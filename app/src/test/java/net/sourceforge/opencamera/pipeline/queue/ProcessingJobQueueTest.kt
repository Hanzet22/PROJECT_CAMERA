package net.sourceforge.opencamera.pipeline.queue

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6e (roadmap Tahap 5): virtual-time JVM tests for the coroutine job
 * queue (roadmap Tahap 4, §34).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProcessingJobQueueTest {

    private class FakeExecutor(
        private val gate: CompletableDeferred<Unit>? = null,
        private val failOnPath: String? = null,
    ) : JobExecutor {
        val executed = mutableListOf<String>()

        override suspend fun execute(
            job: ProcessingJob,
            onProgress: (stage: String, progress: Float) -> Unit,
        ): ProcessingJob {
            executed += job.id
            onProgress("half", 0.5f)
            gate?.await()
            if (job.inputPath == failOnPath) throw IllegalStateException("boom")
            return job.copy(
                outputPath = "/out/${job.id.take(8)}.jpg",
                provenancePath = "/prov/${job.id.take(8)}.json",
            )
        }
    }

    private fun TestScope.newQueue(executor: JobExecutor): ProcessingJobQueue =
        ProcessingJobQueue(executor, workerCount = 1, dispatcher = StandardTestDispatcher(testScheduler))

    private fun spec(path: String, profileId: String = "sample") = JobSpec(
        type = JobType.COLOR_GRADE,
        inputPath = path,
        profileId = profileId,
    )

    @Test
    fun `jobs run serially and publish completed snapshots`() = runTest {
        val executor = FakeExecutor()
        val queue = newQueue(executor)
        val a = queue.enqueue(spec("/a.jpg"))
        val b = queue.enqueue(spec("/b.jpg"))
        val c = queue.enqueue(spec("/c.jpg"))
        queue.awaitIdle()
        assertEquals(listOf(a.id, b.id, c.id), executor.executed)
        val states = queue.jobs.value.associateBy { it.id }
        assertEquals(JobStatus.COMPLETED, states.getValue(a.id).status)
        assertEquals(JobStatus.COMPLETED, states.getValue(b.id).status)
        assertEquals(JobStatus.COMPLETED, states.getValue(c.id).status)
        assertEquals("/out/${a.id.take(8)}.jpg", states.getValue(a.id).outputPath)
        assertNotNull(states.getValue(a.id).provenancePath)
    }

    @Test
    fun `canceling a running job marks it cancelled and keeps the worker alive`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate)
        val queue = newQueue(executor)
        val a = queue.enqueue(spec("/a.jpg"))
        val b = queue.enqueue(spec("/b.jpg"))
        advanceUntilIdle() // a parks inside the executor, b stays queued

        assertEquals(JobStatus.RUNNING, queue.jobs.value.first { it.id == a.id }.status)
        assertEquals(JobStatus.QUEUED, queue.jobs.value.first { it.id == b.id }.status)

        queue.cancel(a.id)
        gate.complete(Unit)
        queue.awaitIdle()

        assertEquals(JobStatus.CANCELLED, queue.jobs.value.first { it.id == a.id }.status)
        assertEquals(JobStatus.COMPLETED, queue.jobs.value.first { it.id == b.id }.status)
        assertEquals(listOf(a.id, b.id), executor.executed)
    }

    @Test
    fun `canceling a queued job skips execution`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val executor = FakeExecutor(gate)
        val queue = newQueue(executor)
        val a = queue.enqueue(spec("/a.jpg"))
        val b = queue.enqueue(spec("/b.jpg"))
        advanceUntilIdle() // a parked inside the executor, b queued

        queue.cancel(b.id)
        assertEquals(JobStatus.CANCELLED, queue.jobs.value.first { it.id == b.id }.status)

        gate.complete(Unit)
        queue.awaitIdle()

        assertEquals(listOf(a.id), executor.executed)
        assertEquals(JobStatus.CANCELLED, queue.jobs.value.first { it.id == b.id }.status)
        assertEquals(JobStatus.COMPLETED, queue.jobs.value.first { it.id == a.id }.status)
    }

    @Test
    fun `executor failure marks the job failed with the error message`() = runTest {
        val executor = FakeExecutor(failOnPath = "/bad.jpg")
        val queue = newQueue(executor)
        val job = queue.enqueue(spec("/bad.jpg"))
        queue.awaitIdle()
        val snapshot = queue.jobs.value.first { it.id == job.id }
        assertEquals(JobStatus.FAILED, snapshot.status)
        assertEquals("boom", snapshot.error)
    }

    @Test
    fun `clearFinished drops terminal jobs`() = runTest {
        val executor = FakeExecutor()
        val queue = newQueue(executor)
        queue.enqueue(spec("/a.jpg"))
        queue.awaitIdle()
        queue.clearFinished()
        assertTrue(queue.jobs.value.isEmpty())
    }

    @Test
    fun `awaitIdle returns immediately on an empty queue`() = runTest {
        val queue = newQueue(FakeExecutor())
        queue.awaitIdle()
        assertTrue(queue.jobs.value.isEmpty())
    }
}
