package net.sourceforge.opencamera.gcam

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PROJECT_CAMERA Phase 4a: applies the GCam profile color/tone transforms
 * (referencing the LMC 8.4 community looks) to a bitmap.
 *
 * Chain per pixel: look desaturation (Leica) -> JAWB / Auto-CT white
 * balance bias -> vibrance (saturation weighted toward low-saturation
 * pixels) -> smoothstep contrast -> LDR highlight compression -> golden
 * tint -> vignette (radial) -> light 3x3 unsharp. Everything is plain
 * float math on the pixel array; no framework filters are involved.
 */
object GcamColorPipeline {

    /** Max pixels the unsharp pass will run on (guards huge inputs). */
    private const val UNSHARP_MAX_PIXELS = 4_000_000

    /** Returns a processed copy of [bitmap] shaped by [profile]. */
    fun apply(bitmap: Bitmap, profile: GcamProfile, strength: Float = 1f): Bitmap {
        val s = strength.coerceIn(0f, 1f)
        val out = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val w = out.width
        val h = out.height

        // Effective parameters: the configured values plus the look preset
        // on top (Phase 4a fix: the preset boosts are explicit assignments
        // now - the PRO boost used to be a discarded expression).
        var vib = (profile.vibrance * s).coerceIn(-1f, 1f)
        var con = (profile.contrast * s).coerceIn(-1f, 1f)
        var vig = (profile.vignette * s).coerceIn(0f, 1f)
        var gold = (profile.goldenTint * s).coerceIn(0f, 1f)
        var desat = 0f
        var hlCompress = 0f
        when (profile.colorLook) {
            ColorLook.PRO -> vib = (vib + 0.45f * s).coerceAtMost(1f)
            ColorLook.LEICA -> {
                con = (con + 0.18f * s).coerceAtMost(1f)
                desat = 0.12f * s
                if (vig <= 0f) vig = 0.38f * s
            }
            ColorLook.LDR -> hlCompress = 0.35f * s
            ColorLook.GOLDEN -> gold = (gold + 0.4f * s).coerceAtMost(1f)
            ColorLook.NEUTRAL -> Unit
        }
        val wb = (profile.autoWbBias * s).coerceIn(-1f, 1f)

        if (desat == 0f && wb == 0f && vib == 0f && con == 0f &&
            hlCompress == 0f && gold == 0f && vig == 0f
        ) {
            // Nothing configured: only the optional unsharp can still apply.
            if (profile.sharpness * s > 0f) unsharp(out, profile.sharpness * s)
            return out
        }

        val px = IntArray(w * h)
        out.getPixels(px, 0, w, 0, 0, w, h)
        val wbR = 1f + 0.18f * wb
        val wbB = 1f - 0.18f * wb
        val hlFactor = 1f - 0.55f * hlCompress
        val goldR = 1f + 0.10f * gold
        val goldG = 1f + 0.03f * gold
        val goldB = 1f - 0.12f * gold
        val halfW = (w - 1) / 2f
        val halfH = (h - 1) / 2f
        for (y in 0 until h) {
            val ny = (y - halfH) / halfH.coerceAtLeast(1f)
            for (x in 0 until w) {
                val nx = (x - halfW) / halfW.coerceAtLeast(1f)
                val i = y * w + x
                val p = px[i]
                var r = ((p ushr 16) and 0xFF) / 255f
                var g = ((p ushr 8) and 0xFF) / 255f
                var b = (p and 0xFF) / 255f
                if (desat > 0f) {
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    r += (l - r) * desat
                    g += (l - g) * desat
                    b += (l - b) * desat
                }
                if (wb != 0f) {
                    r *= wbR
                    b *= wbB
                }
                if (vib != 0f) {
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    val mx = max(r, max(g, b))
                    val sat = if (mx > 0.001f) (mx - min(r, min(g, b))) / mx else 0f
                    val boost = 1f + vib * (1f - sat)
                    r = l + (r - l) * boost
                    g = l + (g - l) * boost
                    b = l + (b - l) * boost
                }
                if (con != 0f) {
                    r += con * (smoothstep(r) - r)
                    g += con * (smoothstep(g) - g)
                    b += con * (smoothstep(b) - b)
                }
                if (hlCompress > 0f) {
                    r = highlightCompress(r, hlFactor)
                    g = highlightCompress(g, hlFactor)
                    b = highlightCompress(b, hlFactor)
                }
                if (gold > 0f) {
                    r *= goldR
                    g *= goldG
                    b *= goldB
                }
                if (vig > 0f) {
                    // Normalized squared distance from center: 1 at corners.
                    val d2 = (nx * nx + ny * ny) * 0.5f
                    val falloff = 1f - vig * smoothstep((d2 - 0.25f).coerceIn(0f, 1f))
                    r *= falloff
                    g *= falloff
                    b *= falloff
                }
                px[i] = (p and 0xFF000000.toInt()) or
                    (channel(r) shl 16) or
                    (channel(g) shl 8) or
                    channel(b)
            }
        }
        out.setPixels(px, 0, w, 0, 0, w, h)
        if (profile.sharpness * s > 0f && w * h <= UNSHARP_MAX_PIXELS) {
            unsharp(out, profile.sharpness * s)
        }
        return out
    }

    private fun smoothstep(v: Float): Float {
        val t = v.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun highlightCompress(v: Float, factor: Float): Float =
        if (v > 0.5f) 0.5f + (v - 0.5f) * factor else v

    private fun channel(v: Float): Int = (v.coerceIn(0f, 1f) * 255f).roundToInt()

    /** Light 3x3 unsharp on luma; `amount` in 0..1. */
    private fun unsharp(bitmap: Bitmap, amount: Float) {
        val w = bitmap.width
        val h = bitmap.height
        val src = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        val dst = src.copyOf()
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val p = src[i]
                val v = luma(p)
                var blur = 0f
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        blur += luma(src[i + dy * w + dx])
                    }
                }
                blur /= 9f
                val delta = (v - blur) * amount
                if (delta != 0f) {
                    val r = ((p ushr 16) and 0xFF) / 255f + delta
                    val g = ((p ushr 8) and 0xFF) / 255f + delta
                    val b = (p and 0xFF) / 255f + delta
                    dst[i] = (p and 0xFF000000.toInt()) or
                        (channel(r) shl 16) or
                        (channel(g) shl 8) or
                        channel(b)
                }
            }
        }
        bitmap.setPixels(dst, 0, w, 0, 0, w, h)
    }

    private fun luma(p: Int): Float {
        val r = ((p ushr 16) and 0xFF) / 255f
        val g = ((p ushr 8) and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
