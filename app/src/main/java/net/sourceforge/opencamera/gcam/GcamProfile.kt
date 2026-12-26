package net.sourceforge.opencamera.gcam

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Color look presets referencing the community modes of LMC 8.4 configs
 * (Leica vignette look, Pro boosted colors, LDR low dynamic range for
 * sunsets, golden-tint signature looks).
 */
enum class ColorLook(val displayName: String) {
    NEUTRAL("Neutral (GCam default)"),
    PRO("Pro (boosted colors)"),
    LEICA("Leica (vignette, muted)"),
    LDR("LDR (compressed highlights)"),
    GOLDEN("Golden tint")
}

/** HDR+ processing level, referenced from GCam / LMC 8.4. */
enum class HdrPlusMode(val displayName: String) {
    OFF("HDR+ off"),
    HDRP_NET("HDR+ net (fast)"),
    HDRP_ENHANCED("HDR+ enhanced (max quality)")
}

/**
 * AGC (Automatic Gain Control) tuning parameters, referenced from the
 * GCam HDR+ gain model. Values are consumed by [GcamAgc].
 */
data class AgcProfile(
    /** Metering target in 0..1 luma (GCam aims slightly below mid-gray). */
    val targetBrightness: Float = 0.42f,
    val minIso: Int = 50,
    val maxIso: Int = 3200,
    /** Fixed EV bias added on top of the computed gain. */
    val evBias: Float = 0f,
    /** Force night-mode gain handling regardless of scene detection. */
    val nightMode: Boolean = false,
    /** 0 = off, 50 or 60 Hz mains flicker for exposure multiples. */
    val antiFlickerHz: Int = 0,
    /** Minimum shadow lift (the analyzer can raise it). */
    val shadowLift: Float = 0f
)

/**
 * Processing profile translated from a GCam community config
 * ([GcamProfile.fromConfig]) or the neutral default ([DEFAULT]).
 */
