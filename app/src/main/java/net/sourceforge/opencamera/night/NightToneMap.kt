package net.sourceforge.opencamera.night

import kotlin.math.pow

/**
 * Phase 8 (TECHNOLOGY_ANALYSIS.md §3 "Night Mode"): the night tone map -
 * the final brightening stage applied ONCE to the merged output of the
 * Phase 7 engine, in linear light.
 *
 * The merge itself stays in the reference exposure domain (the Phase 7
 * `HdrPlusPipeline` normalizes every frame there); the planned positive
 * gain is a single tone-map pass afterwards, which keeps alignment and
 * robustness decisions independent of the boost. Order of operations, all
 * in linear light and documented for reproducibility (§32 of the owner's
 * master analysis):
 *
 *  1. **Gain** `2^targetGainStops` per channel - the planned brightening;
 *  2. **Shadow lift** - near-black linear values rise by up to
 *     [shadowLift] * [SHADOW_FLOOR_LINEAR] (a gentle floor so night blacks
 *     do not read as crushed while highlights stay untouched);
 *  3. **Highlight shoulder** (gain > 1 only) - everything above
 *     [shoulderStartLinear] is compressed smoothly into
 *     [shoulderStartLinear]..1 with a smoothstep, so even an over-planned
 *     gain NEVER clips to white; the curve is monotonic and bounded by
 *     construction. At gain <= 1 nothing can exceed the range, so the map
 *     is the exact sRGB identity apart from the lift.
 *
 * sRGB decode/encode use the canonical transfer functions (same formulas as
 * the Phase 6 `GammaCurve` and Phase 7 `BurstMerger`, kept self-contained
 * per the repo's self-contained-package pattern). The input array is never
 * mutated; a fresh array is returned.
 *
 * Pure JVM; covered by NightToneMapTest.
 */
class NightToneMap(
    /** Linear-light level where the highlight shoulder starts (0..1). */
    private val shoulderStartLinear: Float = DEFAULT_SHOULDER_START,
    /** Shadow lift strength, 0 = none (validator caps at [MAX_SHADOW_LIFT]). */
    private val shadowLift: Double = DEFAULT_SHADOW_LIFT,
) {
    init {
        require(shoulderStartLinear in 0.1f..0.9f) {
            "shoulderStartLinear must be within 0.1..0.9, was $shoulderStartLinear"
        }
        require(shadowLift in 0.0..MAX_SHADOW_LIFT) {
            "shadowLift must be within 0..$MAX_SHADOW_LIFT, was $shadowLift"
        }
    }

    /**
     * Applies the night tone map and returns a NEW pixel array. Alpha
     * travels from the input untouched; [targetGainStops] may be 0 (the
     * lift still applies).
     */
    fun apply(pixels: IntArray, targetGainStops: Double): IntArray {
        require(targetGainStops >= 0.0) { "targetGainStops must be >= 0, was $targetGainStops" }
        val gain = 2.0.pow(targetGainStops).toFloat()
        val lift = shadowLift.toFloat()
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = encodeByte(mapLinear(linearOf(p ushr 16 and 0xFF), gain, lift))
            val g = encodeByte(mapLinear(linearOf(p ushr 8 and 0xFF), gain, lift))
            val b = encodeByte(mapLinear(linearOf(p and 0xFF), gain, lift))
            out[i] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    /**
     * One channel, linear light: gain -> shadow lift -> highlight shoulder,
     * clamped to 0..1. The shoulder engages only when the gain actually
     * pushes (gain > 1): at gain <= 1 no value can exceed the sRGB range,
     * so the map is the exact identity apart from the shadow lift. Exposed
     * for tests so the curve is pinned exactly.
     */
    internal fun mapLinear(v: Float, gain: Float, lift: Float): Float {
        var x = v * gain
        // Shadow lift: values below the floor rise toward the floor, zero at
        // the floor itself. The slope stays positive for lift <= 0.45.
        if (x < SHADOW_FLOOR_LINEAR && lift > 0f) {
            x += lift * (SHADOW_FLOOR_LINEAR - x) * (1f - x / SHADOW_FLOOR_LINEAR)
        }
        // Highlight shoulder: smoothstep compression above the start level,
        // only once the gain can push values out of range.
        if (gain > 1f && x > shoulderStartLinear) {
            val t = ((x - shoulderStartLinear) / (1f - shoulderStartLinear)).coerceIn(0f, 1f)
            val s = t * t * (3f - 2f * t)
            x = shoulderStartLinear + (1f - shoulderStartLinear) * s
        }
        return x.coerceIn(0f, 1f)
    }

    companion object {
        /** Default shoulder start: the top half of linear light rolls off. */
        const val DEFAULT_SHOULDER_START = 0.5f

        /** Default shadow lift strength. */
        const val DEFAULT_SHADOW_LIFT = 0.12

        /** Validator cap: beyond this the lift slope would turn negative. */
        const val MAX_SHADOW_LIFT = 0.45

        /** Linear-light floor the shadow lift acts below. */
        const val SHADOW_FLOOR_LINEAR = 0.08f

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
