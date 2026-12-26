package net.sourceforge.opencamera.live

/**
 * PROJECT_CAMERA Phase 5a: rule-based capture advisor for the live
 * intelligence system.
 *
 * Fuses the deterministic metering statistics from [LiveMeter], the frame
 * motion energy, the rolling flicker-suspicion flag and the optional
 * LiteRT scene classification into a small, ordered list of capture
 * recommendations (GCam-style "what should the camera do next" hints).
 *
 * The advisor is deliberately heuristic and threshold-driven: every rule
 * is documented, deterministic and cheap enough to run on every analyzed
 * frame, and it degrades gracefully to metering-only advice when no scene
 * model is installed (same model-optional pattern as Phase 3/4).
 */
class CaptureAdvisor {

    enum class Kind { NIGHT, HIGH_DYNAMIC_RANGE, HIGHLIGHTS, NOISE, MOTION, FLICKER, SCENE }

    /**
     * A single recommendation. [severity] is 1 (info), 2 (warning) or
     * 3 (critical). [args] carry the measured values so the UI layer can
     * localize without re-parsing engine internals.
     */
    data class Recommendation(val kind: Kind, val severity: Int, val args: List<String>)

    fun advise(
        stats: LiveMeter.Stats,
        motion: Double,
        flickerSuspect: Boolean,
        scene: List<SceneClassifier.TopLabel>?
    ): List<Recommendation> {
        val result = mutableListOf<Recommendation>()

        // Night / low light: median luma is the exposure signal that is
        // robust against a few blown highlights.
        if (stats.p50 < NIGHT_CRITICAL_P50) {
            result.add(Recommendation(Kind.NIGHT, 3, listOf(stats.p50.toString())))
        } else if (stats.mean < NIGHT_WARNING_MEAN) {
            result.add(Recommendation(Kind.NIGHT, 2, listOf(stats.mean.toString())))
        }

        // Highlight protection: > 4% of the frame at >= 250 is visibly blown.
        if (stats.highlightClipRatio > HIGHLIGHT_CLIP_RATIO) {
            result.add(
                Recommendation(
                    Kind.HIGHLIGHTS, 2,
                    listOf(format(stats.highlightClipRatio * 100.0))
                )
            )
        }

        // Wide dynamic range: large spread between the shadows and the
        // bright tail reaching the top of the range.
        if (stats.contrast > HDR_CONTRAST && stats.p95 >= HDR_P95) {
            result.add(
                Recommendation(
                    Kind.HIGH_DYNAMIC_RANGE, 1,
                    listOf(stats.p50.toString(), stats.p95.toString())
                )
            )
        }

        // Noise: Laplacian energy rising while the scene is dark is the
        // classic high-ISO fingerprint.
        if (stats.noise > NOISE_WARNING && stats.mean < NOISE_MEAN_CAP) {
            result.add(Recommendation(Kind.NOISE, 2, listOf(format(stats.noise))))
        }

        // Motion: sustained frame-to-frame change means either the subject
        // or the hands are moving.
        if (motion > MOTION_WARNING) {
            result.add(Recommendation(Kind.MOTION, 2, listOf(format(motion))))
        }

        // Mains flicker suspicion (rolling luma oscillation index).
        if (flickerSuspect) {
            result.add(Recommendation(Kind.FLICKER, 2, emptyList()))
        }

        // Scene insight from the optional LiteRT classifier (top label only).
        scene?.firstOrNull()?.let { top ->
            result.add(
                Recommendation(Kind.SCENE, 1, listOf(top.label, format(top.score * 100.0)))
            )
        }

        return result
    }

    private fun format(value: Double): String =
        String.format(java.util.Locale.US, "%.1f", value)

    companion object {
        const val NIGHT_CRITICAL_P50 = 25
        const val NIGHT_WARNING_MEAN = 60
        const val HIGHLIGHT_CLIP_RATIO = 0.04
        const val HDR_CONTRAST = 55.0
        const val HDR_P95 = 200
        const val NOISE_WARNING = 14.0
        const val NOISE_MEAN_CAP = 70.0
        const val MOTION_WARNING = 6.0
    }
}
