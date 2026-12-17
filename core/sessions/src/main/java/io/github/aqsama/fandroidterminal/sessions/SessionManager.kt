// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.content.Context
import io.github.aqsama.fandroidterminal.runtime.AndroidShell
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.PtyTransport
import io.github.aqsama.fandroidterminal.runtime.SessionTransport
import io.github.aqsama.fandroidterminal.runtime.ShellSpec
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Service-owned registry. Tabs and archives reference sessions; neither owns their lifetime. */
class SessionManager(private val context: Context) : AutoCloseable {
    val generation: String = UUID.randomUUID().toString()
    private val sequence = mutableMapOf<String?, Int>()
    private val closing = mutableSetOf<String>()
    private val registry = MutableStateFlow<List<TerminalSession>>(emptyList())
    // The command itself is not part of the session metadata. Tokens are keyed,
    // process-local and discarded when the corresponding session is removed.
    private val jobs = mutableMapOf<String, ByteArray>()
    class DuplicateTask : IllegalStateException("This task is already running")

    val sessions: StateFlow<List<TerminalSession>> = registry.asStateFlow()

    fun create(
        environmentId: String? = null,
        title: String = "Shell",
        spec: ShellSpec = AndroidShell.specification(context.filesDir, context.cacheDir),
        mode: ExecutionMode = if (environmentId == null) ExecutionMode.Android else ExecutionMode.PRoot,
        taskToken: ByteArray? = null,
        transport: (suspend () -> SessionTransport)? = null,
    ): TerminalSession {
        if (taskToken != null) {
            require(transport == null && !mode.needsProvider && mode.linux == (environmentId != null))
            if (registry.value.any { row ->
                    val status = row.status.value
                    (status == SessionStatus.Starting || status == SessionStatus.Running) &&
                        jobs[row.id]?.contentEquals(taskToken) == true
                }) throw DuplicateTask()
        }
        check(registry.value.size < LIMIT) { "Close a session before opening another (limit: $LIMIT)" }
        val number = (sequence[environmentId] ?: 0) + 1
        val session = TerminalSession("$title $number", environmentId, mode, taskToken != null)
        if (taskToken != null) jobs[session.id] = taskToken.copyOf()
        sequence[environmentId] = number
        registry.value += session
        session.start(transport ?: { PtyTransport.open(spec) })
        return session
    }

    fun archive(id: String, archived: Boolean) {
        registry.value.firstOrNull { it.id == id && it.status.value != SessionStatus.Closing }?.archived = archived
    }

    fun remove(id: String) {
        val target = registry.value.firstOrNull { it.id == id } ?: return
        if (!closing.add(id)) return
        target.closeWhenReaped {
            registry.value = registry.value - target
            jobs.remove(id)
            closing.remove(id)
        }
    }

    override fun close() {
        for (session in registry.value) remove(session.id)
    }

    companion object { const val LIMIT = 12 }
}
