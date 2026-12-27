package net.sourceforge.opencamera.night

import net.sourceforge.opencamera.hdrplus.ImageLuma
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Phase 8 (TECHNOLOGY_ANALYSIS.md §3 "Night Mode (multi-frame)", the Night
 * Sight row of the high-priority table): the Night Sight-style planner that
 * turns metering statistics of a staged burst into a concrete merge plan -
 * how much positive gain to apply, how many frames to stack, and whether a
 * dark frame is worth subtracting.
 *
 * The planner is the Night-mode counterpart of the Phase 7
 * `ExposureBracketPlanner`: that one plans what to SHOOT against device
 * limits; this one plans what to DO with frames that were already shot,
 * from measured scene evidence. All thresholds are named constants and all
 * decisions are deterministic, so JVM tests pin the exact behavior.
 *
 * Inputs (measured on display luma 0..1, see [measureScene] /
 * [measureMotion]):
 *  - [SceneStats]: P50/P95 percentiles, highlight fraction and a relative
 *    noise estimate of the reference frame;
 *  - [MotionStats]: mean/worst inter-frame motion of the staged burst.
 *
 * Decisions:
 *  - **Target gain**: brighten the P50 mid-tone to [targetMidLuma] with a
 *    linear-light gain `decode(target) / decode(p50)` (the same canonical
 *    sRGB transfer the Phase 6/7 engines use, kept self-contained), capped
 *    by [maxGainStops] and by the highlight cap `decode(0.95) / decode(p95)`
 *    so a window or a lamp in the frame limits the amplification instead of
 *    clipping. Gain <= [LOW_GAIN_STOPS] is reported as 0 (no night merge
 *    needed); a scene that is already bright simply gets no boost.
 *  - **Frame count**: motion ladder - HIGH motion caps the stack at
 *    [MOTION_FRAMES_HIGH] frames (ghosting dominates), MODERATE at
 *    [MOTION_FRAMES_MODERATE], LOW lets the darkness cap decide. Bright
 *    scenes (gain <= [LOW_GAIN_STOPS]) never need long stacks.
 *  - **Dark frame**: recommended only when the gain is worth the noise
 *    floor it removes (>= [DARK_FRAME_GAIN_STOPS] stops) and one was staged.
 *
 * Pure JVM; covered by NightPlannerTest.
 */
