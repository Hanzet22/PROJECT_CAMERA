package net.sourceforge.opencamera.tools

import androidx.camera.extensions.ExtensionMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the Phase 9 extension mode catalog.
 *
 * The catalog is pure Kotlin (no Android-framework or androidx imports),
 * so these run on the plain JVM without an emulator or Robolectric — same
 * pattern as the Phase 6-8 engine tests. androidx.camera.extensions
 * .ExtensionMode is a constants-only class that loads fine on the JVM test
 * classpath; the mirror cross-check pins the catalog against upstream
 * CameraX drift.
 */
class ExtensionModeCatalogTest {

    @Test
    fun modes_coverExactlyTheFourPhase9Modes_inDisplayOrder() {
        assertEquals(
            listOf("auto", "night", "hdr", "bokeh"),
            ExtensionModeCatalog.modes.map { it.key }
        )
        assertEquals(
            listOf(0, 1, 2, 3),
            ExtensionModeCatalog.modes.map { it.order }
        )
    }

    @Test
    fun modeInts_mirrorTheCameraXExtensionModeConstants() {
        assertEquals(ExtensionMode.AUTO, ExtensionModeCatalog.MODE_AUTO)
        assertEquals(ExtensionMode.NIGHT, ExtensionModeCatalog.MODE_NIGHT)
        assertEquals(ExtensionMode.HDR, ExtensionModeCatalog.MODE_HDR)
        assertEquals(ExtensionMode.BOKEH, ExtensionModeCatalog.MODE_BOKEH)
    }

    @Test
    fun modeInts_andKeys_areUnique() {
        val ints = ExtensionModeCatalog.modes.map { it.mode }
        assertEquals(ints.size, ints.toSet().size)
        val keys = ExtensionModeCatalog.modes.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun modeInfo_roundTripsEveryCard() {
        ExtensionModeCatalog.modes.forEach { info ->
            assertEquals(info, ExtensionModeCatalog.modeInfo(info.mode))
            assertEquals(info, ExtensionModeCatalog.modeInfoForKey(info.key))
        }
    }

    @Test
    fun modeInfo_unknownIntsAndKeysReturnNull() {
        assertNull(ExtensionModeCatalog.modeInfo(ExtensionModeCatalog.MODE_NONE))
        assertNull(ExtensionModeCatalog.modeInfo(ExtensionModeCatalog.MODE_FACE_RETOUCH))
        assertNull(ExtensionModeCatalog.modeInfo(-1))
        assertNull(ExtensionModeCatalog.modeInfoForKey("nope"))
        assertNull(ExtensionModeCatalog.modeInfoForKey(""))
    }

    @Test
    fun defaultMode_isPartOfTheCatalog() {
        assertTrue(ExtensionModeCatalog.modeInfo(ExtensionModeCatalog.DEFAULT_MODE) != null)
        assertEquals(ExtensionModeCatalog.MODE_AUTO, ExtensionModeCatalog.DEFAULT_MODE)
    }

    @Test
    fun selectorPlan_availableModesUseTheExtensionSelector() {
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
