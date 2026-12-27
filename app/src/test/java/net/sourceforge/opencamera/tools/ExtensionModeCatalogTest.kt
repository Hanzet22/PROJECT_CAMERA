package net.sourceforge.opencamera.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM unit tests for the Phase 9 extension mode catalog. The catalog only
 * references constants-only classes (the androidx ExtensionMode ints inline
 * at compile time), so these tests run on the plain JVM without an emulator.
 */
class ExtensionModeCatalogTest {

    @Test
    fun coversExactlyTheFiveOemModes() {
        assertEquals(
            listOf("auto", "night", "hdr", "bokeh", "face_retouch"),
            ExtensionModeCatalog.modes.map { it.key }
        )
    }

    @Test
    fun keysAndExtensionModeIntsAreUnique() {
        val keys = ExtensionModeCatalog.modes.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        val modes = ExtensionModeCatalog.modes.map { it.mode }
        assertEquals(modes.size, modes.toSet().size)
    }

    @Test
    fun displayOrderIsStrictlyIncreasingFromZero() {
        assertEquals(listOf(0, 1, 2, 3, 4), ExtensionModeCatalog.modes.map { it.displayOrder })
    }

    @Test
    fun extensionModeIntsMatchTheVerifiedCameraXContract() {
        // Values verified against the androidx source of
        // androidx.camera.extensions.ExtensionMode (BOKEH=1, HDR=2, NIGHT=3,
        // FACE_RETOUCH=4, AUTO=5). If a future CameraX upgrade ever moved a
        // value, this test - not a user's broken capture - is where it
        // surfaces.
        assertEquals(5, ExtensionModeCatalog.forKey("auto")!!.mode)
        assertEquals(3, ExtensionModeCatalog.forKey("night")!!.mode)
        assertEquals(2, ExtensionModeCatalog.forKey("hdr")!!.mode)
        assertEquals(1, ExtensionModeCatalog.forKey("bokeh")!!.mode)
        assertEquals(4, ExtensionModeCatalog.forKey("face_retouch")!!.mode)
    }

    @Test
    fun forKeyRoundTripsAndRejectsUnknownKeys() {
        ExtensionModeCatalog.modes.forEach { info ->
            assertEquals(info, ExtensionModeCatalog.forKey(info.key))
        }
        assertNull(ExtensionModeCatalog.forKey("nope"))
        assertNull(ExtensionModeCatalog.forKey(""))
    }

    @Test
    fun forModeRoundTripsAndRejectsUnknownInts() {
        ExtensionModeCatalog.modes.forEach { info ->
            assertEquals(info, ExtensionModeCatalog.forMode(info.mode))
        }
        // ExtensionMode.NONE (0) deliberately has no studio card.
        assertNull(ExtensionModeCatalog.forMode(0))
        assertNull(ExtensionModeCatalog.forMode(99))
    }

    @Test
    fun defaultKeyResolvesToTheAutoCard() {
        val default = ExtensionModeCatalog.forKey(ExtensionModeCatalog.DEFAULT_KEY)
        assertNotNull(default)
        assertEquals("auto", default!!.key)
        assertEquals(0, default.displayOrder)
    }

    @Test
    fun bindPlanUsesExtensionWhenOemProvidesTheMode() {
        val all = ExtensionModeCatalog.modes.map { it.mode }.toSet()
        ExtensionModeCatalog.modes.forEach { info ->
            assertEquals(
                ExtensionModeCatalog.BindPlan.EXTENSION,
                ExtensionModeCatalog.bindPlanFor(info.key, all)
            )
        }
    }

    @Test
    fun bindPlanFallsBackToBaselineWhenOemLacksTheMode() {
        ExtensionModeCatalog.modes.forEach { info ->
            assertEquals(
                ExtensionModeCatalog.BindPlan.BASELINE_FALLBACK,
                ExtensionModeCatalog.bindPlanFor(info.key, emptySet())
            )
            // Even when every other mode is supported, a missing mode falls
            // back rather than binding blindly:
            val others = ExtensionModeCatalog.modes
                .filter { it.key != info.key }
                .map { it.mode }
                .toSet()
            assertEquals(
                ExtensionModeCatalog.BindPlan.BASELINE_FALLBACK,
                ExtensionModeCatalog.bindPlanFor(info.key, others)
            )
        }
    }

    @Test
    fun bindPlanDegradesToBaselineForUnknownKeys() {
        // Unknown keys must never crash the studio: the safe answer is the
        // baseline selector, not an exception.
        assertEquals(
            ExtensionModeCatalog.BindPlan.BASELINE_FALLBACK,
            ExtensionModeCatalog.bindPlanFor("nope", setOf(1, 2, 3, 4, 5))
        )
        assertEquals(
            ExtensionModeCatalog.BindPlan.BASELINE_FALLBACK,
            ExtensionModeCatalog.bindPlanFor("", emptySet())
        )
    }
}
