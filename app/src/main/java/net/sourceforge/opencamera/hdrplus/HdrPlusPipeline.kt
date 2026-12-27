package net.sourceforge.opencamera.hdrplus

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3): end-to-end HDR+-style burst
 * pipeline - exposure bracket planning input -> alignment -> robust weighted
 * merge, the LMC/AGC "multi-frame" core, implemented independently in pure
 * Kotlin.
 *
 * Data flow per run:
 *  1. Validation: all frames share dimensions; at least one frame.
 *  2. Reference selection: the frame whose EV offset is closest to 0
 *     (ties -> lowest index). Everything merges into its exposure domain.
 *  3. EV normalization: every alternate is scaled into the reference
 *     exposure domain in linear light through a per-frame 256-entry LUT
 *     (factor 2^(-evOffset)). A frame normalized UP saturates where it had
 *     no capture data; its robustness drops there and the merge falls back
 *     to the reference - the honest behavior.
 *  4. Alignment: the aligner runs on a working-resolution luma (longest
 *     side <= [alignMaxDimension], power-of-two downscale) and the tile
 *     shifts are scaled back to full resolution, mirroring the HDR+ paper's
 *     downsampled-luma alignment.
 *  5. Robust merge in linear light ([BurstMerger]) with per-tile
 *     robustness weights and noise-sigma weighting.
 *
 * Progress travels as a single 0..1 fraction (60% alignment, 40% merge);
 * cancellation is polled once per frame and once per merge tile row and
 * surfaces as [CancellationException]. Inputs are never mutated - the
 * alternates are normalized into private copies.
 *
 * Pure JVM; covered by HdrPlusPipelineTest.
 */
