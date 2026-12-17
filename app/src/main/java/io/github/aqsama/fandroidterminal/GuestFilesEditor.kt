// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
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
    fun reviewOwners() {
        if (canReviewOwners && stillShowingDraft() && state.androidCopy == null && state.form == null &&
            state.running == null && !state.browsingLiveWithDraft) manage()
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
                saveCopy = { if (stillCurrent()) copy() }, reload = ::requestReload)
        }
        return
    }
    val bytes = remember(rendered) { rendered.toByteArray().size }
    // Only in-memory offsets and the activity-owned draft survive recreation. Never put the
    // megabyte-sized document, a page or clipboard contents in a saved-state Bundle.
    val pages = remember(path, rendered) { draftPages(rendered) }
    val pageIndex = state.page.coerceIn(0, pages.lastIndex)
    val page = pages[pageIndex]
    var cursor by remember(identity, pageIndex) { mutableStateOf(TextFieldValue(page.slice(rendered),
        TextRange(state.offset.coerceIn(0, page.end - page.start)))) }
    val code = page.slice(rendered)
    val value = if (cursor.text == code) cursor else TextFieldValue(code, TextRange(state.offset.coerceIn(0, code.length)))
    fun changePage(index: Int) {
        state.page = index
        state.offset = 0
    }
    // A disposed split pane must not send a final IME update into its replacement.
    val input = remember(identity, pageIndex, active) { DraftInput(active) }
    DisposableEffect(input) { onDispose { input.active = false } }
    fun edit(next: TextFieldValue) {
        if (!input.active || state.editorIdentity !== identity || state.running != null || state.androidCopy != null ||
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
            if (draft.text != updated) state.androidCopyFeedback = null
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
            IconButton(onClick = close, enabled = active && state.running == null && !copyingToAndroid) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_label))
            }
            Column(Modifier.weight(1f)) {
                Text(filename, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Ltr), fontFamily = FontFamily.Monospace)
                Text(stringResource(when {
                    draft.dirty -> R.string.draft_pending
                    state.conflict -> R.string.live_draft_conflict_label
                    owners > 0 -> R.string.draft_unedited
                    else -> R.string.ff_clean
                }), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (draft.dirty) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }, enabled = active && !copyingToAndroid) {
                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.file_actions_a11y, ltr(filename)))
                }
                DropdownMenu(menu, { menu = false }) {
                    if (owners == 0) ActionMenuItem(stringResource(R.string.ff_save_copy), R.drawable.ic_copy, ready) {
                        menu = false; copy()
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
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val limit = maxHeight * .42f
            Column(Modifier.fillMaxSize()) {
                val actions = key(identity, owners > 0, state.conflict) { rememberScrollState() }
                Column(Modifier.fillMaxWidth().heightIn(max = limit).verticalScroll(actions)) {
                    if (copyingToAndroid) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        SettingsHint(stringResource(R.string.live_draft_android_copying))
                    } else if (owners > 0) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = ::reviewOwners, enabled = canReviewOwners,
                                contentPadding = PaddingValues(horizontal = 14.dp)) {
                                Text(reviewSessionLabel(owners))
                            }
                            if (androidCopy != null) TextButton(onClick = ::requestAndroidCopy, enabled = canCopyToAndroid) {
                                Text(stringResource(R.string.live_draft_android_copy))
                            }
                        }
                        SettingsHint(stringResource(if (androidCopy == null) R.string.live_draft_memory
                            else R.string.live_draft_android_policy))
                    } else if (busy != null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        SettingsHint(busy)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.conflict) {
                                if (compare != null) Button(onClick = { if (stillCurrent()) compare() }, enabled = ready) {
                                    Text(stringResource(R.string.conflict_compare))
                                }
                            } else Button(onClick = ::saveOriginal, enabled = canSaveOriginal) {
                                Text(stringResource(R.string.draft_save_linux))
                            }
                            if (state.conflict || problem != null) FilledTonalButton(onClick = copy, enabled = ready) {
                                Text(stringResource(if (state.conflict) R.string.conflict_keep_both else R.string.ff_save_copy))
                            }
                            if (!state.conflict && compare != null && draft.dirty) TextButton(onClick = { if (stillCurrent()) compare() }, enabled = ready) {
                                Text(stringResource(R.string.conflict_compare))
                            }
                        }
                        if (problem != null || state.conflict) {
                            FileFeedback(problem ?: stringResource(R.string.conflict_detected), error = true)
                        }
                    }
                    if (!copyingToAndroid) state.androidCopyFeedback?.let {
                        FileFeedback(stringResource(it), error = it != R.string.live_draft_android_saved,
                            action = { state.androidCopyFeedback = null })
                    }
                    if (notice != null && busy == null && owners == 0) FileFeedback(notice, action = { state.notice = null })
                    validation?.let { FileFeedback(stringResource(it), true, { validation = null }) }
                    if (!copyingToAndroid && busy == null) RecoveryControls(draft, active && state.running == null, guest)
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    key(pageIndex) {
                        TextField(value, ::edit, modifier = Modifier.fillMaxWidth().weight(1f),
                            readOnly = !active || state.running != null || copyingToAndroid,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
                            shape = MaterialTheme.shapes.medium,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                            label = { Text(stringResource(R.string.file_contents)) })
                    }
                }
                if (pages.size > 1) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { changePage(pageIndex - 1) }, enabled = pageIndex > 0) {
                                Icon(painterResource(R.drawable.ic_key_left), stringResource(R.string.ff_prev))
                            }
                            Text(stringResource(R.string.ff_page, pageIndex + 1, pages.size),
                                style = MaterialTheme.typography.labelMedium)
                            IconButton(onClick = { changePage(pageIndex + 1) }, enabled = pageIndex < pages.lastIndex) {
                                Icon(painterResource(R.drawable.ic_key_right), stringResource(R.string.ff_next))
                            }
                        }
                    }
                } else if (this@BoxWithConstraints.maxHeight >= 240.dp) {
                    SettingsHint("UTF-8  ·  " + Formatter.formatShortFileSize(LocalContext.current, bytes.toLong()) + " / 1 MiB",
                        Modifier.padding(horizontal = 6.dp, vertical = 8.dp))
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
