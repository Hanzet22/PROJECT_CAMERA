package net.sourceforge.opencamera.night

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the Phase 8 night tone map: sRGB round-trip identity at
 * zero gain, exact shoulder compression at +2 stops, bounded output under
 * extreme gain, shadow lift of the blacks, monotonicity and alpha
 * preservation.
 */
class NightToneMapTest {

    private fun argb(r: Int, g: Int, b: Int, a: Int = 0xFF) =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    // ------------------------------------------------------------------
    // Identity / round trip
    // ------------------------------------------------------------------

    @Test
    fun zeroGainWithoutLiftIsASrgbRoundTripIdentity() {
        val map = NightToneMap(shadowLift = 0.0)
        val input = IntArray(256) { i -> argb(i, (i * 7) % 256, (i * 13) % 256) }
        val output = map.apply(input, 0.0)
        for (i in input.indices) {
            assertEquals("byte round trip at index $i", input[i], output[i])
        }
    }

    // ------------------------------------------------------------------
    // Gain + shoulder
    // ------------------------------------------------------------------

    @Test
    fun twoStopsBrightenTheMidtoneThroughTheShoulder() {
        // Byte 128 decodes to linear ~0.2158; +2 stops -> 0.8633, which sits
        // in the shoulder (start 0.5) and compresses to ~0.9083 -> byte 244.
        val map = NightToneMap(shadowLift = 0.0)
        val out = map.apply(intArrayOf(argb(128, 128, 128)), 2.0)
        val r = out[0] ushr 16 and 0xFF
        val g = out[0] ushr 8 and 0xFF
        val b = out[0] and 0xFF
        assertEquals(244, r)
        assertEquals(244, g)
        assertEquals(244, b)
        assertTrue("the midtone must brighten", r > 128)
    }

    @Test
    fun extremeGainNeverClipsAboveWhite() {
        val map = NightToneMap(shadowLift = 0.0)
        // +1 stop: below the shoulder (linear ~0.432) -> the plain sRGB
        // encode of the doubled linear value.
        // +2 stops: inside the shoulder -> byte 244.
        // +4 stops: saturated smoothly at white -> byte 255, never beyond.
        val one = map.apply(intArrayOf(argb(128, 128, 128)), 1.0)[0] ushr 16 and 0xFF
        val two = map.apply(intArrayOf(argb(128, 128, 128)), 2.0)[0] ushr 16 and 0xFF
        val four = map.apply(intArrayOf(argb(128, 128, 128)), 4.0)[0] ushr 16 and 0xFF
        val expectedOne = NightToneMap.encodeByte(NightToneMap.linearOf(128) * 2f)
        assertEquals(expectedOne, one)
        assertEquals(244, two)
        assertEquals(255, four)
        assertTrue("more gain must not be darker", four >= two && two > one)
    }

    // ------------------------------------------------------------------
    // Shadow lift
    // ------------------------------------------------------------------

    @Test
    fun shadowLiftRaisesTheBlacks() {
        val lifting = NightToneMap(shadowLift = 0.12)
        val out = lifting.apply(intArrayOf(argb(0, 0, 0)), 0.0)
        val r = out[0] ushr 16 and 0xFF
        // 0.12 * floor(0.08) = 0.0096 linear -> display byte 25.
        assertEquals(25, r)
        val flat = NightToneMap(shadowLift = 0.0)
        val none = flat.apply(intArrayOf(argb(0, 0, 0)), 0.0)
        assertEquals(0, none[0] and 0xFF)
    }

    @Test
    fun shadowLiftLeavesTheHighlightsUntouched() {
        val map = NightToneMap(shadowLift = 0.12)
        // Linear 0.6 (above the floor and the shoulder start compresses)
        // and linear ~0.25 (above the floor, below the shoulder) are
        // unaffected by the lift: byte 128 round-trips at zero gain even
        // with the lift on (0.2158 linear > 0.08 floor).
        val out = map.apply(intArrayOf(argb(128, 128, 128)), 0.0)
        assertEquals(128, out[0] and 0xFF)
    }

    // ------------------------------------------------------------------
    // Curve properties
    // ------------------------------------------------------------------

    @Test
    fun theMappedCurveIsMonotonicAcrossTheWholeRange() {
        val map = NightToneMap()
        var previous = -1.0
        for (byte in 0..255) {
            val mapped = map.mapLinear(NightToneMap.linearOf(byte), 8f, 0.12f)
            assertTrue(
                "curve must be monotonic at byte $byte ($previous -> $mapped)",
                mapped >= previous,
            )
            assertTrue(mapped in 0f..1f)
            previous = mapped.toDouble()
        }
    }

    @Test
    fun alphaIsPreserved() {
        val map = NightToneMap()
        val out = map.apply(intArrayOf(argb(10, 20, 30, a = 0x80)), 3.0)
        assertEquals(0x80, out[0] ushr 24 and 0xFF)
    }

    @Test
    fun theInputIsNeverMutated() {
        val map = NightToneMap()
        val input = intArrayOf(argb(50, 60, 70), argb(90, 100, 110))
        val copy = input.copyOf()
        map.apply(input, 2.5)
        assertTrue(input.contentEquals(copy))
    }
}
