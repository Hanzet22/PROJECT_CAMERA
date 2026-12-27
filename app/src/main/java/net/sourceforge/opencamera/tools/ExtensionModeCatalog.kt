package net.sourceforge.opencamera.tools

import androidx.camera.extensions.ExtensionMode

/**
 * PROJECT_CAMERA Phase 9 (TECHNOLOGY_ANALYSIS.md item 6): catalog of the OEM
 * camera extension modes surfaced through CameraX ExtensionsManager
 * (androidx.camera:camera-extensions).
 *
 * The only non-stdlib reference is androidx.camera.extensions.ExtensionMode,
 * a constants-only class: Kotlin inlines its static final ints at compile
 * time, so this catalog (and its JVM unit tests) never touches Android
 * framework classes and runs on the plain JVM. There is deliberately no
 * dependency on Android resources either - the studio activity maps each
 * stable key to its own string resources, keeping this file purely data
 * plus the Phase 9 fallback policy.
 */
object ExtensionModeCatalog {

    /** Metadata for one mode card in the extensions studio. */
    data class ModeInfo(
        /** CameraX ExtensionMode int, passed straight to
         *  ExtensionsManager.isExtensionAvailable / getExtensionEnabledCameraSelector. */
        val mode: Int,
        /** Stable identifier (never shown to the user; the activity maps it to resources). */
        val key: String,
        /** Position on the studio screen; the list below is already in this order. */
        val displayOrder: Int,
    )

    /**
     * The five vendor modes CameraX ExtensionsManager can expose, in studio
     * display order. AUTO first: it is the vendor's own "do the right thing"
     * mode and the studio default. NIGHT rides second, mirroring the Phase 8
     * night-engine line; then HDR, BOKEH and FACE_RETOUCH.
     */
    val modes: List<ModeInfo> = listOf(
        ModeInfo(ExtensionMode.AUTO, "auto", 0),
        ModeInfo(ExtensionMode.NIGHT, "night", 1),
        ModeInfo(ExtensionMode.HDR, "hdr", 2),
        ModeInfo(ExtensionMode.BOKEH, "bokeh", 3),
        ModeInfo(ExtensionMode.FACE_RETOUCH, "face_retouch", 4),
    )

    /** Mode selected when the studio opens. */
    const val DEFAULT_KEY = "auto"

    /** Resolves a mode by its stable key; null for unknown keys. */
    fun forKey(key: String): ModeInfo? = modes.firstOrNull { it.key == key }

    /** Resolves a mode by its CameraX ExtensionMode int; null when unknown. */
    fun forMode(mode: Int): ModeInfo? = modes.firstOrNull { it.mode == mode }

    /**
     * What binding strategy to use for a mode, given the set of ExtensionMode
     * ints the OEM actually supports on the queried camera (the answers of
     * ExtensionsManager.isExtensionAvailable, collected by the activity).
     *
     * Phase 9 fallback policy: a mode the OEM does not provide is never
     * disabled - the studio binds the baseline camera selector instead and
     * shows an explicit hint, so every card stays usable on every device.
     * Unknown keys degrade the same way instead of crashing.
     */
    enum class BindPlan { EXTENSION, BASELINE_FALLBACK }

    fun bindPlanFor(key: String, oemAvailableModes: Set<Int>): BindPlan {
        val info = forKey(key) ?: return BindPlan.BASELINE_FALLBACK
        return if (info.mode in oemAvailableModes) BindPlan.EXTENSION else BindPlan.BASELINE_FALLBACK
    }
}
