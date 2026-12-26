package net.sourceforge.opencamera.pipeline.color

import android.graphics.Bitmap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * Phase 6 (roadmap Tahap 3 + §32): applies a color grade to a bitmap in a
 * documented, fixed order (the §32 requirement to document the
 * transformation order):
 *
 *  1. tone curve LUT (display-encoded domain),
 *  2. saturation around Rec. 601 luma (display domain approximation),
 *  3. optional .cube LUT (display-encoded input; output taken as-is),
 *  4. gamma transfer: sRGB decode -> target encode (identity for SRGB).
 *
 * Work runs in horizontal bands so the intermediate pixel buffers stay
 * bounded regardless of the image size (same banding pattern as the Phase 3
 * resampler); [isCancelled] is polled once per band so queue cancellation
 * lands within one band of work, and [onProgress] reports the fraction of
 * finished rows in 0..1.
 */
class ColorGradeRenderer(
    /** Tone LUT from [ToneCurve.buildLut], or null for identity. */
    private val toneLut: FloatArray?,
    /** Saturation multiplier; 1 = neutral, 0 = grayscale. */
    private val saturation: Float,
    /** Optional parsed .cube LUT. */
    private val lut: CubeLut?,
    /** Gamma stage; null skips step 4 entirely. */
    private val gamma: GammaCurve?,
) {

    /**
     * Grades [src] into a fresh mutable ARGB_8888 copy; the source bitmap
     * is left untouched and must be recycled by the caller.
     */
    fun processBitmap(
        src: Bitmap,
        bandRows: Int = DEFAULT_BAND_ROWS,
        isCancelled: () -> Boolean = { false },
        onProgress: (fraction: Float) -> Unit = {},
    ): Bitmap {
        require(bandRows >= 1) { "bandRows must be >= 1" }
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw IllegalStateException("could not copy the source bitmap")
        val w = src.width
        val h = src.height
        var bandStart = 0
        while (bandStart < h) {
            if (isCancelled()) throw CancellationException("color grade cancelled")
            val rows = minOf(bandRows, h - bandStart)
            val pixels = IntArray(w * rows)
            src.getPixels(pixels, 0, w, 0, bandStart, w, rows)
            for (i in pixels.indices) {
                pixels[i] = gradePixel(pixels[i])
            }
            out.setPixels(pixels, 0, w, 0, bandStart, w, rows)
            bandStart += rows
            onProgress(bandStart.toFloat() / h)
        }
        return out
    }

    private fun gradePixel(pixel: Int): Int {
        var r = (pixel ushr 16 and 0xFF) / 255f
        var g = (pixel ushr 8 and 0xFF) / 255f
        var b = (pixel and 0xFF) / 255f

        toneLut?.let {
            r = sampleLut(it, r)
            g = sampleLut(it, g)
            b = sampleLut(it, b)
        }

        if (saturation != 1f) {
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            r = luma + (r - luma) * saturation
            g = luma + (g - luma) * saturation
            b = luma + (b - luma) * saturation
        }

        lut?.let {
            val out = it.sample(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
            r = out.r
            g = out.g
            b = out.b
        }

        gamma?.let {
            r = it.apply(r)
            g = it.apply(g)
            b = it.apply(b)
        }

        return (pixel and 0xFF000000.toInt()) or
            (toByte255(r) shl 16) or
            (toByte255(g) shl 8) or
            toByte255(b)
    }

    companion object {
        const val DEFAULT_BAND_ROWS = 128

        private fun sampleLut(lut: FloatArray, v: Float): Float {
            val index = (v.coerceIn(0f, 1f) * (lut.size - 1)).roundToInt()
            return lut[index]
        }

        private fun toByte255(v: Float): Int = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    }
}
