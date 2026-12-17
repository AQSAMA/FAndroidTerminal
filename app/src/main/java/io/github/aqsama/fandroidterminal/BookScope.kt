// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

/** A non-null scope can deliberately mean Android (rather than inheriting the selected tab). */
internal data class BookScope(val guest: String?, val directory: String? = null) {
    override fun toString() = "BookScope(redacted)"
}

internal fun BookCell.scopeKey() = BookScope(guest, if (guest == null) null else directory ?: "/root")

/** Do not guess a replacement for an invalid project folder, including an Android
 * request carrying a Linux path. This check is repeated at the launch boundary. */
internal fun validProjectFolder(guest: String?, folder: String?): Boolean =
    if (guest == null) folder == null else !guest.isBlank() && folder != null &&
        validCellArgument(folder) && io.github.aqsama.fandroidterminal.runtime.linux.LinuxLaunch.privateFolder(folder)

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
    else controller.open(guest, if (guest == null) null else directory ?: "/root", project = guest != null)
}

/** Never trade a finished console for an unrelated existing editor,
 * recovery prompt or operation. Opening the Files destination normally
 * remains possible but must preserve all of those pre-existing states. */
internal fun EditorDraft.canAcceptBookFolder(directory: String?, busy: Boolean): Boolean =
    !busy && canStartLiveDraft && recovery?.protectsGuest != true &&
        files.details == null && files.usage == null && files.androidCopy == null && files.review == null &&
        files.liveEditorRequest == null &&
        io.github.aqsama.fandroidterminal.runtime.linux.LinuxLaunch.privateFolder(directory ?: "/root")

internal fun openBookFiles(
    controller: WorkspaceController, workspace: WorkspaceState, service: TerminalService,
    guest: String, directory: String?, spot: PatchSpot? = null, openLine: Boolean = false,
) {
    val folder = directory ?: "/root"
    val draft = workspace.draft(guest)
    if (draft.canAcceptBookFolder(folder, busy = false)) {
        draft.files.reviewedFolder = if (spot != null || openLine) folder else null
        draft.files.revision++
        draft.files.spot = spot?.takeIf { it.folder == folder }
        draft.directory = folder
        draft.previewDirectory = folder
        draft.files.openLive(LiveFilesLocation(guest, service.sessions.generation, folder, false))
        // This is a single foreground request at the named file confirmation.
        // Never retry when an owner releases, on a new screen or after a rotation.
        if (openLine && spot != null && spot === draft.files.spot &&
            service.sessions.sessions.value.none { it.environmentId == guest }) {
            GuestFileWork(service, guest, draft).openReviewedSpot(spot)
        }
    }
    controller.navigator.push(Screen.Files(guest))
}
