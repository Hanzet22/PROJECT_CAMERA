package net.sourceforge.opencamera.hdrplus

import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random
import kotlin.math.sin

/**
 * Phase 7: JVM end-to-end tests for the HDR+ burst pipeline
 * (TECHNOLOGY_ANALYSIS.md §11 item 3).
 */
class HdrPlusPipelineTest {

    private val pipeline = HdrPlusPipeline()

    private fun gray(v: Int): Int = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v

    /**
     * Smooth band-limited pattern + small jitter (see GridAlignerTest for
     * why pure noise is not a realistic pyramid alignment signal).
     * [frequency] scales the pattern's spatial frequencies - the large-frame
     * test lowers it so the texture stays band-limited under the full 16x
     * decimation (working scale x pyramid), the assumption real captures
     * satisfy through their optical low-pass.
     */
    private fun texture(width: Int, height: Int, seed: Long, frequency: Double = 1.0): IntArray {
        val rnd = Random(seed)
        val phase = rnd.nextDouble() * 6.283185307
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                // Operators trail their lines: a leading "+" on a continuation
                // line would parse as a discarded unary-plus statement in Kotlin.
                val v = 0.45 +
                    0.30 * sin(x * 0.22 * frequency + phase) * sin(y * 0.19 * frequency + phase * 0.5) +
                    0.20 * sin((x + y) * 0.30 * frequency + phase * 1.5) +
                    0.02 * (rnd.nextDouble() - 0.5)
                val g = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
                px[y * width + x] = gray(g)
            }
        }
        return px
    }

    /** out(x, y) = ref(x - sx, y - sy), border clamped. */
    private fun shifted(ref: IntArray, width: Int, height: Int, sx: Int, sy: Int): IntArray {
        val out = IntArray(ref.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val sxp = (x - sx).coerceIn(0, width - 1)
                val syp = (y - sy).coerceIn(0, height - 1)
                out[y * width + x] = ref[syp * width + sxp]
            }
        }
        return out
    }

    /** Brightens by +1 EV in linear light (the encode-decode round trip quantizes). */
    private fun brightenByOneEv(px: IntArray): IntArray {
        val lut = IntArray(256) { c ->
            val linear = (BurstMerger.linearOf(c) * 2f).coerceIn(0f, 1f)
            (BurstMerger.srgbEncode(linear) * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
        return IntArray(px.size) { i ->
            val p = px[i]
            (p and 0xFF000000.toInt()) or
                (lut[p ushr 16 and 0xFF] shl 16) or
                (lut[p ushr 8 and 0xFF] shl 8) or
                lut[p and 0xFF]
        }
    }

    private fun frame(pixels: IntArray, size: Int, ev: Double = 0.0, sigma: Double = 1.0) =
        HdrPlusPipeline.FrameInput(pixels, size, size, ev, sigma)

    private fun meanAbsDelta(a: IntArray, b: IntArray, channel: Int = 1): Double =
        a.indices.map { i ->
            val va = when (channel) {
                0 -> a[i] ushr 16 and 0xFF
                1 -> a[i] ushr 8 and 0xFF
                else -> a[i] and 0xFF
            }
            val vb = when (channel) {
                0 -> b[i] ushr 16 and 0xFF
                1 -> b[i] ushr 8 and 0xFF
                else -> b[i] and 0xFF
            }
            Math.abs(va - vb).toDouble()
        }.average()

    @Test
    fun `burst with shifts and ev offsets merges toward the reference`() {
        val base = texture(64, 64, 0xBEEFL)
        val frames = listOf(
            frame(base, 64),
            frame(brightenByOneEv(shifted(base, 64, 64, 3, 1)), 64, ev = 1.0),
            frame(shifted(base, 64, 64, -1, -2), 64, ev = 0.0),
        )
        val result = pipeline.process(frames)

        assertEquals(64, result.width)
        assertEquals(64, result.height)
        assertEquals(0, result.referenceIndex)
        assertEquals(2, result.stats.size)

        // The merge must land close to the reference despite the shifts.
        val delta = meanAbsDelta(result.pixels, base)
        assertTrue("mean delta was $delta", delta < 5.0)

        // Alignment statistics report the recovered full-resolution shifts.
        assertTrue(result.stats[0].meanAbsoluteShift > 1.0)
        assertTrue(result.stats[1].meanAbsoluteShift > 1.0)
        assertEquals(1, result.stats[0].alignScale)
        // The +1 EV copy clips its brightest texture peaks at byte 255; after
        // normalization those pixels cannot recover and the robustness model
        // correctly fades the affected tiles out (ghost suppression), so the
        // mean robustness lands below 1 but stays comfortably above the drop
        // threshold region.
        assertTrue(result.stats.all { it.meanRobustness > 0.3 })
    }

    @Test
    fun `bright frame is normalized back to the reference exposure`() {
        val base = IntArray(64 * 64) { gray(100) }
        val bright = brightenByOneEv(base)
        // Sanity: the brightened copy really is brighter in byte values.
        assertTrue((bright[0] ushr 8 and 0xFF) > (base[0] ushr 8 and 0xFF))
        val result = pipeline.process(
            listOf(
                frame(base, 64),
                frame(bright, 64, ev = 1.0),
            )
        )
        // Merged output stays at the base exposure (delta = noise + quantization).
        assertTrue("mean delta was ${meanAbsDelta(result.pixels, base)}", meanAbsDelta(result.pixels, base) < 2.0)
    }

    @Test
    fun `reference selection picks the frame closest to zero EV`() {
        val base = texture(64, 64, 5L)
        val frames = listOf(
            frame(base, 64, ev = 1.0),
            frame(base, 64, ev = 0.0),
            frame(base, 64, ev = -2.0),
        )
        val result = pipeline.process(frames)
        // Only the selection itself is asserted here: the frames share pixel
        // data while claiming different exposures, so the EV-normalized
        // alternates legitimately differ from the reference and the merged
        // brightness is covered by the dedicated normalization tests.
        assertEquals(1, result.referenceIndex)
    }

    @Test
    fun `single frame passes through untouched`() {
        val base = texture(64, 64, 11L)
        val result = pipeline.process(listOf(frame(base, 64)))
        assertEquals(0, result.referenceIndex)
        assertTrue(result.stats.isEmpty())
        assertTrue(base.contentEquals(result.pixels))
    }

    @Test
    fun `progress is monotonic and ends at one`() {
        val base = texture(64, 64, 13L)
        val frames = listOf(frame(base, 64), frame(base, 64, ev = 1.0))
        val progress = mutableListOf<Float>()
        pipeline.process(frames, onProgress = { progress.add(it) })
        assertEquals(1.0f, progress.last(), 1e-6f)
        for (i in 1 until progress.size) {
            assertTrue("progress went backwards at $i", progress[i] >= progress[i - 1] - 1e-6f)
        }
    }

    @Test
    fun `cancellation surfaces as cancellation exception`() {
        val base = texture(64, 64, 17L)
        val frames = listOf(frame(base, 64), frame(base, 64, ev = 1.0))
        try {
            pipeline.process(frames, isCancelled = { true })
            fail("expected CancellationException")
        } catch (expected: CancellationException) {
            // expected
        }
    }

    @Test
    fun `mismatched frame dimensions are rejected`() {
        val a = texture(64, 64, 19L)
        val b = texture(32, 64, 23L)
        try {
            pipeline.process(listOf(frame(a, 64), HdrPlusPipeline.FrameInput(b, 32, 64)))
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `empty burst is rejected`() {
        try {
            pipeline.process(emptyList())
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `large frames downscale the alignment working luma`() {
        // 2048 px frame with a 1024 px working cap -> scale 2. The texture
        // runs at a quarter frequency so it stays band-limited under the
        // full 16x decimation (working scale 2 x pyramid 8).
        val big = texture(2048, 256, seed = 31L, frequency = 0.25)
        val frames = listOf(
            HdrPlusPipeline.FrameInput(big, 2048, 256),
            HdrPlusPipeline.FrameInput(shifted(big, 2048, 256, 6, -4), 2048, 256, evOffsetStops = 0.5),
        )
        val result = pipeline.process(frames)
        assertEquals(1, result.stats.size)
        assertEquals(2, result.stats[0].alignScale)
        // True shift magnitude sqrt(6^2 + 4^2) = 7.2 full-res px.
        assertTrue(
            "mean shift was ${result.stats[0].meanAbsoluteShift}",
            result.stats[0].meanAbsoluteShift in 4.0..12.0,
        )
        assertTrue(
            "mean delta was ${meanAbsDelta(result.pixels, big)}",
            meanAbsDelta(result.pixels, big) < 8.0,
        )
    }
}
