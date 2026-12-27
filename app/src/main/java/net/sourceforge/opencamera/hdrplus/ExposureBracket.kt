package net.sourceforge.opencamera.hdrplus

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3, roadmap §11 "Multi-frame burst
 * capture HDR+ style"): physical capture limits of the active camera, taken
 * from Camera2 characteristics (SENSOR_INFO_SENSITIVITY_RANGE,
 * SENSOR_INFO_EXPOSURE_TIME_RANGE). The planner clamps every bracket step to
 * these bounds and compensates the residual gain through ISO, exactly the
 * way GCam-style bracketing behaves when the exposure time saturates.
 */
data class DeviceLimits(
    val minIso: Int,
    val maxIso: Int,
    val minExposureNs: Long,
    val maxExposureNs: Long,
)

/**
 * One planned frame of the bracket. [evOffsetStops] is what the bracket
 * asked for; [effectiveEvStops] is what the device can actually deliver once
 * the exposure time and ISO were clamped to [DeviceLimits] - the burst merge
 * uses the achieved values, never the requested ones.
 */
data class BracketFrame(
    /** Position in the capture order (0 = first frame to shoot). */
    val sequenceIndex: Int,
    /** Requested EV offset from the base exposure, in stops. */
    val evOffsetStops: Double,
    /** ISO to capture with (already clamped to the device range). */
    val iso: Int,
    /** Exposure time to capture with, in nanoseconds (clamped, flicker-safe when enabled). */
    val exposureNs: Long,
    /** True when the device limits forced gain compensation through ISO. */
    val compensatedByIso: Boolean,
    /** Achieved EV relative to the base exposure: log2(exposure * iso / base). */
    val effectiveEvStops: Double,
)

/**
 * Phase 7: HDR+-style exposure bracket planner.
 *
 * Given a base exposure it lays out an even span of EV offsets around 0
 * (e.g. 5 frames / 4 stops -> [-2, -1, 0, +1, +2]) and returns them in the
 * capture order HDR+ uses: the base frame first, then alternating
 * under/over exposures with growing magnitude (0, -1, +1, -2, +2). Shooting
 * the darker frame before the brighter one at each magnitude step spreads
 * motion across the bracket instead of stacking it.
 *
 * Exposure changes are realized on the exposure time first; when the time
 * saturates against [DeviceLimits] the remaining gain moves to ISO (and vice
 * versa on the short end). With [flickerSafe] enabled, exposure times above
 * one flicker period are rounded to whole multiples of 10 ms (1/100 s), the
 * common period of 50/60 Hz mains, and the rounding error is compensated
 * through ISO again.
 *
 * Pure JVM; covered by ExposureBracketPlannerTest.
 */
class ExposureBracketPlanner(
    private val limits: DeviceLimits,
    private val flickerSafe: Boolean = false,
) {
    init {
        require(limits.minIso in 1..limits.maxIso) { "ISO range must satisfy 1 <= min <= max" }
        require(limits.minExposureNs in 1..limits.maxExposureNs) {
            "exposure range must satisfy 1ns <= min <= max"
        }
    }

    /**
     * Plans [frameCount] frames around the base exposure. [spanStops] is the
     * full width of the bracket (2.0 = one stop under + one stop over).
     */
    fun plan(baseIso: Int, baseExposureNs: Long, frameCount: Int, spanStops: Double = DEFAULT_SPAN_STOPS): List<BracketFrame> {
        require(frameCount in 1..MAX_FRAMES) { "frameCount must be within 1..$MAX_FRAMES, was $frameCount" }
        require(spanStops in 0.5..MAX_SPAN_STOPS) { "spanStops must be within 0.5..$MAX_SPAN_STOPS, was $spanStops" }

        val iso = baseIso.coerceIn(limits.minIso, limits.maxIso)
        val exposure = baseExposureNs.coerceIn(limits.minExposureNs, limits.maxExposureNs)
        val baseProduct = exposure.toDouble() * iso

        val offsets = requestedOffsets(frameCount, spanStops)
        val frames = offsets.map { offset -> realize(offset, iso, exposure, baseProduct) }

        // Capture order: base frame first, then |offset| ascending with the
        // darker (negative) frame before the brighter one on each magnitude.
        val ordered = frames.sortedWith(
            compareBy({ abs(it.evOffsetStops) }, { it.evOffsetStops })
        )
        return ordered.mapIndexed { index, frame -> frame.copy(sequenceIndex = index) }
    }

    /** Even linspace across the span; for even counts the closest-to-zero offset snaps to 0. */
    private fun requestedOffsets(frameCount: Int, spanStops: Double): List<Double> {
        if (frameCount == 1) return listOf(0.0)
        val half = spanStops / 2.0
        val step = spanStops / (frameCount - 1)
        val offsets = List(frameCount) { i -> -half + step * i }
        if (frameCount % 2 == 0) {
            val nearest = offsets.minByOrNull { abs(it) } ?: 0.0
            return offsets.map { if (it == nearest) 0.0 else it }
        }
        return offsets
    }

    /** Converts one requested EV offset into achievable (iso, exposureNs). */
    private fun realize(offset: Double, baseIso: Int, baseExposureNs: Long, baseProduct: Double): BracketFrame {
        val targetProduct = baseProduct * SMALL_OFFSET.pow(offset)
        val desiredExposure = baseExposureNs * SMALL_OFFSET.pow(offset)
        var exposureNs = desiredExposure.roundToLong().coerceIn(limits.minExposureNs, limits.maxExposureNs)
        if (flickerSafe && exposureNs > FLICKER_PERIOD_NS) {
            exposureNs = (exposureNs.toDouble() / FLICKER_PERIOD_NS).roundToLong()
                .coerceAtLeast(1L) * FLICKER_PERIOD_NS
            exposureNs = exposureNs.coerceIn(limits.minExposureNs, limits.maxExposureNs)
        }
        val targetIso = targetProduct / exposureNs
        val roundedIso = targetIso.roundToInt().coerceIn(limits.minIso, limits.maxIso)
        val compensated = desiredExposure.roundToLong() != exposureNs ||
            abs(targetIso - roundedIso) > ISO_COMPENSATION_TOLERANCE
        val effective = log2(exposureNs.toDouble() * roundedIso / baseProduct)
        return BracketFrame(
            sequenceIndex = 0,
            evOffsetStops = offset,
            iso = roundedIso,
            exposureNs = exposureNs,
            compensatedByIso = compensated,
            effectiveEvStops = effective,
        )
    }

    companion object {
        /** Default bracket width: +/-2 stops around the base exposure. */
        const val DEFAULT_SPAN_STOPS = 4.0

        /** HDR+-style burst length cap for the planner (3-7 frames per the roadmap). */
        const val MAX_FRAMES = 7

        const val MAX_SPAN_STOPS = 8.0

        /** 10 ms = 1/100 s, the common period of 50/60 Hz mains flicker. */
        const val FLICKER_PERIOD_NS = 10_000_000L

        /** Rounding slack before an ISO change counts as real compensation. */
        const val ISO_COMPENSATION_TOLERANCE = 0.5

        private val SMALL_OFFSET = 2.0
    }
}
