package net.sourceforge.opencamera.pipeline.queue

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import net.sourceforge.opencamera.pipeline.color.ColorGradeRenderer
import net.sourceforge.opencamera.pipeline.color.CubeLut
import net.sourceforge.opencamera.pipeline.color.GammaCurve
import net.sourceforge.opencamera.pipeline.color.ToneCurve
import net.sourceforge.opencamera.pipeline.color.parseCubeLut
import net.sourceforge.opencamera.pipeline.profile.ColorStage
import net.sourceforge.opencamera.pipeline.profile.ProfileStore
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Job

/**
 * Phase 6 (roadmap §34 + Tahap 1/4): executes pipeline jobs end to end.
 *
 * Per §34: input validation -> color grade (tone LUT -> saturation -> LUT ->
 * gamma) -> output written as a NEW file -> provenance record. Per §36: the
 * original is only ever read (never overwritten), the output is a separate
 * file, every run leaves a provenance document - including failures - and
 * nothing ever runs on the main thread (the queue's Default workers own
 * this code).
 *
 * The engine holds no per-job state, so one instance can serve the whole
 * app. The queue's [JobExecutor] interface is the extension point for
 * chaining the HG-ESR-NET reconstruction pass (§34 steps 3-6 are already
 * implemented by the Phase 3 stack).
 */
