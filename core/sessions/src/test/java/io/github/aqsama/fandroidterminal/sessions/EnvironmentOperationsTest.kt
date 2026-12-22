// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EnvironmentOperationsTest {
    /** Stop exactly between the worker's return and the service dispatch. */
    private class ManualIo : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) = pending.addLast(block)
        fun step() = pending.removeFirst().run()
    }

    @Test fun lateCancellationCannotTurnCommittedRestoreIntoFailure() = runTest {
        val io = ManualIo()
        val queue = EnvironmentOperations(this, io) {}
        var commits = 0
        val callbacks = mutableListOf<Exception?>()
        queue.submit("restore", EnvironmentTask("Restoring", completed = { callbacks += it }) { _, _ -> commits++ })
        io.step()
        assertEquals(1, commits)
        assertTrue(callbacks.isEmpty())
        queue.cancel("restore")
        testScheduler.runCurrent()
        assertEquals(listOf<Exception?>(null), callbacks)
        assertTrue(queue.progress.value.isEmpty())
    }

    @Test fun deniedStartAndBusyAdmissionDoNotConsumeReviewsOrStartMoreWork() = runTest {
        var denied = true
        var accepted = 0
        var starts = 0
        val queue = EnvironmentOperations(this, StandardTestDispatcher(testScheduler)) {
            starts++
            check(!denied)
        }
        val task = EnvironmentTask("Review", accepted = { accepted++ }) { _, _ -> awaitCancellation() }
        assertThrows(IllegalStateException::class.java) { queue.submit("one", task) }
        assertEquals(0, accepted)
        denied = false
        queue.submit("one", task)
        queue.cancel("one")
        assertThrows(IllegalStateException::class.java) { queue.submit("two", task) }
        assertEquals(1, accepted)
        assertEquals(2, starts)
        testScheduler.runCurrent()
        assertTrue(queue.progress.value.isEmpty())
    }

    @Test fun cancelledBatchRetainsOwnershipThroughCleanupAndNeverStartsItsNextGuest() = runTest {
        val queue = EnvironmentOperations(this, StandardTestDispatcher(testScheduler)) {}
        val entered = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val outcomes = mutableListOf<String>()
        queue.batch(linkedSetOf("one", "two", "three")) { id ->
            EnvironmentTask("Reading", completed = { outcomes += operationOutcome(it) }) { _, _ ->
                entered += id
                if (id == "two") {
                    try { awaitCancellation() }
                    finally { withContext(NonCancellable) { release.await() } }
                }
            }
        }
        testScheduler.runCurrent()
        queue.cancel("one")
        assertTrue(queue.batchRunning.value)
        assertEquals(setOf("two"), queue.progress.value.keys)
        queue.cancel("two")
        testScheduler.runCurrent()
        assertThrows(IllegalStateException::class.java, queue::requireIdle)
        assertTrue(queue.batchRunning.value)
        release.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(listOf("one", "two"), entered)
        assertEquals(listOf("Complete", "Cancelled"), outcomes)
        assertEquals(mapOf("one" to "Complete", "two" to "Cancelled", "three" to "Cancelled"),
            queue.batchOutcomes.value)
        assertTrue(queue.progress.value.isEmpty())
        assertFalse(queue.batchRunning.value)
        queue.requireIdle()
    }

    @Test fun batchUsesItsOwnOutcomesAndChecksEachGuestWhenReached() = runTest {
        val queue = EnvironmentOperations(this, StandardTestDispatcher(testScheduler)) {}
        val ids = linkedSetOf("missing", "failed", "succeeded")
        queue.batch(ids) { id ->
            check(id != "missing") { "Owned" }
            EnvironmentTask("Read") { _, _ -> check(id != "failed") { "Pending" } }
        }
        ids.clear()
        testScheduler.runCurrent()
        assertEquals(mapOf("missing" to "Owned", "failed" to "Pending", "succeeded" to "Complete"),
            queue.batchOutcomes.value)
    }

    @Test fun readOnlyCompletionCanImmediatelyRequestAnotherWithoutStartingForeground() = runTest {
        val queue = EnvironmentOperations(this, StandardTestDispatcher(testScheduler)) { error("Unexpected start") }
        val events = mutableListOf<String>()
        queue.submit("one", EnvironmentTask("Read", completed = {
            assertNull(it)
            queue.submit("two", EnvironmentTask("Read") { _, _ -> events += "two" }, foreground = false)
        }) { _, _ -> events += "one" }, foreground = false)
        testScheduler.runCurrent()
        assertEquals(listOf("one", "two"), events)
        assertTrue(queue.progress.value.isEmpty())
    }

    @Test fun liveSnapshotRequiresIntegratedOwnerAndRejectsAnyProvider() {
        val owner = "guest" to ExecutionMode.PRoot
        assertTrue(canBrowseLive("guest", listOf(owner, null to ExecutionMode.Android, "other" to ExecutionMode.PRoot)))
        assertFalse(canBrowseLive("other", listOf(owner)))
        assertFalse(canBrowseLive("guest", listOf(owner, "guest" to ExecutionMode.Android)))
        for (mode in listOf(ExecutionMode.Root, ExecutionMode.Shizuku, ExecutionMode.Chroot)) {
            assertFalse(canBrowseLive("guest", listOf(owner, "other" to mode)))
            assertFalse(canBrowseLive("guest", listOf(owner, null to mode)))
        }
    }

    @Test fun archivePathFloodIsCoalescedWithoutMaskingTheNextPhase() {
        var now = 0L
        val stages = mutableListOf<String>()
        val progress = OperationStages({ now }) { stages += it }
        repeat(10_000) { progress.report("Backing up $it") }
        now += 80_000_000L
        progress.report("Backing up end")
        progress.report("Restoring first")
        progress.report("Restoring second")
        progress.report("Complete")
        assertEquals(listOf("Backing up 0", "Backing up end", "Restoring first", "Complete"), stages)
    }
}
