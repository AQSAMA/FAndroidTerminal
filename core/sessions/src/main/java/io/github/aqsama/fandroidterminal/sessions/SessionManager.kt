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
    private val registry = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = registry.asStateFlow()

    fun create(
        environmentId: String? = null,
        title: String = "Shell",
        spec: ShellSpec = AndroidShell.specification(context.filesDir, context.cacheDir),
        mode: ExecutionMode = if (environmentId == null) ExecutionMode.Android else ExecutionMode.PRoot,
        transport: (suspend () -> SessionTransport)? = null,
    ): TerminalSession {
        check(registry.value.size < LIMIT) { "Close a session before opening another (limit: $LIMIT)" }
        val number = (sequence[environmentId] ?: 0) + 1
        val session = TerminalSession("$title $number", environmentId, mode)
        sequence[environmentId] = number
        registry.value += session
        session.start(transport ?: { PtyTransport.open(spec) })
        return session
    }

    fun archive(id: String, archived: Boolean) {
        registry.value.firstOrNull { it.id == id }?.archived = archived
    }

    fun remove(id: String) {
        val previous = registry.value
        val target = previous.firstOrNull { it.id == id } ?: return
        registry.value = previous - target
        target.close()
    }

    override fun close() {
        val previous = registry.value
        registry.value = emptyList()
        previous.forEach(TerminalSession::close)
    }

    companion object { const val LIMIT = 12 }
}
