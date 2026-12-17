// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.*
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Modal surfaces above the workspace. Only one is shown at a time. */
sealed interface Overlay {
    data class ReturnOwner(val guestId: String) : Overlay
    data class Commands(val sessionId: String?) : Overlay
    data class ComposeCommand(val sessionId: String) : Overlay
    data class Close(val sessionId: String) : Overlay
    data class Rename(val sessionId: String) : Overlay
    /** Sessions that hold an environment's files or settings lock. */
    data class Owners(
        val environmentId: String?, val fromFiles: Boolean = false, val packageQuery: String? = null,
        val keepPackageScope: Boolean = false,
    ) : Overlay
    /** Text waiting for confirmation before it reaches a terminal. */
    data class Send(
        val owner: TerminalSession, val text: String, val run: Boolean, val fromDraft: Boolean, val path: Boolean = false,
    ) : Overlay {
        val sessionId = owner.id
        init { require(!path || !run && !fromDraft) }
    }
    data object Licenses : Overlay
    /** A link tapped in terminal output; never opened without confirmation. */
    data class OpenLink(val url: String) : Overlay
}

const val SESSION_LIMIT = 12

/** A remembered guest is not permission to adopt a provider-backed shell after removal. */
internal data class SessionScope(val guest: String?, val mode: ExecutionMode) {
    fun admits(candidate: String?, authority: ExecutionMode): Boolean =
        !mode.needsProvider && mode == authority && guest == candidate
}

/**
 * Session operations used by every surface (top bar, tabs, drawer, environments). The service owns
 * the sessions; this controller only chooses which one is shown and asks the service for new ones.
 */
