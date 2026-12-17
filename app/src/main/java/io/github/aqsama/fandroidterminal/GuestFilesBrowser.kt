// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.text.format.Formatter
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    var searching by rememberSaveable(path) { mutableStateOf(false) }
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
                        FileActionStrip(searching, query, update = { if (it.length <= 256) query = it }, toggleSearch = {
                            searching = !searching
                            if (!searching) query = ""
                        }, leading = {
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
                        }, trailing = {
                            FileShellButton(ready && shellAvailable) { task(FolderTask.Terminal) }
                        })
                        if (hidden || newest) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hidden) InputChip(true, onClick = { hidden = false }, label = { Text(stringResource(R.string.files_hidden_on)) })
                            if (newest) InputChip(true, onClick = { newest = false }, label = { Text(stringResource(R.string.sort_file_date)) })
                        }
                        FileSummary(visible.size, path, if (ready) openProject else null)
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
                    FileShelfRow(entry.name, entry.directory, "$kind · " + date.format(Date(entry.modified)),
                        Modifier.combinedClickable(enabled = ready, onClick = { open(entry) }, onLongClick = { actions(entry) })) {
                        IconButton(onClick = { actions(entry) }, enabled = ready) {
                            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.file_actions_a11y, entry.name))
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
    FileLocationBar(path, navigate, refresh = { task(FolderTask.Refresh) }, refreshEnabled = idle,
        navigationEnabled = idle, showPath = { task(FolderTask.Path) }) {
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
