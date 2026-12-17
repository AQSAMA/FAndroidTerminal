// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftReviewPanel(
    review: DraftReview, conflict: Boolean, busy: String?, problem: String?, notice: String?,
    enabled: Boolean, canReturn: Boolean, dismiss: () -> Unit, refresh: () -> Unit,
    saveCopy: () -> Unit, reload: () -> Unit,
) {
    SettingsColumn() {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = dismiss, enabled = canReturn) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.live_return_draft))
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.conflict_title), style = MaterialTheme.typography.titleMedium)
                Text(review.source.path, style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
            IconButton(onClick = refresh, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.conflict_check))
            }
        }
        if (busy != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            SettingsHint(busy)
        } else if (problem != null) FileFeedback(problem, error = true)
        else if (notice != null) FileFeedback(notice)
        else SettingsHint(stringResource(when {
            review.differences.isEmpty() -> R.string.conflict_same
            review.local.text == review.latest.text -> R.string.conflict_local_same
            !conflict -> R.string.conflict_file_same
            else -> R.string.conflict_safe
        }))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = saveCopy, enabled = enabled) {
                Text(stringResource(if (conflict) R.string.conflict_keep_both else R.string.ff_save_copy))
            }
            TextButton(onClick = reload, enabled = enabled) { Text(stringResource(R.string.live_draft_reload)) }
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
        VersionCard(R.string.conflict_base, review.original, page, base, MaterialTheme.colorScheme.surfaceContainerHighest)
        TextButton(onClick = dismiss, enabled = canReturn) { Text(stringResource(R.string.live_return_draft)) }
    }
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