data class GcamProfile(
    val name: String,
    val family: GcamFamily,
    val colorLook: ColorLook = ColorLook.NEUTRAL,
    /** 0..1 global strength of the configured look. */
    val lookStrength: Float = 0.6f,
    /** -1 (cool) .. +1 (warm) JAWB / Auto-CT white balance bias. */
    val autoWbBias: Float = 0f,
    /** -1..1 vibrance (low-saturation weighted saturation boost). */
    val vibrance: Float = 0f,
    /** -1..1 contrast (smoothstep curve around mid-gray). */
    val contrast: Float = 0f,
    /** 0..1 unsharp amount. */
    val sharpness: Float = 0f,
    /** 0..1 vignette strength. */
    val vignette: Float = 0f,
    /** 0..1 golden warm tint. */
    val goldenTint: Float = 0f,
    val hdrPlus: HdrPlusMode = HdrPlusMode.OFF,
    /** 0..1 noise reduction strength fed into the reconstruction pass. */
    val noiseReduction: Float = 0.3f,
    /**
     * LMC's "RES" toggle. In LMC 8.4 it stretches the resolution ~1.5x;
     * PROJECT_CAMERA deliberately maps it to a HG-ESR-NET **reconstruction**
     * pass at native resolution instead (no upscale pipeline).
     */
    val resReconstruction: Boolean = false,
    val agc: AgcProfile = AgcProfile(),
    /** Human-readable list of systems detected in the config. */
    val featureSummary: List<String> = emptyList(),
    val mappedKeys: Int = 0,
    val totalKeys: Int = 0
) {
    /** True when the processing chain includes the HG-ESR-NET model step. */
    val hasModelStep: Boolean
        get() = resReconstruction || hdrPlus != HdrPlusMode.OFF

    companion object {

        /** Profile used when no config is loaded. */
        val DEFAULT = GcamProfile(
            name = "GCam reference default",
            family = GcamFamily.GENERIC_GCAM
        )

        /**
         * Fuzzy-maps a parsed config onto a profile. Community config keys
         * differ wildly between releases, so matching runs over the
         * normalized key (lowercase letters/digits only) with substring
         * checks on a documented vocabulary; anything not matched is
         * counted as unmapped and reported in the studio UI instead of
         * being silently dropped.
         */
        fun fromConfig(config: GcamConfig): GcamProfile {
            var look = ColorLook.NEUTRAL
            var lookStrength = 0.6f
            var wb = 0f
            var vibrance = 0f
            var contrast = 0f
            var sharpness = 0f
            var vignette = 0f
            var golden = 0f
            var hdr = HdrPlusMode.OFF
            var nr = 0.3f
            var res = false
            var agc = AgcProfile()
            val features = mutableListOf<String>()
            var mapped = 0

            for ((key, raw) in config.settings) {
                val n = normalize(key)
                if (n.isEmpty()) continue
                val v = raw.trim()
                var used = true
                when {
                    // HDR+ level (LMC: HDR+ net fast, HDR+ enhanced max quality)
                    has(n, "hdrplus", "enhanced") || has(n, "hdr", "enhance") ->
                        if (truthy(v)) {
                            hdr = HdrPlusMode.HDRP_ENHANCED
                            features.add("HDR+ enhanced")
                        }
                    has(n, "hdrplus", "net") || has(n, "hdr", "net") ->
                        if (truthy(v)) {
                            hdr = HdrPlusMode.HDRP_NET
                            features.add("HDR+ net")
                        }
                    has(n, "hdrplus") || (has(n, "hdr") && has(n, "plus")) ->
                        if (truthy(v) && hdr == HdrPlusMode.OFF) {
                            hdr = HdrPlusMode.HDRP_NET
                            features.add("HDR+ (fast default)")
                        }

                    // LMC RES -> reconstruction at native resolution
                    // (deliberate deviation: never an upscale pipeline)
                    has(n, "resolution") || has(n, "resmode") ||
                        has(n, "upscale") || has(n, "upsc") ->
                        if (truthy(v)) {
                            res = true
                            features.add("RES -> reconstruction (native res)")
                        }

                    // Looks
                    has(n, "leica") ->
                        if (truthy(v)) {
                            look = ColorLook.LEICA
                            features.add("Leica look")
                        }
                    has(n, "ldr") || has(n, "lowdynamic") ->
                        if (truthy(v)) {
                            look = ColorLook.LDR
                            features.add("LDR look")
                        }
                    has(n, "procolor") || has(n, "promode") || has(n, "vibrantmode") ->
                        if (truthy(v)) {
                            look = ColorLook.PRO
                            features.add("Pro look")
                        }
                    has(n, "golden") || has(n, "goldtint") -> {
                        val x = ratio0(v)
                        if (x != null) golden = maxOf(golden, x)
                        if (truthy(v) && x == null) golden = maxOf(golden, 0.5f)
                        if (golden > 0f && !features.contains("Golden tint")) {
                            features.add("Golden tint")
                        }
                    }

                    // White balance (JAWB = "Just Another White Balance" / Auto-CT)
                    has(n, "jawb") || has(n, "autoct") || has(n, "autocolorcorrection") ->
                        if (truthy(v)) {
                            wb = ratio(v, 0.25f)
                            features.add("JAWB / Auto-CT AWB")
                        }
                    has(n, "awb") -> {
                        val x = ratio(v, 0f)
                        wb = if (truthy(v) && x == 0f) 0.2f else x
                    }

                    // Generic tunables
                    has(n, "lookstrength") -> lookStrength = ratioAbs(v, lookStrength)
                    has(n, "saturation") -> vibrance = ratio(v, vibrance)
                    has(n, "contrast") -> contrast = ratio(v, contrast)
                    has(n, "sharp") -> sharpness = ratioAbs(v, sharpness)
                    has(n, "vignette") -> vignette = ratioAbs(v, vignette)
                    has(n, "noisereduction") || has(n, "nrstrength") ||
                        has(n, "denoise") || has(n, "noisemodel") ->
                        nr = ratioAbs(v, nr)

                    // AGC / gain system
                    has(n, "maxiso") ->
                        agc = agc.copy(maxIso = num(v)?.roundToInt()?.coerceAtLeast(50) ?: agc.maxIso)
                    has(n, "miniso") ->
                        agc = agc.copy(minIso = num(v)?.roundToInt()?.coerceIn(25, 800) ?: agc.minIso)
                    has(n, "targetbrightness") || has(n, "targetluma") || has(n, "agctarget") ->
                        agc = agc.copy(
                            targetBrightness = num(v)
                                ?.let { if (it > 1.001f) it / 100f else it }
                                ?.coerceIn(0.05f, 0.95f)
                                ?: agc.targetBrightness
                        )
                    has(n, "evbias") || has(n, "exposurebias") ->
                        agc = agc.copy(evBias = num(v)?.coerceIn(-3f, 3f) ?: agc.evBias)
                    has(n, "nightmode") || has(n, "nightsight") ->
                        if (truthy(v)) {
                            agc = agc.copy(nightMode = true)
                            features.add("Night mode boost")
                        }
                    has(n, "antibanding") || has(n, "flicker") ->
                        agc = agc.copy(antiFlickerHz = flickerHz(v))
                    has(n, "shadowlift") || has(n, "shadowboost") ->
                        agc = agc.copy(shadowLift = ratioAbs(v, agc.shadowLift))
                    has(n, "lens") || has(n, "auxcamera") ->
                        if (truthy(v)) {
                            features.add("Aux lens control (reported, not auto-switched)")
                        }

                    else -> used = false
                }
                if (used) mapped++
            }

            if (nr != 0.3f) features.add("Noise reduction ${(nr * 100).roundToInt()}%")
            if (agc.maxIso != AgcProfile().maxIso) features.add("AGC ISO cap ${agc.maxIso}")

            return GcamProfile(
                name = config.displayName,
                family = config.family,
                colorLook = look,
                lookStrength = lookStrength.coerceIn(0f, 1f),
                autoWbBias = wb.coerceIn(-1f, 1f),
                vibrance = vibrance.coerceIn(-1f, 1f),
                contrast = contrast.coerceIn(-1f, 1f),
                sharpness = sharpness.coerceIn(0f, 1f),
                vignette = vignette.coerceIn(0f, 1f),
                goldenTint = golden.coerceIn(0f, 1f),
                hdrPlus = hdr,
                noiseReduction = nr.coerceIn(0f, 1f),
                resReconstruction = res,
                agc = agc,
                featureSummary = features,
                mappedKeys = mapped,
                totalKeys = config.settings.size
            )
        }

        private fun normalize(key: String): String =
            key.lowercase(Locale.US).filter { it.isLetterOrDigit() }

        private fun has(n: String, vararg words: String): Boolean = words.all { n.contains(it) }

        private fun truthy(v: String): Boolean = when (v.lowercase(Locale.US)) {
            "1", "true", "on", "yes", "enabled", "enable", "active" -> true
            "0", "false", "off", "no", "disabled", "disable", "inactive" -> false
            else -> v.toFloatOrNull()?.let { it != 0f } ?: false
        }

        private fun num(v: String): Float? =
            v.removeSuffix("%").replace(',', '.').toFloatOrNull()

        /** Parses -1..1 or 0..100 style values; [fallback] when not numeric. */
        private fun ratio(v: String, fallback: Float): Float {
            val x = num(v) ?: return fallback
            return if (abs(x) > 1.001f) (x / 100f).coerceIn(-1f, 1f) else x.coerceIn(-1f, 1f)
        }

        /** Parses 0..1 or 0..100 style values (never negative). */
        private fun ratio0(v: String): Float? {
            val x = num(v) ?: return null
            return if (x > 1.001f) (x / 100f).coerceIn(0f, 1f) else x.coerceIn(0f, 1f)
        }

        private fun ratioAbs(v: String, fallback: Float): Float =
            (ratio0(v) ?: fallback).coerceIn(0f, 1f)

        private fun flickerHz(v: String): Int = when {
            v.contains("50") -> 50
            v.contains("60") -> 60
            else -> 0
        }
    }
}
