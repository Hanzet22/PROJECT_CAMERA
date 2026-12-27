package net.sourceforge.opencamera.hdrplus

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3): coarse-to-fine tile alignment
 * for the HDR+-style burst merger - the hierarchical block-matching scheme of
 * "Burst photography for high dynamic range and low-light imaging on mobile
 * cameras" (Hasinoff et al., SIGGRAPH Asia 2016), implemented independently
 * in pure Kotlin without any Google code.
 *
 * How it works:
 *  1. Both luminance planes are built into [LumaPyramid]s.
 *  2. At the coarsest level every tile searches exhaustively within
 *     [coarseRadius] pixels (sum of absolute differences).
 *  3. Each finer level upsamples the parent tile's shift (2x per level) and
 *     refines it within [fineRadius] pixels.
 *  4. The final per-tile scores are measured at level 0, the input
 *     resolution of [align].
 *
 * Integer shifts only - sub-pixel refinement is left to a future GPU pass
 * (roadmap §11 item 4). The aligner runs on whatever resolution it is given:
 * [HdrPlusPipeline] feeds it a working-resolution luma and scales the shifts
 * up to full resolution afterwards, exactly like the HDR+ paper aligns on a
 * downsampled luma.
 *
 * Shift convention: for a tile anchored at reference position (x, y) the
 * recovered shift (dx, dy) locates the matching content inside the alternate
 * frame, ref(x, y) = alt(x + dx, y + dy). An alternate whose content is
 * shifted right/down by (sx, sy) therefore yields (dx, dy) = (sx, sy).
 *
 * Two assumptions inherited from the reference design: the input is
 * band-limited (real captures are, through the optical low-pass) and levels
 * smaller than twice the tile carry no reliable block-matching signal - they
 * pass the zero shift down for the finer levels to refine, because their
 * search window would be dominated by clamped edge reads.
 *
 * Pure JVM; covered by GridAlignerTest.
 */
