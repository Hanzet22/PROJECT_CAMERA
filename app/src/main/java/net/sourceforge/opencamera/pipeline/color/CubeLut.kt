package net.sourceforge.opencamera.pipeline.color

/**
 * Phase 6 (roadmap §32, Tahap 3): Adobe .cube LUT support - the LUT
 * exchange format the LMC-style workflows use for import/export.
 *
 * Supported header keywords: TITLE, LUT_1D_SIZE, LUT_3D_SIZE,
 * LUT_3D_INPUT_RANGE, DOMAIN_MIN, DOMAIN_MAX. '#' comments and blank lines
 * are skipped. Data rows are RGB float triplets; a trailing alpha column is
 * accepted and ignored. 3D tables are stored red-fastest per the format
 * spec: lattice index = (b * size + g) * size + r.
 *
 * Parsing and sampling are pure JVM (CubeLutParserTest); bitmap application
 * lives in [ColorGradeRenderer].
 */
sealed class CubeLut {

    abstract val title: String?
    abstract val domainMin: Vec3
    abstract val domainMax: Vec3

    /** Minimal float triple; keeps this file free of Android types. */
    data class Vec3(val r: Float, val g: Float, val b: Float)

    /** Samples the LUT; inputs and outputs live in 0..1 (clamped). */
    abstract fun sample(r: Float, g: Float, b: Float): Vec3

    /** Per-channel 1D LUT; [data] holds `size` RGB row triplets. */
    class Lut1d(
        val size: Int,
        val data: FloatArray,
        title: String?,
        min: Vec3,
        max: Vec3,
    ) : CubeLut() {
        override val title: String? = title
        override val domainMin: Vec3 = min
        override val domainMax: Vec3 = max

        override fun sample(r: Float, g: Float, b: Float): Vec3 = Vec3(
            sampleChannel(r, 0),
            sampleChannel(g, 1),
            sampleChannel(b, 2),
        )

        private fun sampleChannel(v: Float, channel: Int): Float {
            val x = domainCoord(v, domainMin, domainMax, channel) * (size - 1)
            val i0 = x.toInt().coerceIn(0, size - 1)
            val i1 = (i0 + 1).coerceIn(0, size - 1)
            val f = x - i0
            val a = data[i0 * 3 + channel]
            val c = data[i1 * 3 + channel]
            return a + (c - a) * f
        }
    }

    /** 3D LUT; [data] holds `size^3` RGB row triplets, red varying fastest. */
    class Lut3d(
        val size: Int,
        val data: FloatArray,
        title: String?,
        min: Vec3,
        max: Vec3,
    ) : CubeLut() {
        override val title: String? = title
        override val domainMin: Vec3 = min
        override val domainMax: Vec3 = max

        override fun sample(r: Float, g: Float, b: Float): Vec3 = trilinear(
            domainCoord(r, domainMin, domainMax, 0),
            domainCoord(g, domainMin, domainMax, 1),
            domainCoord(b, domainMin, domainMax, 2),
        )

        /** Lattice index; the .cube spec stores red fastest. */
        private fun index(r: Int, g: Int, b: Int): Int = (b * size + g) * size + r

        private fun trilinear(fr: Float, fg: Float, fb: Float): Vec3 {
            val n = size
            val x = fr * (n - 1)
            val y = fg * (n - 1)
            val z = fb * (n - 1)
            val x0 = x.toInt().coerceIn(0, n - 1)
            val y0 = y.toInt().coerceIn(0, n - 1)
            val z0 = z.toInt().coerceIn(0, n - 1)
            val x1 = (x0 + 1).coerceIn(0, n - 1)
            val y1 = (y0 + 1).coerceIn(0, n - 1)
            val z1 = (z0 + 1).coerceIn(0, n - 1)
            val dx = x - x0
            val dy = y - y0
            val dz = z - z0
            var outR = 0f
            var outG = 0f
            var outB = 0f
            for (bz in 0..1) {
                val wz = if (bz == 0) 1f - dz else dz
                for (by in 0..1) {
                    val wy = if (by == 0) 1f - dy else dy
                    for (bx in 0..1) {
                        val wx = if (bx == 0) 1f - dx else dx
                        val i = index(
                            if (bx == 0) x0 else x1,
                            if (by == 0) y0 else y1,
                            if (bz == 0) z0 else z1,
                        )
                        val w = wx * wy * wz
                        outR += data[i * 3] * w
                        outG += data[i * 3 + 1] * w
                        outB += data[i * 3 + 2] * w
                    }
                }
            }
            return Vec3(outR, outG, outB)
        }
    }
}

/** Thrown on malformed .cube input; the message carries the offending line. */
class CubeLutParseException(message: String) : IllegalArgumentException(message)

