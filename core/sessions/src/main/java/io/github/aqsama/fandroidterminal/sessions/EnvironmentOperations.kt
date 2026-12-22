// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The two hooks run on the service dispatcher. Only work may suspend or touch a guest. */
internal class EnvironmentTask(
    val label: String,
    val accepted: () -> Unit = {},
    val completed: (Exception?) -> Unit = {},
    val work: suspend (checkCancelled: () -> Unit, report: (String) -> Unit) -> Unit,
)

internal fun operationOutcome(failure: Exception?): String = when (failure) {
    null -> "Complete"
    is CancellationException -> "Cancelled"
    else -> failure.message ?: "Failed"
}

/**
 * One service job owns the current operation, including every guest in a batch.
 * Admission, cancellation and result delivery are serialized on the service dispatcher.
 * A cancelling job still owns its targets until cleanup has actually returned.
 */
internal class EnvironmentOperations(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val startForeground: () -> Unit,
) {
    private var owner: Job? = null
    private val current = MutableStateFlow<Map<String, String>>(emptyMap())
    val progress = current.asStateFlow()
    private val running = MutableStateFlow(false)
    val batchRunning = running.asStateFlow()
    private val outcomes = MutableStateFlow<Map<String, String>>(emptyMap())
    val batchOutcomes = outcomes.asStateFlow()

    fun requireIdle() {
        scope.ensureActive()
        check(owner == null) { "Wait for the current operation to finish" }
    }

    fun cancel(id: String) {
        if (id in current.value) owner?.cancel()
    }

    fun submit(id: String, task: EnvironmentTask, foreground: Boolean = true) {
        requireIdle()
        if (foreground) startForeground()
        // Reserve the slot before returning to the caller, even on a queued dispatcher.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            owner = coroutineContext.job
            val failure = try {
                execute(id, task)
            } finally {
                owner = null
                current.value = emptyMap()
            }
            // A completion callback may immediately request the next operation.
            task.completed(failure)
        }
    }

    fun batch(ids: Set<String>, prepare: (String) -> EnvironmentTask) {
        requireIdle()
        val targets = ids.toList()
        require(targets.isNotEmpty())
        startForeground()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            owner = coroutineContext.job
            val results = linkedMapOf<String, String>()
            outcomes.value = targets.associateWith { "Pending" }
            running.value = true
            try {
                for (id in targets) {
                    ensureActive()
                    val failure = try {
                        // Check each guest at its turn, not just when the batch was queued.
                        val task = prepare(id)
                        execute(id, task).also(task.completed)
                    } catch (error: Exception) {
                        error
                    }
                    results[id] = operationOutcome(failure)
                    outcomes.value = outcomes.value + (id to results.getValue(id))
                    if (failure is CancellationException) break
                }
            } finally {
                outcomes.value = targets.associateWith { results[it] ?: "Cancelled" }
                current.value = emptyMap()
                owner = null
                running.value = false
            }
        }
    }

    private suspend fun execute(id: String, task: EnvironmentTask): Exception? {
        var committed = false
        return try {
            current.value = mapOf(id to task.label)
            task.accepted()
            withContext(io) {
                val worker = currentCoroutineContext()
                worker.ensureActive()
                val stages = OperationStages { current.value = mapOf(id to it) }
                task.work({ worker.ensureActive() }, stages::report)
                // IO has returned successfully. Prompt cancellation while dispatching
                // back must not invite a duplicate restore or resurrect a deletion.
                committed = true
            }
            null
        } catch (cancelled: CancellationException) {
            if (committed) null else cancelled
        } catch (failure: Exception) {
            failure
        }
    }
}

/** A backup may visit 500,000 paths. Publish phase changes immediately, not every path. */
internal class OperationStages(
    private val clock: () -> Long = System::nanoTime,
    private val publish: (String) -> Unit,
) {
    private var previous: String? = null
    private var sent = 0L

    fun report(message: String) {
        if (message == previous) return
        val now = clock()
        if (now - sent < 80_000_000L &&
            ((message.startsWith("Backing up ") && previous?.startsWith("Backing up ") == true) ||
                (message.startsWith("Restoring ") && previous?.startsWith("Restoring ") == true))) return
        previous = message
        sent = now
        publish(message)
    }
}