@Stable
class WorkspaceController(
    private val context: Context,
    private val scope: CoroutineScope,
    val preferences: Preferences,
    val navigator: Navigator,
    private val state: WorkspaceState,
) {
    var service by mutableStateOf<TerminalService?>(null)
    var selectedId: String?
        get() = state.selectedSessionId
        set(value) {
            session(value)?.let { state.lastOwner = SessionScope(it.environmentId, it.mode) }
            state.selectedSessionId = value
        }
    var overlay by mutableStateOf<Overlay?>(null)
    var error by mutableStateOf<String?>(null)
    /** Incremented to ask the phone drawer to open (the drawer state lives in the shell). */
    var drawerRequests by mutableIntStateOf(0)

    private val resources get() = context.resources
    private val sessionList get() = service?.sessions?.sessions?.value.orEmpty()

    fun session(id: String?) = sessionList.firstOrNull { it.id == id }

    /** A directory handoff selects the notebook scope only. No shell, command
     * or document is opened, and no command is transferred across projects. */
    internal fun openProject(owner: TerminalService, origin: Screen, guest: String, folder: String) {
        if (navigator.current != origin || service !== owner || overlay != null ||
            !state.ownsGeneration(owner.sessions.generation)) return
        val ready = owner.environments.environments.value.any { it.id == guest && it.ready }
        if (!ready || !validProjectFolder(guest, folder)) {
            error = resources.getString(if (ready) R.string.book_long_path else R.string.book_missing)
            return
        }
        val target = BookCell(resources.getString(R.string.book_new_title), guest = guest, directory = folder)
        if (!state.runbook.switchProject(target)) {
            error = resources.getString(R.string.book_draft_limit)
            return
        }
        navigator.push(Screen.Runbook)
    }

    /** Only an explicit selection can activate a privileged session. After a removal
     * prefer a running peer in the same ordinary scope. Otherwise show the picker. */
    fun selected(sessions: List<TerminalSession>): TerminalSession? {
        val previous = sessions.firstOrNull { it.id == selectedId }
        if (previous != null && !previous.archived) return previous
        if (state.launchSlot.busy || state.launchSlot.result != null) return null
        val scope = previous?.let { SessionScope(it.environmentId, it.mode) } ?: state.lastOwner
        fun eligible(candidate: TerminalSession) = !candidate.archived && !candidate.mode.needsProvider &&
            (scope == null || scope.admits(candidate.environmentId, candidate.mode))
        return sessions.lastOrNull { eligible(it) && it.status.value == SessionStatus.Running }
            ?: sessions.lastOrNull(::eligible)
    }

    fun environmentName(session: TerminalSession): String =
        service?.environments?.environments?.value?.firstOrNull { it.id == session.environmentId }?.name
            ?: if (session.environmentId == null) resources.getString(R.string.android_shell) else "Linux"

    fun identity(session: TerminalSession) = resources.getString(R.string.session_identity, session.title, environmentName(session))

    fun select(session: TerminalSession) {
        archive(session, false)
        selectedId = session.id
        overlay = null
        navigator.home()
    }

    /** A callback from an old input view cannot acquire the replacement session. */
    fun acceptsInput(source: TerminalSession): Boolean =
        overlay == null && navigator.current == Screen.Terminal && !source.archived &&
            selected(sessionList) === source && source.status.value == SessionStatus.Running

    fun cycle(source: TerminalSession, step: Int) {
        if (!acceptsInput(source) || source.mode.needsProvider) return
        val peers = sessionList.filter {
            it.environmentId == source.environmentId && it.mode == source.mode &&
                !it.archived && it.status.value == SessionStatus.Running
        }
        val index = peers.indexOfFirst { it === source }
        if (index >= 0 && peers.size > 1) {
            val next = peers[Math.floorMod(index + step % peers.size, peers.size)]
            state.runbook.keepConsole(next.id)
            selectedId = next.id
        }
    }

    /** Shortcut opens a sandboxed session. Elevated modes require an explicit chooser action. */
    fun open(environmentId: String?, directory: String? = null, mode: ExecutionMode? = null, project: Boolean = false) {
        if (environmentId != null && (mode == null || mode == ExecutionMode.PRoot) &&
            sessionList.any { it.environmentId == environmentId && it.mode == ExecutionMode.Chroot }) {
            overlay = Overlay.Owners(environmentId)
            return
        }
        val request = if (mode == null) SessionLaunch(environmentId, directory = directory, project = project)
            else SessionLaunch(environmentId, mode, directory, project = project)
        submit(request)
    }

    fun launch(launcher: CliLauncher) = submit(SessionLaunch(launcher.environmentId, launcher = launcher))

    private fun submit(request: SessionLaunch) {
        val owner = service ?: run { error = resources.getString(R.string.status_starting); return }
        val slot = state.launchSlot
        slot.checkEpoch(owner.launchGeneration)
        if (slot.busy) return
        if (sessionList.size >= SESSION_LIMIT) {
            error = resources.getString(R.string.session_limit_reached, SESSION_LIMIT)
            drawerRequests++
            return
        }
        val origin = LaunchResult(owner.sessions.generation, navigator.current, selectedId)
        val token = slot.claim() ?: return
        val admission = SessionAdmission(context, owner) {
            service === owner && slot.owns(token) && state.ownsGeneration(origin.generation)
        }
        scope.launch {
            var outcome: LaunchResult? = null
            try {
                outcome = origin.copy(id = admission.create(request).id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                outcome = origin.copy(error = failure.message ?: resources.getString(R.string.launch_failed_generic))
            } finally {
                slot.finish(token, outcome)
            }
        }
    }

    /** The newly attached UI consumes the result once, after rotation if necessary.
     * A late provider response must not interrupt another command, route or confirmation. */
    internal fun receive(result: LaunchResult) {
        val current = service ?: return
        if (!state.launchSlot.consume(result)) return
        if (current.sessions.generation != result.generation) return
        if (result.error != null) {
            error = result.error
        } else if (overlay == null && result.mayFocus(navigator.current, selectedId)) {
            session(result.id)?.let {
                selectedId = it.id
                error = null
                navigator.home()
            }
        }
    }

    /** A live file preview can return to a visible owner. Never revive, start or send text to a shell here. */
    fun returnFromFiles(environmentId: String) {
        val visible = sessionList.filter {
            !it.archived && it.environmentId == environmentId &&
                it.mode == ExecutionMode.PRoot && it.status.value == SessionStatus.Running
        }
        val owner = visible.firstOrNull { it.id == selectedId } ?: visible.lastOrNull()
        if (owner != null) select(owner) else overlay = Overlay.ReturnOwner(environmentId)
    }

    /** Prefer an existing foreground terminal; do not start another when all are archived. */
    fun resume(environmentId: String?) {
        val rows = sessionList.filter { it.environmentId == environmentId }
        val ordinary = rows.filterNot { it.mode.needsProvider }
        val target = ordinary.lastOrNull { !it.archived && it.status.value == SessionStatus.Running }
            ?: ordinary.lastOrNull { !it.archived } ?: ordinary.lastOrNull()
        when {
            target != null -> select(target)
            rows.isNotEmpty() -> overlay = Overlay.Owners(environmentId)
            else -> open(environmentId)
        }
    }

    fun archive(session: TerminalSession, archived: Boolean) {
        state.runbook.keepConsole(session.id)
        service?.sessions?.archive(session.id, archived)
    }
    fun close(session: TerminalSession) { service?.sessions?.remove(session.id) }

    /** Read plain text only. Never open a provider URI or turn a copied Intent into shell input. */
    fun paste(target: TerminalSession, selection: org.connectbot.terminal.SelectionController? = null) {
        if (!acceptsInput(target)) return
        val item = try {
            context.getSystemService(ClipboardManager::class.java).primaryClip
                ?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        } catch (_: SecurityException) { null }
        val text = item?.text?.toString()
        if (text.isNullOrEmpty()) {
            error = resources.getString(R.string.clipboard_plain_only)
            return
        }
        if (!acceptsInput(target)) return
        when (InputReview.paste(text, preferences.confirmMultilinePaste)) {
            InputReview.Decision.Unsafe -> error = resources.getString(R.string.clipboard_hidden)
            InputReview.Decision.TooLarge -> error = resources.getString(R.string.paste_too_large)
            InputReview.Decision.Confirm -> overlay = Overlay.Send(target, text, run = false, fromDraft = false)
            InputReview.Decision.Direct -> {
                selection?.clearSelection()
                target.emulator.pasteText(text)
            }
        }
    }

    /** Session-bound shortcut, not a prompt inference: do not read a prompt, stage clipboard
     * data or press Enter. This is a paste into a PTY, not a shell execution API. */
    fun offerPath(owner: TerminalSession, guest: String, path: String) {
        if (owner.mode != ExecutionMode.PRoot || owner.environmentId != guest || !acceptsInput(owner)) return
        val argument = InputReview.guestArgument(path)
        if (argument == null) error = resources.getString(R.string.clipboard_hidden)
        else overlay = Overlay.Send(owner, argument, run = false, fromDraft = false, path = true)
    }

    /** Delivers confirmed text; [run] presses Enter after it. */
    fun send(request: Overlay.Send, workspace: WorkspaceState) {
        if (overlay !== request) return
        val destination = session(request.sessionId)
        when {
            InputReview.paste(request.text, false) == InputReview.Decision.Unsafe ->
                error = resources.getString(R.string.clipboard_hidden)
            destination == null || destination !== request.owner || destination.archived ||
                selectedId != destination.id || request.path && navigator.current != Screen.Terminal ->
                error = resources.getString(R.string.session_closed_input)
            destination.status.value != SessionStatus.Running -> error = resources.getString(R.string.session_finished_input)
            else -> {
                destination.emulator.pasteText(request.text)
                if (request.run) destination.emulator.dispatchKey(0, org.connectbot.terminal.VTermKey.ENTER)
                if (request.fromDraft) workspace.command(destination.id).text = ""
            }
        }
        overlay = null
    }
}
