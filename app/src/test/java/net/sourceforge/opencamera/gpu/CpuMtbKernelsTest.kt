package net.sourceforge.opencamera.gpu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Numeric parity pins for the create_mtb.rs port ([CpuMtbKernels]) — the
 * JVM oracle whose values the GLSL programs must reproduce on device
 * (Phase 11b A/B verification), and the CPU fallback's own regression
 * net. Every expected value below is hand-derived from the RS source:
 * value = max(r,g,b); |value - median| <= 4 -> 127; value <= median -> 0;
 * else 255.
 */
class CpuMtbKernelsTest {
    private fun argb(a: Int = 255, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    /** RS uchar4 input: only the max of r/g/b matters. */
    @Test
    fun maxChannelValueIsTheMaxOfRgb() {
        assertEquals(200, CpuMtbKernels.maxChannelValue(argb(r = 10, g = 200, b = 50)))
        assertEquals(255, CpuMtbKernels.maxChannelValue(argb(r = 255, g = 254, b = 253)))
        assertEquals(0, CpuMtbKernels.maxChannelValue(argb(a = 0, r = 0, g = 0, b = 0)))
        assertEquals(7, CpuMtbKernels.maxChannelValue(argb(r = 1, g = 7, b = 3)))
    }

    @Test
    fun minDiffMatchesTheRsCommentContract() {
        // "should be same value as min_diff_c in HDRProcessor.autoAlignment()"
        // — HDRProcessor.java declares `final int min_diff_c = 4;`
        assertEquals(4, CpuMtbKernels.MIN_DIFF_C)
    }

    /** The exact RS ladder at both edges of the noise band (median 100). */
    @Test
    fun thresholdLadderBoundaryValues() {
        assertEquals(127.toByte(), CpuMtbKernels.thresholdAgainstMedian(104, 100)) // diff 4
        assertEquals(255.toByte(), CpuMtbKernels.thresholdAgainstMedian(105, 100)) // diff 5, above
        assertEquals(127.toByte(), CpuMtbKernels.thresholdAgainstMedian(96, 100)) // diff 4
        assertEquals(0.toByte(), CpuMtbKernels.thresholdAgainstMedian(95, 100)) // diff 5, below
        assertEquals(127.toByte(), CpuMtbKernels.thresholdAgainstMedian(100, 100)) // diff 0
        assertEquals(127.toByte(), CpuMtbKernels.thresholdAgainstMedian(106, 110)) // diff 4
        assertEquals(0.toByte(), CpuMtbKernels.thresholdAgainstMedian(105, 110))
        assertEquals(127.toByte(), CpuMtbKernels.thresholdAgainstMedian(114, 110))
        assertEquals(255.toByte(), CpuMtbKernels.thresholdAgainstMedian(115, 110))
    }

    @Test
    fun medianClampMirrorsHdRProcessor() {
        // HDRProcessor.autoAlignment: max(min_diff_c+1, min(255-(min_diff_c+1), median))
        assertEquals(5, CpuMtbKernels.clampMedianValue(0))
        assertEquals(5, CpuMtbKernels.clampMedianValue(3))
        assertEquals(100, CpuMtbKernels.clampMedianValue(100))
        assertEquals(250, CpuMtbKernels.clampMedianValue(251))
        assertEquals(250, CpuMtbKernels.clampMedianValue(255))
    }

    /** 4x4 golden MTB, hand-computed from the RS ladder (median 110). */
    @Test
    fun createMtbGoldenImage() {
        val values = intArrayOf(
            20, 90, 160, 230,
            40, 110, 180, 240,
            10, 100, 170, 250,
            60, 130, 200, 255,
        )
        val argb = values.map { argb(r = it, g = 0, b = 0) }.toIntArray()
        val mtb = CpuMtbKernels.createMtb(argb, 4, 4, medianValue = 110, startX = 0, startY = 0, outWidth = 4, outHeight = 4)
        val expected = byteArrayOf(
            0.toByte(), 0.toByte(), 255.toByte(), 255.toByte(),
            0.toByte(), 127.toByte(), 255.toByte(), 255.toByte(),
            0.toByte(), 0.toByte(), 255.toByte(), 255.toByte(),
            0.toByte(), 255.toByte(), 255.toByte(), 255.toByte(),
        )
        assertArrayEquals(expected, mtb)
    }

    /** The window mapping: result (x, y) reads the input at (startX + x, startY + y). */
    @Test
    fun createMtbWindowOffsetsIntoTheInput() {
        // value(x, y) = x * 20 + y  (r carries the value)
        val input = IntArray(8 * 8) { i ->
            val x = i % 8
            val y = i / 8
            argb(r = x * 20 + y, g = 0, b = 0)
        }
        val mtb = CpuMtbKernels.createMtb(input, 8, 8, medianValue = 50, startX = 2, startY = 1, outWidth = 4, outHeight = 6)
        assertEquals(4 * 6, mtb.size)
        // out(0,0) <- source(2,1) value 41 (diff 9 -> below median -> 0)
        assertEquals(0.toByte(), mtb[0])
        // out(1,0) <- source(3,1) value 61 (diff 11 -> above -> 255)
        assertEquals(255.toByte(), mtb[1])
        // out(0,1) <- source(2,2) value 42 -> 0
        assertEquals(0.toByte(), mtb[4])
        // out(1,1) <- source(3,2) value 62 -> 255
        assertEquals(255.toByte(), mtb[5])
        // out(3,5) <- source(5,6) value 106 (diff 56 -> 255); index = y*outWidth + x
        assertEquals(255.toByte(), mtb[5 * 4 + 3])
    }

    @Test
    fun createMtbRejectsOutOfBoundsWindows() {
        val input = IntArray(8 * 8)
        try {
            CpuMtbKernels.createMtb(input, 8, 8, 100, startX = 5, startY = 0, outWidth = 4, outHeight = 1)
            throw AssertionError("expected IllegalArgumentException for x overflow")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            CpuMtbKernels.createMtb(input, 8, 8, 100, startX = 0, startY = 5, outWidth = 1, outHeight = 4)
            throw AssertionError("expected IllegalArgumentException for y overflow")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            CpuMtbKernels.createMtb(input, 8, 8, 100, startX = -1, startY = 0, outWidth = 1, outHeight = 1)
            throw AssertionError("expected IllegalArgumentException for negative start")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun createGreyscalePassesTheMaxChannelThrough() {
        val argb = intArrayOf(
            argb(r = 10, g = 200, b = 50),
            argb(r = 255, g = 254, b = 253),
            argb(a = 0, r = 0, g = 0, b = 0),
            argb(r = 1, g = 7, b = 3),
        )
        val grey = CpuMtbKernels.createGreyscale(argb, 2, 2, 0, 0, 2, 2)
        assertEquals(4, grey.size)
        assertEquals(200.toByte(), grey[0])
        assertEquals(255.toByte(), grey[1])
        assertEquals(0.toByte(), grey[2])
        assertEquals(7.toByte(), grey[3])
    }

    /** RS quantization: (uchar)clamp(v + 0.5f, 0, 255) — truncation after clamp. */
    @Test
    fun floatQuantizationTruncatesAfterTheClamp() {
        assertEquals(104, CpuMtbKernels.quantizeChannel(104.2f))
        assertEquals(105, CpuMtbKernels.quantizeChannel(104.6f))
        assertEquals(255, CpuMtbKernels.quantizeChannel(254.7f))
        assertEquals(0, CpuMtbKernels.quantizeChannel(0.2f))
        assertEquals(1, CpuMtbKernels.quantizeChannel(0.7f))
        assertEquals(0, CpuMtbKernels.quantizeChannel(-3.0f))
        assertEquals(255, CpuMtbKernels.quantizeChannel(255.0f))
    }

    @Test
    fun createGreyscaleFloatGoldenImage() {
        // 2x2, triplets (r, g, b)
        val rgb = floatArrayOf(
            104.2f, 0.2f, 50.0f, // -> 104, 0, 50   -> 104
            254.7f, 104.6f, 0.7f, // -> 255, 105, 1  -> 255
            0.0f, 0.0f, 0.0f, // -> 0
            100.0f, 99.4f, 40.0f, // -> 100, 99, 40  -> 100
        )
        val grey = CpuMtbKernels.createGreyscaleFloat(rgb, 2, 2, 0, 0, 2, 2)
        assertArrayEquals(byteArrayOf(104.toByte(), 255.toByte(), 0.toByte(), 100.toByte()), grey)
    }

    @Test
    fun createGreyscaleFloatRejectsShortInput() {
        try {
            CpuMtbKernels.createGreyscaleFloat(FloatArray(3), 2, 2, 0, 0, 2, 2)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun createMtbCoversEveryOutputPixelRowMajor() {
        // r = i * 17 keeps every channel inside u8 (max 255 at i = 15)
        val input = IntArray(4 * 4) { i -> argb(r = i * 17, g = 0, b = 0) }
        val mtb = CpuMtbKernels.createMtb(input, 4, 4, 100, 0, 0, 4, 4)
        for (i in mtb.indices) {
            val expected = CpuMtbKernels.thresholdAgainstMedian(i * 17, 100)
            assertEquals("index $i row-major", expected, mtb[i])
        }
        assertTrue(mtb[0] < mtb[6]) // monotone sanity on the ascending ramp
    }
}
