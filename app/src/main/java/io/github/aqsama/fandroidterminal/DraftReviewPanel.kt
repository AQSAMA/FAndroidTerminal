// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftReviewPanel(
    review: DraftReview, conflict: Boolean, busy: String?, problem: String?, notice: String?,
    enabled: Boolean, canReturn: Boolean, dismiss: () -> Unit, refresh: () -> Unit,
    saveCopy: () -> Unit, reload: () -> Unit, useMerge: (DraftMergePreview) -> Unit,
) {
    val merge = review.merge?.takeIf { conflict && review.source.canonical != null }
    if (merge != null && merge.step >= 0 && problem == null) {
        if (LocalOnBackPressedDispatcherOwner.current != null) {
            BackHandler(canReturn) { merge.back() }
        }
        key(merge.step) {
            MergeStep(review.source.path, merge, enabled && busy == null, canReturn, useMerge)
        }
        return
    }
    SettingsColumn() {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = dismiss, enabled = canReturn) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.live_return_draft))
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.conflict_title), style = MaterialTheme.typography.titleMedium)
                Text(draftDisplayPath(review.source.path), style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
            IconButton(onClick = refresh, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.conflict_check))
            }
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        val checked = android.text.format.DateUtils.formatDateTime(context, review.checkedAt,
            android.text.format.DateUtils.FORMAT_SHOW_TIME or android.text.format.DateUtils.FORMAT_SHOW_DATE)
        SettingsHint(stringResource(R.string.conflict_last_checked, checked))
        if (busy != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            SettingsHint(busy)
        } else if (problem != null) FileFeedback(problem, error = true)
        else if (notice != null) FileFeedback(notice)
        else SettingsHint(stringResource(when {
            review.differences.isEmpty() -> R.string.conflict_same
            review.local.text == review.latest.text -> R.string.conflict_local_same
            !conflict -> R.string.conflict_file_same
            merge != null -> R.string.merge_intro
            review.local.text != review.original.text -> R.string.merge_unavailable
            else -> R.string.conflict_safe
        }))
        if (merge != null && problem == null) {
            Button(onClick = merge::begin, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (merge.conflicts.isEmpty()) R.string.merge_preview else R.string.merge_resolve))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = saveCopy, enabled = enabled) {
                Text(stringResource(if (conflict) R.string.conflict_keep_both else R.string.ff_save_copy))
            }
            TextButton(onClick = reload, enabled = enabled) {
                val name = ltr(draftDisplayPath(review.source.path.substringAfterLast('/')))
                Text(stringResource(R.string.conflict_reload_name, name))
            }
        }
        val page = review.page
        if (review.count > 1) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    IconButton({ review.page = page - 1 }, enabled = page > 0) {
                        Icon(painterResource(R.drawable.ic_key_left), stringResource(R.string.ff_prev))
                    }
                    Text(stringResource(R.string.ff_page, page + 1, review.count),
                        modifier = Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium)
                    IconButton({ review.page = page + 1 }, enabled = page < review.count - 1) {
                        Icon(painterResource(R.drawable.ic_key_right), stringResource(R.string.ff_next))
                    }
                }
            }
            val next = review.differences.firstOrNull { it > page } ?: review.differences.firstOrNull()
            if (next != null && next != page) TextButton({ review.page = next }) {
                Text(stringResource(R.string.conflict_next))
            }
        }
        val base = review.original.part(page)
        VersionCard(R.string.conflict_local, review.local, page, base, MaterialTheme.colorScheme.primaryContainer)
        VersionCard(R.string.conflict_file, review.latest, page, base, MaterialTheme.colorScheme.tertiaryContainer)
        VersionCard(R.string.merge_base, review.original, page, base, MaterialTheme.colorScheme.surfaceContainerHighest)
        TextButton(onClick = dismiss, enabled = canReturn) { Text(stringResource(R.string.live_return_draft)) }
    }
}

