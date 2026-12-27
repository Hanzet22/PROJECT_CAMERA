package net.sourceforge.opencamera.pipeline.profile

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Phase 6 (roadmap `_docs/ROADMAP_AGC_LMC.md` §35-§36): versioned processing
 * profile for the post-capture pipeline studio.
 *
 * Every profile persists as one JSON document (a `.pcprofile` file) that
 * carries a `schema_version`. [ProfileStore] migrates older documents on
 * load and refuses documents from a future schema instead of silently
 * misreading them. All new fields must ship with a default value so older
 * documents keep decoding.
 *
 * The model mirrors the global/per-lens/per-profile configuration style the
 * AGC and LMC mods popularized (roadmap §31-§32) without embedding any mod
 * code: a profile is global by default and [perLens] overrides individual
 * stages for one Camera2 logical lens id (e.g. "0"/"1"/"2").
 *
 * Pure data + pure validation: no Android types, so this file is
 * unit-testable on the JVM.
 */
@Serializable
data class ProcessingProfile(
    /** Bump on incompatible shape changes; older versions migrate on load. */
    @SerialName("schema_version") val schemaVersion: Int = SCHEMA_VERSION,
    /** Stable, filename-safe identifier (regex [ID_REGEX]). */
    val id: String,
    /** Human readable name shown in the studio UI. */
    val name: String,
    /** Optional free-form description (v2). */
    val description: String = "",
    /** Creation timestamp in epoch ms (v2; 0 = unknown/legacy document). */
    @SerialName("created_at_ms") val createdAtMs: Long = 0L,
    /** Last-edit timestamp in epoch ms (v2). */
    @SerialName("updated_at_ms") val updatedAtMs: Long = 0L,
    /** Color rendering stage: tone curve, gamma, LUT and saturation. */
    val color: ColorStage = ColorStage(),
    /** Noise stage wiring the profile to the AGC-style engines. */
    val noise: NoiseStage = NoiseStage(),
    /** Per-lens overrides keyed by lens id; every field is optional. */
    @SerialName("per_lens") val perLens: Map<String, LensOverride> = emptyMap(),
) {
    /**
     * Merges this profile with the override for [lensId]; a null override
     * field inherits the global stage (config inheritance, roadmap §31).
     */
    fun resolveForLens(lensId: String): ResolvedProfile {
        val override = perLens[lensId]
        return ResolvedProfile(
            profileId = id,
            lensId = lensId,
            color = override?.color ?: color,
            noise = override?.noise ?: noise,
        )
    }

    companion object {
        /** Current schema version; see ProfileStore.migrate. */
        const val SCHEMA_VERSION = 2

        /** Profile ids must be filename-safe and lower case. */
        const val ID_REGEX = "^[a-z0-9][a-z0-9._-]{0,63}$"

        /** Tone curve point budget (keeps profiles hand-editable). */
        const val MAX_CURVE_POINTS = 16
    }
}

/** Color rendering stage (roadmap Tahap 3). */
@Serializable
data class ColorStage(
    /**
     * Monotone tone curve control points in 0..1; empty = identity. Applied
     * first, in the display-encoded domain (see ColorGradeRenderer).
     */
    @SerialName("tone_curve") val toneCurve: List<CurvePoint> = emptyList(),
    /** Target transfer function of the graded output. */
    @SerialName("gamma_mode") val gammaMode: GammaMode = GammaMode.SRGB,
    /** Exponent for [GammaMode.PURE]; ignored by the other modes. */
    @SerialName("gamma_exponent") val gammaExponent: Float = 2.2f,
    /** Optional .cube LUT applied after tone curve and saturation. */
    val lut: LutReference? = null,
    /** Saturation multiplier around Rec. 601 luma; 1 = neutral. */
    val saturation: Float = 1.0f,
)

/** One tone curve control point; both axes live in 0..1. */
@Serializable
data class CurvePoint(
    val x: Float,
    val y: Float,
)

/**
 * Target transfer function of the graded output. Input pixels are assumed
 * sRGB-encoded (JPEG/HEIF display domain); the renderer converts
 * sRGB -> linear light -> target encoding.
 */
@Serializable
enum class GammaMode {
    /** No transfer change (sRGB stays sRGB). */
    SRGB,
    /** Linear light output (sRGB decode only). */
    LINEAR,
    /** Pure power law: out = linear^(1/exponent). */
    PURE,
    /** ITU-R BT.709 transfer function. */
    REC709,
}

/** Reference to a .cube LUT stored in the pipeline LUT folder. */
@Serializable
data class LutReference(
    /** File name inside filesDir/pipeline/luts (never a full path). */
    @SerialName("file_name") val fileName: String,
    /** LUT_3D_SIZE for 3D tables; null for 1D tables. */
    @SerialName("size_3d") val size3d: Int? = null,
    /** LUT_1D_SIZE for 1D tables; null for 3D tables. */
    @SerialName("size_1d") val size1d: Int? = null,
    /** TITLE line from the .cube header, when present. */
    val title: String? = null,
)

