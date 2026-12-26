package net.sourceforge.opencamera.pipeline.queue

/** Kind of post-capture work. New stages extend this enum (roadmap §34). */
enum class JobType {
    /** Color grade: tone curve -> saturation -> LUT -> gamma. */
    COLOR_GRADE,
}

/** Lifecycle of a queue entry. */
enum class JobStatus {
    /** Waiting in the hand-off channel. */
    QUEUED,

    /** The executor is running. */
    RUNNING,

    /** Finished successfully; a provenance record was written. */
    COMPLETED,

    /** The executor threw; [ProcessingJob.error] carries the message. */
    FAILED,

    /** Cancelled before or during execution. */
    CANCELLED,
}

/** Enqueue request; the queue mints the id and the timestamps. */
data class JobSpec(
    val type: JobType,
    /** Absolute path of the staged input file (inside app storage). */
    val inputPath: String,
    /** Profile id from the ProfileStore. */
    val profileId: String,
    /** Camera2 logical lens id the profile resolves against (per-lens override key). */
    val lensId: String = "0",
    /** Optional explicit output path; empty = engine default naming. */
    val outputPath: String = "",
)

/**
 * Immutable snapshot of one queue entry. The queue publishes updated copies
 * through its StateFlow, so the UI renders live status without callbacks.
 */
data class ProcessingJob(
    val id: String,
    val type: JobType,
    val inputPath: String,
    val outputPath: String,
    val profileId: String,
    val lensId: String,
    val createdAtMs: Long,
    val status: JobStatus = JobStatus.QUEUED,
    /** Executor progress in 0..1. */
    val progress: Float = 0f,
    /** Short executor stage label ("validate", "grade", "save", ...). */
    val stage: String = "",
    val error: String? = null,
    val startedAtMs: Long? = null,
    val finishedAtMs: Long? = null,
    /** Absolute path of the provenance JSON document, once written. */
    val provenancePath: String? = null,
) {
    /** True while the job still occupies the queue. */
    val isActive: Boolean
        get() = status == JobStatus.QUEUED || status == JobStatus.RUNNING
}
