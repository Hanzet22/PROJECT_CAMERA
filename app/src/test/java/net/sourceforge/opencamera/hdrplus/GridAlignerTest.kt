package net.sourceforge.opencamera.hdrplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Phase 7: JVM unit tests for the coarse-to-fine tile aligner
 * (TECHNOLOGY_ANALYSIS.md §11 item 3, the HDR+ block-matching scheme).
 */
class GridAlignerTest {

    private val aligner = GridAligner()

    /**
     * Smooth multi-frequency pattern + small seeded jitter. Natural photos
     * are band-limited; pure random noise decorrelates under the 2x2 box
     * filter of the pyramid (every coarse block becomes independent), which
     * would make the coarsest levels meaningless for sub-block shifts - so
     * the pyramid tests use a realistic band-limited texture.
     */
    private fun texture(width: Int, height: Int, seed: Long): ImageLuma {
        val rnd = Random(seed)
        val phase = rnd.nextDouble() * 6.283185307
        val data = FloatArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                // Operators trail their lines: a leading "+" on a continuation
                // line would parse as a discarded unary-plus statement in Kotlin.
                val v = 0.45 +
                    0.30 * sin(x * 0.22 + phase) * sin(y * 0.19 + phase * 0.5) +
                    0.20 * sin((x + y) * 0.30 + phase * 1.5) +
                    0.02 * (rnd.nextDouble() - 0.5)
                data[y * width + x] = v.toFloat().coerceIn(0f, 1f)
            }
        }
        return ImageLuma(width, height, data)
    }

    /**
     * Shifted copy: out(x, y) = ref(x - sx, y - sy) with border-clamped
     * reads, i.e. the content moves right/down by (sx, sy).
     */
    private fun shifted(ref: ImageLuma, sx: Int, sy: Int): ImageLuma {
        val out = FloatArray(ref.width * ref.height)
        for (y in 0 until ref.height) {
            for (x in 0 until ref.width) {
                val sxp = (x - sx).coerceIn(0, ref.width - 1)
                val syp = (y - sy).coerceIn(0, ref.height - 1)
                out[y * ref.width + x] = ref[sxp, syp]
            }
        }
        return ImageLuma(ref.width, ref.height, out)
    }

    @Test
    fun `shifted texture is recovered exactly on every tile`() {
        val ref = texture(64, 64, 0x5EEDL)
        val alt = shifted(ref, sx = 3, sy = -2)
        val result = aligner.align(ref, alt)
        assertEquals(4, result.tileColumns)
        assertEquals(4, result.tileRows)
        for (tile in result.tileShifts) {
            assertEquals(3, tile.dx)
            assertEquals(-2, tile.dy)
            // Only the seeded jitter separates the exact match from 0.
            assertTrue("score was ${tile.score}", tile.score < 0.05)
        }
        assertEquals(sqrt(3.0 * 3.0 + 2.0 * 2.0), result.meanAbsoluteShift, 1e-9)
    }

    @Test
    fun `noise texture is recovered by single-level matching`() {
        // Pure noise decorrelates across pyramid levels, but at a single
        // level the exact shift wins decisively - this covers the plain
        // block-matching path that the pyramid refines.
        val single = GridAligner(maxLevels = 1)
        val rnd = Random(0x5EEDL)
        val data = FloatArray(64 * 64) { rnd.nextInt(256) / 255f }
        val ref = ImageLuma(64, 64, data)
        val alt = shifted(ref, sx = 3, sy = -2)
        val result = single.align(ref, alt)
        for (tile in result.tileShifts) {
            assertEquals(3, tile.dx)
            assertEquals(-2, tile.dy)
        }
        // Interior tiles match exactly; border tiles pay the clamped-edge
        // rows of the shifted copy.
        val interior = result.tileShifts.filter { it.tileX in 1..2 && it.tileY in 1..2 }
        for (tile in interior) {
            assertEquals(0.0, tile.score, 1e-9)
        }
        assertTrue(result.tileShifts.all { it.score < 0.1 })
    }

    @Test
    fun `vertical and negative shifts are recovered too`() {
        val ref = texture(64, 64, 0x1234L)
        for (shift in listOf(0 to 5, -4 to 2, -6 to -3)) {
            val (sx, sy) = shift
            val result = aligner.align(ref, shifted(ref, sx, sy))
            for (tile in result.tileShifts) {
                assertEquals("dx for shift $shift", sx, tile.dx)
                assertEquals("dy for shift $shift", sy, tile.dy)
            }
        }
    }

    @Test
    fun `identical frames align at zero everywhere`() {
        val ref = texture(64, 64, 99L)
        val result = aligner.align(ref, ImageLuma(ref.width, ref.height, ref.data.copyOf()))
        for (tile in result.tileShifts) {
            assertEquals(0, tile.dx)
            assertEquals(0, tile.dy)
            assertEquals(0.0, tile.score, 1e-9)
        }
        assertEquals(0.0, result.meanAbsoluteShift, 1e-12)
    }

    @Test
    fun `flat image keeps the zero shift on ties`() {
        val flat = ImageLuma(64, 64, FloatArray(64 * 64) { 0.5f })
        val result = aligner.align(flat, ImageLuma(64, 64, FloatArray(64 * 64) { 0.5f }))
        for (tile in result.tileShifts) {
            assertEquals(0, tile.dx)
            assertEquals(0, tile.dy)
        }
    }

    @Test
    fun `shift beyond the coarse radius still converges through the pyramid`() {
        // (5, -6): coarsest level sees ~0.6/-0.75 and the coarse radius is 8,
        // so this exercises the guess-and-refine chain across all 4 levels.
        val ref = texture(128, 128, 0xC0FFEL)
        val alt = shifted(ref, sx = 5, sy = -6)
        val result = aligner.align(ref, alt)
        assertEquals(8, result.tileColumns)
        assertEquals(8, result.tileRows)
        val recovered = result.tileShifts.map { it.dx to it.dy }.toSet()
        assertTrue("expected (5, -6) among $recovered", 5 to -6 in recovered)
        // Interior tiles must all land exactly; border tiles may differ, but
        // the mean shift must stay close to the true magnitude.
        assertTrue(result.meanAbsoluteShift > 4.0)
    }

    @Test
    fun `images below the tile floor align at zero by design`() {
        // 16 px under a 16 px tile is below the 2x-tile searchability floor:
        // a search there would saturate on clamped edge reads, so the level
        // passes the zero shift down (see GridAligner.align). The grid is
        // still a single tile and the call stays safe.
        val ref = texture(16, 16, 7L)
        val result = aligner.align(ref, shifted(ref, 2, 1))
        assertEquals(1, result.tileColumns)
        assertEquals(1, result.tileRows)
        assertEquals(0, result.tileShifts[0].dx)
        assertEquals(0, result.tileShifts[0].dy)
    }

    @Test
    fun `shifts recover on the smallest searchable level count`() {
        // 32 px images have exactly 2x2 tiles at tileSize 16 and one
        // searchable level (32x32) - the minimal real alignment case.
        val ref = texture(32, 32, 17L)
        val result = aligner.align(ref, shifted(ref, 2, 1))
        assertEquals(2, result.tileColumns)
        assertEquals(2, result.tileRows)
        for (tile in result.tileShifts) {
            assertEquals(2, tile.dx)
            assertEquals(1, tile.dy)
        }
    }

    @Test
    fun `mismatched dimensions are rejected`() {
        val a = texture(64, 64, 1L)
        val b = texture(32, 64, 2L)
        try {
            aligner.align(a, b)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
