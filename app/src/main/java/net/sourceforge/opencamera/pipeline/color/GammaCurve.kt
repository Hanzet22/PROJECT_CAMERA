package net.sourceforge.opencamera.pipeline.color

import net.sourceforge.opencamera.pipeline.profile.GammaMode
import kotlin.math.pow

/**
 * Phase 6 (roadmap Tahap 3 / §32): gamma stage between sRGB-encoded input
 * pixels and the profile's target transfer function.
 *
 * Input pixels are assumed display-encoded (sRGB, the JPEG/HEIF domain).
 * [apply] converts sRGB -> linear light -> target encoding:
 *  - [GammaMode.SRGB] is the identity round trip,
 *  - [GammaMode.LINEAR] outputs linear light,
 *  - [GammaMode.PURE] applies out = linear^(1/exponent),
 *  - [GammaMode.REC709] applies the ITU-R BT.709 OETF.
 *
 * The transformation order is documented on [ColorGradeRenderer] per the
 * roadmap §32 requirement ("document transformation order").
 *
 * Pure JVM; covered by GammaCurveTest.
 */
class GammaCurve(
    val mode: GammaMode,
    /** Exponent for [GammaMode.PURE] (must be > 0). */
    val exponent: Float = 2.2f,
) {
    init {
        require(exponent > 0f) { "gamma exponent must be > 0, was $exponent" }
    }

    /** Maps one sRGB-encoded channel value (0..1) to the target encoding. */
    fun apply(srgbEncoded: Float): Float {
        val v = srgbEncoded.coerceIn(0f, 1f)
        if (mode == GammaMode.SRGB) return v
        val linear = srgbDecode(v)
        return when (mode) {
            GammaMode.LINEAR -> linear
            GammaMode.PURE -> linear.pow(1f / exponent)
            GammaMode.REC709 -> rec709Encode(linear)
            GammaMode.SRGB -> v
        }
    }

    companion object {
        /** sRGB EOTF decode (display -> linear). */
        fun srgbDecode(v: Float): Float =
            if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

        /** sRGB encode (linear -> display); exposed for round-trip tests. */
        fun srgbEncode(linear: Float): Float =
            if (linear <= 0.0031308f) linear * 12.92f
            else 1.055f * linear.pow(1f / 2.4f) - 0.055f

        /** ITU-R BT.709 OETF encode (linear -> display). */
        fun rec709Encode(linear: Float): Float =
            if (linear < 0.018f) linear * 4.5f
            else 1.099f * linear.pow(0.45f) - 0.099f
    }
}
