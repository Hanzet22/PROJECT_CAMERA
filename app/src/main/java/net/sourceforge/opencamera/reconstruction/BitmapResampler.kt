package net.sourceforge.opencamera.reconstruction

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * PROJECT_CAMERA Phase 3a: high-quality separable resampler for the
 * reconstruction pipeline.
 *
 * Design notes:
 * - Two-pass (horizontal then vertical) convolution with pre-computed,
 *   normalized per-destination weight tables ([ResampleKernel]).
 * - Runs premultiplied (alpha-weighted) so transparent edges and the JPEG
 *   alpha=255 case are both filtered correctly; unpremultiplied again on
 *   write with alpha-safe clamping (negative Lanczos lobes included).
 * - Minification anti-aliasing: the kernel is stretched by src/dst when
 *   downscaling, so the filter always covers enough source pixels.
 * - Banded processing: the intermediate (horizontal-pass) buffer is bounded
 *   to [BAND_BUDGET_BYTES] regardless of image size, with vertical bands
 *   extended by the kernel margin so banding is bit-identical to a full
 *   single-buffer pass.
 *
 * The algorithm was validated against a reference implementation before
 * porting: weight normalization for all kernels and scales, band-vs-full
 * equivalence, solid-image invariance and monotonic-gradient preservation.
 */
object BitmapResampler {

    /** Peak memory (bytes) allowed for the intermediate pass buffer. */
    private const val BAND_BUDGET_BYTES = 48L * 1024L * 1024L

    private const val INV_255 = 1f / 255f

    /** Pre-computed, normalized resampling weights for one axis. */
    internal class AxisTables(
        val indices: Array<IntArray>,
        val weights: Array<FloatArray>
    )

    /** Resamples [src] to [dstWidth] x [dstHeight] using [kernel]. */
    fun resample(src: Bitmap, dstWidth: Int, dstHeight: Int, kernel: ResampleKernel): Bitmap {
        require(dstWidth > 0 && dstHeight > 0) { "destination size must be positive" }
        if (src.width == dstWidth && src.height == dstHeight) {
            return src.copy(Bitmap.Config.ARGB_8888, false)
        }
        val srcPixels = IntArray(src.width * src.height)
        src.getPixels(srcPixels, 0, src.width, 0, 0, src.width, src.height)
        val dstPixels = resamplePixels(srcPixels, src.width, src.height, dstWidth, dstHeight, kernel)
        val dst = Bitmap.createBitmap(dstWidth, dstHeight, Bitmap.Config.ARGB_8888)
        dst.setPixels(dstPixels, 0, dstWidth, 0, 0, dstWidth, dstHeight)
        return dst
    }

    /**
     * Resamples a packed ARGB_8888 pixel array. Cheap no-op when the size is
     * unchanged (a correct kernel at scale 1 is the identity anyway).
     */
    fun resamplePixels(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        kernel: ResampleKernel
    ): IntArray {
        require(src.size >= srcW * srcH) { "source buffer smaller than dimensions" }
        require(dstW > 0 && dstH > 0) { "destination size must be positive" }
        if (srcW == dstW && srcH == dstH) {
            return src.copyOf()
        }

        val horizontal = buildAxisTables(srcW, dstW, kernel)
        val vertical = buildAxisTables(srcH, dstH, kernel)

        val out = IntArray(dstW * dstH)
        val computed = BooleanArray(dstH)
        val margin = axisMargin(srcH, dstH, kernel)
        val bandRows = max(32, min(srcH, (BAND_BUDGET_BYTES / (dstW * 16L)).toInt()))

        var bandStart = 0
        while (bandStart < srcH) {
            val bandEnd = min(srcH, bandStart + bandRows)
            val rowStart = max(0, bandStart - margin)
            val rowEnd = min(srcH, bandEnd + margin)
            val bandHeight = rowEnd - rowStart
            // Premultiplied horizontal pass for the extended band rows.
            val temp = FloatArray(bandHeight * dstW * 4)
            horizontalPass(src, srcW, rowStart, rowEnd, dstW, horizontal, temp)
            verticalPass(temp, bandHeight, dstW, out, dstH, vertical, rowStart, computed)
            bandStart = bandEnd
        }

        // Defensive: every destination row must have been covered by some band
        // (the margin guarantees this; if it ever failed, fall back to a full
        // single-buffer pass so output is always complete).
        var missing = false
        for (done in computed) {
            if (!done) {
                missing = true
                break
            }
        }
        if (missing) {
            val temp = FloatArray(srcH * dstW * 4)
            horizontalPass(src, srcW, 0, srcH, dstW, horizontal, temp)
            verticalPass(temp, srcH, dstW, out, dstH, vertical, 0, BooleanArray(dstH))
        }
        return out
    }

    // ------------------------------------------------------------------
    // Passes
    // ------------------------------------------------------------------

