package net.sourceforge.opencamera.gpu

/**
 * Phase 11a — GLES 3.1 compute shader sources for the port of
 * `app/src/main/rs/create_mtb.rs` (HDR/NR median threshold bitmaps).
 *
 * This is the FIRST RenderScript script of the one-script-per-PR migration
 * (TECHNOLOGY_ANALYSIS.md §11 item 4). The GLSL below is a 1:1 semantic
 * port of the RS kernels:
 *
 *  - `create_mtb`      — max(r,g,b) thresholded against the median value:
 *                        |value - median| <= 4 -> 127 (noise band, must stay
 *                        equal to min_diff_c in HDRProcessor.autoAlignment()),
 *                        value <= median -> 0, else 255.
 *  - `create_greyscale`— max(r,g,b) passthrough.
 *  - `create_greyscale_f` — the float3 variant used by the noise-reduction
 *                        merge path: per channel (uchar)clamp(v + 0.5, 0, 255)
 *                        quantization, then max(r,g,b).
 *
 * Semantics preserved from the RS launch (HDRProcessor.autoAlignment):
 * the kernel runs over the WINDOW [start_x, start_x + out_width) x
 * [start_y, start_y + out_height) of the full-size input allocation and
 * writes the RESULT coordinates (0..out_width-1, 0..out_height-1). The GL
 * port inverts that mapping — thread (x, y) reads the input at
 * (start_x + x, start_y + y) and stores at (x, y) — which is
 * mathematically identical to the RS `x - start_x` store coordinate while
 * guaranteeing every thread writes strictly inside the output image
 * (RS out-of-window stores are never launched; GL out-of-bounds stores are
 * silently dropped — the port needs neither).
 *
 * Format notes:
 *  - Input u8x4 kernels read `rgba8ui` (exact uchar4 bytes — the RS uchar4
 *    allocation uploaded from an ARGB_8888 Bitmap via copyPixelsToBuffer,
 *    byte order R,G,B,A).
 *  - The float variant reads `rgba32f` (the RS F32_3 allocation; alpha
 *    channel ignored, xyz=rgb — ES 3.1 image units have no rgb32f layout).
 *  - ALL outputs are stored as `rgba8ui` and read back as R,G,B,A bytes
 *    with every 4th byte extracted: r8ui is avoided for the write target so
 *    the renderable/readback path stays on the universally supported rgba8ui
 *    layout; the Kotlin API still exposes the single-byte MTB (the RS
 *    Element.U8 wire format consumed by align_mtb in Phase 11b).
 *
 * Pure Kotlin: the sources are JVM-tested for structural invariants
 * (version header, local size, uniform declarations, no RS tokens), while
 * the numeric parity against the RS math is pinned by CpuMtbKernelsTest.
 */
object MtbShaderSources {
    /** GLSL ES 3.1 — compute shaders, image load/store, uniform ints. */
    const val GLSL_VERSION = "#version 310 es"

    /** Local work group — must match [GpuComputePolicy.DEFAULT_LOCAL_X/_Y]. */
    const val LOCAL_SIZE_X = 16
    const val LOCAL_SIZE_Y = 16

    /** Image unit bindings (uniform ints set by the runtime). */
    const val IN_IMAGE_BINDING = 0
    const val OUT_IMAGE_BINDING = 1

    /** Uniform names (glGetUniformLocation keys used by the runtime). */
    const val UNIFORM_START_X = "u_start_x"
    const val UNIFORM_START_Y = "u_start_y"
    const val UNIFORM_MEDIAN_VALUE = "u_median_value"

    private val header = """
        |$GLSL_VERSION
        |precision highp float;
        |precision highp int;
        |
        |layout(local_size_x = $LOCAL_SIZE_X, local_size_y = $LOCAL_SIZE_Y, local_size_z = 1) in;
        |
        |layout(binding = $IN_IMAGE_BINDING, rgba8ui) uniform highp uimage2D u_in_image;
        |layout(binding = $OUT_IMAGE_BINDING, rgba8ui) uniform highp writeonly uimage2D u_out_image;
        |
        |uniform int $UNIFORM_START_X;
        |uniform int $UNIFORM_START_Y;
        |
        |// max(r,g,b) over the exact u8 channels — the RS `uchar value = max(in.r, max(in.g, in.b))`.
        |int maxChannel(uvec4 px) {
        |    return int(max(px.r, max(px.g, px.b)));
        |}
        |
        |// (uchar)clamp(v + 0.5f, 0.0f, 255.0f) — the RS float3 -> uchar3 quantization
        |// (truncation after clamp, exactly like the RS cast).
        |int quantizeChannel(float v) {
        |    return int(clamp(v + 0.5, 0.0, 255.0));
        |}
    """.trimMargin()

