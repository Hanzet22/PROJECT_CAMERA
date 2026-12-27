package net.sourceforge.opencamera.tools

/**
 * PROJECT_CAMERA Phase 9 (TECHNOLOGY_ANALYSIS.md §11 item 6): catalog of
 * the CameraX vendor extension modes surfaced by the extensions studio
 * (tools.ExtensionsStudioActivity).
 *
 * Pure Kotlin on purpose — no Android-framework or androidx imports — so
 * the JVM unit-test suite can pin the mode metadata exactly like the
 * Phase 6-8 engine tests (NightPlanner, ExposureBracketPlanner, ...). The
 * mode ints mirror the stable public constants of
 * androidx.camera.extensions.ExtensionMode
 * (NONE=0, BOKEH=1, HDR=2, NIGHT=3, FACE_RETOUCH=4, AUTO=5); the test
 * suite cross-checks every mirror against the real androidx constants, so
 * an upstream value change can never slip through silently.
 */
object ExtensionModeCatalog {

    // CameraX ExtensionMode ints (androidx.camera.extensions.ExtensionMode).
    const val MODE_NONE = 0
    const val MODE_BOKEH = 1
    const val MODE_HDR = 2
    const val MODE_NIGHT = 3
    const val MODE_FACE_RETOUCH = 4
    const val MODE_AUTO = 5

    /** UI metadata for one studio card. */
    data class ModeInfo(
        /** CameraX ExtensionMode int — passed straight to
         *  ExtensionsManager.isExtensionAvailable /
         *  getExtensionEnabledCameraSelector. */
        val mode: Int,
        /** Stable key; the activity maps it to string resources. */
        val key: String,
        /** Card position on the studio screen (ascending). */
        val order: Int,
    )

    /**
     * The four Phase 9 modes in studio display order
     * (TECHNOLOGY_ANALYSIS.md §11 item 6: OEM Night / Bokeh / HDR / Auto).
     */
    val modes: List<ModeInfo> = listOf(
        ModeInfo(MODE_AUTO, "auto", 0),
        ModeInfo(MODE_NIGHT, "night", 1),
        ModeInfo(MODE_HDR, "hdr", 2),
        ModeInfo(MODE_BOKEH, "bokeh", 3),
    )

    /** Mode the studio selects on open — AUTO lets the vendor decide. */
    const val DEFAULT_MODE = MODE_AUTO

    /** Resolves a card by CameraX mode int; null for unknown modes. */
    fun modeInfo(mode: Int): ModeInfo? = modes.firstOrNull { it.mode == mode }

    /** Resolves a card by stable key; null for unknown keys. */
    fun modeInfoForKey(key: String): ModeInfo? = modes.firstOrNull { it.key == key }

    /** What the studio should bind when the user taps a mode. */
    enum class SelectorPlan { EXTENSION_SELECTOR, BASELINE_FALLBACK }

    /**
     * Fallback policy (Phase 9): a mode the OEM does not provide is never
     * disabled — the studio binds the baseline camera selector and shows an
     * explicit hint instead, so every mode stays usable on every device.
     * Unknown modes degrade the same way instead of crashing.
     */
    fun selectorPlan(mode: Int, oemAvailableModes: Set<Int>): SelectorPlan {
        if (modeInfo(mode) == null) return SelectorPlan.BASELINE_FALLBACK
        return if (mode in oemAvailableModes) SelectorPlan.EXTENSION_SELECTOR
        else SelectorPlan.BASELINE_FALLBACK
    }
}
