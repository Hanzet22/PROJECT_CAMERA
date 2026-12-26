package net.sourceforge.opencamera.pipeline.queue

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Phase 6 (roadmap §35 processing record + §36 provenance): what was done to
 * a capture, persisted as a standalone JSON document per job.
 *
 * §36 rules honored by construction: file NAMES and SHA-256 hashes travel,
 * never absolute paths; no GPS or other sensitive metadata is ever added;
 * the original-to-output relationship is explicit; status is always recorded
 * so a record can never masquerade as an untouched camera original.
 */
@Serializable
data class ProvenanceRecord(
    @SerialName("schema_version") val schemaVersion: Int = SCHEMA_VERSION,
    @SerialName("job_id") val jobId: String,
    @SerialName("job_type") val jobType: String,
    /** Engine that executed the job (roadmap §35: "engine"). */
    val engine: String,
    @SerialName("input_name") val inputName: String,
    @SerialName("input_bytes") val inputBytes: Long = 0L,
    @SerialName("input_sha256") val inputSha256: String? = null,
    @SerialName("output_name") val outputName: String = "",
    @SerialName("output_sha256") val outputSha256: String? = null,
    @SerialName("profile_id") val profileId: String,
    @SerialName("profile_schema_version") val profileSchemaVersion: Int = 0,
    @SerialName("lens_id") val lensId: String = "",
    /** Optional model fields for future HG-ESR-NET passes (§35). */
    val model: String? = null,
    @SerialName("model_version") val modelVersion: String? = null,
    val scale: Int? = null,
    /** "fp32" / "fp16" / "int8"; fixed-precision for the color stage. */
    val precision: String = "fp32",
    /** Ordered pipeline steps with their parameters and durations. */
    val steps: List<ProvenanceStep> = emptyList(),
    @SerialName("started_at_ms") val startedAtMs: Long = 0L,
    @SerialName("finished_at_ms") val finishedAtMs: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    /** [STATUS_COMPLETED] or [STATUS_FAILED]. */
    val status: String,
    val error: String? = null,
    /** Device/app environment captured at run time (no location data). */
    val environment: Map<String, String> = emptyMap(),
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
    }
}

/** One pipeline step with its parameters and wall-clock duration. */
@Serializable
data class ProvenanceStep(
    val name: String,
    val parameters: Map<String, String> = emptyMap(),
    @SerialName("duration_ms") val durationMs: Long = 0L,
)

/**
 * Writes/reads provenance documents under `<root>/pipeline/provenance/<job_id>.json`.
 * Pure JVM (takes a directory, not a Context), so it is unit-testable.
 */
class ProvenanceWriter(private val rootDir: File) {

    private val json = Json {
        encodeDefaults = true
        prettyPrint = true
    }

    private fun dir(): File = File(rootDir, DIR_NAME).apply { mkdirs() }

    /** Writes the record; returns the file. */
    fun write(record: ProvenanceRecord): File {
        val file = File(dir(), "${record.jobId}.json")
        file.writeText(json.encodeToString(ProvenanceRecord.serializer(), record))
        return file
    }

    /** Newest provenance document (by lastModified), or null. */
    fun latest(): File? =
        dir().listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.maxByOrNull { it.lastModified() }

    /** Raw JSON text for a job id, or null. */
    fun read(jobId: String): String? {
        val file = File(dir(), "$jobId.json")
        return if (file.isFile) file.readText() else null
    }

    companion object {
        const val DIR_NAME = "pipeline/provenance"
        const val FILE_SUFFIX = ".json"

        /** Streaming SHA-256 hex digest, or null on I/O failure. */
        fun sha256(file: File): String? = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }
}