class HdrPlusPipeline(
    private val aligner: GridAligner = GridAligner(),
    private val merger: BurstMerger = BurstMerger(),
    /** Longest working side the aligner runs on (full-res side <= this). */
    private val alignMaxDimension: Int = DEFAULT_ALIGN_MAX_DIMENSION,
) {
    init {
        require(alignMaxDimension >= 64) {
            "alignMaxDimension must be >= 64, was $alignMaxDimension"
        }
    }

    /** One burst frame; pixels are caller-owned and never mutated. */
    class FrameInput(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        /** EV offset relative to the burst base, in stops (+1 = one stop brighter). */
        val evOffsetStops: Double = 0.0,
        /** Relative noise sigma (1.0 = base exposure quality; grows with ISO). */
        val noiseSigma: Double = 1.0,
    ) {
        init {
            require(width > 0 && height > 0) { "dimensions must be positive" }
            require(pixels.size == width * height) { "pixel buffer size mismatch" }
            require(noiseSigma > 0.0) { "noiseSigma must be > 0" }
        }
    }

    /** Per-alternate statistics for the studio readout. */
    class FrameStats(
        val frameIndex: Int,
        val evOffsetStops: Double,
        /** Mean shift magnitude in FULL-RESOLUTION pixels. */
        val meanAbsoluteShift: Double,
        val meanRobustness: Double,
        val droppedTileFraction: Double,
        /** Working-resolution downscale factor the alignment ran at. */
        val alignScale: Int,
    )

    class BurstResult(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        val referenceIndex: Int,
        val stats: List<FrameStats>,
    )

    fun process(
        frames: List<FrameInput>,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): BurstResult {
        require(frames.isNotEmpty()) { "a burst needs at least one frame" }
        val width = frames[0].width
        val height = frames[0].height
        frames.forEachIndexed { i, f ->
            require(f.width == width && f.height == height) {
                "frame #$i dimensions ${f.width}x${f.height} differ from ${width}x${height}"
            }
        }
        if (isCancelled()) throw CancellationException("hdr+ burst cancelled")

        if (frames.size == 1) {
            onProgress(1f)
            return BurstResult(frames[0].pixels.copyOf(), width, height, 0, emptyList())
        }

        // Reference: EV offset closest to zero; ties -> lowest index.
        var referenceIndex = 0
        for (i in frames.indices) {
            if (abs(frames[i].evOffsetStops) < abs(frames[referenceIndex].evOffsetStops)) {
                referenceIndex = i
            }
        }

        val scale = alignScale(maxOf(width, height))
        val downsampleSteps = log2(scale.toDouble()).roundToInt()
        val ref = frames[referenceIndex]
        val refWork = workingLuma(ImageLuma.fromArgb(ref.pixels, width, height), downsampleSteps)

        val alternates = ArrayList<BurstMerger.Alternate>(frames.size - 1)
        for (i in frames.indices) {
            if (i == referenceIndex) continue
            if (isCancelled()) throw CancellationException("hdr+ burst cancelled")
            val frame = frames[i]

            // EV normalization: linear-light scale 2^(-ev), clamped, re-encoded.
            val normalized = normalizeFrame(frame.pixels, frame.evOffsetStops)
            val workLuma = workingLuma(ImageLuma.fromArgb(normalized, width, height), downsampleSteps)
            val alignment = aligner.align(refWork, workLuma)
            val robustness = DoubleArray(alignment.tileShifts.size) { t ->
                merger.robustnessOf(alignment.tileShifts[t].score)
            }
            alternates.add(
                BurstMerger.Alternate(
                    pixels = normalized,
                    alignment = alignment,
                    robustness = robustness,
                    noiseSigma = frame.noiseSigma,
                    shiftScale = scale,
                )
            )
            onProgress(0.6f * alternates.size / (frames.size - 1))
        }

        val merged = merger.merge(
            reference = ref.pixels,
            width = width,
            height = height,
            referenceNoiseSigma = ref.noiseSigma,
            alternates = alternates,
            isCancelled = isCancelled,
            onProgress = { fraction -> onProgress(0.6f + 0.4f * fraction) },
        )

        val stats = ArrayList<FrameStats>(alternates.size)
        var altCursor = 0
        for (i in frames.indices) {
            if (i == referenceIndex) continue
            val alt = alternates[altCursor++]
            stats.add(
                FrameStats(
                    frameIndex = i,
                    evOffsetStops = frames[i].evOffsetStops,
                    meanAbsoluteShift = alt.alignment.meanAbsoluteShift * scale,
                    meanRobustness = merged.frameStats[altCursor - 1].meanRobustness,
                    droppedTileFraction = merged.frameStats[altCursor - 1].droppedTileFraction,
                    alignScale = scale,
                )
            )
        }
        onProgress(1f)
        return BurstResult(merged.pixels, width, height, referenceIndex, stats)
    }

    /**
     * Power-of-two downscale factor so the working luma's longest side lands
     * at or below [alignMaxDimension] (capped at [MAX_ALIGN_SCALE]).
     */
    private fun alignScale(maxDimension: Int): Int {
        var scale = 1
        while (maxDimension / scale > alignMaxDimension && scale < MAX_ALIGN_SCALE) {
            scale *= 2
        }
        return scale
    }

    private fun workingLuma(base: ImageLuma, steps: Int): ImageLuma {
        var current = base
        repeat(steps) { current = current.downsample() }
        return current
    }

    /**
     * Copies [pixels] and applies the linear-light EV normalization
     * (factor 2^(-[evOffsetStops]), clamped to the sRGB range) through a
     * 256-entry per-frame LUT. Channel order is per-byte identical because
     * the normalization is a scalar on linear light.
     */
    private fun normalizeFrame(pixels: IntArray, evOffsetStops: Double): IntArray {
        val factor = 2.0.pow(-evOffsetStops).toFloat()
        val lut = IntArray(256) { c ->
            val linear = (BurstMerger.linearOf(c) * factor).coerceIn(0f, 1f)
            (BurstMerger.srgbEncode(linear) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = lut[p ushr 16 and 0xFF]
            val g = lut[p ushr 8 and 0xFF]
            val b = lut[p and 0xFF]
            out[i] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    companion object {
        /** Default working-resolution cap for the aligner (HDR+ uses ~1/4 res). */
        const val DEFAULT_ALIGN_MAX_DIMENSION = 1024

        /** Never downscale below this factor (aligns on at most 16x smaller luma). */
        const val MAX_ALIGN_SCALE = 16
    }
}
