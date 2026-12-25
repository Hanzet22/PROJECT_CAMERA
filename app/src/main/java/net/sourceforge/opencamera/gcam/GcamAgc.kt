package net.sourceforge.opencamera.gcam

import android.graphics.Bitmap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Scene classification used by the AGC model. */
enum class SceneHint(val displayName: String) {
    NIGHT("Night"),
    LOW_LIGHT("Low light"),
    BACKLIT("Backlit / high contrast"),
    INDOOR("Indoor"),
    OUTDOOR("Outdoor / bright")
}

/** Center-weighted metering statistics of one analyzed frame. */
data class AgcStats(
    val meanLuma: Float,
    val p05: Float,
    val p95: Float,
    val clippedRatio: Float,
    val shadowRatio: Float,
    val contrast: Float,
    val relativeNoise: Float,
    val scene: SceneHint
)

/** AGC recommendation: capture-side gain plus tone-shaping corrections. */
data class AgcRecommendation(
    /** Recommended ISO-equivalent for the capture. */
    val gainIso: Int,
    /** EV bias; negative values protect highlights, positive lift shadows. */
    val evBias: Float,
    val nightMode: Boolean,
    /** 0..1 shadow lift strength (rendered by [GcamAgc.apply]). */
    val shadowLift: Float,
    /** 0..1 highlight shoulder rolloff strength. */
    val highlightRolloff: Float,
    /** Anti-flicker mains frequency (0 = off). */
    val antiFlickerHz: Int,
    /** Exposure multiple hint in ms (0 when anti-flicker is off). */
    val exposureMultipleMs: Float,
    /** Human-readable explanation lines for the studio readout. */
    val explanation: List<String>
)

/**
 * PROJECT_CAMERA Phase 4a: AGC (Automatic Gain Control) engine, referenced
 * from Google Camera's HDR+ gain model.
 *
 * The GCam approach this mirrors:
 * - center-weighted luminance metering of the scene;
 * - gain aimed at a fixed target luma (slightly below mid-gray);
 * - highlights are protected (EV pulled down / shoulder rolloff) while
 *   shadows are lifted afterwards, instead of clipping;
 * - night scenes raise the gain cap and lean on shadow lift;
 * - mains flicker is countered by exposure-time multiples (50/60 Hz).
 *
 * [analyze] followed by [recommend] gives the capture-side
 * recommendation; [apply] renders it onto a bitmap (per-channel gain in
 * approximate linear light + shadow lift + highlight shoulder) so the
 * studio can demonstrate the correction without touching the camera
 * capture path.
 */
object GcamAgc {

    /** GCam-style metering target (slightly below mid-gray). */
    const val TARGET_LUMA = 0.42f

    private const val ANALYSIS_DIM = 192

