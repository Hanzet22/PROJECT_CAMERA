package net.sourceforge.opencamera.gpu

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Thrown when the GLES compute transport itself fails (EGL setup, shader
 *  compile/link, GL error, incomplete framebuffer). Callers route to the
 *  CPU reference kernel — never propagate into the capture pipeline. */
class GpuComputeException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

/**
 * Phase 11a — offscreen GLES 3.1 compute runtime.
 *
 * Owns a private EGL pbuffer context (never the app's view hierarchy) and
 * runs the Phase 11a compute programs of [MtbShaderSources]: texture upload
 * (rgba8ui / rgba32f), dispatch, memory barrier, FBO readback.
 *
 * Transport notes:
 *  - The EGL display handle is process-wide; close() destroys THIS context
 *    and surface only and never calls eglTerminate (which would tear down
 *    every other GL consumer in the app, e.g. CameraX).
 *  - Integer textures are never filtered: NEAREST + CLAMP are set to keep
 *    the texture complete and the pixels exact.
 *  - Output readback goes through an FBO color attachment (rgba8ui is
 *    color-renderable in ES 3.x) with GL_RGBA_INTEGER/GL_UNSIGNED_BYTE —
 *    GLES 3.1 has no client-visible SSBO readback (glGetBufferSubData does
 *    not exist in ES).
 *  - Confinement: all GL calls happen under the [MtbGpuOps] lock on the
 *    caller's thread, mirroring the single-thread confinement discipline
 *    the Phase 5 LiteRT engine documents. Bitmaps and buffers are allocated
 *    per call in this phase; caching is a Phase 11b concern once the legacy
 *    call sites are wired.
 *
 * NOT covered by the JVM suite (Android GL surface) — CI compiles it, and
 * every failure mode degrades to the CPU path by design.
 */
class Gles31ComputeRuntime private constructor() : AutoCloseable {
    // EGL registry values not exposed by android.opengl.EGL14:
    private val EGL_OPENGL_ES3_BIT = 0x00000040 // EGL_OPENGL_ES3_BIT_KHR
    private val EGL_CONTEXT_MAJOR_VERSION_KHR = 0x3098 // == EGL_CONTEXT_CLIENT_VERSION
    private val EGL_CONTEXT_MINOR_VERSION_KHR = 0x30FB // EGL_KHR_create_context

    private var display: android.opengl.EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: android.opengl.EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: android.opengl.EGLSurface = EGL14.EGL_NO_SURFACE
    private var closed = false

    /** Whether close() has released the context/surface. */
    val isClosed: Boolean
        get() = closed

    /** Capability snapshot probed right after the context became current. */
    var deviceInfo: GpuDeviceInfo? = null
        private set

    companion object {
        /**
         * Create the runtime, or null when EGL/GLES cannot provide a usable
         * offscreen context at all (no ES 3 driver, emulator quirk) — the
         * caller falls back to the CPU reference kernels.
         */
        fun create(): Gles31ComputeRuntime? = try {
            val runtime = Gles31ComputeRuntime()
            if (runtime.initContext()) runtime else {
                runtime.closeQuietly()
                null
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun initContext(): Boolean {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false

        // ES 2 + ES 3 renderable bits: permissive configs, the requested
        // context version below decides the API actually offered.
        val configAttribs = intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT or EGL_OPENGL_ES3_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
            numConfigs[0] < 1 || configs[0] == null
        ) {
            return false
        }
        val config = configs[0]!!

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 1,
            EGL14.EGL_HEIGHT, 1,
            EGL14.EGL_NONE,
        )
        surface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
        if (surface == EGL14.EGL_NO_SURFACE) return false

        // Request 3.1 first (compute shaders); degrade to 3.0 — the policy
        // then reports no compute and everything routes to CPU.
        val context31Attribs = intArrayOf(
            EGL_CONTEXT_MAJOR_VERSION_KHR, 3,
            EGL_CONTEXT_MINOR_VERSION_KHR, 1,
            EGL14.EGL_NONE,
        )
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, context31Attribs, 0)
        if (context == EGL14.EGL_NO_CONTEXT) {
            val context30Attribs = intArrayOf(
                EGL_CONTEXT_MAJOR_VERSION_KHR, 3,
                EGL14.EGL_NONE,
            )
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, context30Attribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) return false
        }
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return false

