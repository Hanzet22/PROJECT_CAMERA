package net.sourceforge.opencamera.hdrplus

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow

/**
 * Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3): robust per-tile burst merge -
 * the HDR+ "merge" stage of Hasinoff et al. 2016, implemented independently.
 *
 * Design (all deterministic, pure JVM):
 *  - The merge runs in **linear light**: every sRGB byte is decoded through a
 *    256-entry LUT, weighted-averaged, and the result is re-encoded with the
 *    canonical sRGB transfer function (same formulas as the Phase 6
 *    `pipeline.color.GammaCurve`, kept self-contained per the repo's
 *    self-contained-package pattern).
 *  - Every tile of every alternate contributes with a Wiener-style weight
 *    `robustness / noiseSigma^2`; the reference always contributes with
 *    `1 / referenceNoiseSigma^2` over the WHOLE image, so dropped tiles and
 *    uncovered edges simply fall back to the reference frame.
 *  - [robustnessOf] turns an alignment score (mean absolute luma difference
 *    of the tile after shifting) into a smooth 0..1 weight
 *    `1 / (1 + (score/falloff)^2)`: identical tiles weigh full, moving or
 *    saturated tiles fade out, tiles below [dropThreshold] are dropped
 *    entirely (ghost suppression).
 *
 * Alternate pixels must be EV-normalized into the reference exposure domain
 * before merging ([HdrPlusPipeline] does this per frame with a 256-entry
 * linear-light scaling LUT).
 *
 * Pure JVM; covered by BurstMergerTest.
 */