    /** Computes center-weighted metering statistics for [bitmap]. */
    fun analyze(bitmap: Bitmap): AgcStats {
        val src = if (max(bitmap.width, bitmap.height) > ANALYSIS_DIM) {
            val scale = ANALYSIS_DIM.toFloat() / max(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)

        val hist = FloatArray(256)
        val cx = (w - 1) / 2f
        val cy = (h - 1) / 2f
        val norm = hypot(cx, cy).coerceAtLeast(1f)
        var weightSum = 0f
        var lumaSum = 0f
        var noiseSum = 0f
        var noiseCount = 0
        for (y in 0 until h) {
            val dy = (y - cy) / norm
            for (x in 0 until w) {
                val dx = (x - cx) / norm
                val weight = 1f + 3f * exp(-(dx * dx + dy * dy) * 3f)
                val p = px[y * w + x]
                val l = luma(p)
                hist[(l * 255f).roundToInt().coerceIn(0, 255)] += weight
                weightSum += weight
                lumaSum += l * weight
                if (x > 0) {
                    noiseSum += abs(l - luma(px[y * w + x - 1]))
                    noiseCount++
                }
            }
        }
        val safeWeight = weightSum.coerceAtLeast(1e-6f)
        val mean = (lumaSum / safeWeight).coerceIn(0f, 1f)

        var p05 = 0f
        var p95 = 1f
        var cumulative = 0f
        var got05 = false
        var got95 = false
        for (b in 0..255) {
            cumulative += hist[b]
            val fraction = cumulative / safeWeight
            if (!got05 && fraction >= 0.05f) {
                p05 = b / 255f
                got05 = true
            }
            if (!got95 && fraction >= 0.95f) {
                p95 = b / 255f
                got95 = true
            }
        }
        var clipped = 0f
        for (b in 245..255) clipped += hist[b]
        var shadows = 0f
        for (b in 0..10) shadows += hist[b]

        val relativeNoise = (noiseSum / noiseCount.coerceAtLeast(1)) / mean.coerceAtLeast(0.05f)
        val contrast = (p95 - p05).coerceAtLeast(0f)
        val scene = when {
            mean < 0.15f && contrast < 0.4f -> SceneHint.NIGHT
            mean < 0.30f -> SceneHint.LOW_LIGHT
            p95 > 0.92f && p05 < 0.20f -> SceneHint.BACKLIT
            mean > 0.55f -> SceneHint.OUTDOOR
            else -> SceneHint.INDOOR
        }
        return AgcStats(
            meanLuma = mean,
            p05 = p05,
            p95 = p95,
            clippedRatio = clipped / safeWeight,
            shadowRatio = shadows / safeWeight,
            contrast = contrast,
            relativeNoise = relativeNoise,
            scene = scene
        )
    }

    /** Turns metering statistics into a capture-side AGC recommendation. */
    fun recommend(stats: AgcStats, agc: AgcProfile = AgcProfile()): AgcRecommendation {
        val night = agc.nightMode || stats.scene == SceneHint.NIGHT
        val gain = (agc.targetBrightness / stats.meanLuma.coerceAtLeast(0.01f)).coerceIn(1f / 8f, 8f)
        var ev = log2(gain) + agc.evBias

        var rolloff = 0f
        val highlightSeverity = max(
            (stats.p95 - 0.92f) / 0.08f,
            stats.clippedRatio / 0.05f
        ).coerceIn(0f, 1f)
        if (highlightSeverity > 0f) {
            // GCam principle: protect highlights, recover shadows later.
            ev -= 0.8f * highlightSeverity
            rolloff = 0.4f + 0.5f * highlightSeverity
        }

        val isoCap = if (night) max(agc.maxIso, 6400) else agc.maxIso
        val iso = (100f * 2f.pow(ev)).roundToInt().coerceIn(agc.minIso, isoCap)
        var shadowLift = ((0.45f - stats.p05) / 0.45f).coerceIn(0f, 1f) *
            (if (night) 0.85f else 0.55f)
        shadowLift = max(shadowLift, agc.shadowLift).coerceIn(0f, 1f)

        val multiple = exposureMultiple(agc.antiFlickerHz)
        val explanation = buildString {
            append(
                String.format(
                    Locale.US,
                    "metering: mean %.2f · P05 %.2f · P95 %.2f · contrast %.2f · rel. noise %.2f",
                    stats.meanLuma, stats.p05, stats.p95, stats.contrast, stats.relativeNoise
                )
            )
            append('\n')
            append(
                String.format(
                    Locale.US,
                    "gain: target %.2f / mean -> %.2fx linear -> EV %+.2f -> ISO %d",
                    agc.targetBrightness, gain, ev, iso
                )
            )
            if (highlightSeverity > 0f) {
                append('\n')
                append(
                    String.format(
                        Locale.US,
                        "highlights near clipping - EV pulled down %.2f, shoulder rolloff %.2f",
                        0.8f * highlightSeverity, rolloff
                    )
                )
            }
            if (night) {
                append('\n')
                append(
                    String.format(
                        Locale.US,
                        "night scene - shadow lift %.2f, ISO cap raised to %d",
                        shadowLift, isoCap
                    )
                )
            }
            if (agc.antiFlickerHz > 0) {
                append('\n')
                append(
                    String.format(
                        Locale.US,
                        "anti-flicker: exposure multiples of %.1f ms (%d Hz)",
                        multiple, agc.antiFlickerHz
                    )
                )
            }
        }.split('\n')

        return AgcRecommendation(
            gainIso = iso,
            evBias = ev,
            nightMode = night,
            shadowLift = shadowLift,
            highlightRolloff = rolloff,
            antiFlickerHz = agc.antiFlickerHz,
            exposureMultipleMs = multiple,
            explanation = explanation
        )
    }

    /**
     * Renders the recommendation onto a copy of [bitmap] and returns it.
     * [strength] scales the whole correction (0 keeps the original).
     */
    fun apply(bitmap: Bitmap, rec: AgcRecommendation, strength: Float = 1f): Bitmap {
        val out = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        if (strength <= 0.001f) return out
        val w = out.width
        val h = out.height
        val px = IntArray(w * h)
        out.getPixels(px, 0, w, 0, 0, w, h)
        val gain = 2f.pow(rec.evBias.coerceIn(-4f, 4f) * strength)
        val lift = rec.shadowLift * strength
        val roll = rec.highlightRolloff * strength
        for (i in px.indices) {
            val p = px[i]
            var r = ((p ushr 16) and 0xFF) / 255f
            var g = ((p ushr 8) and 0xFF) / 255f
            var b = (p and 0xFF) / 255f
            // Capture gain in approximate linear light.
            r = (r.pow(2.2f) * gain).pow(1f / 2.2f)
            g = (g.pow(2.2f) * gain).pow(1f / 2.2f)
            b = (b.pow(2.2f) * gain).pow(1f / 2.2f)
            // Shadow lift (strongest where the signal is small) and
            // highlight shoulder (strongest near white).
            r = r + lift * (1f - r) * (1f - r) - roll * r * r
            g = g + lift * (1f - g) * (1f - g) - roll * g * g
            b = b + lift * (1f - b) * (1f - b) - roll * b * b
            px[i] = (p and 0xFF000000.toInt()) or
                (channel(r) shl 16) or
                (channel(g) shl 8) or
                channel(b)
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /** 10 ms multiples for 50 Hz mains, 8.33 ms for 60 Hz. */
    private fun exposureMultiple(hz: Int): Float = when (hz) {
        50 -> 10f
        60 -> 100f / 12f
        else -> 0f
    }

    private fun channel(v: Float): Int = (v.coerceIn(0f, 1f) * 255f).roundToInt()

    private fun luma(p: Int): Float {
        val r = ((p ushr 16) and 0xFF) / 255f
        val g = ((p ushr 8) and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
