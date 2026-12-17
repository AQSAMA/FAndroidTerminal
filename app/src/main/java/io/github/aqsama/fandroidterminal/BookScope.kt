// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

/** A non-null scope can deliberately mean Android (rather than inheriting the selected tab). */
internal data class BookScope(val guest: String?, val directory: String? = null)

/** Entered names can contain directional controls or collide with other names. Keep the ID
 * visible at the point of review, and isolate the sanitized name for correct RTL layout. */
internal fun bookGuestLabel(guest: LinuxEnvironment, peers: List<LinuxEnvironment>, verifyId: Boolean = true): String {
    val name = buildString {
        guest.name.codePoints().forEachOrdered { point ->
            when (Character.getType(point).toByte()) {
                Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
                Character.PARAGRAPH_SEPARATOR, Character.SURROGATE -> append('�')
                else -> appendCodePoint(point)
            }
        }
    }
    if (!verifyId && guest.name == name && peers.none { it.id != guest.id && it.name.equals(name, ignoreCase = true) }) {
        return "\u2068$name\u2069"
    }
    val prefix = guest.id.take(8)
    val identity = if (peers.any { it.id != guest.id && it.id.startsWith(prefix) }) guest.id else prefix
    return "\u2068$name\u2069 · ${ltr(identity)}"
}

internal fun TerminalSession.isBookShell(guest: String?): Boolean =
    environmentId == guest && !archived && noteOutput == null && status.value == SessionStatus.Running &&
        mode == (if (guest == null) ExecutionMode.Android else ExecutionMode.PRoot)

internal fun bookShellSession(sessions: List<TerminalSession>, guest: String?, preferred: TerminalSession? = null) =
    preferred?.takeIf { it in sessions && it.isBookShell(guest) }
        ?: sessions.lastOrNull { it.isBookShell(guest) }

/** Existing guest shells may have changed folders; only a fresh shell can honor the project path. */
internal fun openBookShell(controller: WorkspaceController, guest: String?, directory: String?) {
    val roster = controller.service?.sessions?.sessions?.value ?: return
    val shell = if (guest == null) bookShellSession(roster, null, controller.selected(roster)) else null
    if (shell != null) controller.select(shell)
    else controller.open(guest, if (guest == null) null else directory ?: "/root")
}

internal fun openBookFiles(
    controller: WorkspaceController, workspace: WorkspaceState, service: TerminalService,
    guest: String, directory: String?,
) {
    val folder = directory ?: "/root"
    val draft = workspace.draft(guest)
    if (draft.canStartLiveDraft && folder.length < 4096 && folder.startsWith('/')) {
        draft.directory = folder
        draft.previewDirectory = folder
        draft.files.openLive(LiveFilesLocation(guest, service.sessions.generation, folder, false))
    }
    controller.navigator.push(Screen.Files(guest))
}
