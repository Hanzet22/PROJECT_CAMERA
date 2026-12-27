package net.sourceforge.opencamera.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM contract tests for the Phase 9 vendor extension mode catalog -
 * the same kotlinc + JUnitCore pattern as the Phase 6-8 engine tests:
 * the catalog is pure Kotlin (no Android/CameraX imports) so these run
 * on the JVM without an emulator, and CI picks them up through the
 * scoped testDebugUnitTest step (net.sourceforge.opencamera.tools.*).
 */
class ExtensionModeCatalogTest {

    @Test
    fun modes_are_exposed_in_the_documented_ui_order() {
        assertEquals(
            listOf("off", "night", "bokeh", "hdr", "auto"),
            ExtensionModeCatalog.modes.map { it.id }
        )
    }

    @Test
    fun mode_ids_are_unique() {
        val ids = ExtensionModeCatalog.modes.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun off_is_the_only_non_vendor_mode() {
        val vendor = ExtensionModeCatalog.vendorModes
        assertEquals(4, vendor.size)
        assertFalse(vendor.contains(ExtensionModeCatalog.Mode.OFF))
        ExtensionModeCatalog.vendorModes.forEach {
            assertTrue(ExtensionModeCatalog.isVendorMode(it))
        }
        assertFalse(ExtensionModeCatalog.isVendorMode(ExtensionModeCatalog.Mode.OFF))
    }

    @Test
    fun byId_round_trips_every_mode() {
        ExtensionModeCatalog.modes.forEach { mode ->
            assertEquals(mode, ExtensionModeCatalog.byId(mode.id))
        }
    }

    @Test
    fun byId_returns_null_for_unknown_ids() {
        assertNull(ExtensionModeCatalog.byId("not-a-mode"))
        assertNull(ExtensionModeCatalog.byId(""))
    }

    @Test
    fun orders_are_distinct_and_sorted() {
        val orders = ExtensionModeCatalog.modes.map { it.order }
        assertEquals(orders.size, orders.toSet().size)
        assertEquals(orders.sorted(), orders)
    }
}
