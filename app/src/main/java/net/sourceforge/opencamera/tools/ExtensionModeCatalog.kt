package net.sourceforge.opencamera.tools

/**
 * PROJECT_CAMERA Phase 9: stable metadata for the CameraX vendor extension
 * modes surfaced by the vendor extensions studio
 * (tools.ExtensionsStudioActivity).
 *
 * Pure Kotlin with NO Android/CameraX imports on purpose: the studio maps
 * each mode to its androidx.camera.core.extensions.ExtensionMode constant
 * at the Android call site, while this catalog stays loadable on the JVM
 * so the unit test suite can pin the contract (mode set, ids, order) the
 * same way the Phase 6-8 engine tests do. The studio's fallback policy
 * lives in the activity: a vendor mode that is not provided by the OEM is
 * never disabled - it falls back to the baseline camera with an explicit
 * notice (TECHNOLOGY_ANALYSIS.md §11 item 6 acceptance criterion).
 */
object ExtensionModeCatalog {

    /** Modes offered by the studio, declared in the documented UI order. */
    enum class Mode(val id: String, val order: Int) {
        /** Baseline CameraX pipeline - no vendor extension selector. */
        OFF("off", 0),

        /** OEM low-light mode (ExtensionMode.NIGHT at the call site). */
        NIGHT("night", 1),

        /** OEM bokeh / depth mode (ExtensionMode.BOKEH at the call site). */
        BOKEH("bokeh", 2),

        /** OEM HDR mode (ExtensionMode.HDR at the call site). */
        HDR("hdr", 3),

        /** OEM auto mode - the vendor picks the enhancement
         *  (ExtensionMode.AUTO at the call site). */
        AUTO("auto", 4)
    }

    /** All modes in the documented UI order (OFF first). */
    val modes: List<Mode> = Mode.entries.sortedBy { it.order }

    /** The vendor (extension) modes, i.e. everything except OFF. */
    val vendorModes: List<Mode> = modes.filter { it != Mode.OFF }

    /** Resolves a mode by its stable id (e.g. for state restore). */
    fun byId(id: String): Mode? = modes.firstOrNull { it.id == id }

    /** True when binding this mode needs a vendor extension selector. */
    fun isVendorMode(mode: Mode): Boolean = mode != Mode.OFF
}
