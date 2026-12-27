package net.sourceforge.opencamera.hdrplus

/**
 * Phase 7 (TECHNOLOGY_ANALYSIS.md §11 item 3): luminance plane extracted
 * from an ARGB_8888 pixel buffer, plus the coarse-to-fine pyramid the
 * [GridAligner] walks. Mirrors the shared Grid abstraction of the Phase 5
 * live engines but as a dense float plane, because alignment needs
 * exact per-pixel differences instead of metering statistics.
 *
 * Pure JVM; covered by ImageLumaTest.
 */
class ImageLuma(val width: Int, val height: Int, val data: FloatArray) {

    init {
        require(width > 0 && height > 0) { "dimensions must be positive, was ${width}x${height}" }
        require(data.size == width * height) {
            "data size ${data.size} does not match ${width}x${height}"
        }
    }

    /** Row-major access; y-major indexing matches the pixel buffer layout. */
    operator fun get(x: Int, y: Int): Float = data[y * width + x]

    /** Border-clamped sampling; search windows and tile reads never go out of bounds. */
    fun sampleClamped(x: Int, y: Int): Float {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return data[cy * width + cx]
    }

    /**
     * Halves the dimensions with the Burt-Adelson REDUCE kernel - a 5-tap
     * [1 4 6 4 1]/16 separable low-pass followed by 2x subsampling. A plain
     * 2x2 box filter leaks aliasing into deep pyramid levels (high-frequency
     * texture folds into garbage that the coarse alignment then matches),
     * which is why the HDR+ reference uses a proper Gaussian pyramid.
     */
    fun downsample(): ImageLuma {
        val w2 = width / 2
        val h2 = height / 2
        require(w2 > 0 && h2 > 0) { "image too small to downsample: ${width}x${height}" }
        val out = FloatArray(w2 * h2)
        for (y in 0 until h2) {
            val cy = y * 2
            for (x in 0 until w2) {
                val cx = x * 2
                var acc = 0f
                for (ky in -2..2) {
                    val wy = KERNEL[ky + 2]
                    val sy = (cy + ky).coerceIn(0, height - 1)
                    var rowAcc = 0f
                    for (kx in -2..2) {
                        val sx = (cx + kx).coerceIn(0, width - 1)
                        rowAcc += data[sy * width + sx] * KERNEL[kx + 2]
                    }
                    acc += rowAcc * wy
                }
                out[y * w2 + x] = acc
            }
        }
        return ImageLuma(w2, h2, out)
    }

    companion object {
        /** Rec. 601 luma of an ARGB_8888 buffer, normalized 0..1 (alpha ignored). */
        fun fromArgb(pixels: IntArray, width: Int, height: Int): ImageLuma {
            require(pixels.size >= width * height) {
                "pixel buffer ${pixels.size} is smaller than ${width}x${height}"
            }
            val data = FloatArray(width * height)
            for (i in 0 until width * height) {
                val p = pixels[i]
                val r = (p ushr 16 and 0xFF) * (1f / 255f)
                val g = (p ushr 8 and 0xFF) * (1f / 255f)
                val b = (p and 0xFF) * (1f / 255f)
                data[i] = 0.299f * r + 0.587f * g + 0.114f * b
            }
            return ImageLuma(width, height, data)
        }

        /** Burt-Adelson REDUCE kernel, normalized to sum 1 in each dimension. */
        private val KERNEL = floatArrayOf(1f / 16f, 4f / 16f, 6f / 16f, 4f / 16f, 1f / 16f)
    }
}

/**
 * Coarse-to-fine pyramid over an [ImageLuma]: level 0 is the input plane and
 * every following level halves the dimensions with a 2x2 box filter. The
 * builder stops before the pyramid gets too small to hold one alignment
 * tile ([MIN_LEVEL_DIMENSION]), so small test images produce short pyramids
 * and the aligner adapts automatically.
 */
class LumaPyramid private constructor(val levels: List<ImageLuma>) {

    /** Finest plane (the full input resolution). */
    val finest: ImageLuma get() = levels.first()

    /** Coarsest plane the builder produced. */
    val coarsest: ImageLuma get() = levels.last()

    val levelCount: Int get() = levels.size

    /** Level [k] (0 = finest); throws for an out-of-range index. */
    fun level(k: Int): ImageLuma = levels[k]

    companion object {
        /** Never build levels smaller than this side; keeps tiles meaningful. */
        const val MIN_LEVEL_DIMENSION = 8

        fun build(base: ImageLuma, maxLevels: Int): LumaPyramid {
            require(maxLevels >= 1) { "maxLevels must be >= 1, was $maxLevels" }
            val levels = ArrayList<ImageLuma>()
            levels.add(base)
            while (levels.size < maxLevels) {
                val current = levels.last()
                if (current.width / 2 < MIN_LEVEL_DIMENSION || current.height / 2 < MIN_LEVEL_DIMENSION) {
                    break
                }
                levels.add(current.downsample())
            }
            return LumaPyramid(levels)
        }
    }
}
