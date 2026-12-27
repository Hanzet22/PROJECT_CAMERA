package net.sourceforge.opencamera.pipeline.queue

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Runs one job to completion; throws to fail it. [onProgress] reports the
 * stage label and progress in 0..1 and doubles as the cancellation surface:
 * implementations should call it often enough for cancellation to land
 * promptly (once per band for the color grade renderer).
 */
fun interface JobExecutor {
    suspend fun execute(
        job: ProcessingJob,
        onProgress: (stage: String, progress: Float) -> Unit,
    ): ProcessingJob
}

/**
 * Phase 6 (roadmap Tahap 4 / §34): coroutine post-capture job queue.
 *
 * Design notes:
 *  - Work runs on [Dispatchers.Default] by default - never the UI thread
 *    (§36). The dispatcher is injectable so tests can use virtual time.
 *  - Each job executes in its own child coroutine that the worker loop
 *    joins, so cancelling one running job never kills the worker itself.
 *  - Cancellation is cooperative: the executor's [JobExecutor.onProgress]
 *    callback calls [Job.ensureActive], which lands within one progress
 *    step (one band for the color grade renderer). A job the user cancelled
 *    right before completion reports CANCELLED, not COMPLETED - the status
 *    reflects the user's intent.
 *  - State lives in a single [StateFlow] of immutable snapshots; the UI
 *    collects it, no callbacks cross into the activity.
 */
class ProcessingJobQueue(
    private val executor: JobExecutor,
    private val workerCount: Int = 1,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    init {
        require(workerCount >= 1) { "workerCount must be >= 1" }
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val channel = Channel<ProcessingJob>(Channel.UNLIMITED)
    private val running = ConcurrentHashMap<String, Job>()
    private val cancelRequests = ConcurrentHashMap.newKeySet<String>()
    private val _jobs = MutableStateFlow<List<ProcessingJob>>(emptyList())

    /** Live job list, oldest first; the UI renders this directly. */
    val jobs: StateFlow<List<ProcessingJob>> = _jobs.asStateFlow()

    @Volatile
    private var started = false

    /** Queues [spec]; returns the QUEUED snapshot. Never blocks. */
    fun enqueue(spec: JobSpec): ProcessingJob {
        val job = ProcessingJob(
            id = UUID.randomUUID().toString(),
            type = spec.type,
            inputPath = spec.inputPath,
            outputPath = spec.outputPath,
            profileId = spec.profileId,
            lensId = spec.lensId,
            createdAtMs = System.currentTimeMillis(),
        )
        _jobs.update { it + job }
        channel.trySend(job)
        ensureStarted()
        return job
    }

    /**
     * Requests cancellation. A QUEUED job is skipped when dequeued; a RUNNING
     * job stops at its next progress callback (band boundary). Marking a
     * finished job is a no-op.
     */
    fun cancel(jobId: String) {
        cancelRequests += jobId
        running[jobId]?.cancel()
        mark(jobId) { job ->
            if (job.isActive) {
                job.copy(status = JobStatus.CANCELLED, stage = "", finishedAtMs = System.currentTimeMillis())
            } else {
                job
            }
        }
    }

    /** Cancels the first active job (queued or running), if any. */
    fun cancelActive() {
        _jobs.value.firstOrNull { it.isActive }?.let { cancel(it.id) }
    }

    /** Drops terminal jobs (COMPLETED/FAILED/CANCELLED) from the visible list. */
    fun clearFinished() {
        _jobs.update { list -> list.filter { it.isActive } }
    }

    /** Cancels everything and stops the workers. */
    fun shutdown() {
        scope.cancel()
    }

    /** Suspends until no job is QUEUED/RUNNING (virtual-time friendly). */
    suspend fun awaitIdle(pollMs: Long = 10) {
        while (_jobs.value.any { it.isActive }) delay(pollMs)
    }

    private fun ensureStarted() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            repeat(workerCount) {
                scope.launch { workerLoop() }
            }
        }
    }

    private suspend fun workerLoop() {
        for (job in channel) {
            if (cancelRequests.remove(job.id)) {
                mark(job.id) {
                    it.copy(status = JobStatus.CANCELLED, stage = "", finishedAtMs = System.currentTimeMillis())
                }
                continue
            }
            val child = scope.launch { runJob(job) }
            child.join()
        }
    }

    private suspend fun runJob(job: ProcessingJob) {
        val handle = coroutineContext[Job]!!
        running[job.id] = handle
        mark(job.id) {
            it.copy(status = JobStatus.RUNNING, startedAtMs = System.currentTimeMillis())
        }
        try {
            val done = executor.execute(job) { stage, progress ->
                handle.ensureActive() // cooperative cancellation surface
                mark(job.id) {
                    it.copy(stage = stage, progress = progress.coerceIn(0f, 1f))
                }
            }
            mark(job.id) {
                it.copy(
                    status = JobStatus.COMPLETED,
                    progress = 1f,
                    stage = "",
                    finishedAtMs = System.currentTimeMillis(),
                    outputPath = done.outputPath,
                    provenancePath = done.provenancePath,
                )
            }
        } catch (e: CancellationException) {
            mark(job.id) {
                it.copy(status = JobStatus.CANCELLED, stage = "", finishedAtMs = System.currentTimeMillis())
            }
        } catch (t: Throwable) {
            mark(job.id) {
                it.copy(
                    status = JobStatus.FAILED,
                    error = t.message ?: t.javaClass.simpleName,
                    stage = "",
                    finishedAtMs = System.currentTimeMillis(),
                )
            }
        } finally {
            running.remove(job.id)
        }
    }

    private fun mark(id: String, transform: (ProcessingJob) -> ProcessingJob) {
        _jobs.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }
}
