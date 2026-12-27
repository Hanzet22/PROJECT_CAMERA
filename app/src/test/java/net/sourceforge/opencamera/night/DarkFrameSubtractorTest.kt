package net.sourceforge.opencamera.night

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the Phase 8 dark-frame subtractor: constant dark-current
 * removal in linear light, hot-pixel replacement in BOTH images, clamping
 * at zero, dimension validation and input immutability.
 */
class DarkFrameSubtractorTest {

    private val subtractor = DarkFrameSubtractor()

    private fun buffer(size: Int, fill: (Int) -> Int) = IntArray(size) { i -> 0xFF000000.toInt() or (fill(i) and 0xFFFFFF) }

    private fun gray(value: Int) = 0xFF000000.toInt() or (value shl 16) or (value shl 8) or value

    // ------------------------------------------------------------------
    // Constant dark current
    // ------------------------------------------------------------------

    @Test
    fun constantDarkOffsetIsRemovedInLinearLight() {
        // Frame byte 80 (linear 0.0802), dark byte 40 (linear 0.0212):
        // the linear difference encodes back to byte 69 on every channel.
        val w = 8
        val h = 8
        val frame = buffer(w * h) { gray(80) }
        val dark = buffer(w * h) { gray(40) }
        val out = subtractor.subtract(frame, dark, w, h)
        for (p in out) {
            val r = p ushr 16 and 0xFF
            val g = p ushr 8 and 0xFF
            val b = p and 0xFF
            assertEquals(69, r)
            assertEquals(69, g)
            assertEquals(69, b)
        }
    }

    @Test
    fun aFrameDarkerThanTheDarkFrameClampsAtZero() {
        val w = 4
        val h = 4
        val frame = buffer(w * h) { gray(10) }
        val dark = buffer(w * h) { gray(80) }
        val out = subtractor.subtract(frame, dark, w, h)
        for (p in out) {
            assertEquals(0, p ushr 16 and 0xFF)
            assertEquals(0, p ushr 8 and 0xFF)
            assertEquals(0, p and 0xFF)
        }
    }

    // ------------------------------------------------------------------
    // Hot pixels
    // ------------------------------------------------------------------

    @Test
    fun hotPixelIsReplacedInBothImagesSoTheSpotBecomesTheSurroundingLevel() {
        // 5x5: dark is byte 13 everywhere except the center (byte 200, hot);
        // the frame carries the same hot reflection. The corrected center
        // must equal the corrected neighbors (byte 80 - byte 13 -> 78).
        val w = 5
        val h = 5
        val center = (h / 2) * w + (w / 2)
        val frame = buffer(w * h) { i -> if (i == center) gray(200) else gray(80) }
        val dark = buffer(w * h) { i -> if (i == center) gray(200) else gray(13) }
        val out = subtractor.subtract(frame, dark, w, h)
        for ((i, p) in out.withIndex()) {
            val r = p ushr 16 and 0xFF
            assertEquals("pixel $i must equal the surrounding level", 78, r)
            if (i == center) {
                assertEquals("the hot spot must not survive as a black hole", 78, r)
            }
        }
        // And the output is uniform: the hot coordinate blends in.
        val first = out[0]
        for (p in out) assertEquals(first, p)
    }

    @Test
    fun aHotClusterFallsBackToItsOwnValues() {
        // Every pixel hot: no non-hot neighbor exists, so each coordinate
        // falls back to its own value and the subtraction still runs.
        val w = 4
        val h = 4
        val frame = buffer(w * h) { gray(200) }
        val dark = buffer(w * h) { gray(200) }
        val out = subtractor.subtract(frame, dark, w, h)
        for (p in out) assertEquals(0, p and 0xFF)
    }

    // ------------------------------------------------------------------
    // Contracts
    // ------------------------------------------------------------------

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedDarkDimensionsThrow() {
        val frame = buffer(8 * 8) { gray(80) }
        val dark = buffer(4 * 4) { gray(40) }
        subtractor.subtract(frame, dark, 8, 8)
    }

    @Test
    fun inputsAreNeverMutated() {
        val w = 6
        val h = 6
        val frame = buffer(w * h) { i -> if (i == 7) gray(200) else gray(80) }
        val dark = buffer(w * h) { i -> if (i == 7) gray(200) else gray(13) }
        val frameCopy = frame.copyOf()
        val darkCopy = dark.copyOf()
        subtractor.subtract(frame, dark, w, h)
        assertTrue(frame.contentEquals(frameCopy))
        assertTrue(dark.contentEquals(darkCopy))
    }

    @Test
    fun aCleanDarkFrameChangesAlmostNothing() {
        // Dark byte 1 vs frame byte 80: the subtraction removes a sliver.
        val w = 8
        val h = 8
        val frame = buffer(w * h) { gray(80) }
        val dark = buffer(w * h) { gray(1) }
        val out = subtractor.subtract(frame, dark, w, h)
        val r = out[0] ushr 16 and 0xFF
        assertTrue("a near-zero dark frame keeps the frame intact", r in 75..80)
        assertEquals(69, subtractor.subtract(frame, buffer(w * h) { gray(40) }, w, h)[0] ushr 16 and 0xFF)
    }
}