class ProcessingEngine(
    filesDir: File,
    private val profileStore: ProfileStore,
    lutDir: File = File(filesDir, "pipeline/luts"),
    outputDir: File = File(filesDir, "pipeline/output"),
    /** Static environment metadata recorded into every provenance document. */
    private val environment: Map<String, String> = emptyMap(),
) : JobExecutor {

    private val lutDir: File = lutDir.apply { mkdirs() }
    private val outputDir: File = outputDir.apply { mkdirs() }
    private val provenance = ProvenanceWriter(filesDir)

    override suspend fun execute(
        job: ProcessingJob,
        onProgress: (stage: String, progress: Float) -> Unit,
    ): ProcessingJob {
        val startedAt = System.currentTimeMillis()
        val steps = mutableListOf<ProvenanceStep>()
        val handle: Job = coroutineContext[Job]!!
        try {
            val input = File(job.inputPath)
            if (!input.isFile) {
                throw IllegalArgumentException("input file missing: ${input.name}")
            }
            val profile = profileStore.load(job.profileId)
                ?: throw IllegalArgumentException("unknown profile: ${job.profileId}")
            val resolved = profile.resolveForLens(job.lensId)
            onProgress("validate", 0.05f)

            val source = decodeInput(job.inputPath, steps)
            val graded: Bitmap = try {
                buildRenderer(resolved.color, steps).processBitmap(
                    source,
                    isCancelled = { !handle.isActive },
                    onProgress = { fraction -> onProgress("grade", 0.1f + 0.8f * fraction) },
                )
            } finally {
                source.recycle()
            }
            onProgress("save", 0.9f)

            val outFile = outputFor(job)
            FileOutputStream(outFile).use { stream ->
                if (!graded.compress(Bitmap.CompressFormat.JPEG, 95, stream)) {
                    throw IllegalStateException("JPEG compression failed")
                }
            }
            graded.recycle()
            onProgress("provenance", 0.97f)

            val finishedAt = System.currentTimeMillis()
            val record = ProvenanceRecord(
                jobId = job.id,
                jobType = job.type.name.lowercase(),
                engine = ENGINE_NAME,
                inputName = input.name,
                inputBytes = input.length(),
                inputSha256 = ProvenanceWriter.sha256(input),
                outputName = outFile.name,
                outputSha256 = ProvenanceWriter.sha256(outFile),
                profileId = profile.id,
                profileSchemaVersion = profile.schemaVersion,
                lensId = job.lensId,
                steps = steps.toList(),
                startedAtMs = startedAt,
                finishedAtMs = finishedAt,
                durationMs = finishedAt - startedAt,
                status = ProvenanceRecord.STATUS_COMPLETED,
                environment = environment,
            )
            val recordFile = provenance.write(record)
            onProgress("done", 1f)
            return job.copy(outputPath = outFile.absolutePath, provenancePath = recordFile.absolutePath)
        } catch (e: CancellationException) {
            // Cancelled jobs write no record; the original stays untouched (§36).
            throw e
        } catch (t: Throwable) {
            writeFailureRecord(job, startedAt, steps, t)
            throw t
        }
    }

    /** Assembles the color renderer from the resolved stage, recording steps. */
    private fun buildRenderer(stage: ColorStage, steps: MutableList<ProvenanceStep>): ColorGradeRenderer {
        var mark = System.currentTimeMillis()
        val toneLut = if (stage.toneCurve.isEmpty()) {
            null
        } else {
            ToneCurve(stage.toneCurve.map { ToneCurve.ControlPoint(it.x, it.y) }).buildLut()
        }
        steps += ProvenanceStep(
            name = "tone_curve",
            parameters = mapOf(
                "points" to stage.toneCurve.size.toString(),
                "mode" to if (toneLut == null) "identity" else "monotone_spline",
            ),
            durationMs = System.currentTimeMillis() - mark,
        )
        mark = System.currentTimeMillis()
        val lut = stage.lut?.let { ref ->
            val file = File(lutDir, ref.fileName)
            if (!file.isFile) {
                throw IllegalArgumentException("LUT file missing: ${ref.fileName}")
            }
            parseCubeLut(file.readText())
        }
        steps += ProvenanceStep(
            name = "lut",
            parameters = mapOf(
                "file" to (stage.lut?.fileName ?: "none"),
                "kind" to when (lut) {
                    null -> "none"
                    is CubeLut.Lut3d -> "3d"
                    else -> "1d"
                },
            ),
            durationMs = System.currentTimeMillis() - mark,
        )
        steps += ProvenanceStep(
            name = "saturation",
            parameters = mapOf("value" to stage.saturation.toString()),
        )
        val gamma = GammaCurve(stage.gammaMode, stage.gammaExponent)
        steps += ProvenanceStep(
            name = "gamma",
            parameters = mapOf(
                "mode" to stage.gammaMode.name,
                "exponent" to stage.gammaExponent.toString(),
            ),
        )
        return ColorGradeRenderer(toneLut, stage.saturation, lut, gamma)
    }

    /**
     * Decodes with two-pass sampling so very large inputs stay within
     * [MAX_INPUT_DIMENSION] on their longest side (§36: bound memory).
     */
    private fun decodeInput(path: String, steps: MutableList<ProvenanceStep>): Bitmap {
        val mark = System.currentTimeMillis()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException("not a decodable image: ${File(path).name}")
        }
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > MAX_INPUT_DIMENSION) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeFile(path, options)
            ?: throw IllegalStateException("failed to decode input image: ${File(path).name}")
        steps += ProvenanceStep(
            name = "decode",
            parameters = mapOf(
                "source_width" to bounds.outWidth.toString(),
                "source_height" to bounds.outHeight.toString(),
                "in_sample_size" to sample.toString(),
            ),
            durationMs = System.currentTimeMillis() - mark,
        )
        return bitmap
    }

    private fun outputFor(job: ProcessingJob): File {
        if (job.outputPath.isNotBlank()) return File(job.outputPath)
        return File(outputDir, "pipe_${job.id.substring(0, 8)}.jpg")
    }

    private fun writeFailureRecord(job: ProcessingJob, startedAt: Long, steps: List<ProvenanceStep>, t: Throwable) {
        runCatching {
            val finishedAt = System.currentTimeMillis()
            provenance.write(
                ProvenanceRecord(
                    jobId = job.id,
                    jobType = job.type.name.lowercase(),
                    engine = ENGINE_NAME,
                    inputName = File(job.inputPath).name,
                    inputBytes = File(job.inputPath).takeIf { it.isFile }?.length() ?: 0L,
                    profileId = job.profileId,
                    lensId = job.lensId,
                    steps = steps,
                    startedAtMs = startedAt,
                    finishedAtMs = finishedAt,
                    durationMs = finishedAt - startedAt,
                    status = ProvenanceRecord.STATUS_FAILED,
                    error = t.message ?: t.javaClass.simpleName,
                    environment = environment,
                )
            )
        }
    }

    companion object {
        const val ENGINE_NAME = "ColorGradeRenderer (Phase 6 color stage)"
        const val MAX_INPUT_DIMENSION = 4096
        const val JPEG_QUALITY = 95
    }
}