class GridAligner(
    /** Square tile side in level pixels (HDR+ uses 16). */
    private val tileSize: Int = DEFAULT_TILE_SIZE,
    /** Exhaustive search radius at the coarsest level, in level pixels. */
    private val coarseRadius: Int = DEFAULT_COARSE_RADIUS,
    /** Local refinement radius around the upsampled guess, in level pixels. */
    private val fineRadius: Int = DEFAULT_FINE_RADIUS,
    /** Pyramid depth cap; [LumaPyramid.build] stops earlier on small images. */
    private val maxLevels: Int = DEFAULT_MAX_LEVELS,
) {
    init {
        require(tileSize in 4..64) { "tileSize must be within 4..64, was $tileSize" }
        require(coarseRadius in 1..64) { "coarseRadius must be within 1..64, was $coarseRadius" }
        require(fineRadius in 0..16) { "fineRadius must be within 0..16, was $fineRadius" }
        require(maxLevels in 1..8) { "maxLevels must be within 1..8, was $maxLevels" }
    }

    /** Alignment outcome for one tile, in the coordinate space of [align]'s inputs. */
    data class TileShift(
        val tileX: Int,
        val tileY: Int,
        val dx: Int,
        val dy: Int,
        /** Mean absolute luma difference at the final shift (0 = identical). */
        val score: Double,
    )

    /** Full alignment result: one [TileShift] per tile of a [tileColumns] x [tileRows] grid. */
    class Result(
        val tileShifts: List<TileShift>,
        val tileColumns: Int,
        val tileRows: Int,
        val tileSize: Int,
    ) {
        /** Mean shift magnitude in input pixels (0 for a perfectly static scene). */
        val meanAbsoluteShift: Double
            get() {
                if (tileShifts.isEmpty()) return 0.0
                var sum = 0.0
                for (t in tileShifts) {
                    sum += sqrt(t.dx.toDouble() * t.dx + t.dy.toDouble() * t.dy)
                }
                return sum / tileShifts.size
            }
    }

    /**
     * Aligns [alternate] against [reference]. Both must share dimensions;
     * they may be working-resolution luma planes of full-size frames.
     */
    fun align(reference: ImageLuma, alternate: ImageLuma): Result {
        require(reference.width == alternate.width && reference.height == alternate.height) {
            "reference ${reference.width}x${reference.height} and alternate " +
                "${alternate.width}x${alternate.height} must share dimensions"
        }
        val refPyramid = LumaPyramid.build(reference, maxLevels)
        val altPyramid = LumaPyramid.build(alternate, maxLevels)
        val levelCount = minOf(refPyramid.levelCount, altPyramid.levelCount)

        // Shift grids per level, coarsest first. Level k stores shifts in
        // level-k pixels for its own tile grid; the parent of fine tile
        // (tx, ty) is coarse tile (tx / 2, ty / 2) because consecutive grids
        // double, and its shift doubles with the resolution.
        var shiftsX = IntArray(1)
        var shiftsY = IntArray(1)
        var columns = 1
        var rows = 1

        for (k in levelCount - 1 downTo 0) {
            val ref = refPyramid.level(k)
            val alt = altPyramid.level(k)
            val c = maxOf(1, ref.width / tileSize)
            val r = maxOf(1, ref.height / tileSize)
            val nextX = IntArray(c * r)
            val nextY = IntArray(c * r)

            // Levels below 2x the tile size are passed through with zero
            // shifts: their search windows would saturate on clamped edge
            // reads and poison the coarse-to-fine chain (verified in
            // GridAlignerTest with an 8 px level under a 16 px tile).
            val searchable = ref.width >= 2 * tileSize && ref.height >= 2 * tileSize

            if (searchable) {
                for (ty in 0 until r) {
                    for (tx in 0 until c) {
                        val baseX = tx * tileSize
                        val baseY = ty * tileSize
                        var bestDx: Int
                        var bestDy: Int
                        if (k == levelCount - 1) {
                            // Coarsest searchable level: exhaustive search
                            // around zero. The zero shift is the standing
                            // best so ties (e.g. a flat scene) keep the
                            // reference position.
                            var best = sad(ref, alt, baseX, baseY, 0, 0)
                            bestDx = 0
                            bestDy = 0
                            for (dy in -coarseRadius..coarseRadius) {
                                for (dx in -coarseRadius..coarseRadius) {
                                    if (dx == 0 && dy == 0) continue
                                    val s = sad(ref, alt, baseX, baseY, dx, dy)
                                    if (s < best) {
                                        best = s
                                        bestDx = dx
                                        bestDy = dy
                                    }
                                }
                            }
                        } else {
                            val parentX = minOf(columns - 1, tx / 2)
                            val parentY = minOf(rows - 1, ty / 2)
                            val parentIndex = parentY * columns + parentX
                            val guessX = shiftsX[parentIndex] * 2
                            val guessY = shiftsY[parentIndex] * 2
                            var best = sad(ref, alt, baseX, baseY, guessX, guessY)
                            bestDx = guessX
                            bestDy = guessY
                            for (dy in -fineRadius..fineRadius) {
                                for (dx in -fineRadius..fineRadius) {
                                    if (dx == 0 && dy == 0) continue
                                    val s = sad(ref, alt, baseX, baseY, guessX + dx, guessY + dy)
                                    if (s < best) {
                                        best = s
                                        bestDx = guessX + dx
                                        bestDy = guessY + dy
                                    }
                                }
                            }
                        }
                        nextX[ty * c + tx] = bestDx
                        nextY[ty * c + tx] = bestDy
                    }
                }
            }
            shiftsX = nextX
            shiftsY = nextY
            columns = c
            rows = r
        }

        // Final per-tile scores measured at the input resolution.
        val ref0 = refPyramid.level(0)
        val alt0 = altPyramid.level(0)
        val tiles = ArrayList<TileShift>(columns * rows)
        for (ty in 0 until rows) {
            for (tx in 0 until columns) {
                val dx = shiftsX[ty * columns + tx]
                val dy = shiftsY[ty * columns + tx]
                val score = sad(ref0, alt0, tx * tileSize, ty * tileSize, dx, dy)
                tiles.add(TileShift(tx, ty, dx, dy, score))
            }
        }
        return Result(tiles, columns, rows, tileSize)
    }

    /** Mean absolute luma difference of the tile at (baseX, baseY) under shift (dx, dy). */
    private fun sad(ref: ImageLuma, alt: ImageLuma, baseX: Int, baseY: Int, dx: Int, dy: Int): Double {
        var sum = 0.0
        for (y in 0 until tileSize) {
            val ry = baseY + y
            for (x in 0 until tileSize) {
                val rx = baseX + x
                sum += abs(ref.sampleClamped(rx, ry) - alt.sampleClamped(rx + dx, ry + dy))
            }
        }
        return sum / (tileSize.toDouble() * tileSize)
    }

    companion object {
        const val DEFAULT_TILE_SIZE = 16
        const val DEFAULT_COARSE_RADIUS = 8
        const val DEFAULT_FINE_RADIUS = 2
        const val DEFAULT_MAX_LEVELS = 4
    }
}
