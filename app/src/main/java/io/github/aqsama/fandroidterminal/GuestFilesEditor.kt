// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuestFilesEditor(
    draft: EditorDraft,
    busy: String? = null,
    problem: String? = null,
    notice: String? = null,
    owners: Int = 0,
    browse: (() -> Unit)? = null,
    manage: () -> Unit = {},
    terminal: () -> Unit = {},
    pathInfo: () -> Unit = {},
    save: () -> Unit = {},
    copy: () -> Unit = {},
    close: () -> Unit = {},
    active: Boolean = true,
    reload: (() -> Unit)? = null,
    androidCopy: ((LiveDraftCopySource) -> Unit)? = null,
    compare: (() -> Unit)? = null,
    guest: String? = null,
    pinForLater: (() -> Unit)? = null,
    continueInTerminal: (() -> Unit)? = null,
    checkAgainstLinux: (() -> Unit)? = null,
) {
    val path = draft.path ?: return
    val filename = remember(path) { draftDisplayPath(path.substringAfterLast('/')) }
    val state = draft.files
    val copyingToAndroid = state.androidCopy != null
    val writable = active && owners == 0 && busy == null && state.running == null && !copyingToAndroid
    val canReviewOwners = active && owners > 0 && !copyingToAndroid && state.running == null &&
        state.form == null && state.details == null && state.picker == null && state.review == null
    val identity = state.editorIdentity
    var validation by remember(identity) { mutableStateOf<Int?>(null) }
    val rendered = draft.text
    fun stillShowingDraft() = state.editorIdentity === identity && draft.path == path && draft.text == rendered
    fun reviewOwners(action: () -> Unit = manage) {
        if (canReviewOwners && stillShowingDraft() && state.androidCopy == null && state.form == null &&
            state.running == null && state.details == null && state.picker == null && state.review == null &&
            !state.browsingLiveWithDraft) action()
    }
    val canCopyToAndroid = active && !copyingToAndroid && state.running == null && state.picker == null && state.form == null
    fun requestAndroidCopy() {
        if (canCopyToAndroid) androidCopy?.invoke(LiveDraftCopySource(identity, path, rendered))
    }
    val review = state.review
    val reviewing = review != null && owners == 0 && review.source.matches(draft)
    LaunchedEffect(review, reviewing) {
        if (!reviewing && state.review === review) state.review = null
    }
    val ready = writable && state.form == null && state.details == null
    fun stillCurrent() = ready && stillShowingDraft() && state.review === review && state.running == null && state.form == null
    val canSaveOriginal = ready && review == null && !state.conflict && draft.dirty
    fun saveOriginal() {
        if (canSaveOriginal && stillCurrent()) save()
    }
    var confirmReload by remember(identity, rendered, ready, review) { mutableStateOf(false) }
    fun requestReload() {
        if (!stillCurrent() || reload == null) return
        when {
            reviewing -> confirmReload = true
            draft.dirty || state.conflict -> compare?.invoke()
            else -> reload()
        }
    }
    if (confirmReload && reviewing && ready && reload != null) {
        AlertDialog(onDismissRequest = { confirmReload = false },
            title = { Text(stringResource(R.string.live_draft_reload)) },
            text = { Text(stringResource(R.string.conflict_confirm_reload), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReload = false
                    if (stillCurrent()) reload()
                }) { Text(stringResource(R.string.live_draft_reload)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReload = false }) { Text(stringResource(R.string.cancel_label)) }
            })
    }
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(active && reviewing && state.form == null) {
            if (state.running == null && state.review === review) state.review = null
        }
    }
    if (reviewing && review != null) {
        key(review) {
            DraftReviewPanel(review, state.conflict, busy, problem, notice,
                enabled = ready, canReturn = active && state.running == null,
                dismiss = { if (state.running == null && state.review === review) state.review = null },
                refresh = { if (stillCurrent()) compare?.invoke() },
                saveCopy = { if (stillCurrent()) copy() }, reload = ::requestReload,
                useMerge = { preview -> if (stillCurrent()) review.useMerge(draft, preview) })
        }
        return
    }
    val bytes = remember(rendered) { rendered.toByteArray().size }
    // Only in-memory offsets and the activity-owned draft survive recreation. Never put the
    // megabyte-sized document, a page or clipboard contents in a saved-state Bundle.
    val pages = remember(path, rendered) { draftPages(rendered) }
    val pageIndex = state.page.coerceIn(0, pages.lastIndex)
    val page = pages[pageIndex]
    var cursor by remember(identity, pageIndex, draft.baseline) { mutableStateOf(TextFieldValue(page.slice(rendered),
        TextRange(state.offset.coerceIn(0, page.end - page.start)))) }
    val code = remember(page, rendered) { page.slice(rendered) }
    val origin = remember(identity, page.start, draft.baseline) { PageOrigin(rendered, page.start) }
    val value = if (cursor.text == code) cursor else TextFieldValue(code, TextRange(state.offset.coerceIn(0, code.length)))
    fun changePage(index: Int) {
        state.page = index
        state.offset = 0
    }
    // A disposed split pane must not send a final IME update into its replacement.
    // A merge and its Undo deliberately keep the recovery identity. The
    // Linux baseline still distinguishes a late IME callback from a new edit.
    val original = draft.baseline
    val input = remember(identity, pageIndex, active, original) { DraftInput(active) }
    DisposableEffect(input) { onDispose { input.active = false } }
    fun edit(next: TextFieldValue) {
        if (!input.active || state.editorIdentity !== identity || original != draft.baseline ||
            state.running != null || state.androidCopy != null ||
            state.review != null || state.form != null || draft.path != path) return
        // Two IME edits may land before recomposition. The page offsets belong to the
        // immutable source that the editor displayed, not the preceding callback's draft.
        if (next.text != cursor.text || cursor.text != code) {
            val updated = page.replace(rendered, next.text)
            validation = when {
                '\u0000' in next.text || !Charsets.UTF_8.newEncoder().canEncode(next.text) -> R.string.ff_invalid_text
                updated.length > MAX_DRAFT_BYTES || updated.toByteArray().size > MAX_DRAFT_BYTES -> R.string.editor_size_limit
                else -> null
            }
            if (validation != null) return
            if (draft.text != updated) {
                state.androidCopyFeedback = null
                state.mergeUndo = null
            }
            draft.text = updated
            draft.recovery?.changed(draft)
            state.notice = null
            val position = page.start + next.selection.end
            val changed = draftPages(updated)
            state.page = caretPage(changed, pageIndex, position)
            state.offset = position - changed[state.page].start
        } else state.offset = next.selection.end
        cursor = next
    }
    Column(Modifier.widthIn(max = 920.dp).fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 4.dp)
        .onPreviewKeyEvent {
            if (it.isCtrlPressed && it.key == Key.S && it.type == KeyEventType.KeyDown) {
                // A blocked shortcut opens the same review as the button. It never queues a
                // save, stops sessions or spends a keystroke on a different editor.
                if (it.nativeKeyEvent.repeatCount == 0 && draft.dirty) when {
                    owners > 0 -> reviewOwners()
                    state.conflict -> if (stillCurrent()) compare?.invoke()
                    else -> saveOriginal()
                }
                true
            } else false
        }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RowIcon(R.drawable.ic_commands)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(filename, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr), fontFamily = FontFamily.Monospace)
                Text(stringResource(when {
                    draft.dirty -> R.string.draft_pending
                    state.conflict -> R.string.live_draft_conflict_label
                    owners > 0 -> R.string.draft_unedited
                    else -> R.string.ff_clean
                }), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = when {
                        state.conflict -> MaterialTheme.colorScheme.error
                        draft.dirty -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }, enabled = active && !copyingToAndroid) {
                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.file_actions_a11y, ltr(filename)))
                }
                DropdownMenu(menu, { menu = false }) {
                    if (pages.size > 1) {
                        ActionMenuItem(stringResource(R.string.ff_prev), R.drawable.ic_key_left, pageIndex > 0) {
                            menu = false; changePage(pageIndex - 1)
                        }
                        ActionMenuItem(stringResource(R.string.ff_next), R.drawable.ic_key_right, pageIndex < pages.lastIndex) {
                            menu = false; changePage(pageIndex + 1)
                        }
                    }
                    if (owners == 0) ActionMenuItem(stringResource(R.string.ff_save_copy), R.drawable.ic_copy, ready) {
                        menu = false
                        if (stillCurrent()) copy()
                    }
                    if (owners == 0 && compare != null) ActionMenuItem(stringResource(R.string.conflict_compare), R.drawable.ic_file, ready) {
                        menu = false
                        if (stillCurrent()) compare()
                    }
                    if (owners == 0 && reload != null && !draft.dirty && !state.conflict) ActionMenuItem(stringResource(R.string.live_draft_reload), R.drawable.ic_refresh, ready) {
                        menu = false
                        requestReload()
                    }
                    ActionMenuItem(stringResource(R.string.full_path), R.drawable.ic_info) { menu = false; pathInfo() }
                    if (owners > 0) {
                        if (browse != null) ActionMenuItem(stringResource(R.string.live_browse), R.drawable.ic_files) {
                            menu = false; browse()
                        }
                        ActionMenuItem(stringResource(R.string.return_to_terminal), R.drawable.ic_terminal) { menu = false; terminal() }
                    }
                }
            }
            IconButton(onClick = close, enabled = active && state.running == null && !copyingToAndroid) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_label))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val limit = maxHeight * .46f
            val pager = pages.size > 1 && maxHeight >= 192.dp
            val status = maxHeight >= (if (pager) 340.dp else 240.dp)
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                key(identity, pageIndex) {
                    DraftSourcePane(value, ::edit, !active || state.running != null || copyingToAndroid,
                        origin, filename, bytes, status, Modifier.fillMaxWidth().weight(1f))
                }
                if (pager) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { changePage(pageIndex - 1) }, enabled = pageIndex > 0) {
                                Icon(painterResource(R.drawable.ic_key_left), stringResource(R.string.ff_prev))
                            }
                            Text(stringResource(R.string.ff_page, pageIndex + 1, pages.size),
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            IconButton(onClick = { changePage(pageIndex + 1) }, enabled = pageIndex < pages.lastIndex) {
                                Icon(painterResource(R.drawable.ic_key_right), stringResource(R.string.ff_next))
                            }
                        }
                    }
                }
                val actions = key(identity, owners > 0, state.conflict, validation, problem, state.androidCopyFeedback) {
                    rememberScrollState()
                }
                Column(Modifier.fillMaxWidth().heightIn(max = limit).verticalScroll(actions),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    validation?.let { FileFeedback(stringResource(it), true, { validation = null }) }
                    if (!copyingToAndroid) state.androidCopyFeedback?.let {
                        FileFeedback(stringResource(it), error = it != R.string.live_draft_android_saved,
                            action = { state.androidCopyFeedback = null })
                    }
                    if (notice != null && busy == null && owners == 0) FileFeedback(notice, action = { state.notice = null }, actionText = R.string.editor_dismiss_message)
                    if (copyingToAndroid) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        SettingsHint(stringResource(R.string.live_draft_android_copying))
                    } else if (owners > 0) {
                        if (checkAgainstLinux != null) {
                            Button(onClick = { reviewOwners(checkAgainstLinux) },
                                enabled = canReviewOwners && busy == null, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.readback_action))
                            }
                        }
                        if (continueInTerminal != null) {
                            FilledTonalButton(onClick = { reviewOwners(continueInTerminal) }, enabled = canReviewOwners,
                                modifier = Modifier.fillMaxWidth()) {
                                Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.courier_action))
                            }
                            Text(stringResource(R.string.courier_action_hint), style = MaterialTheme.typography.bodySmall)
                            if (problem != null) FileFeedback(problem, error = true)
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { reviewOwners() }, enabled = canReviewOwners,
                                modifier = Modifier.weight(1f), contentPadding = PaddingValues(12.dp, 8.dp)) {
                                Text(reviewSessionLabel(owners))
                            }
                            if (androidCopy != null) FilledTonalButton(onClick = ::requestAndroidCopy,
                                enabled = canCopyToAndroid, modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(12.dp, 8.dp)) {
                                Text(stringResource(R.string.live_draft_android_copy))
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsHint(stringResource(if (androidCopy == null) R.string.live_draft_memory
                                else R.string.live_draft_android_policy), Modifier.widthIn(min = 150.dp)
                                .weight(1f).align(Alignment.CenterVertically))
                            if (pinForLater != null) TextButton(onClick = { reviewOwners(pinForLater) },
                                enabled = canReviewOwners) {
                                Icon(painterResource(R.drawable.ic_bell), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.project_editor_later))
                            }
                        }
                    } else if (busy != null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        SettingsHint(busy)
                    } else {
                        MergeUndoBar(draft, enabled = ready)
                        if (problem != null || state.conflict) {
                            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                                Text(problem ?: stringResource(R.string.conflict_detected),
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.conflict) {
                                if (compare != null) Button(onClick = { if (stillCurrent()) compare() },
                                    enabled = ready, modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.conflict_compare))
                                }
                            } else Button(onClick = ::saveOriginal, enabled = canSaveOriginal, modifier = Modifier.weight(1f)) {
                                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.draft_save_linux))
                            }
                            if (state.conflict || problem != null) FilledTonalButton(onClick = {
                                if (stillCurrent()) copy()
                            }, enabled = ready, modifier = Modifier.weight(1f)) {
                                Text(stringResource(if (state.conflict) R.string.conflict_keep_both else R.string.ff_save_copy))
                            }
                            if (!state.conflict && compare != null && draft.dirty) TextButton(onClick = { if (stillCurrent()) compare() }, enabled = ready) {
                                Text(stringResource(R.string.conflict_compare))
                            }
                        }
                    }
                    if (!copyingToAndroid && busy == null) RecoveryControls(draft, active && state.running == null, guest)
                }
            }
        }
    }
}

private class DraftInput(var active: Boolean)

/** A guest filename must not reorder a confirmation or disguise its extension. Display only;
 * writes and ownership comparisons still use the original path byte for byte. */
internal fun draftDisplayPath(path: String): String = buildString {
    path.codePoints().forEachOrdered { point ->
        when (Character.getType(point).toByte()) {
            Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR, Character.SURROGATE ->
                append("⟨U+").append(point.toString(16).uppercase().padStart(4, '0')).append('⟩')
            else -> appendCodePoint(point)
        }
    }
}