/** Noise stage; the engine wires these knobs onto the AGC-style engines. */
@Serializable
data class NoiseStage(
    /** Noise model/preset id; empty = none. */
    @SerialName("model") val model: String = "",
    /** Application mode: "auto", "luma", "chroma" or "off". */
    val mode: String = "auto",
    /** Strength multiplier in 0..2; 1 = neutral. */
    val strength: Float = 1.0f,
)

/** Per-lens override; null fields inherit the global stage. */
@Serializable
data class LensOverride(
    val color: ColorStage? = null,
    val noise: NoiseStage? = null,
)

/** Immutable merge result of [ProcessingProfile.resolveForLens]. */
data class ResolvedProfile(
    val profileId: String,
    val lensId: String,
    val color: ColorStage,
    val noise: NoiseStage,
)

private val NOISE_MODES = setOf("auto", "luma", "chroma", "off")

/**
 * Structural validation; returns human-readable issues (empty = valid).
 * Kept self-contained (no color-package types) so the profile stage can
 * ship and compile before the color stage lands.
 */
fun ProcessingProfile.validate(): List<String> {
    val issues = mutableListOf<String>()
    if (!Regex(ProcessingProfile.ID_REGEX).matches(id)) {
        issues += "id '$id' must match ${ProcessingProfile.ID_REGEX}"
    }
    if (name.isBlank()) issues += "name must not be blank"
    validateStage("color", color, issues)
    if (noise.strength !in 0f..2f) issues += "noise.strength must be within 0..2"
    if (noise.mode !in NOISE_MODES) issues += "noise.mode must be one of $NOISE_MODES"
    perLens.forEach { (lensId, override) ->
        override.color?.let { validateStage("per_lens[$lensId].color", it, issues) }
        override.noise?.let {
            if (it.strength !in 0f..2f) issues += "per_lens[$lensId].noise.strength must be within 0..2"
            if (it.mode !in NOISE_MODES) issues += "per_lens[$lensId].noise.mode must be one of $NOISE_MODES"
        }
    }
    return issues
}

private fun validateStage(prefix: String, stage: ColorStage, issues: MutableList<String>) {
    if (stage.toneCurve.size > ProcessingProfile.MAX_CURVE_POINTS) {
        issues += "$prefix.tone_curve supports at most ${ProcessingProfile.MAX_CURVE_POINTS} points"
    }
    val xs = stage.toneCurve.mapIndexed { index, point ->
        if (point.x !in 0f..1f || point.y !in 0f..1f) {
            issues += "$prefix.tone_curve point #$index must live in 0..1"
        }
        point.x
    }
    xs.zipWithNext().forEach { (a, b) ->
        if (b <= a) issues += "$prefix.tone_curve x values must strictly increase"
    }
    if (stage.gammaExponent <= 0f) issues += "$prefix.gamma_exponent must be > 0"
    if (stage.saturation !in 0f..2f) issues += "$prefix.saturation must be within 0..2"
    stage.lut?.let {
        val plainName = it.fileName.isNotBlank() &&
            !it.fileName.contains('/') &&
            !it.fileName.contains('\\') &&
            !it.fileName.contains("..")
        if (!plainName) {
            issues += "$prefix.lut.file_name must be a plain file name inside the LUT folder"
        }
        if (it.size3d == null && it.size1d == null) {
            issues += "$prefix.lut needs size_3d or size_1d"
        }
    }
}

/** Built-in profiles seeded into an empty store by [ProfileStore.seedDefaults]. */
object DefaultProfiles {

    /** Identity grade - the safe starting point. */
    fun neutral(nowMs: Long = 0L) = ProcessingProfile(
        id = "default-neutral",
        name = "Default neutral",
        description = "Identity color grade; the safe baseline profile.",
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
    )

    /** Gentle monotone S-curve with a touch of saturation. */
    fun punch(nowMs: Long = 0L) = ProcessingProfile(
        id = "punch-contrast",
        name = "Punch contrast",
        description = "Monotone S-curve, slightly lifted saturation.",
        createdAtMs = nowMs,
        updatedAtMs = nowMs,
        color = ColorStage(
            toneCurve = listOf(
                CurvePoint(0.0f, 0.0f),
                CurvePoint(0.25f, 0.18f),
                CurvePoint(0.75f, 0.85f),
                CurvePoint(1.0f, 1.0f),
            ),
            saturation = 1.12f,
        ),
        noise = NoiseStage(mode = "auto", strength = 0.8f),
    )
}
