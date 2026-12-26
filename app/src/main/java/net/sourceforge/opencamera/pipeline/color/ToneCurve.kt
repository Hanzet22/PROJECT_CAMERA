package net.sourceforge.opencamera.pipeline.color

import kotlin.math.sqrt

/**
 * Phase 6 (roadmap Tahap 3): monotone tone curve from control points,
 * evaluated with a Fritsch-Carlson monotone cubic Hermite spline so the
 * curve never overshoots between control points - no negative lobes, no
 * ringing - which is what makes per-channel grading safe.
 *
 * The curve anchors at x = 0 and x = 1 and both axes live in 0..1; inputs
 * are clamped. This is the LMC-style tone-curve control from the roadmap
 * (§25.5, §32) implemented independently, without any mod code.
 *
 * Pure JVM (no Android types); covered by ToneCurveTest.
 */
class ToneCurve(points: List<ControlPoint>) {

    data class ControlPoint(val x: Float, val y: Float)

    private val xs: FloatArray
    private val ys: FloatArray
    private val tangents: FloatArray

    init {
        // Sort by x and keep the last point for duplicate x values.
        val sorted = points.sortedBy { it.x }
            .fold(mutableListOf<ControlPoint>()) { acc, p ->
                if (acc.isNotEmpty() && acc.last().x == p.x) acc[acc.lastIndex] = p else acc += p
                acc
            }
        require(sorted.size >= 2) { "a tone curve needs at least 2 distinct control points" }
        require(sorted.size <= MAX_POINTS) { "a tone curve supports at most $MAX_POINTS points" }
        require(sorted.first().x == 0f) { "the first control point must sit at x = 0" }
        require(sorted.last().x == 1f) { "the last control point must sit at x = 1" }
        sorted.forEachIndexed { index, p ->
            require(p.x in 0f..1f && p.y in 0f..1f) { "control point #$index must live in 0..1" }
        }
        xs = FloatArray(sorted.size) { sorted[it].x }
        ys = FloatArray(sorted.size) { sorted[it].y }
        tangents = monotoneTangents(xs, ys)
    }

    /** Evaluates the curve; input and output live in 0..1 (clamped). */
    fun evaluate(x: Float): Float {
        val cx = x.coerceIn(0f, 1f)
        var lo = 0
        var hi = xs.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (xs[mid] <= cx) lo = mid else hi = mid
        }
        val width = xs[hi] - xs[lo]
        val t = if (width <= 0f) 0f else (cx - xs[lo]) / width
        // The tangents are stored as dy/dx, but the unit-width Hermite basis
        // below expects dy/dt - both endpoint tangents must be scaled by the
        // segment width. Missing this factor amplified the tangent terms on
        // narrow segments and made the curve dip hard inside them (caught by
        // the Phase 6e monotonicity sweep: the punch S-curve sagged from
        // y=0.081 back down to y=0.034 inside its first quarter).
        return hermite(t, ys[lo], ys[hi], tangents[lo] * width, tangents[hi] * width).coerceIn(0f, 1f)
    }

    /** Builds a lookup table for fast per-pixel application. */
    fun buildLut(size: Int = LUT_SIZE): FloatArray {
        require(size >= 2) { "LUT size must be >= 2" }
        return FloatArray(size) { evaluate(it.toFloat() / (size - 1)) }
    }

    companion object {
        const val MAX_POINTS = 16
        const val LUT_SIZE = 256

        val IDENTITY = ToneCurve(listOf(ControlPoint(0f, 0f), ControlPoint(1f, 1f)))

        /** Cubic Hermite basis on the normalized segment t in 0..1. */
        internal fun hermite(t: Float, y0: Float, y1: Float, m0: Float, m1: Float): Float {
            val t2 = t * t
            val t3 = t2 * t
            return (2f * t3 - 3f * t2 + 1f) * y0 +
                (t3 - 2f * t2 + t) * m0 +
                (-2f * t3 + 3f * t2) * y1 +
                (t3 - t2) * m1
        }

        /**
         * Fritsch-Carlson tangents: averaged slopes where the data is
         * monotone through the joint, zero where it is not, then the
         * three-point limiter keeps every segment free of overshoot.
         */
        internal fun monotoneTangents(xs: FloatArray, ys: FloatArray): FloatArray {
            val n = xs.size
            val delta = FloatArray(n - 1)
            for (i in 0 until n - 1) {
                delta[i] = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i])
            }
            val m = FloatArray(n)
            if (n == 2) {
                m[0] = delta[0]
                m[1] = delta[0]
                return m
            }
            m[0] = delta[0]
            m[n - 1] = delta[n - 2]
            for (i in 1 until n - 1) {
                m[i] = if (delta[i - 1] * delta[i] <= 0f) 0f else (delta[i - 1] + delta[i]) / 2f
            }
            for (i in 0 until n - 1) {
                if (delta[i] == 0f) {
                    m[i] = 0f
                    m[i + 1] = 0f
                    continue
                }
                val a = m[i] / delta[i]
                val b = m[i + 1] / delta[i]
                val s = a * a + b * b
                if (s > 9f) {
                    val tau = 3f / sqrt(s)
                    m[i] = tau * a * delta[i]
                    m[i + 1] = tau * b * delta[i]
                }
            }
            return m
        }
    }
}
