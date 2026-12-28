package net.sourceforge.opencamera.gpu

/**
 * Phase 11a — pure-Kotlin CPU reference kernels for the port of
 * `app/src/main/rs/create_mtb.rs`.
 *
 * Three roles, mirroring the Phase 6-9 engine convention:
 *  1. Parity oracle — these are 1:1 ports of the RS kernel math over the
 *     same wire formats (ARGB ints in, single-byte MTB out), so the JVM
 *     suite pins the numeric contract the GLSL must match (the GLSL is
 *     validated structurally by MtbShaderSourcesTest; the numeric contract
 *     lives here and in CpuMtbKernelsTest).
 *  2. CPU fallback — [MtbGpuOps] routes here whenever GLES 3.1 compute is
 *     unavailable (ES 3.0-only device, driver failure, oversized image).
 *  3. Documented semantics for Phase 11b — the align_mtb port consumes the
 *     same single-byte MTB wire format these kernels produce.
 *
 * Pixel format: Android `Bitmap.getPixel` ARGB ints
 * (`a shl 24 | r shl 16 | g shl 8 | b`), matching the ARGB_8888 allocations
 * the legacy RS path uploads. Output: row-major single-byte MTB — the exact
 * `Element.U8` allocation layout of HDRProcessor.autoAlignment.
 */
object CpuMtbKernels {
    /** The noise band — must equal min_diff_c in HDRProcessor.autoAlignment()
     *  (and create_mtb.rs's `diff <= 4`). */
    const val MIN_DIFF_C = 4

    /** Median clamp applied by HDRProcessor.autoAlignment before dispatch
     *  ("avoid too low/high median_values" — keeps dark/light pixels from
     *  reading as noise): max(min_diff_c+1, min(255-(min_diff_c+1), median)). */
    fun clampMedianValue(median: Int): Int =
        median.coerceIn(MIN_DIFF_C + 1, 255 - (MIN_DIFF_C + 1))

    /** max(r,g,b) of an ARGB int — the RS `max(in.r, max(in.g, in.b))`. */
    fun maxChannelValue(argb: Int): Int {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return maxOf(r, g, b)
    }

    /**
     * Port of `create_mtb.rs / create_mtb`: threshold the max channel
     * against [medianValue] over the window [startX, startX + outWidth) x
     * [startY, startY + outHeight); result index (x, y) stores
     * 127 inside the noise band (|value - median| <= [MIN_DIFF_C]),
     * 0 at or below the median, 255 above it.
     */
    fun createMtb(
        argb: IntArray,
        inputWidth: Int,
        inputHeight: Int,
        medianValue: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): ByteArray {
        validateWindow(argb, inputWidth, inputHeight, startX, startY, outWidth, outHeight)
        val out = ByteArray(outWidth * outHeight)
        for (y in 0 until outHeight) {
            for (x in 0 until outWidth) {
                val value = maxChannelValue(argb[(startY + y) * inputWidth + (startX + x)])
                out[y * outWidth + x] = thresholdAgainstMedian(value, medianValue)
            }
        }
        return out
    }

    /**
     * Port of `create_mtb.rs / create_greyscale`: the max channel value
     * written through unchanged (the panorama/align greyscale path).
     */
    fun createGreyscale(
        argb: IntArray,
        inputWidth: Int,
        inputHeight: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): ByteArray {
        validateWindow(argb, inputWidth, inputHeight, startX, startY, outWidth, outHeight)
        val out = ByteArray(outWidth * outHeight)
        for (y in 0 until outHeight) {
            for (x in 0 until outWidth) {
                out[y * outWidth + x] =
                    maxChannelValue(argb[(startY + y) * inputWidth + (startX + x)]).toByte()
            }
        }
        return out
    }

    /**
     * Port of `create_mtb.rs / create_greyscale_f`: the float3 input
     * (noise-reduction average allocation, rgb triplets) is quantized with
     * the RS `(uchar)clamp(v + 0.5f, 0.0f, 255.0f)` cast — truncation after
     * the clamp — then max(r,g,b) passes through.
     */
    fun createGreyscaleFloat(
        rgb: FloatArray,
        inputWidth: Int,
        inputHeight: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ): ByteArray {
        require(rgb.size >= inputWidth * inputHeight * 3) {
            "rgb triplets must cover the input, got ${rgb.size} floats for $inputWidth x $inputHeight"
        }
        validateWindow(
            placeholderArgb = null,
            inputWidth = inputWidth,
            inputHeight = inputHeight,
            startX = startX,
            startY = startY,
            outWidth = outWidth,
            outHeight = outHeight,
        )
        val out = ByteArray(outWidth * outHeight)
        for (y in 0 until outHeight) {
            for (x in 0 until outWidth) {
                val base = ((startY + y) * inputWidth + (startX + x)) * 3
                val value = maxOf(
                    quantizeChannel(rgb[base]),
                    quantizeChannel(rgb[base + 1]),
                    quantizeChannel(rgb[base + 2]),
                )
                out[y * outWidth + x] = value.toByte()
            }
        }
        return out
    }

    /** The exact RS threshold ladder of `create_mtb.rs / create_mtb`. */
    fun thresholdAgainstMedian(value: Int, medianValue: Int): Byte {
        val diff = if (value > medianValue) value - medianValue else medianValue - value
        return when {
            diff <= MIN_DIFF_C -> 127.toByte()
            value <= medianValue -> 0.toByte()
            else -> 255.toByte()
        }
    }

    /** (uchar)clamp(v + 0.5f, 0.0f, 255.0f) — truncation after the clamp. */
    fun quantizeChannel(v: Float): Int = v.plus(0.5f).coerceIn(0.0f, 255.0f).toInt()

    /**
     * The window must lie strictly inside the input — the GL port reads
     * (start + result) with no clamping, exactly like the RS launch options
     * window. A caller passing an out-of-bounds window has a coordinate
     * bug; fail fast rather than silently reading wrapped pixels.
     */
    private fun validateWindow(
        placeholderArgb: IntArray?,
        inputWidth: Int,
        inputHeight: Int,
        startX: Int,
        startY: Int,
        outWidth: Int,
        outHeight: Int,
    ) {
        require(placeholderArgb == null || placeholderArgb.size >= inputWidth * inputHeight) {
            "pixels must cover the input, got ${placeholderArgb?.size} for $inputWidth x $inputHeight"
        }
        require(inputWidth > 0 && inputHeight > 0) {
            "input must be non-empty, got $inputWidth x $inputHeight"
        }
        require(outWidth > 0 && outHeight > 0) {
            "output must be non-empty, got $outWidth x $outHeight"
        }
        require(startX >= 0 && startY >= 0) { "start must be >= 0, got ($startX, $startY)" }
        require(startX + outWidth <= inputWidth && startY + outHeight <= inputHeight) {
            "window ($startX, $startY) + ($outWidth, $outHeight) exceeds input ($inputWidth, $inputHeight)"
        }
    }
}
