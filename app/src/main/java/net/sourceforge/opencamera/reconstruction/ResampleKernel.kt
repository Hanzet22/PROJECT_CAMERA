package net.sourceforge.opencamera.reconstruction

import kotlin.math.abs
import kotlin.math.sin

/**
 * PROJECT_CAMERA Phase 3a: classical resampling kernels for the
 * reconstruction pipeline ("Lanczos dan kawan-kawanya").
 *
 * Every kernel is separable and evaluated from one of two canonical
 * formulations:
 *
 * - **Windowed sinc** - [LANCZOS3] / [LANCZOS2] are `sinc(x) * sinc(x / N)`;
 *   the reference high-quality resampling filters (sharp, minimal ringing
 *   with 3 lobes, slightly softer with 2 lobes).
 * - **Mitchell-Netravali BC-spline** - a two-parameter family of cubics:
 *   [MITCHELL] is the B=C=1/3 compromise filter, [CATMULL_ROM] (B=0, C=1/2)
 *   is the sharpening cubic, [BSPLINE] (B=1, C=0) is the smoothest cubic
 *   with zero overshoot, and [HERMITE] (B=C=0) is a mild-sharpening
 *   piecewise cubic with support 1.
 * - [BILINEAR] / [BOX] are the fast fallbacks; box doubles as the
 *   area-average filter for large downscales.
 *
 * Anti-aliasing on minification is handled by stretching the kernel by the
 * downscale factor (filterScale = src/dst when dst < src) before sampling;
 * see [BitmapResampler] for the weight-table construction. The table
 * construction, premultiplied-alpha pipeline and band processing were
 * validated against a reference implementation (weight normalization,
 * band-vs-full equivalence, solid-image and gradient invariants).
 */
enum class ResampleKernel(val displayName: String, val support: Float) {
    BOX("Box (area average)", 0.5f),
    BILINEAR("Bilinear", 1.0f),
    HERMITE("Hermite cubic", 1.0f),
    BSPLINE("Cubic B-spline", 2.0f),
    CATMULL_ROM("Catmull-Rom", 2.0f),
    MITCHELL("Mitchell-Netravali", 2.0f),
    LANCZOS2("Lanczos 2-lobe", 2.0f),
    LANCZOS3("Lanczos 3-lobe", 3.0f);

    /** Kernel evaluation at distance `x` from the sample center. */
    fun weight(x: Float): Float {
        val ax = abs(x)
        return when (this) {
            BOX -> if (ax <= 0.5f) 1f else 0f
            BILINEAR -> if (ax < 1f) 1f - ax else 0f
            HERMITE -> if (ax < 1f) cubic(ax, 0f, 0f) else 0f
            BSPLINE -> cubic(ax, 1f, 0f)
            CATMULL_ROM -> cubic(ax, 0f, 0.5f)
            MITCHELL -> cubic(ax, 1f / 3f, 1f / 3f)
            LANCZOS2 -> if (ax < 2f) sinc(ax) * sinc(ax / 2f) else 0f
            LANCZOS3 -> if (ax < 3f) sinc(ax) * sinc(ax / 3f) else 0f
        }
    }

    /** Mitchell-Netravali two-parameter cubic spline (BC-spline). */
    private fun cubic(x: Float, b: Float, c: Float): Float = when {
        x < 1f -> (12f - 9f * b - 6f * c) * x * x * x +
            (-18f + 12f * b + 6f * c) * x * x +
            (6f - 2f * b)
        x < 2f -> (-6f * b - 6f * c) * x * x * x +
            (30f * b + 30f * c) * x * x +
            (-48f * b - 48f * c) * x +
            (24f * b + 24f * c)
        else -> 0f
    }

    /** Normalized sinc, numerically guarded at the origin. */
    private fun sinc(x: Float): Float {
        if (abs(x) < 1e-6f) return 1f
        val t = Math.PI.toFloat() * x
        return sin(t) / t
    }
}
