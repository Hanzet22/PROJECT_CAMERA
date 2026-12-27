package net.sourceforge.opencamera.hdrplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 7: JVM unit tests for the luminance plane and pyramid
 * (TECHNOLOGY_ANALYSIS.md §11 item 3).
 */
class ImageLumaTest {

    @Test
    fun `rec601 luma is computed per pixel`() {
        // r=128 g=64 b=32 -> 0.299*(128/255) + 0.587*(64/255) + 0.114*(32/255)
        val expected = 0.299f * (128f / 255f) + 0.587f * (64f / 255f) + 0.114f * (32f / 255f)
        val luma = ImageLuma.fromArgb(intArrayOf(0xFF804020.toInt()), 1, 1)
        assertEquals(expected, luma[0, 0], 1e-4f)
    }

    @Test
    fun `grayscale pixels keep their value`() {
        val pixels = IntArray(4) { i ->
            val v = (i + 1) * 50
            0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        val luma = ImageLuma.fromArgb(pixels, 2, 2)
        for (i in 0 until 4) {
            assertEquals((i + 1) * 50f / 255f, luma.data[i], 1e-4f)
        }
    }

    @Test
    fun `downsample halves dimensions and preserves constants`() {
        val flat = ImageLuma(4, 4, FloatArray(16) { 0.5f })
        val small = flat.downsample()
        assertEquals(2, small.width)
        assertEquals(2, small.height)
        // The REDUCE kernel is normalized, so a constant plane maps to itself.
        for (v in small.data) assertEquals(0.5f, v, 1e-6f)
    }

    @Test
    fun `downsample preserves a monotonic gradient`() {
        // Horizontal ramp 0..7 (values x/7) over an 8x2 plane: every output
        // column must stay below the next one (no ordering inversions).
        val data = FloatArray(8 * 2) { i -> (i % 8) / 7f }
        val small = ImageLuma(8, 2, data).downsample()
        assertEquals(4, small.width)
        assertEquals(1, small.height)
        for (x in 0 until 3) {
            assertTrue(
                "inversion at column $x: ${small[x, 0]} >= ${small[x + 1, 0]}",
                small[x + 1, 0] > small[x, 0],
            )
        }
    }

    @Test
    fun `pyramid halves until the minimum level dimension stops it`() {
        val base = ImageLuma(64, 64, FloatArray(64 * 64))
        val pyramid = LumaPyramid.build(base, maxLevels = 4)
        assertEquals(4, pyramid.levelCount)
        assertEquals(64, pyramid.level(0).width)
        assertEquals(32, pyramid.level(1).width)
        assertEquals(16, pyramid.level(2).width)
        assertEquals(8, pyramid.level(3).width)

        // 16 px input: 16 -> 8, then 8/2 = 4 < MIN_LEVEL_DIMENSION stops.
        val small = LumaPyramid.build(ImageLuma(16, 16, FloatArray(16 * 16)), maxLevels = 4)
        assertEquals(2, small.levelCount)
    }

    @Test
    fun `level zero is the input plane itself`() {
        val base = ImageLuma(8, 8, FloatArray(8 * 8) { it.toFloat() })
        val pyramid = LumaPyramid.build(base, maxLevels = 3)
        assertEquals(8, pyramid.finest.width)
        assertTrue(pyramid.finest === base)
    }

    @Test
    fun `clamped sampling repeats the edge pixels`() {
        val data = floatArrayOf(
            1f, 2f,
            3f, 4f,
        )
        val luma = ImageLuma(2, 2, data)
        assertEquals(1f, luma.sampleClamped(-5, -5), 1e-6f)
        assertEquals(2f, luma.sampleClamped(5, -5), 1e-6f)
        assertEquals(3f, luma.sampleClamped(-5, 5), 1e-6f)
        assertEquals(4f, luma.sampleClamped(5, 5), 1e-6f)
        assertEquals(1f, luma.sampleClamped(0, 0), 1e-6f)
    }

    @Test
    fun `invalid inputs are rejected`() {
        try {
            ImageLuma(0, 4, FloatArray(0))
            fail("expected rejection for zero width")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ImageLuma(2, 2, FloatArray(3))
            fail("expected rejection for a short data array")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ImageLuma.fromArgb(IntArray(3), 2, 2)
            fail("expected rejection for an undersized pixel buffer")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
        try {
            ImageLuma(1, 1, FloatArray(1)).downsample()
            fail("expected rejection for downsampling below one pixel")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }
}