        deviceInfo = probeDeviceInfo()
        return true
    }

    private fun probeDeviceInfo(): GpuDeviceInfo {
        val version = IntArray(2)
        GLES31.glGetIntegerv(GLES30.GL_MAJOR_VERSION, version, 0)
        val major = version[0]
        GLES31.glGetIntegerv(GLES30.GL_MINOR_VERSION, version, 0)
        val minor = version[0]
        GLES31.glGetIntegerv(GLES31.GL_MAX_TEXTURE_SIZE, version, 0)
        val maxTexture = version[0]

        val indexed = IntArray(1)
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0, indexed, 0)
        val maxCountX = indexed[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 1, indexed, 0)
        val maxCountY = indexed[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0, indexed, 0)
        val maxSizeX = indexed[0]
        GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 1, indexed, 0)
        val maxSizeY = indexed[0]
        GLES31.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, indexed, 0)
        val maxInvocations = indexed[0]

        return GpuDeviceInfo(
            glesMajor = major,
            glesMinor = minor,
            maxWorkGroupCountX = maxCountX,
            maxWorkGroupCountY = maxCountY,
            maxWorkGroupSizeX = maxSizeX,
            maxWorkGroupSizeY = maxSizeY,
            maxInvocations = maxInvocations,
            maxTextureSize = maxTexture,
        )
    }

    /**
     * Run one compute program over an [inputWidth] x [inputHeight] input and
     * read back the rgba8ui output as raw RGBA bytes ([outWidth] x
     * [outHeight] x 4). [uniformInts] are plain int uniforms; the image unit
     * bindings are pinned by the shader layout qualifiers AND set explicitly
     * through [GLES31.glBindImageTexture].
     *
     * @param inputRgba8 exact u8x4 pixels (from copyPixelsToBuffer), or null
     *   when [inputRgba32f] carries the input instead.
     * @param inputRgba32f float RGBA pixels (rgb in xyz), or null when the
     *   u8 input carries the input instead.
     */
    fun runComputeProgram(
        source: String,
        inputRgba8: ByteArray?,
        inputRgba32f: FloatArray?,
        inputWidth: Int,
        inputHeight: Int,
        outWidth: Int,
        outHeight: Int,
        uniformInts: Map<String, Int>,
    ): ByteArray {
        check(!closed) { "runtime is closed" }
        val dispatch = GpuComputePolicy.dispatchFor(deviceInfo, outWidth, outHeight)
            ?: throw GpuComputeException("no valid dispatch for $outWidth x $outHeight on $deviceInfo")
        if (inputRgba8 == null && inputRgba32f == null) {
            throw GpuComputeException("no input provided")
        }

        val program = compileProgram(source)
        try {
            val inputTex = glGenTexture()
            val outputTex = glGenTexture()
            val fbo = IntArray(1)
            GLES31.glGenFramebuffers(1, fbo, 0)
            try {
                if (inputRgba8 != null) {
                    uploadRgba8(inputTex, inputRgba8, inputWidth, inputHeight)
                } else {
                    uploadRgba32f(inputTex, inputRgba32f!!, inputWidth, inputHeight)
                }
                allocateOutput(outputTex, outWidth, outHeight)

                GLES31.glUseProgram(program)
                for ((name, value) in uniformInts) {
                    val location = GLES31.glGetUniformLocation(program, name)
                    if (location >= 0) GLES31.glUniform1i(location, value)
                }

                GLES31.glActiveTexture(GLES31.GL_TEXTURE0)
                GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, inputTex)
                GLES31.glBindImageTexture(
                    MtbShaderSources.IN_IMAGE_BINDING, inputTex, 0, false, 0,
                    GLES31.GL_READ_ONLY, if (inputRgba8 != null) GLES31.GL_RGBA8UI else GLES31.GL_RGBA32F,
                )
                GLES31.glBindImageTexture(
                    MtbShaderSources.OUT_IMAGE_BINDING, outputTex, 0, false, 0,
                    GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA8UI,
                )

                GLES31.glDispatchCompute(dispatch.groupsX, dispatch.groupsY, 1)
                checkGlError("glDispatchCompute")
                GLES31.glMemoryBarrier(
                    GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT or
                        GLES31.GL_TEXTURE_FETCH_BARRIER_BIT,
                )
                GLES31.glFinish()

                GLES31.glBindFramebuffer(GLES31.GL_FRAMEBUFFER, fbo[0])
                GLES31.glFramebufferTexture2D(
                    GLES31.GL_FRAMEBUFFER, GLES31.GL_COLOR_ATTACHMENT0,
                    GLES31.GL_TEXTURE_2D, outputTex, 0,
                )
                val status = GLES31.glCheckFramebufferStatus(GLES31.GL_FRAMEBUFFER)
                if (status != GLES31.GL_FRAMEBUFFER_COMPLETE) {
                    throw GpuComputeException("incomplete framebuffer: 0x" + status.toString(16))
                }
                val rgba = ByteBuffer.allocateDirect(outWidth * outHeight * 4)
                    .order(ByteOrder.nativeOrder())
                GLES31.glReadPixels(
                    0, 0, outWidth, outHeight,
                    GLES31.GL_RGBA_INTEGER, GLES31.GL_UNSIGNED_BYTE, rgba,
                )
                checkGlError("glReadPixels")
                rgba.rewind()
                val out = ByteArray(outWidth * outHeight * 4)
                rgba.get(out)
                return out
            } finally {
                GLES31.glBindFramebuffer(GLES31.GL_FRAMEBUFFER, 0)
                GLES31.glDeleteFramebuffers(1, fbo, 0)
                GLES31.glDeleteTextures(1, intArrayOf(inputTex), 0)
                GLES31.glDeleteTextures(1, intArrayOf(outputTex), 0)
            }
        } finally {
            GLES31.glDeleteProgram(program)
        }
    }

    private fun compileProgram(source: String): Int {
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        if (shader == 0) throw GpuComputeException("glCreateShader returned 0")
        GLES31.glShaderSource(shader, source)
        GLES31.glCompileShader(shader)
        val status = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, status, 0)
        if (status[0] == GLES31.GL_FALSE) {
            val log = GLES31.glGetShaderInfoLog(shader)
            GLES31.glDeleteShader(shader)
            throw GpuComputeException("compute shader compile failed: $log")
        }
        val program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glGetProgramiv(program, GLES31.GL_LINK_STATUS, status, 0)
        GLES31.glDeleteShader(shader)
        if (status[0] == GLES31.GL_FALSE) {
            val log = GLES31.glGetProgramInfoLog(program)
            GLES31.glDeleteProgram(program)
            throw GpuComputeException("compute program link failed: $log")
        }
        return program
    }

    private fun uploadRgba8(texture: Int, pixels: ByteArray, width: Int, height: Int) {
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
        setNearestClamp()
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ALIGNMENT, 1)
        val buffer = ByteBuffer.allocateDirect(pixels.size).order(ByteOrder.nativeOrder())
        buffer.put(pixels)
        buffer.rewind()
        GLES31.glTexImage2D(
            GLES31.GL_TEXTURE_2D, 0, GLES31.GL_RGBA8UI, width, height, 0,
            GLES31.GL_RGBA_INTEGER, GLES31.GL_UNSIGNED_BYTE, buffer,
        )
        checkGlError("glTexImage2D rgba8ui")
    }

    private fun uploadRgba32f(texture: Int, pixels: FloatArray, width: Int, height: Int) {
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
        setNearestClamp()
        GLES31.glPixelStorei(GLES31.GL_UNPACK_ALIGNMENT, 1)
        val buffer = ByteBuffer.allocateDirect(pixels.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(pixels)
        buffer.rewind()
        GLES31.glTexImage2D(
            GLES31.GL_TEXTURE_2D, 0, GLES31.GL_RGBA32F, width, height, 0,
            GLES31.GL_RGBA, GLES31.GL_FLOAT, buffer,
        )
        checkGlError("glTexImage2D rgba32f")
    }

    private fun allocateOutput(texture: Int, width: Int, height: Int) {
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texture)
        setNearestClamp()
        GLES31.glTexImage2D(
            GLES31.GL_TEXTURE_2D, 0, GLES31.GL_RGBA8UI, width, height, 0,
            GLES31.GL_RGBA_INTEGER, GLES31.GL_UNSIGNED_BYTE,
            ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder()),
        )
        checkGlError("glTexImage2D output")
    }

    private fun setNearestClamp() {
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MIN_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MAG_FILTER, GLES31.GL_NEAREST)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_S, GLES31.GL_CLAMP_TO_EDGE)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_WRAP_T, GLES31.GL_CLAMP_TO_EDGE)
    }

    private fun glGenTexture(): Int {
        val ids = IntArray(1)
        GLES31.glGenTextures(1, ids, 0)
        return ids[0]
    }

    private fun checkGlError(where: String) {
        val error = GLES31.glGetError()
        if (error != GLES20.GL_NO_ERROR) {
            throw GpuComputeException("$where failed with GL error 0x" + error.toString(16))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        if (context != EGL14.EGL_NO_CONTEXT) {
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroyContext(display, context)
            context = EGL14.EGL_NO_CONTEXT
        }
        if (surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display, surface)
            surface = EGL14.EGL_NO_SURFACE
        }
        // Never eglTerminate: the display connection is process-wide and
        // other GL consumers (CameraX, previews) share it.
    }

    private fun closeQuietly() = try {
        close()
    } catch (t: Throwable) {
        // best effort during failed construction
    }
}

/** Internal Bitmap adapter for the rgba8 upload path (copyPixelsToBuffer
 *  emits RGBA byte order for ARGB_8888, exactly the upload format). */
fun Bitmap.copyToRgba8Buffer(): ByteArray {
    val bytes = ByteArray(width * height * 4)
    val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
    copyPixelsToBuffer(buffer)
    buffer.rewind()
    buffer.get(bytes)
    return bytes
}
