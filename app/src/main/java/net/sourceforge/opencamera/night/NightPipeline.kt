package net.sourceforge.opencamera.night

import net.sourceforge.opencamera.hdrplus.HdrPlusPipeline
import kotlin.coroutines.cancellation.CancellationException

/**
 * Phase 8 (TECHNOLOGY_ANALYSIS.md §3 "Night Mode (multi-frame)"): end-to-end
 * Night Sight-style pipeline on top of the Phase 7 HDR+ engine - dark-frame
 * subtraction -> robust alignment + merge -> night tone map.
 *
 * The Phase 7 `HdrPlusPipeline` already owns the hard part (EV
 * normalization into the reference domain, coarse-to-fine pyramid
 * alignment, robust Wiener-style merge in linear light, cancellation and
 * per-frame stats), so this pipeline composes instead of re-implementing:
 *
 *  1. **Frame selection**: the first [NightPlanner.NightPlan.useFrameCount]
 *     staged frames are consumed (the motion ladder decided how long a
 *     stack this scene tolerates).
 *  2. **Dark-frame subtraction** (optional, [NightPlanner.NightPlan.useDarkFrame]):
 *     the staged dark frame is subtracted from every selected frame in the
 *     frame's own exposure domain, BEFORE any normalization - dark current
 *     is a property of the capture settings, not of the merge domain
 *     ([DarkFrameSubtractor]).
 *  3. **Robust merge**: the Phase 7 engine runs unchanged over the
 *     corrected frames.
 *  4. **Night tone map**: the planned positive gain is applied ONCE on the
 *     merged output in linear light ([NightToneMap]: gain -> shadow lift ->
 *     highlight shoulder), so alignment and robustness decisions never see
 *     the boost.
 *
 * Progress: 0..0.1 dark subtraction, 0.1..0.85 merge (delegated), 0.85..1
 * tone. Cancellation is polled per stage and surfaces as
 * [CancellationException]. Inputs are never mutated.
 *
 * Pure JVM; covered by NightPipelineTest.
 */
class NightPipeline(
    private val hdrPlus: HdrPlusPipeline = HdrPlusPipeline(),
    private val subtractor: DarkFrameSubtractor = DarkFrameSubtractor(),
    private val toneMap: NightToneMap = NightToneMap(),
) {
    /** The staged dark frame (a lens-cap shot of the same burst). */
    class DarkFrame(val pixels: IntArray, val width: Int, val height: Int) {
        init {
            require(width > 0 && height > 0) { "dimensions must be positive" }
            require(pixels.size == width * height) { "pixel buffer size mismatch" }
        }
    }

    /** Tone-map statistics for the studio readout. */
    class ToneStats(
        /** Mean Rec. 601 display luma of the merged image before the tone map (0..1). */
        val meanLumaBefore: Double,
        /** Mean display luma after the tone map (0..1). */
        val meanLumaAfter: Double,
    )

    class NightResult(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        /** The plan this run executed. */
        val plan: NightPlanner.NightPlan,
        /** Index of the reference frame WITHIN the selected (consumed) frames. */
        val referenceIndex: Int,
        /** Per-alternate merge stats, parallel to the consumed alternates. */
        val frameStats: List<HdrPlusPipeline.FrameStats>,
        /** How many staged frames were consumed. */
        val framesUsed: Int,
        /** Whether the dark frame was actually subtracted. */
        val darkApplied: Boolean,
        val tone: ToneStats,
    )

    fun process(
        frames: List<HdrPlusPipeline.FrameInput>,
        darkFrame: DarkFrame?,
        plan: NightPlanner.NightPlan,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): NightResult {
        require(frames.isNotEmpty()) { "a night burst needs at least one frame" }
        val width = frames[0].width
        val height = frames[0].height
        frames.forEachIndexed { i, f ->
            require(f.width == width && f.height == height) {
                "frame #$i dimensions ${f.width}x${f.height} differ from ${width}x${height}"
            }
        }
        if (isCancelled()) throw CancellationException("night merge cancelled")

        // 1. Frame selection by the motion ladder.
        val useCount = plan.useFrameCount.coerceIn(1, frames.size)
        val selected = frames.take(useCount)

        // 2. Dark-frame subtraction in each frame's own exposure domain.
        var darkApplied = false
        var corrected = selected
        if (darkFrame != null && plan.useDarkFrame) {
            require(darkFrame.width == width && darkFrame.height == height) {
                "dark frame ${darkFrame.width}x${darkFrame.height} differs from frames ${width}x${height}"
            }
            corrected = selected.mapIndexed { index, frame ->
                if (isCancelled()) throw CancellationException("night merge cancelled")
                onProgress(0.1f * (index + 1) / selected.size)
                val pixels = subtractor.subtract(frame.pixels, darkFrame.pixels, width, height)
                HdrPlusPipeline.FrameInput(
                    pixels = pixels,
                    width = width,
                    height = height,
                    evOffsetStops = frame.evOffsetStops,
                    noiseSigma = frame.noiseSigma,
                )
            }
            darkApplied = true
        }

        // 3. Robust merge (Phase 7 engine, unchanged).
        val merged = hdrPlus.process(
            corrected,
            isCancelled = isCancelled,
            onProgress = { fraction -> onProgress(0.1f + 0.75f * fraction.coerceIn(0f, 1f)) },
        )

        // 4. Night tone map, once, on the merged output.
        if (isCancelled()) throw CancellationException("night merge cancelled")
        val meanBefore = meanDisplayLuma(merged.pixels)
        val toned = toneMap.apply(merged.pixels, plan.targetGainStops)
        val meanAfter = meanDisplayLuma(toned)
        onProgress(1f)

        return NightResult(
            pixels = toned,
            width = width,
            height = height,
            plan = plan,
            referenceIndex = merged.referenceIndex,
            frameStats = merged.stats,
            framesUsed = corrected.size,
            darkApplied = darkApplied,
            tone = ToneStats(meanBefore, meanAfter),
        )
    }

    /** Mean Rec. 601 display luma of an ARGB buffer (0..1). */
    private fun meanDisplayLuma(pixels: IntArray): Double {
        if (pixels.isEmpty()) return 0.0
        var sum = 0.0
        for (p in pixels) {
            val r = (p ushr 16 and 0xFF) / 255.0
            val g = (p ushr 8 and 0xFF) / 255.0
            val b = (p and 0xFF) / 255.0
            sum += 0.299 * r + 0.587 * g + 0.114 * b
        }
        return sum / pixels.size
    }
}
