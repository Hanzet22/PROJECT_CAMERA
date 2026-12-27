package net.sourceforge.opencamera.night

import kotlin.math.pow

/**
 * Phase 8 (TECHNOLOGY_ANALYSIS.md §3 "Night Mode"): dark-frame subtraction -
 * the fixed-pattern noise remover of long-exposure night captures
 * (sensor §2.3 "dark-frame subtraction" and §2.2 "hot-pixel correction" of
 * the owner's master analysis).
 *
 * A dark frame is a capture of the same scene with the lens covered: it
 * contains nothing but the sensor's own output at the active exposure -
 * dark current, read offsets and STUCK/HOT pixels (coordinates whose output
 * is bright regardless of light). Two corrections are applied here:
 *
 *  1. **Hot-pixel replacement**: coordinates where the dark frame exceeds
 *     [hotPixelLinearThreshold] in any channel are flagged; at those
 *     coordinates BOTH the frame and the dark value are replaced by the
 *     mean of their NON-hot 4-neighbors before subtraction. Replacing in
 *     both images keeps the subtraction consistent (frame_corrected -
 *     dark_corrected), so a hot spot becomes the surrounding level instead
 *     of a black hole. The trade-off matches real implementations: genuine
 *     scene detail at a hot coordinate is surrendered.
 *  2. **Linear-light subtraction**: every channel is decoded to linear
 *     light (canonical sRGB, self-contained LUT as in Phase 6/7), the dark
 *     value is subtracted and the result clamped at zero - dark current is
 *     additive in linear light, so subtracting there is the honest model.
 *
 * The dark frame should be captured at settings matching the frames it
 * corrects (a lens-cap shot of the same burst); it is applied per frame in
 * the frame's own exposure domain, before any EV normalization. Inputs are
 * never mutated; a fresh array is returned.
 *
 * Pure JVM; covered by DarkFrameSubtractorTest.
 */
class DarkFrameSubtractor(
    /** Linear-light dark value above which a coordinate counts as hot. */
    private val hotPixelLinearThreshold: Float = DEFAULT_HOT_PIXEL_LINEAR,
) {
    init {
        require(hotPixelLinearThreshold in 0.05f..0.99f) {
            "hotPixelLinearThreshold must be within 0.05..0.99, was $hotPixelLinearThreshold"
        }
    }

    /**
     * Subtracts [dark] from [frame]. Both buffers must be [width] x [height]
     * ARGB_8888; a fresh corrected array is returned.
     */
    fun subtract(frame: IntArray, dark: IntArray, width: Int, height: Int): IntArray {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(frame.size == width * height) { "frame size mismatch" }
        require(dark.size == width * height) { "dark size mismatch" }

        // Hot mask: any channel of the DARK frame above the threshold.
        val hot = BooleanArray(width * height)
        for (i in hot.indices) {
            val p = dark[i]
            hot[i] = linearOf(p ushr 16 and 0xFF) >= hotPixelLinearThreshold ||
                linearOf(p ushr 8 and 0xFF) >= hotPixelLinearThreshold ||
                linearOf(p and 0xFF) >= hotPixelLinearThreshold
        }

        val out = IntArray(frame.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val fp = frame[i]
                val dp = dark[i]
                out[i] = if (hot[i]) {
                    // Hot coordinate: replace BOTH values with the mean of
                    // their non-hot 4-neighbors (read from the ORIGINAL
                    // arrays, never from replaced outputs), then subtract.
                    pixel(
                        fp,
                        clampSub(neighborMean(frame, x, y, width, height, 0), neighborMean(dark, x, y, width, height, 0)),
                        clampSub(neighborMean(frame, x, y, width, height, 1), neighborMean(dark, x, y, width, height, 1)),
                        clampSub(neighborMean(frame, x, y, width, height, 2), neighborMean(dark, x, y, width, height, 2)),
                    )
                } else {
                    pixel(
                        fp,
                        clampSub(linearOf(fp ushr 16 and 0xFF), linearOf(dp ushr 16 and 0xFF)),
                        clampSub(linearOf(fp ushr 8 and 0xFF), linearOf(dp ushr 8 and 0xFF)),
                        clampSub(linearOf(fp and 0xFF), linearOf(dp and 0xFF)),
                    )
                }
            }
        }
        return out
    }

    /** Mean linear light of the non-hot 4-neighbors, or the pixel itself when all are hot. */
    private fun neighborMean(pixels: IntArray, x: Int, y: Int, width: Int, height: Int, channel: Int): Float {
        var sum = 0f
        var count = 0
        if (x > 0 && !isHot(pixels, y * width + x - 1)) { sum += channelLinear(pixels, y * width + x - 1, channel); count++ }
        if (x < width - 1 && !isHot(pixels, y * width + x + 1)) { sum += channelLinear(pixels, y * width + x + 1, channel); count++ }
        if (y > 0 && !isHot(pixels, (y - 1) * width + x)) { sum += channelLinear(pixels, (y - 1) * width + x, channel); count++ }
        if (y < height - 1 && !isHot(pixels, (y + 1) * width + x)) { sum += channelLinear(pixels, (y + 1) * width + x, channel); count++ }
        if (count == 0) {
            // Every neighbor is hot (a hot cluster): fall back to the pixel
            // itself - the subtraction still removes its dark component.
            return channelLinear(pixels, y * width + x, channel)
        }
        return sum / count
    }

    private fun isHot(pixels: IntArray, i: Int): Boolean =
        linearOf(pixels[i] ushr 16 and 0xFF) >= hotPixelLinearThreshold ||
            linearOf(pixels[i] ushr 8 and 0xFF) >= hotPixelLinearThreshold ||
            linearOf(pixels[i] and 0xFF) >= hotPixelLinearThreshold

    private fun channelLinear(pixels: IntArray, i: Int, channel: Int): Float =
        linearOf(
            when (channel) {
                0 -> pixels[i] ushr 16 and 0xFF
                1 -> pixels[i] ushr 8 and 0xFF
                else -> pixels[i] and 0xFF
            }
        )

    private fun clampSub(frameLinear: Float, darkLinear: Float): Float =
        (frameLinear - darkLinear).coerceAtLeast(0f)

    private fun pixel(original: Int, r: Float, g: Float, b: Float): Int =
        (original and 0xFF000000.toInt()) or
            (encodeByte(r) shl 16) or
            (encodeByte(g) shl 8) or
            encodeByte(b)

    companion object {
        /** Linear 0.5 (~display 0.73): a dark frame never legitimately sits here. */
        const val DEFAULT_HOT_PIXEL_LINEAR = 0.5f

        /** Canonical sRGB decode (display -> linear). */
        internal fun srgbDecode(v: Float): Float =
            if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

        /** Canonical sRGB encode (linear -> display). */
        internal fun srgbEncode(linear: Float): Float =
            if (linear <= 0.0031308f) linear * 12.92f
            else 1.055f * linear.pow(1f / 2.4f) - 0.055f

        private val SRGB_TO_LINEAR = FloatArray(256) { i -> srgbDecode(i / 255f) }

        internal fun linearOf(byte: Int): Float = SRGB_TO_LINEAR[byte.coerceIn(0, 255)]

        internal fun encodeByte(linear: Float): Int =
            (srgbEncode(linear.coerceIn(0f, 1f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
    }
}