    /** Port of `create_mtb.rs / create_mtb` (the median threshold bitmap). */
    fun createMtb(): String = """
        |${header}
        |
        |uniform int $UNIFORM_MEDIAN_VALUE;
        |
        |void main() {
        |    ivec2 out_pos = ivec2(gl_GlobalInvocationID.xy);
        |    ivec2 in_size = imageSize(u_in_image);
        |    if (out_pos.x >= in_size.x || out_pos.y >= in_size.y) {
        |        return;
        |    }
        |    ivec2 in_pos = out_pos + ivec2($UNIFORM_START_X, $UNIFORM_START_Y);
        |    uvec4 px = imageLoad(u_in_image, in_pos);
        |    int value = maxChannel(px);
        |
        |    // take care of being unsigned! (RS comment) — signed int diff, both orders
        |    int diff;
        |    if (value > $UNIFORM_MEDIAN_VALUE)
        |        diff = value - $UNIFORM_MEDIAN_VALUE;
        |    else
        |        diff = $UNIFORM_MEDIAN_VALUE - value;
        |    uint out_v;
        |    if (diff <= 4) // noise band; same value as min_diff_c in HDRProcessor.autoAlignment()
        |        out_v = 127u;
        |    else if (value <= $UNIFORM_MEDIAN_VALUE)
        |        out_v = 0u;
        |    else
        |        out_v = 255u;
        |
        |    imageStore(u_out_image, out_pos, uvec4(out_v, out_v, out_v, 255u));
        |}
    """.trimMargin()

    /** Port of `create_mtb.rs / create_greyscale` (max-channel passthrough). */
    fun createGreyscale(): String = """
        |${header}
        |
        |void main() {
        |    ivec2 out_pos = ivec2(gl_GlobalInvocationID.xy);
        |    ivec2 in_size = imageSize(u_in_image);
        |    if (out_pos.x >= in_size.x || out_pos.y >= in_size.y) {
        |        return;
        |    }
        |    ivec2 in_pos = out_pos + ivec2($UNIFORM_START_X, $UNIFORM_START_Y);
        |    uvec4 px = imageLoad(u_in_image, in_pos);
        |    int value = maxChannel(px);
        |
        |    imageStore(u_out_image, out_pos, uvec4(uint(value), uint(value), uint(value), 255u));
        |}
    """.trimMargin()

    /**
     * Port of `create_mtb.rs / create_greyscale_f` (float3 input; the
     * noise-reduction merge path where the input is the F32_3 average
     * allocation). Input texture is rgba32f with rgb in xyz.
     */
    fun createGreyscaleFloat(): String = """
        |$GLSL_VERSION
        |precision highp float;
        |precision highp int;
        |
        |layout(local_size_x = $LOCAL_SIZE_X, local_size_y = $LOCAL_SIZE_Y, local_size_z = 1) in;
        |
        |layout(binding = $IN_IMAGE_BINDING, rgba32f) uniform highp readonly image2D u_in_image_f;
        |layout(binding = $OUT_IMAGE_BINDING, rgba8ui) uniform highp writeonly uimage2D u_out_image;
        |
        |uniform int $UNIFORM_START_X;
        |uniform int $UNIFORM_START_Y;
        |
        |// (uchar)clamp(v + 0.5f, 0.0f, 255.0f) — the RS float3 -> uchar3 quantization.
        |int quantizeChannel(float v) {
        |    return int(clamp(v + 0.5, 0.0, 255.0));
        |}
        |
        |void main() {
        |    ivec2 out_pos = ivec2(gl_GlobalInvocationID.xy);
        |    ivec2 in_size = imageSize(u_in_image_f);
        |    if (out_pos.x >= in_size.x || out_pos.y >= in_size.y) {
        |        return;
        |    }
        |    ivec2 in_pos = out_pos + ivec2($UNIFORM_START_X, $UNIFORM_START_Y);
        |    vec4 px = imageLoad(u_in_image_f, in_pos);
        |    int r = quantizeChannel(px.r);
        |    int g = quantizeChannel(px.g);
        |    int b = quantizeChannel(px.b);
        |    int value = max(r, max(g, b));
        |
        |    imageStore(u_out_image, out_pos, uvec4(uint(value), uint(value), uint(value), 255u));
        |}
    """.trimMargin()

    /** All Phase 11a programs (one GLSL program per RS kernel entry point). */
    val programs: List<String>
        get() = listOf(createMtb(), createGreyscale(), createGreyscaleFloat())
}