class BurstMerger(
    /** Luma-difference falloff of the robustness model. */
    private val robustnessFalloff: Double = DEFAULT_ROBUSTNESS_FALLOFF,
    /** Tiles below this robustness contribute nothing (reference only). */
    private val dropThreshold: Double = DEFAULT_DROP_THRESHOLD,
) {
    init {
        require(robustnessFalloff > 0.0) { "robustnessFalloff must be > 0" }
        require(dropThreshold in 0.0..1.0) { "dropThreshold must be within 0..1" }
    }

    /** One aligned, EV-normalized alternate frame, ready to merge. */
    class Alternate(
        /** EV-normalized sRGB pixels (same dimensions as the reference). */
        val pixels: IntArray,
        /** Alignment from [GridAligner]; shifts are in that alignment's pixels. */
        val alignment: GridAligner.Result,
        /** Per-tile robustness 0..1, parallel to [alignment][GridAligner.Result.tileShifts]. */
        val robustness: DoubleArray,
        /** Relative noise sigma (1.0 = as clean as the base exposure). */
        val noiseSigma: Double,
        /** Full-resolution pixels per alignment pixel (working-resolution factor). */
        val shiftScale: Int = 1,
    ) {
        init {
            require(noiseSigma > 0.0) { "noiseSigma must be > 0" }
            require(shiftScale >= 1) { "shiftScale must be >= 1" }
            require(alignment.tileShifts.size == alignment.tileColumns * alignment.tileRows) {
                "alignment grid size mismatch"
            }
            require(robustness.size == alignment.tileShifts.size) {
                "robustness array must parallel the alignment tile grid"
            }
        }

        /** Full-resolution shift of tile (tx, ty). */
        internal fun shiftFor(tileX: Int, tileY: Int): Pair<Int, Int> {
            val t = alignment.tileShifts[tileY * alignment.tileColumns + tileX]
            return t.dx * shiftScale to t.dy * shiftScale
        }

        internal fun robustnessAt(tileX: Int, tileY: Int): Double =
            robustness[tileY * alignment.tileColumns + tileX]
    }

    /** Merge statistics for one alternate frame. */
    class FrameStats(
        val meanRobustness: Double,
        /** Fraction of tiles that were dropped by the robustness model. */
        val droppedTileFraction: Double,
    )

    class MergedBurst(
        val pixels: IntArray,
        val width: Int,
        val height: Int,
        val frameStats: List<FrameStats>,
        /** Fraction of tiles where every alternate was dropped (reference only). */
        val referenceOnlyFraction: Double,
    )

    /**
     * Maps an alignment score (mean absolute luma difference, 0..1) to a
     * smooth robustness weight in 0..1. Exposed for the pipeline so the
     * weights it reports and the weights the merger applies stay identical.
     */
    fun robustnessOf(score: Double): Double {
        val s = score.coerceIn(0.0, 1.0)
        return 1.0 / (1.0 + (s / robustnessFalloff).pow(2))
    }

    /**
     * Merges the burst. The reference contributes everywhere with weight
     * `1 / referenceNoiseSigma^2`; each alternate tile adds its weight on
     * top within the tile's full-resolution bounds, sampling the alternate
     * at (x + dx, y + dy) with border-clamped reads.
     */
    fun merge(
        reference: IntArray,
        width: Int,
        height: Int,
        referenceNoiseSigma: Double = 1.0,
        alternates: List<Alternate>,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): MergedBurst {
        require(width > 0 && height > 0) { "dimensions must be positive" }
        require(reference.size == width * height) { "reference size mismatch" }
        require(referenceNoiseSigma > 0.0) { "referenceNoiseSigma must be > 0" }
        alternates.forEachIndexed { i, alt ->
            require(alt.pixels.size == width * height) { "alternate #$i size mismatch" }
            if (i > 0) {
                val first = alternates[0].alignment
                require(
                    alt.alignment.tileColumns == first.tileColumns &&
                        alt.alignment.tileRows == first.tileRows &&
                        alt.alignment.tileSize == first.tileSize
                ) { "alternate #$i alignment grid differs from the first alternate" }
            }
        }

        val refWeight = (1.0 / (referenceNoiseSigma * referenceNoiseSigma)).toFloat()
        val n = width * height
        val sumR = FloatArray(n)
        val sumG = FloatArray(n)
        val sumB = FloatArray(n)
        val sumW = FloatArray(n)

        // The reference always contributes over the whole image.
        for (i in 0 until n) {
            val p = reference[i]
            sumR[i] = SRGB_TO_LINEAR[p ushr 16 and 0xFF] * refWeight
            sumG[i] = SRGB_TO_LINEAR[p ushr 8 and 0xFF] * refWeight
            sumB[i] = SRGB_TO_LINEAR[p and 0xFF] * refWeight
            sumW[i] = refWeight
        }

        val perFrameStats = ArrayList<FrameStats>(alternates.size)
        val rows = if (alternates.isEmpty()) 1 else alternates.maxOf { it.alignment.tileRows }

        // Per-tile alternates pass: each tile's full-resolution bounds are
        // derived from the alignment tile size scaled up by shiftScale.
        alternates.forEachIndexed { index, alt ->
            val altWeight = 1.0 / (alt.noiseSigma * alt.noiseSigma)
            val cols = alt.alignment.tileColumns
            val tileSide = alt.alignment.tileSize * alt.shiftScale
            var robustSum = 0.0
            var dropped = 0
            for (ty in 0 until alt.alignment.tileRows) {
                if (isCancelled()) throw CancellationException("hdr+ burst merge cancelled")
                for (tx in 0 until cols) {
                    val robust = alt.robustnessAt(tx, ty)
                    robustSum += robust
                    if (robust < dropThreshold) {
                        dropped++
                        continue
                    }
                    val (dx, dy) = alt.shiftFor(tx, ty)
                    val weight = (robust * altWeight).toFloat()
                    val x0 = tx * tileSide
                    val y0 = ty * tileSide
                    val x1 = minOf(width, x0 + tileSide)
                    val y1 = minOf(height, y0 + tileSide)
                    for (y in y0 until y1) {
                        val sy = (y + dy).coerceIn(0, height - 1)
                        for (x in x0 until x1) {
                            val sx = (x + dx).coerceIn(0, width - 1)
                            val p = alt.pixels[sy * width + sx]
                            val i = y * width + x
                            sumR[i] += SRGB_TO_LINEAR[p ushr 16 and 0xFF] * weight
                            sumG[i] += SRGB_TO_LINEAR[p ushr 8 and 0xFF] * weight
                            sumB[i] += SRGB_TO_LINEAR[p and 0xFF] * weight
                            sumW[i] += weight
                        }
                    }
                }
                onProgress(((index * rows + ty + 1).toFloat()) / (alternates.size * rows))
            }
            val tilesSeen = alt.alignment.tileRows * cols
            perFrameStats.add(
                FrameStats(
                    meanRobustness = if (tilesSeen == 0) 0.0 else robustSum / tilesSeen,
                    droppedTileFraction = if (tilesSeen == 0) 0.0 else dropped.toDouble() / tilesSeen,
                )
            )
        }

        // Normalize in linear light and re-encode; alpha always from the reference.
        val out = IntArray(n)
        for (i in 0 until n) {
            val total = sumW[i]
            val p = reference[i]
            if (total <= 0f) {
                out[i] = p
                continue
            }
            val r = encodeByte(sumR[i] / total)
            val g = encodeByte(sumG[i] / total)
            val b = encodeByte(sumB[i] / total)
            out[i] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }

        // A tile position is "reference only" when EVERY alternate dropped it
        // (ghost suppression left that region to the reference frame).
        val tilePositions = alternates.firstOrNull()
            ?.let { it.alignment.tileRows * it.alignment.tileColumns } ?: 0
        var referenceOnlyPositions = 0
        if (tilePositions > 0) {
            for (t in 0 until tilePositions) {
                if (alternates.all { it.robustness[t] < dropThreshold }) referenceOnlyPositions++
            }
        }
        val referenceOnlyFraction = if (tilePositions == 0) {
            0.0
        } else {
            referenceOnlyPositions.toDouble() / tilePositions
        }
        return MergedBurst(out, width, height, perFrameStats, referenceOnlyFraction)
    }

    companion object {
        /** Robustness falloff: a tile scoring this luma difference weighs 50%. */
        const val DEFAULT_ROBUSTNESS_FALLOFF = 0.08

        /** Tiles below this robustness are dropped (ghost suppression). */
        const val DEFAULT_DROP_THRESHOLD = 0.12

        /** Canonical sRGB decode (display -> linear), matching GammaCurve.srgbDecode. */
        internal fun srgbDecode(v: Float): Float =
            if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)

        /** Canonical sRGB encode (linear -> display), matching GammaCurve.srgbEncode. */
        internal fun srgbEncode(linear: Float): Float =
            if (linear <= 0.0031308f) linear * 12.92f
            else 1.055f * linear.pow(1f / 2.4f) - 0.055f

        private val SRGB_TO_LINEAR = FloatArray(256) { i -> srgbDecode(i / 255f) }

        /** Decoded LUT access for tests and the pipeline's normalization LUT. */
        internal fun linearOf(byte: Int): Float = SRGB_TO_LINEAR[byte.coerceIn(0, 255)]

        internal fun encodeByte(linear: Float): Int =
            (srgbEncode(linear.coerceIn(0f, 1f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
    }
}