private val WHITESPACE = Regex("\\s+")

private fun channelValue(v: CubeLut.Vec3, channel: Int): Float = when (channel) {
    0 -> v.r
    1 -> v.g
    else -> v.b
}

private fun domainCoord(v: Float, min: CubeLut.Vec3, max: CubeLut.Vec3, channel: Int): Float {
    val lo = channelValue(min, channel)
    val hi = channelValue(max, channel)
    val span = hi - lo
    return if (span <= 0f) 0f else ((v.coerceIn(0f, 1f) - lo) / span).coerceIn(0f, 1f)
}

private fun parseIntToken(token: String?, keyword: String, line: Int): Int {
    return token?.toIntOrNull()
        ?: throw CubeLutParseException("line $line: $keyword needs an integer, got '$token'")
}

private fun parseFloatToken(token: String?, what: String, line: Int): Float {
    return token?.toFloatOrNull()
        ?: throw CubeLutParseException("line $line: $what needs a float, got '$token'")
}

private fun parseVec3(tokens: List<String>, keyword: String, line: Int): CubeLut.Vec3 {
    if (tokens.size < 4) {
        throw CubeLutParseException(
            "line $line: $keyword needs 3 floats, got '${tokens.drop(1).joinToString(" ")}'"
        )
    }
    return CubeLut.Vec3(
        parseFloatToken(tokens[1], keyword, line),
        parseFloatToken(tokens[2], keyword, line),
        parseFloatToken(tokens[3], keyword, line),
    )
}

/**
 * Parses a .cube document. Exactly one of LUT_1D_SIZE / LUT_3D_SIZE must be
 * declared and the data row count must match the declared size (size^3 for
 * 3D, size for 1D).
 */
fun parseCubeLut(text: String): CubeLut {
    var title: String? = null
    var size1d = 0
    var size3d = 0
    var min = CubeLut.Vec3(0f, 0f, 0f)
    var max = CubeLut.Vec3(1f, 1f, 1f)
    val rows = ArrayList<FloatArray>()

    text.lineSequence().forEachIndexed { lineIdx, raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
        val tokens = line.split(WHITESPACE)
        val lineNumber = lineIdx + 1
        when (tokens[0].uppercase()) {
            "TITLE" -> title = tokens.drop(1).joinToString(" ").trim().ifEmpty { null }
            "LUT_1D_SIZE" -> size1d = parseIntToken(tokens.getOrNull(1), "LUT_1D_SIZE", lineNumber)
            "LUT_3D_SIZE" -> size3d = parseIntToken(tokens.getOrNull(1), "LUT_3D_SIZE", lineNumber)
            "DOMAIN_MIN" -> min = parseVec3(tokens, "DOMAIN_MIN", lineNumber)
            "DOMAIN_MAX" -> max = parseVec3(tokens, "DOMAIN_MAX", lineNumber)
            "LUT_3D_INPUT_RANGE" -> {
                // Two scalars "<min> <max>" applied to every channel.
                val lo = parseFloatToken(tokens.getOrNull(1), "LUT_3D_INPUT_RANGE", lineNumber)
                val hi = parseFloatToken(tokens.getOrNull(2), "LUT_3D_INPUT_RANGE", lineNumber)
                min = CubeLut.Vec3(lo, lo, lo)
                max = CubeLut.Vec3(hi, hi, hi)
            }
            else -> {
                if (tokens.size < 3) {
                    throw CubeLutParseException("line $lineNumber: expected 3 floats, got '$line'")
                }
                rows += floatArrayOf(
                    parseFloatToken(tokens[0], "data row", lineNumber),
                    parseFloatToken(tokens[1], "data row", lineNumber),
                    parseFloatToken(tokens[2], "data row", lineNumber),
                )
            }
        }
    }

    if ((size3d > 0) == (size1d > 0)) {
        throw CubeLutParseException("exactly one of LUT_1D_SIZE / LUT_3D_SIZE must be declared")
    }
    val size = if (size3d > 0) size3d else size1d
    if (size < 2 || size > 256) {
        throw CubeLutParseException("LUT size $size is out of the supported 2..256 range")
    }
    val expected = if (size3d > 0) size3d * size3d * size3d else size1d
    if (rows.size != expected) {
        throw CubeLutParseException("expected $expected data rows, found ${rows.size}")
    }
    val data = FloatArray(expected * 3)
    rows.forEachIndexed { i, row ->
        data[i * 3] = row[0]
        data[i * 3 + 1] = row[1]
        data[i * 3 + 2] = row[2]
    }
    return if (size3d > 0) {
        CubeLut.Lut3d(size3d, data, title, min, max)
    } else {
        CubeLut.Lut1d(size1d, data, title, min, max)
    }
}
