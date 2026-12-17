// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.SharedWorkspace
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.sessions.ExecutionAccess
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A regular + never silently reuses an earlier elevated authorization. A provider must
 * be explicitly chosen for each elevated session, even if the active tab uses it. */
internal data class SessionLaunch(
    val environmentId: String?,
    val mode: ExecutionMode = if (environmentId == null) ExecutionMode.Android else ExecutionMode.PRoot,
    val directory: String? = null,
    val launcher: CliLauncher? = null,
    val project: Boolean = false,
) {
    init {
        require(mode.linux == (environmentId != null))
        require(!project || mode == ExecutionMode.PRoot && launcher == null && validProjectFolder(environmentId, directory))
        require(launcher == null || (launcher.environmentId == environmentId && mode == ExecutionMode.PRoot))
    }
}

/** Only IDs, not a pending command or credentials, can outlive the creating composition. */
internal data class LaunchResult(
    val generation: String, val origin: Screen, val previousSelection: String?,
    val id: String? = null, val error: String? = null,
) {
    fun mayFocus(route: Screen, selected: String?): Boolean =
        route == origin && (selected == previousSelection || selected == id || selected == null)
}

/**
 * All launch paths share a single two-phase admission contract. Filesystem or provider work
 * can suspend for a long time. The final ownership check, service start and session insertion
 * are one contiguous operation on the main dispatcher, with no suspension between them.
 */
internal class SessionAdmission(
    private val context: Context, private val owner: TerminalService,
    private val stillBound: () -> Boolean,
) {
    private val ticket = owner.launchGeneration

    private fun validate(request: SessionLaunch) {
        if (ticket != owner.launchGeneration || !stillBound()) throw CancellationException("Session owner changed")
        val sessions = owner.sessions.sessions.value
        check(sessions.size < SESSION_LIMIT) { context.getString(R.string.session_limit_reached, SESSION_LIMIT) }
        val id = request.environmentId ?: return
        check(owner.environments.canLaunch(id)) { context.getString(R.string.environment_busy) }
        val chroot = request.mode == ExecutionMode.Chroot
        check(sessions.none { it.environmentId == id && (it.mode == ExecutionMode.Chroot) != chroot }) {
            context.getString(R.string.chroot_switch_blocked)
        }
    }

    suspend fun create(request: SessionLaunch, cell: NotebookCellCommand? = null): TerminalSession {
        currentCoroutineContext().ensureActive()
        validate(request)
        val id = request.environmentId
        val mode = request.mode
        val prepared: () -> TerminalSession = when {
            cell != null -> {
                require(request.launcher == null && !mode.needsProvider)
                val spec = if (id == null) {
                    require(request.directory == null)
                    withContext(Dispatchers.IO) { cell.android(context.filesDir, context.cacheDir) }
                } else owner.environments.launcherSpecification(cell.linux(id, request.directory), project = true)
                val token = withContext(Dispatchers.Default) { cell.taskToken(id, request.directory) }
                fun(): TerminalSession = owner.sessions.create(id, "Runbook", spec, mode, taskToken = token)
            }
            request.launcher != null -> {
                val launcher = request.launcher
                val spec = owner.environments.launcherSpecification(launcher)
                fun(): TerminalSession = owner.sessions.create(id, launcher.name, spec, mode)
            }
            id != null -> {
                val spec = owner.environments.specification(id, request.directory, mode == ExecutionMode.Chroot, request.project)
                fun(): TerminalSession = owner.sessions.create(id, "Terminal", spec, mode)
            }
            mode == ExecutionMode.Shizuku -> {
                val access = ExecutionAccess(context)
                val uid = access.requestShizukuUid()
                val shared = SharedWorkspace(context).mountFor(null)?.takeIf { it.start }?.folder?.path
                fun(): TerminalSession = owner.sessions.create(mode = mode, transport = {
                    // Never re-prompt from the service or accept a different provider after admission.
                    access.shizukuTransport(shared, uid).first
                }).also { it.executionIdentity = "Android · Shizuku · UID $uid" }
            }
            else -> {
                val spec = ExecutionAccess(context).androidSpec(mode, SharedWorkspace(context))
                fun(): TerminalSession = owner.sessions.create(null, "Shell", spec, mode)
            }
        }
        currentCoroutineContext().ensureActive()
        validate(request)
        TerminalService.ensureStarted(context)
        return prepared()
    }
}


/** Main-thread only. An obsolete permission result cannot complete a later launch. */
internal class LaunchSlot {
    private var owner by mutableStateOf<Any?>(null)
    var result by mutableStateOf<LaunchResult?>(null)
        private set
    val busy get() = owner != null

    private var epoch: Long? = null

    /** A foreground Close all is authoritative even if its provider dialog is still open. */
    fun checkEpoch(value: Long) {
        if (epoch != null && epoch != value) invalidate()
        epoch = value
    }

    fun claim(): Any? {
        if (busy || result != null) return null
        return Any().also { owner = it }
    }

    fun owns(ticket: Any) = owner === ticket

    fun finish(ticket: Any, value: LaunchResult?) {
        if (owns(ticket)) {
            owner = null
            result = value
        }
    }

    fun consume(value: LaunchResult): Boolean {
        if (result !== value) return false
        result = null
        return true
    }

    fun invalidate() {
        owner = null
        result = null
    }
}
