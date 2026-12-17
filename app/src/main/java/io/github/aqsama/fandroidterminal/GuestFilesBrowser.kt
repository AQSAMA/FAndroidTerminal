// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.text.format.Formatter
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles.Entry
import java.text.DateFormat
import java.util.Date

internal enum class FolderTask { NewFolder, NewText, Import, External, Storage, GoTo, Path, Refresh, Terminal }

/** A project is the exact displayed folder. Never tidy an ambiguous path into a different project. */
internal fun observedProjectFolder(path: String, canonical: String): String? = path.takeIf {
    path == canonical && path.startsWith('/') && validCellArgument(path) && path.toByteArray().size < 4096 &&
        (path == "/" || path.drop(1).split('/').all(::validGuestName))
}

@Composable
internal fun ProjectFolderAction(path: String, openProject: (String) -> Unit) {
    TextButton(onClick = { openProject(path) }) {
        Icon(painterResource(R.drawable.ic_play_book), null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.draft_project_folder))
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun GuestFilesBrowser(
    path: String,
    entries: List<Entry>,
    listed: Boolean = true,
    busy: String? = null,
    problem: String? = null,
    notice: String? = null,
    shellAvailable: Boolean = true,
    cancel: (() -> Unit)? = null,
    clearNotice: () -> Unit = {},
    navigate: (String) -> Unit = {},
    task: (FolderTask) -> Unit = {},
    open: (Entry) -> Unit = {},
    actions: (Entry) -> Unit = {},
    openProject: ((String) -> Unit)? = null,
) {
    var query by rememberSaveable(path) { mutableStateOf("") }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var newest by rememberSaveable { mutableStateOf(false) }
    val visible = remember(entries, query, hidden, newest) { guestRows(entries, query, hidden, newest) }
    val ready = busy == null && listed
    val context = LocalContext.current
    val date = remember(context) { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Page("", showTitle = false) {
        key(path) {
            LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    FolderBar(path, ready, busy == null, navigate, task, hidden, { hidden = !hidden }, newest, { newest = !newest })
                    if (listed) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                var adding by remember { mutableStateOf(false) }
                                FilledTonalButton(onClick = { adding = true }, enabled = ready,
                                    contentPadding = PaddingValues(horizontal = 12.dp)) {
                                    Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.ff_new))
                                }
                                DropdownMenu(adding, { adding = false }) {
                                    fun choose(kind: FolderTask) { adding = false; task(kind) }
                                    ActionMenuItem(stringResource(R.string.new_text_file), R.drawable.ic_file, ready) { choose(FolderTask.NewText) }
                                    ActionMenuItem(stringResource(R.string.new_folder), R.drawable.ic_folder_add, ready) { choose(FolderTask.NewFolder) }
                                    ActionMenuItem(stringResource(R.string.import_file), R.drawable.ic_download, ready) { choose(FolderTask.Import) }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { task(FolderTask.Terminal) }, enabled = ready && shellAvailable,
                                modifier = Modifier.weight(5f, fill = false)) {
                                Icon(painterResource(R.drawable.ic_shell), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.file_terminal_short), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedTextField(query, { if (it.length <= 256) query = it }, Modifier.fillMaxWidth(),
                            singleLine = true, shape = MaterialTheme.shapes.large,
                            placeholder = { Text(stringResource(R.string.search_files), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search_files)) },
                            trailingIcon = {
                                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                                }
                            })
                        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            itemVerticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.folder_item_count, visible.size), Modifier.padding(vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (hidden) InputChip(true, onClick = { hidden = false }, label = { Text(stringResource(R.string.files_hidden_on)) })
                            if (newest) InputChip(true, onClick = { newest = false }, label = { Text(stringResource(R.string.sort_file_date)) })
                            if (openProject != null && ready) ProjectFolderAction(path, openProject)
                        }
                    }
                    if (busy != null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        FileFeedback(busy, action = cancel, actionText = R.string.cancel_label)
                    }
                    if (problem != null) FileFeedback(problem, true, if (busy != null) null else if (listed) clearNotice
                        else ({ task(FolderTask.Refresh) }), if (listed) R.string.close_label else R.string.retry_label)
                    else if (notice != null) FileFeedback(notice, action = clearNotice)
                }
                if (ready && visible.isEmpty()) item {
                    FeatureEmptyState(R.drawable.ic_files,
                        stringResource(if (query.isNotEmpty() || entries.isNotEmpty()) R.string.files_no_matches else R.string.empty_directory),
                        if (query.isNotEmpty()) stringResource(R.string.files_filter_hint) else "")
                    if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text(stringResource(R.string.clear_search)) }
                    else if (entries.isNotEmpty() && !hidden) TextButton(onClick = { hidden = true }) { Text(stringResource(R.string.show_hidden_files)) }
                }
                items(visible, key = { it.name }) { entry ->
                    val kind = when {
                        entry.link -> stringResource(R.string.file_type_link)
                        entry.directory -> stringResource(R.string.file_type_directory)
                        else -> Formatter.formatShortFileSize(context, entry.bytes)
                    }
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Row(Modifier.fillMaxWidth().combinedClickable(enabled = ready, onClick = { open(entry) },
                            onLongClick = { actions(entry) }).padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RowIcon(if (entry.directory) R.drawable.ic_files else R.drawable.ic_file)
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Ltr),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                SettingsHint("$kind · " + date.format(Date(entry.modified)))
                            }
                            IconButton(onClick = { actions(entry) }, enabled = ready) {
                                Icon(painterResource(R.drawable.ic_more), stringResource(R.string.file_actions_a11y, entry.name))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderBar(
    path: String, ready: Boolean, idle: Boolean, navigate: (String) -> Unit, task: (FolderTask) -> Unit,
    hidden: Boolean, toggleHidden: () -> Unit, newest: Boolean, toggleNewest: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = idle && path != "/", onClick = { navigate(guestParent(path)) }) {
                Icon(painterResource(R.drawable.ic_chevron_up), stringResource(R.string.file_parent_folder))
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                val scroll = rememberScrollState()
                LaunchedEffect(path, scroll.maxValue) {
                    if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
                }
                Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                    // Slice at actual separators; never normalize ".." before GuestPaths resolves links.
                    val stops = remember(path) { path.indices.filter { it > 1 && path[it] == '/' && path[it - 1] != '/' } + path.length }
                    if (path != "/") TextButton(enabled = idle, onClick = { navigate("/") }, contentPadding = PaddingValues(0.dp)) {
                        Text("/", fontFamily = FontFamily.Monospace)
                    }
                    stops.forEachIndexed { index, stop ->
                        val target = path.take(stop)
                        if (index != 0) SettingsHint("/")
                        TextButton(enabled = idle, onClick = {
                            if (target == path) task(FolderTask.Path) else navigate(target)
                        }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(target.substringAfterLast('/').ifEmpty { "/" }, Modifier.widthIn(max = 200.dp),
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            IconButton(enabled = idle, onClick = { task(FolderTask.Refresh) }) {
                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh_label))
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.directory_options)) }
                DropdownMenu(menu, { menu = false }) {
                    fun choose(kind: FolderTask) { menu = false; task(kind) }
                    ActionMenuItem(stringResource(R.string.go_to_folder), R.drawable.ic_files, idle) { choose(FolderTask.GoTo) }
                    ActionMenuItem(stringResource(R.string.full_path), R.drawable.ic_info) { choose(FolderTask.Path) }
                    ActionMenuItem(stringResource(if (hidden) R.string.hide_hidden_files else R.string.show_hidden_files), R.drawable.ic_file) {
                        menu = false; toggleHidden()
                    }
                    ActionMenuItem(stringResource(if (newest) R.string.sort_file_name else R.string.sort_file_date), R.drawable.ic_sort) {
                        menu = false; toggleNewest()
                    }
                    HorizontalDivider()
                    ActionMenuItem(stringResource(R.string.open_external_browser), R.drawable.ic_share, ready) { choose(FolderTask.External) }
                    ActionMenuItem(stringResource(R.string.storage_usage), R.drawable.ic_storage, ready) { choose(FolderTask.Storage) }
                }
            }
        }
    }
}

@Composable
internal fun FileFeedback(
    message: String, error: Boolean = false, action: (() -> Unit)? = null, actionText: Int = R.string.close_label,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (action != null) TextButton(onClick = action) { Text(stringResource(actionText)) }
    }
}
