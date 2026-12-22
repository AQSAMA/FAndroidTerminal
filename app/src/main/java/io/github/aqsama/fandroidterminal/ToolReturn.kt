// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Keep the reminder on its editor even if the one terminal shortcut is
 * later used for a different tool. Never retain a callback to a write. */
internal fun WorkspaceState.pinDraft(id: String, editor: Any): Boolean {
    val draft = draft(id)
    if (!draft.dirty || draft.files.editorIdentity !== editor || draft.files.browsingLiveWithDraft ||
        draft.files.running != null || draft.files.androidCopy != null || draft.files.form != null) return false
    val previous = returnPoint
    val target = ToolReturn.from(Screen.Files(id), id, this, reminder = true) ?: return false
    if (target.draftFor(this) !== draft) return false
    draft.files.reviewPinned = true
    if (previous == null || previous.expired(this) || previous.draftFor(this) === draft) returnPoint = target
    return true
}

internal fun WorkspaceState.clearReturn(target: ToolReturn) {
    if (returnPoint !== target) return
    target.draftFor(this)?.files?.reviewPinned = false
    returnPoint = null
}

internal fun WorkspaceState.canPinDraft(id: String): Boolean =
    draft(id).let { it.dirty && !it.files.browsingLiveWithDraft }

/** A place, not a deferred command. Nothing is executed, installed, closed or written automatically. */
@ConsistentCopyVisibility
internal data class ToolReturn private constructor(
    val id: String, val screen: Screen, private val editor: Any?, private val reminder: Boolean,
) {
    // A pin holds the opaque editor identity, never the filename, text or a pending save.
    // Reopening the same path is a different draft, even within the same guest.
    fun draftFor(workspace: WorkspaceState): EditorDraft? {
        if (editor == null || screen !is Screen.Files || screen.id != id) return null
        return workspace.draft(id).takeIf { it.files.editorIdentity === editor && it.path != null }
    }

    fun expired(workspace: WorkspaceState): Boolean {
        if (editor == null) return false
        val draft = draftFor(workspace) ?: return true
        return reminder && (!draft.dirty || !draft.files.reviewPinned)
    }

    fun prepareOpen(workspace: WorkspaceState): Boolean {
        if (editor == null) return true
        if (expired(workspace)) return false
        val draft = draftFor(workspace) ?: return false
        draft.files.browsingLiveWithDraft = false
        return true
    }

    /** The split pane is destroyed when its last terminal goes away. */
    fun afterReview(fromSplit: Boolean, ownerCount: Int, current: Screen): Screen.Files? =
        (screen as? Screen.Files)?.takeIf { fromSplit && ownerCount == 0 && current == Screen.Terminal }

    companion object {
        fun from(
            source: Screen, id: String?, workspace: WorkspaceState? = null, reminder: Boolean = false,
            keepPackageScope: Boolean = false,
        ): ToolReturn? {
            if (id == null) return null
            val destination = when (source) {
                is Screen.Files -> source.takeIf { it.id == id }
                is Screen.Environment -> source.takeIf { it.id == id }
                is Screen.Packages -> if (keepPackageScope) {
                    // Scope identifies the original basket; id still identifies the session owner.
                    source.takeIf { it.environmentId == null || it.environmentId == id }
                } else source.copy(environmentId = id)
                Screen.Environments -> Screen.Environments
                else -> null
            }
            if (destination == null) return null
            val editor = if (destination is Screen.Files) workspace?.draft(id)?.takeIf {
                it.path != null && !it.files.browsingLiveWithDraft
            }?.files?.editorIdentity else null
            return ToolReturn(id, destination, editor, reminder)
        }
    }
}

