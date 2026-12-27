package net.sourceforge.opencamera.hdrplus

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import kotlin.math.pow

/**
 * Phase 7: JVM unit tests for the robust burst merger
 * (TECHNOLOGY_ANALYSIS.md §11 item 3, the HDR+ merge stage).
 */
class BurstMergerTest {

    private val merger = BurstMerger()

    private fun gray(v: Int): Int = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v

    private fun byteOf(pixel: Int, channel: Int): Int = when (channel) {
        0 -> pixel ushr 16 and 0xFF
        1 -> pixel ushr 8 and 0xFF
        else -> pixel and 0xFF
    }

    /** Horizontal gradient texture: byte value grows with x. */
    private fun gradient(width: Int, height: Int): IntArray {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                px[y * width + x] = gray((x * 255 / (width - 1)).coerceIn(0, 255))
            }
        }
        return px
    }

    /** Zero-shift alignment grid over [width] x [height] for [tileSize] tiles. */
    private fun zeroAlignment(width: Int, height: Int, tileSize: Int = 16): GridAligner.Result {
        val cols = maxOf(1, width / tileSize)
        val rows = maxOf(1, height / tileSize)
        val tiles = ArrayList<GridAligner.TileShift>(cols * rows)
        for (ty in 0 until rows) {
            for (tx in 0 until cols) {
                tiles.add(GridAligner.TileShift(tx, ty, 0, 0, 0.0))
            }
        }
        return GridAligner.Result(tiles, cols, rows, tileSize)
    }

    /** Alignment grid whose every tile reports (dx, dy). */
    private fun fixedAlignment(width: Int, height: Int, dx: Int, dy: Int, tileSize: Int = 16): GridAligner.Result {
        val cols = maxOf(1, width / tileSize)
        val rows = maxOf(1, height / tileSize)
        val tiles = ArrayList<GridAligner.TileShift>(cols * rows)
        for (ty in 0 until rows) {
            for (tx in 0 until cols) {
                tiles.add(GridAligner.TileShift(tx, ty, dx, dy, 0.0))
            }
        }
        return GridAligner.Result(tiles, cols, rows, tileSize)
    }

    private fun fullRobustness(alignment: GridAligner.Result, value: Double = 1.0) =
        DoubleArray(alignment.tileShifts.size) { value }

    private fun alternate(
        pixels: IntArray,
        alignment: GridAligner.Result,
        robustness: DoubleArray = fullRobustness(alignment),
        noiseSigma: Double = 1.0,
    ) = BurstMerger.Alternate(pixels, alignment, robustness, noiseSigma)

    @Test
    fun `identical frames reproduce the reference within one byte`() {
        val ref = gradient(64, 64)
        val merged = merger.merge(ref, 64, 64, alternates = listOf(alternate(ref.copyOf(), zeroAlignment(64, 64))))
        assertEquals(64, merged.width)
        var maxDelta = 0
        for (i in ref.indices) {
            for (c in 0 until 3) {
                maxDelta = maxOf(maxDelta, Math.abs(byteOf(ref[i], c) - byteOf(merged.pixels[i], c)))
            }
        }
        assertTrue("max round-trip delta was $maxDelta", maxDelta <= 1)
    }

    @Test
    fun `averaging a noisy frame reduces the variance`() {
        val rnd = Random(42L)
        val flat = IntArray(64 * 64) { gray(100) }
        val noisy = IntArray(64 * 64) { gray((100 + rnd.nextInt(21) - 10).coerceIn(0, 255)) }

        fun variance(px: IntArray): Double {
            val values = px.map { (it ushr 8 and 0xFF).toDouble() }
            val mean = values.average()
            return values.sumOf { (it - mean).pow(2) } / values.size
        }

        val merged = merger.merge(flat, 64, 64, alternates = listOf(alternate(noisy, zeroAlignment(64, 64))))
        assertTrue(variance(merged.pixels) < variance(noisy) * 0.6)
        assertTrue(variance(merged.pixels) > 0.0)
    }

    @Test
    fun `high noise sigma weighs the alternate down`() {
        val flat = IntArray(64 * 64) { gray(100) }
        val noisy = IntArray(64 * 64) { gray(140) }
        val merged = merger.merge(
            flat, 64, 64,
            alternates = listOf(alternate(noisy, zeroAlignment(64, 64), noiseSigma = 10.0)),
        )
        // weight 1/100 vs the reference's 1 -> the result must stay near 100.
        val values = merged.pixels.map { it ushr 8 and 0xFF }
        val mean = values.average()
        assertTrue("mean was $mean", Math.abs(mean - 100) < 2.0)
    }

    @Test
    fun `dropped tiles fall back to the reference`() {
        val ref = gradient(64, 64)
        val ghost = IntArray(64 * 64) { gray(20) } // wildly different content
        val alignment = zeroAlignment(64, 64)
        val merged = merger.merge(
            ref, 64, 64,
            alternates = listOf(alternate(ghost, alignment, fullRobustness(alignment, 0.05))),
        )
        assertEquals(1.0, merged.frameStats[0].droppedTileFraction, 1e-9)
        assertEquals(1.0, merged.referenceOnlyFraction, 1e-9)
        var maxDelta = 0
        for (i in ref.indices) {
            maxDelta = maxOf(maxDelta, Math.abs((ref[i] ushr 8 and 0xFF) - (merged.pixels[i] ushr 8 and 0xFF)))
        }
        assertTrue(maxDelta <= 1)
    }

    @Test
    fun `robustness model peaks at one and halves at the falloff`() {
        assertEquals(1.0, merger.robustnessOf(0.0), 1e-9)
        assertEquals(0.5, merger.robustnessOf(BurstMerger.DEFAULT_ROBUSTNESS_FALLOFF), 1e-6)
        var previous = 2.0
        for (i in 0..100) {
            val r = merger.robustnessOf(i / 100.0)
            assertTrue(r <= previous + 1e-9)
            previous = r
            assertTrue(r in 0.0..1.0)
        }
    }

    @Test
    fun `shifted alternate follows the ref equals alt of x plus dx convention`() {
        // alt(x, y) = ref(x - 4, y) -> ref(x, y) = alt(x + 4, y); merging the
        // shifted copy with shift (4, 0) must return the reference content.
        val ref = gradient(64, 64)
        val alt = IntArray(ref.size)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                val sxp = (x - 4).coerceIn(0, 63)
                alt[y * 64 + x] = ref[y * 64 + sxp]
            }
        }
        val merged = merger.merge(ref, 64, 64, alternates = listOf(alternate(alt, fixedAlignment(64, 64, 4, 0))))
        // Interior pixels mix two identical values; borders clamp the read
        // window, so sample the middle columns.
        for (y in intArrayOf(8, 32, 55)) {
            for (x in intArrayOf(16, 32, 47)) {
                val i = y * 64 + x
                assertEquals(
                    "pixel ($x, $y)",
                    (ref[i] ushr 8 and 0xFF).toDouble(),
                    (merged.pixels[i] ushr 8 and 0xFF).toDouble(),
                    1.0,
                )
            }
        }
    }

    @Test
    fun `statistics report mean robustness and reference only fraction`() {
        val ref = gradient(64, 64)
        val alignment = zeroAlignment(64, 64)
        val robust = DoubleArray(alignment.tileShifts.size) { if (it % 2 == 0) 0.9 else 0.02 }
        val merged = merger.merge(
            ref, 64, 64,
            alternates = listOf(alternate(ref.copyOf(), alignment, robust)),
        )
        assertEquals(1, merged.frameStats.size)
        assertEquals(0.46, merged.frameStats[0].meanRobustness, 1e-9)
        assertEquals(0.5, merged.frameStats[0].droppedTileFraction, 1e-9)
        assertEquals(0.5, merged.referenceOnlyFraction, 1e-9)
    }

    @Test
    fun `progress reaches one and cancellation throws`() {
        val ref = gradient(64, 64)
        val alignment = zeroAlignment(64, 64)
        val progress = mutableListOf<Float>()
        merger.merge(
            ref, 64, 64,
            alternates = listOf(alternate(ref.copyOf(), alignment)),
            onProgress = { progress.add(it) },
        )
        assertEquals(1.0f, progress.last(), 1e-6f)

        try {
            merger.merge(
                ref, 64, 64,
                alternates = listOf(alternate(ref.copyOf(), alignment)),
                isCancelled = { true },
            )
            fail("expected CancellationException")
        } catch (expected: CancellationException) {
            // expected
        }
    }

    @Test
    fun `merge of two noisy frames is closer to the clean reference than either`() {
        val rnd = Random(7L)
        val clean = IntArray(64 * 64) { gray(120) }
        fun noisy(seed: Long): IntArray {
            val r = Random(seed)
            return IntArray(64 * 64) { gray((120 + r.nextInt(17) - 8).coerceIn(0, 255)) }
        }
        val a = noisy(1L)
        val b = noisy(2L)
        val merged = merger.merge(clean, 64, 64, alternates = listOf(alternate(a, zeroAlignment(64, 64)), alternate(b, zeroAlignment(64, 64))))

        fun meanAbsDelta(px: IntArray): Double =
            px.map { Math.abs((it ushr 8 and 0xFF) - 120).toDouble() }.average()

        assertTrue(meanAbsDelta(merged.pixels) < meanAbsDelta(a))
        assertTrue(meanAbsDelta(merged.pixels) < meanAbsDelta(b))
    }

    @Test
    fun `invalid inputs are rejected`() {
        val ref = gradient(64, 64)
        val alignment = zeroAlignment(64, 64)

        fun expectReject(block: () -> Unit) {
            try {
                block()
                fail("expected IllegalArgumentException")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }

        expectReject { merger.merge(ref, 0, 64, alternates = emptyList()) }
        expectReject { merger.merge(IntArray(3), 64, 64, alternates = emptyList()) }
        expectReject {
            merger.merge(ref, 64, 64, alternates = listOf(alternate(IntArray(10), alignment)))
        }
        expectReject {
            BurstMerger.Alternate(ref, alignment, DoubleArray(alignment.tileShifts.size - 1), 1.0)
        }
        expectReject { merger.merge(ref, 64, 64, referenceNoiseSigma = 0.0, alternates = emptyList()) }
        expectReject {
            merger.merge(ref, 64, 64, alternates = listOf(alternate(ref.copyOf(), alignment, noiseSigma = 0.0)))
        }
    }
}