@Composable
private fun MergeStep(
    path: String, merge: DraftMerge, enabled: Boolean, canReturn: Boolean, useMerge: (DraftMergePreview) -> Unit,
) {
    val current = merge.current
    val preview = merge.preview
    val lifetime = rememberCoroutineScope()
    val active by rememberUpdatedState(enabled)
    SettingsColumn {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = merge::back, enabled = canReturn) {
                Icon(painterResource(R.drawable.ic_back), stringResource(
                    if (merge.step == 0) R.string.merge_back else R.string.merge_previous))
            }
            Column(Modifier.weight(1f)) {
                Text(if (preview != null) stringResource(R.string.merge_result)
                    else stringResource(R.string.merge_step, merge.step + 1, merge.conflicts.size),
                    style = MaterialTheme.typography.titleMedium)
                Text(draftDisplayPath(path), style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
        }
        if (current != null) {
            Text(stringResource(R.string.merge_line, current.number), style = MaterialTheme.typography.titleSmall)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingsHint(stringResource(R.string.merge_base))
                MergeCode(current.base)
            }
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (side in DraftSide.entries) {
                    val selected = merge.selected == side
                    val local = side == DraftSide.Local
                    Surface(color = when {
                        !selected -> MaterialTheme.colorScheme.surfaceContainerLow
                        local -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.tertiaryContainer
                    }, shape = MaterialTheme.shapes.medium) {
                        Row(Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton) {
                            if (active && lifetime.isActive && merge.current === current) merge.choose(side)
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected, onClick = null, enabled = enabled)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(stringResource(if (local) R.string.conflict_local else R.string.conflict_file),
                                    style = MaterialTheme.typography.labelLarge)
                                MergeCode(if (local) current.local else current.linux)
                            }
                        }
                    }
                }
            }
            Button(onClick = {
                if (active && lifetime.isActive && merge.current === current) merge.advance()
            }, enabled = enabled && merge.selected != null, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (merge.step == merge.conflicts.lastIndex) R.string.merge_preview else R.string.merge_next))
            }
        } else if (preview != null) {
            val canUse = preview.changes.isNotEmpty()
            SettingsHint(stringResource(if (canUse) R.string.merge_review else R.string.merge_no_edits))
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsHint(stringResource(R.string.conflict_bytes, preview.bytes))
                    MergeCode(preview.text, preview.changes)
                }
            }
            if (canUse) {
                SettingsHint(stringResource(R.string.merge_undo_hint))
                Button(onClick = {
                    if (active && lifetime.isActive) useMerge(preview)
                }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.merge_apply))
                }
            }
        }
        TextButton(onClick = merge::cancel, enabled = canReturn) {
            Text(stringResource(R.string.merge_back))
        }
    }
}

@Composable
private fun MergeCode(text: String, changes: List<IntRange> = emptyList()) {
    val accent = MaterialTheme.colorScheme.primaryContainer
    val marked = buildAnnotatedString {
        append(text)
        for (range in changes) addStyle(SpanStyle(background = accent,
            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), range.first, range.last + 1)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Text(marked, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium.copy(
            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
    }
}

@Composable
internal fun MergeUndoBar(draft: EditorDraft, enabled: Boolean) {
    val undo = draft.files.mergeUndo?.takeIf { it.available(draft) } ?: return
    val lifetime = rememberCoroutineScope()
    val active by rememberUpdatedState(enabled)
    FileFeedback(stringResource(R.string.merge_applied), actionText = R.string.merge_undo,
        action = if (!enabled) null else ({
            if (active && lifetime.isActive) undo.restore(draft)
        }))
}

@Composable
private fun VersionCard(
    title: Int, version: ReviewVersion, page: Int, base: String?, accent: androidx.compose.ui.graphics.Color,
) {
    val part = version.part(page)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                SettingsHint(stringResource(R.string.conflict_bytes, version.bytes))
            }
            when {
                part == null -> SettingsHint(stringResource(R.string.conflict_end))
                part.isEmpty() -> SettingsHint(stringResource(R.string.conflict_empty))
                else -> CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    // Highlight the changed span on this page; no edit script or automatic merge.
                    val marked = buildAnnotatedString {
                        append(part)
                        if (part != base) {
                            val start = part.commonPrefixWith(base.orEmpty()).length
                            val end = part.length - part.drop(start).commonSuffixWith(base.orEmpty().drop(start)).length
                            if (end > start) addStyle(SpanStyle(background = accent, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline), start, end)
                        }
                    }
                    Text(marked, style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                }
            }
        }
    }
}