@Composable
internal fun OwnerSheetContent(
    guest: String, entries: List<SessionListEntry>, selected: String?, target: ToolReturn?,
    dismiss: () -> Unit, select: (String) -> Unit, action: (String, String) -> Unit,
    postpone: () -> Unit, requestClose: () -> Unit, backToFiles: (() -> Unit)? = null,
    editInTerminal: (() -> Unit)? = null, reviewingAppEditor: Boolean = false,
    draftName: String? = null, dirtyDraft: Boolean = reviewingAppEditor,
) {
    val liveFiles = target?.screen is Screen.Files && backToFiles != null && entries.isNotEmpty() &&
        entries.all { it.mode == ExecutionMode.PRoot }
    val editing = target?.screen is Screen.Files && reviewingAppEditor
    var exclusive by remember(target, liveFiles, editing) { mutableStateOf(editing) }
    val draftTitle = if (editing) stringResource(if (dirtyDraft) R.string.draft_pending else R.string.draft_unedited) else null
    val file = draftName?.let { ltr(draftDisplayPath(it)) }
    if (target?.screen is Screen.Packages && entries.isEmpty()) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader(guest, dismiss)
            Text(stringResource(R.string.no_owned_sessions))
            Button(onClick = dismiss, Modifier.fillMaxWidth()) { Text(stringResource(R.string.project_packages_back)) }
        }
        return
    }
    if (draftTitle != null && entries.isEmpty() && backToFiles != null) {
        // Returning only reveals the editor. The user still reviews and saves through its lease.
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader(draftTitle, dismiss)
            Text(if (file != null) stringResource(R.string.draft_location, file, guest) else guest,
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(if (dirtyDraft) R.string.draft_review_done else R.string.no_owned_sessions))
            Button(onClick = backToFiles, Modifier.fillMaxWidth()) { Text(stringResource(R.string.live_return_draft)) }
        }
        return
    }
    // Do not put destructive controls in the default path to a safe file edit.
    if (liveFiles && !exclusive) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader(guest, dismiss)
            Text(stringResource(R.string.wb_live_head), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(if (editInTerminal != null) R.string.wb_live_hint else R.string.wb_choose_hint),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = editInTerminal ?: requireNotNull(backToFiles), Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(painterResource(if (editInTerminal != null) R.drawable.ic_edit else R.drawable.ic_files),
                    null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (editInTerminal != null) R.string.live_context_edit_terminal else R.string.wb_choose_file))
            }
            HorizontalDivider()
            StudioAction(R.drawable.ic_keyboard, stringResource(R.string.wb_use_app),
                detail = stringResource(R.string.wb_needs_exclusive)) { exclusive = true }
            TextButton(onClick = postpone, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.folio_remind_files))
            }
        }
        return
    }
    val title = if (entries.isEmpty()) null else when (target?.screen) {
        is Screen.Files -> draftTitle ?: stringResource(R.string.live_context_edit_files)
        is Screen.Packages -> stringResource(R.string.live_context_manage_packages)
        is Screen.Environment -> stringResource(R.string.live_context_save_guest)
        else -> null
    }
    val blocker = title?.let {
        val count = stringResource(R.string.live_context_blocker_location, closeCount(entries.size), guest)
        if (editing && file != null) stringResource(R.string.draft_location, file, count) else count
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
        SessionRecoveryList(guest, entries, selected, dismiss, select, action,
            Modifier.weight(1f, fill = false), title = title, blocker = blocker,
            explanation = when {
                editing -> stringResource(R.string.draft_review_help)
                target?.screen is Screen.Files -> stringResource(R.string.wb_exclusive_hint)
                else -> null
            })
        if (entries.isNotEmpty()) {
            HorizontalDivider()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if ((editing || liveFiles) && backToFiles != null) {
                    Button(onClick = backToFiles, Modifier.fillMaxWidth()) {
                        Icon(painterResource(if (editing) R.drawable.ic_edit else R.drawable.ic_files), null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (editing) R.string.live_return_draft else R.string.folio_back_files))
                    }
                    TextButton(onClick = postpone, Modifier.fillMaxWidth()) {
                        Text(stringResource(if (editing) R.string.draft_pin else R.string.folio_remind_files))
                    }
                } else if (target != null) {
                    Button(onClick = postpone, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.studio_keep_running))
                    }
                    Text(stringResource(R.string.live_context_return_shortcut, target.destinationLabel()),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (entries.size > 1) TextButton(onClick = requestClose, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.close_all_sessions, entries.size))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolReturnBanner(
    guest: String, target: ToolReturn, blockers: Int, operation: Boolean, open: () -> Unit, dismiss: () -> Unit,
    workspace: WorkspaceState? = null,
) {
    if (workspace != null && target.expired(workspace)) {
        LaunchedEffect(target) { if (workspace.returnPoint === target && target.expired(workspace)) dismiss() }
        return
    }
    // Do not shrink or redirect an active terminal when a background task finishes.
    if (WindowInsets.isImeVisible) return
    val draft = workspace?.let(target::draftFor)
    val name = draft?.path?.substringAfterLast('/')?.let(::draftDisplayPath)
    val pending = operation || draft?.files?.let {
        it.running != null || it.androidCopy != null || it.form != null || it.review != null
    } == true
    val ready = blockers == 0 && !pending
    val combined = target.screen is Screen.Packages && target.screen.environmentId == null
    val scope = if (combined) stringResource(R.string.routes_all_integrated) else guest
    val detail = when {
        blockers > 0 -> stringResource(R.string.live_context_blocker_location, closeCount(blockers), guest)
        pending -> stringResource(R.string.studio_pending_work, guest)
        draft != null -> guest
        combined -> stringResource(R.string.patch_recheck_packages)
        else -> stringResource(R.string.studio_ready)
    }
    val label = when {
        name != null && ready && draft.dirty && !draft.files.conflict -> stringResource(R.string.draft_finish, ltr(name))
        name != null -> stringResource(R.string.draft_back_named, ltr(name))
        combined || ready -> stringResource(R.string.studio_open_destination, scope, target.destinationLabel())
        else -> stringResource(R.string.studio_return, target.destinationLabel())
    }
    val scheme = MaterialTheme.colorScheme
    Surface(color = if (ready) scheme.secondaryContainer else scheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable {
                if (workspace == null || (workspace.returnPoint === target && target.prepareOpen(workspace))) open()
            }.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(target.screen.iconRes), null, Modifier.size(20.dp))
                Column(Modifier.weight(1f).padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp))
            }
            IconButton(onClick = dismiss) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.studio_clear_return))
            }
        }
    }
}

@Composable
private fun closeCount(count: Int) = pluralStringResource(R.plurals.live_context_blocker_count, count, count)

@Composable
private fun ToolReturn.destinationLabel() = stringResource(
    if (screen is Screen.Environment) R.string.live_context_guest_settings else screen.titleRes,
)