class NightPlanner(
    /** Display-luma mid-tone (P50) the merge should land near. */
    private val targetMidLuma: Double = DEFAULT_TARGET_MID_LUMA,
    /** Hard cap of the positive gain, in stops. */
    private val maxGainStops: Double = DEFAULT_MAX_GAIN_STOPS,
    /** Stack length cap for static dark scenes. */
    private val maxFrames: Int = DEFAULT_MAX_FRAMES,
) {
    init {
        require(targetMidLuma in 0.05..0.95) { "targetMidLuma must be within 0.05..0.95" }
        require(maxGainStops in 0.0..MAX_GAIN_STOPS_LIMIT) {
            "maxGainStops must be within 0..$MAX_GAIN_STOPS_LIMIT, was $maxGainStops"
        }
        require(maxFrames in 2..MAX_FRAMES_LIMIT) { "maxFrames must be within 2..$MAX_FRAMES_LIMIT" }
    }

    /** Measured luminance statistics of the reference frame (display luma 0..1). */
    data class SceneStats(
        val meanLuma: Double,
        val p50Luma: Double,
        val p95Luma: Double,
        /** Fraction of samples at or above [HIGHLIGHT_FRACTION_LUMA]. */
        val highlightFraction: Double,
        /** Mean absolute Laplacian - a relative noise estimate (display luma). */
        val noiseEstimate: Double,
    )

    /** Inter-frame motion metering of the staged burst (display luma planes). */
    data class MotionStats(
        /** Mean absolute luma difference between consecutive frames. */
        val meanMotion: Double,
        /** Worst consecutive-frame motion (max over the pairs). */
        val maxMotion: Double,
    )

    /** Motion advisory for the studio readout, derived from [MotionStats.maxMotion]. */
    enum class MotionAdvisory { LOW, MODERATE, HIGH }

    /**
     * The concrete merge plan. Tests construct it directly; the studio
     * receives it from [plan].
     */
    data class NightPlan(
        /** Positive EV gain applied once on the merged output, in stops (>= 0). */
        val targetGainStops: Double,
        /** How many of the staged frames the merge consumes (>= 1). */
        val useFrameCount: Int,
        /** Whether the staged dark frame is subtracted. */
        val useDarkFrame: Boolean,
        /** Motion advisory the frame-count ladder derived. */
        val motionAdvisory: MotionAdvisory,
        /** True when the highlight cap pulled the gain below the mid-tone request. */
        val highlightLimited: Boolean,
        /**
         * Rough relative noise sigma of the merged output after temporal
         * averaging and gain (advisory readout only): gain amplifies noise,
         * averaging over N-1 alternates divides it by sqrt(N-1).
         */
        val estimatedMergedSigma: Double,
    )

    /**
     * Plans the merge. [availableFrames] is how many frames were staged,
     * [darkFrameAvailable] whether a dark frame was staged.
     */
    fun plan(scene: SceneStats, motion: MotionStats, availableFrames: Int, darkFrameAvailable: Boolean): NightPlan {
        require(availableFrames >= 1) { "availableFrames must be >= 1" }
        require(scene.p50Luma >= 0.0 && scene.p95Luma >= 0.0) { "percentiles must be non-negative" }
        require(motion.maxMotion >= 0.0 && motion.meanMotion >= 0.0) { "motion must be non-negative" }

        // Mid-tone request in stops; a scene already brighter than the
        // target simply asks for no gain.
        val gainFromMid = linearGainStops(scene.p50Luma, targetMidLuma)

        // Highlight cap: the brightest 5% of the frame may grow at most to
        // HIGHLIGHT_SAFE_LUMA before the shoulder would take over.
        val gainFromHighlights = linearGainStops(scene.p95Luma, HIGHLIGHT_SAFE_LUMA)
        val highlightLimited = gainFromHighlights < gainFromMid - GAIN_EPSILON

        val targetGain = gainFromMid
            .coerceAtMost(gainFromHighlights)
            .coerceAtMost(maxGainStops)
            .coerceIn(0.0, maxGainStops)

        // Motion ladder.
        val advisory = when {
            motion.maxMotion >= MOTION_HIGH -> MotionAdvisory.HIGH
            motion.maxMotion >= MOTION_MODERATE -> MotionAdvisory.MODERATE
            else -> MotionAdvisory.LOW
        }
        val motionCap = when (advisory) {
            MotionAdvisory.HIGH -> MOTION_FRAMES_HIGH
            MotionAdvisory.MODERATE -> MOTION_FRAMES_MODERATE
            MotionAdvisory.LOW -> maxFrames
        }
        // Bright scenes gain little from long stacks.
        val darknessCap = if (targetGain <= LOW_GAIN_STOPS) LOW_GAIN_FRAME_CAP else maxFrames
        val useFrameCount = minOf(availableFrames, motionCap, darknessCap).coerceIn(1, availableFrames)

        val useDarkFrame = darkFrameAvailable && targetGain >= DARK_FRAME_GAIN_STOPS
        val alternates = (useFrameCount - 1).coerceAtLeast(1)
        val estimatedMergedSigma = 2.0.pow(targetGain / 2.0) / sqrt(alternates.toDouble())

        return NightPlan(
            targetGainStops = targetGain,
            useFrameCount = useFrameCount,
            useDarkFrame = useDarkFrame,
            motionAdvisory = advisory,
            highlightLimited = highlightLimited,
            estimatedMergedSigma = estimatedMergedSigma,
        )
    }

    /** Stops of linear-light gain that move display luma [from] to [to] (0 when [from] >= [to]). */
    private fun linearGainStops(from: Double, to: Double): Double {
        val linearFrom = srgbDecode(from.toFloat()).toDouble()
        val linearTo = srgbDecode(to.toFloat()).toDouble()
        if (linearFrom <= 0.0 || linearTo <= linearFrom) return 0.0
        return log2(linearTo / linearFrom)
    }

    companion object {
        /** Default mid-tone the merge brightens toward (display luma). */
        const val DEFAULT_TARGET_MID_LUMA = 0.35

        /** Default positive-gain cap, in stops. */
        const val DEFAULT_MAX_GAIN_STOPS = 5.0

        /** Planner-level gain cap (validator bound; keep absurd values out). */
        const val MAX_GAIN_STOPS_LIMIT = 8.0

        /** Default stack length for static dark scenes. */
        const val DEFAULT_MAX_FRAMES = 12

        /** Planner-level frame cap (validator bound). */
        const val MAX_FRAMES_LIMIT = 16

        /** Highlights grow at most to this display luma (the shoulder region). */
        const val HIGHLIGHT_SAFE_LUMA = 0.95

        /** A sample at/above this display luma counts as a highlight. */
        const val HIGHLIGHT_FRACTION_LUMA = 0.95

        /** Motion above this (mean abs luma delta) is MODERATE. */
        const val MOTION_MODERATE = 0.06

        /** Motion above this is HIGH (ghosting dominates the merge). */
        const val MOTION_HIGH = 0.12

        /** Stack cap for MODERATE motion. */
        const val MOTION_FRAMES_MODERATE = 8

        /** Stack cap for HIGH motion. */
        const val MOTION_FRAMES_HIGH = 4

        /** Gain at or below this counts as "no night boost needed". */
        const val LOW_GAIN_STOPS = 1.0

        /** Frame cap when the scene needs no real boost. */
        const val LOW_GAIN_FRAME_CAP = 4

        /** Dark-frame subtraction only pays off above this gain. */
        const val DARK_FRAME_GAIN_STOPS = 2.5

        /** Slack before the highlight cap counts as the binding constraint. */
        const val GAIN_EPSILON = 1e-9

        /** Canonical sRGB decode (display -> linear), same formulas as Phase 6/7. */
        internal fun srgbDecode(v: Float): Float =
            if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

        private val SRGB_TO_LINEAR = FloatArray(256) { i -> srgbDecode(i / 255f) }

        /** Linear light of an sRGB byte (LUT access for the metering helpers). */
        internal fun linearOf(byte: Int): Float = SRGB_TO_LINEAR[byte.coerceIn(0, 255)]

        /**
         * Measures [SceneStats] off a luma plane (typically a downscaled
         * working copy of the reference frame). Percentiles use a bounded,
         * deterministic sample set; noise is the mean absolute 4-neighbor
         * Laplacian - a RELATIVE estimate, the plane it runs on is usually
         * downsampled, so fine-grain noise is smoothed.
         */
        fun measureScene(luma: ImageLuma): SceneStats {
            val n = luma.width * luma.height
            require(n > 0) { "empty luma plane" }
            // Stride keeps the percentile sort bounded on huge planes.
            val stride = if (n > MAX_METER_SAMPLES) {
                kotlin.math.ceil(sqrt(n.toDouble()) / sqrt(MAX_METER_SAMPLES.toDouble())).toInt().coerceAtLeast(1)
            } else {
                1
            }
            val samples = ArrayList<Float>((n / (stride * stride)).coerceAtLeast(1))
            var y = 0
            while (y < luma.height) {
                var x = 0
                while (x < luma.width) {
                    samples.add(luma[x, y])
                    x += stride
                }
                y += stride
            }
            val sorted = samples.toFloatArray().also { it.sort() }
            // Mean accumulates in double: a float sum drifts by ~1e-5 over
            // thousands of samples, which the planner's comparisons notice.
            var sum = 0.0
            for (s in samples) sum += s.toDouble()
            val mean = sum / samples.size
            val p50 = percentile(sorted, 0.50).toDouble()
            val p95 = percentile(sorted, 0.95).toDouble()
            var highlights = 0
            for (s in samples) if (s >= HIGHLIGHT_FRACTION_LUMA) highlights++
            val highlightFraction = highlights.toDouble() / samples.size
            return SceneStats(
                meanLuma = mean,
                p50Luma = p50,
                p95Luma = p95,
                highlightFraction = highlightFraction,
                noiseEstimate = laplacianNoise(luma),
            )
        }

        /** Mean absolute difference between consecutive luma planes (motion metering). */
        fun measureMotion(lumas: List<ImageLuma>): MotionStats {
            require(lumas.size >= 2) { "motion needs at least two planes" }
            lumas.forEachIndexed { i, l ->
                require(l.width == lumas[0].width && l.height == lumas[0].height) {
                    "luma plane #$i dimensions differ from plane #0"
                }
            }
            var sum = 0.0
            var max = 0.0
            var pairs = 0
            for (k in 1 until lumas.size) {
                val a = lumas[k - 1]
                val b = lumas[k]
                var diff = 0.0
                val n = a.width * a.height
                for (i in 0 until n) diff += kotlin.math.abs(a.data[i] - b.data[i])
                diff /= n
                sum += diff
                if (diff > max) max = diff
                pairs++
            }
            return MotionStats(meanMotion = sum / pairs, maxMotion = max)
        }

        /** Nearest-rank percentile of a SORTED array, fraction in 0..1. */
        private fun percentile(sorted: FloatArray, fraction: Double): Float {
            if (sorted.isEmpty()) return 0f
            val index = (fraction * (sorted.size - 1)).let { kotlin.math.round(it).toInt() }
            return sorted[index.coerceIn(0, sorted.size - 1)]
        }

        /** Mean absolute 4-neighbor Laplacian of the plane (relative noise estimate). */
        private fun laplacianNoise(luma: ImageLuma): Double {
            var sum = 0.0
            var count = 0
            for (y in 0 until luma.height) {
                for (x in 0 until luma.width) {
                    val c = luma[x, y].toDouble()
                    val lap = 4.0 * c -
                        luma.sampleClamped(x - 1, y) - luma.sampleClamped(x + 1, y) -
                        luma.sampleClamped(x, y - 1) - luma.sampleClamped(x, y + 1)
                    sum += kotlin.math.abs(lap)
                    count++
                }
            }
            return if (count == 0) 0.0 else sum / count
        }

        private const val MAX_METER_SAMPLES = 262_144
    }
}