    /** Premultiplied horizontal pass: rows [rowStart, rowEnd) into [temp]. */
    private fun horizontalPass(
        src: IntArray,
        srcW: Int,
        rowStart: Int,
        rowEnd: Int,
        dstW: Int,
        tables: AxisTables,
        temp: FloatArray
    ) {
        for (sy in rowStart until rowEnd) {
            val rowBase = sy * srcW
            var t = (sy - rowStart) * dstW * 4
            for (dx in 0 until dstW) {
                val idx = tables.indices[dx]
                val ws = tables.weights[dx]
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for (i in ws.indices) {
                    val p = src[rowBase + idx[i]]
                    val pa = p ushr 24 and 0xFF
                    val w = ws[i]
                    r += (p ushr 16 and 0xFF) * pa * w * INV_255
                    g += (p ushr 8 and 0xFF) * pa * w * INV_255
                    b += (p and 0xFF) * pa * w * INV_255
                    a += pa * w
                }
                temp[t] = r
                temp[t + 1] = g
                temp[t + 2] = b
                temp[t + 3] = a
                t += 4
            }
        }
    }

    /** Vertical pass for destination rows whose window lies inside the band. */
    private fun verticalPass(
        temp: FloatArray,
        bandHeight: Int,
        dstW: Int,
        out: IntArray,
        dstH: Int,
        tables: AxisTables,
        rowStart: Int,
        computed: BooleanArray
    ) {
        val rowEnd = rowStart + bandHeight
        for (dy in 0 until dstH) {
            if (computed[dy]) continue
            val vidx = tables.indices[dy]
            if (vidx[0] < rowStart || vidx[vidx.size - 1] >= rowEnd) continue
            val vws = tables.weights[dy]
            val outBase = dy * dstW
            for (dx in 0 until dstW) {
                var r = 0f
                var g = 0f
                var b = 0f
                var a = 0f
                for (i in vws.indices) {
                    val w = vws[i]
                    val t = ((vidx[i] - rowStart) * dstW + dx) * 4
                    r += temp[t] * w
                    g += temp[t + 1] * w
                    b += temp[t + 2] * w
                    a += temp[t + 3] * w
                }
                out[outBase + dx] = packPixel(r, g, b, a)
            }
            computed[dy] = true
        }
    }

    /** Unpremultiplies and packs to ARGB with channel clamping. */
    private fun packPixel(r: Float, g: Float, b: Float, a: Float): Int {
        val av = (a + 0.5f).toInt().coerceIn(0, 255)
        if (av <= 0) return 0
        val safeA = max(a, 1e-6f)
        val rr = ((r * 255f / safeA) + 0.5f).toInt().coerceIn(0, 255)
        val gg = ((g * 255f / safeA) + 0.5f).toInt().coerceIn(0, 255)
        val bb = ((b * 255f / safeA) + 0.5f).toInt().coerceIn(0, 255)
        return (av shl 24) or (rr shl 16) or (gg shl 8) or bb
    }

    // ------------------------------------------------------------------
    // Weight tables
    // ------------------------------------------------------------------

    /**
     * Builds the normalized weight table for one axis. The kernel is
     * stretched by src/dst when minifying (filterScale > 1) so downscales
     * stay anti-aliased; edge taps are clamped into the source range.
     */
    private fun buildAxisTables(srcSize: Int, dstSize: Int, kernel: ResampleKernel): AxisTables {
        val scale = dstSize.toDouble() / srcSize
        // Phase 3 CI fix: keep this a Float - the Double 1.0/scale form fed a
        // Double division into kernel.weight(Float) and failed to compile.
        val filterScale = (if (scale < 1.0) 1.0 / scale else 1.0).toFloat()
        val support = kernel.support * filterScale

        val maxTaps = (2 * support).toInt() + 3
        val idxBuf = IntArray(maxTaps)
        val wBuf = FloatArray(maxTaps)

        val indices = arrayOfNulls<IntArray>(dstSize)
        val weights = arrayOfNulls<FloatArray>(dstSize)

        for (i in 0 until dstSize) {
            val center = ((i + 0.5) / scale - 0.5).toFloat()
            val left = ceil(center - support).toInt()
            val right = floor(center + support).toInt()
            var n = 0
            var sum = 0f
            var s = left
            while (s <= right && n < maxTaps) {
                val w = kernel.weight((s - center) / filterScale)
                if (w != 0f) {
                    idxBuf[n] = s.coerceIn(0, srcSize - 1)
                    wBuf[n] = w
                    sum += w
                    n++
                }
                s++
            }
            if (n == 0 || sum <= 1e-6f) {
                // Degenerate window: fall back to nearest source pixel.
                val nearest = center.toInt().coerceIn(0, srcSize - 1)
                indices[i] = intArrayOf(nearest)
                weights[i] = floatArrayOf(1f)
            } else {
                val ii = IntArray(n)
                val ww = FloatArray(n)
                for (j in 0 until n) {
                    ii[j] = idxBuf[j]
                    ww[j] = wBuf[j] / sum
                }
                indices[i] = ii
                weights[i] = ww
            }
        }
        @Suppress("UNCHECKED_CAST")
        return AxisTables(indices as Array<IntArray>, weights as Array<FloatArray>)
    }

    /** Vertical band margin: how far a filter window can reach from its center. */
    private fun axisMargin(srcSize: Int, dstSize: Int, kernel: ResampleKernel): Int {
        val scale = dstSize.toDouble() / srcSize
        val filterScale = if (scale < 1.0) 1.0 / scale else 1.0
        return ceil(kernel.support * filterScale.toFloat()).toInt() + 1
    }
}
