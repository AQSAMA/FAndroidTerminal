// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

private fun parentFolder(path: String) = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

// Bound layout height for both blank-line runs and one giant minified line.
// The original text is untouched and a block boundary never splits a surrogate pair.
private fun previewBlocks(text: String): List<String> = buildList {
    var start = 0
    var lines = 0
    for (i in text.indices) {
        val c = text[i]
        if (c == '\n' || c == '\r' && text.getOrNull(i + 1) != '\n') lines++
        if (lines == 80 || (i - start >= 2047 && !c.isHighSurrogate())) {
            add(text.substring(start, i + 1).removeSuffix("\n").removeSuffix("\r"))
            start = i + 1
            lines = 0
        }
    }
    if (start < text.length) add(text.substring(start))
}

private class LiveRequest {
    var started = false
    var loading by mutableStateOf(true)
    var snapshot by mutableStateOf<ReadOnlyGuestFiles.Snapshot?>(null)
}

@Composable
internal fun ReadOnlyFilesPage(
    service: TerminalService,
    id: String,
    environmentName: String,
    owners: Int,
    sessions: List<TerminalSession>,
    initialPath: String,
    idle: Boolean,
    manageSessions: () -> Unit,
    returnToTerminal: () -> Unit,
) {
    // Never persist text previews, nor pass a live path back to the writable browser.
    var path by rememberSaveable(id) { mutableStateOf(initialPath.takeIf { it.length < 4096 } ?: "/root") }
    var preview by rememberSaveable(id) { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val request = remember(service, id, sessions, path, preview, revision) { LiveRequest() }
    val label = stringResource(R.string.live_reading)
    LaunchedEffect(request, idle) {
        // Service progress includes our own read. One request gets one admission,
        // and a late callback can only update the original request object.
        if (!idle || request.started) return@LaunchedEffect
        request.started = true
        try {
            service.environments.browseLive(id, service.sessions, label, path, preview) { result ->
                request.snapshot = result.getOrNull()
                request.loading = false
            }
        } catch (_: IllegalStateException) {
            request.loading = false
        }
    }
    fun open(target: String, asText: Boolean) {
        path = target
        preview = asText
    }
    BackHandler(path != "/") { open(parentFolder(path), false) }
    ReadOnlyFilesContent(environmentName, owners, path, request.snapshot, preview, request.loading,
        ::open, { revision++ }, manageSessions, returnToTerminal)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReadOnlyFilesContent(
    environmentName: String,
    owners: Int,
    path: String,
    snapshot: ReadOnlyGuestFiles.Snapshot?,
    preview: Boolean,
    loading: Boolean,
    onOpen: (String, Boolean) -> Unit,
    refresh: () -> Unit,
    manageSessions: () -> Unit,
    returnToTerminal: () -> Unit,
) {
    val directory = snapshot as? ReadOnlyGuestFiles.Directory
    val blocks = remember(snapshot) {
        if (snapshot is ReadOnlyGuestFiles.Text) previewBlocks(snapshot.text) else emptyList()
    }
    var menu by remember(path) { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable(if (preview) parentFolder(path) else path) { mutableStateOf("") }
    val visible = remember(directory, hidden, search) {
        directory?.entries.orEmpty().filter { (hidden || !it.name.startsWith('.')) && it.name.contains(search, true) }
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    var copyFeedback by remember(path, snapshot) { mutableStateOf<Int?>(null) }
    Page(environmentName, showTitle = false) {
        key(path) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.live_read_only), Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { onOpen(parentFolder(path), false) }, enabled = path != "/") {
                                Icon(painterResource(R.drawable.ic_chevron_up), stringResource(R.string.file_parent_folder))
                            }
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                val scroll = rememberScrollState()
                                LaunchedEffect(path, scroll.maxValue) {
                                    if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
                                }
                                Box(Modifier.weight(1f).horizontalScroll(scroll)) {
                                    Text(path, fontFamily = FontFamily.Monospace, maxLines = 1,
                                        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
                                }
                            }
                            IconButton(onClick = refresh, enabled = !loading) {
                                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh_label))
                            }
                            Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.directory_options))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    if (!preview) ActionMenuItem(
                                        stringResource(if (hidden) R.string.hide_hidden_files else R.string.show_hidden_files),
                                        R.drawable.ic_file,
                                    ) { menu = false; hidden = !hidden }
                                    ActionMenuItem(stringResource(R.string.live_guest_root), R.drawable.ic_files) {
                                        menu = false; onOpen("/", false)
                                    }
                                }
                            }
                        }
                    }
                    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(enabled = snapshot != null,
                            modifier = Modifier.heightIn(min = 48.dp), onClick = {
                                copyFeedback = try {
                                    val clip = ClipData.newPlainText(resources.getString(R.string.live_context_clip_label),
                                        quoteLiveGuestPath(path))
                                    // Same key as ClipDescription.EXTRA_IS_SENSITIVE (API 33).
                                    // Keep the quoted value out of Android's clipboard preview.
                                    clip.description.extras = PersistableBundle().apply {
                                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                                    }
                                    checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                                    R.string.live_context_copied
                                } catch (_: IllegalArgumentException) {
                                    R.string.live_context_copy_failed
                                } catch (_: IllegalStateException) {
                                    R.string.live_context_copy_failed
                                } catch (_: SecurityException) {
                                    R.string.live_context_copy_failed
                                }
                            }) {
                            Icon(painterResource(R.drawable.ic_copy), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.live_context_copy_path))
                        }
                        TextButton(onClick = returnToTerminal, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.live_context_return_terminal))
                        }
                    }
                    Text(stringResource(copyFeedback ?: R.string.live_context_path_help),
                        Modifier.padding(top = 2.dp, bottom = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ReviewToEdit(owners, manageSessions)
                    if (snapshot != null) Text(stringResource(if (preview) R.string.live_snapshot else R.string.live_context_text_limit),
                        Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    snapshot == null -> item {
                        FeatureEmptyState(R.drawable.ic_shield, stringResource(R.string.live_unavailable),
                            stringResource(if (preview) R.string.live_text_error else R.string.live_folder_error))
                        TextButton(onClick = refresh) { Text(stringResource(R.string.retry_label)) }
                    }
                    snapshot is ReadOnlyGuestFiles.Text -> {
                        if (snapshot.text.isEmpty()) item { Text(stringResource(R.string.live_empty_text)) }
                        items(blocks) { block ->
                            SelectionContainer {
                                Text(block, Modifier.fillMaxWidth(), fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
                            }
                        }
                    }
                    directory != null -> {
                        item {
                            OutlinedTextField(search, { search = it.take(255) }, singleLine = true,
                                modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.search_files)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                                trailingIcon = if (search.isNotEmpty()) ({
                                    IconButton(onClick = { search = "" }) {
                                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
                                    }
                                }) else null)
                            if (hidden) InputChip(true, { hidden = false }, { Text(stringResource(R.string.files_hidden_on)) })
                            if (directory.limited || directory.omitted) Text(
                                stringResource(if (directory.limited) R.string.live_limited else R.string.live_omitted),
                                Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (visible.isEmpty()) item {
                            val empty = directory.entries.isEmpty() && !directory.omitted && !directory.limited
                            Text(stringResource(if (empty) R.string.empty_directory else R.string.live_no_results),
                                Modifier.padding(vertical = 12.dp))
                            if (!hidden && directory.entries.any { it.name.startsWith('.') }) {
                                TextButton(onClick = { hidden = true }) { Text(stringResource(R.string.show_hidden_files)) }
                            }
                        }
                        items(visible, key = { it.name }) { entry ->
                            val tooLarge = !entry.directory && entry.bytes > ReadOnlyGuestFiles.TEXT_LIMIT
                            ListItem(
                                modifier = Modifier.clickable(enabled = !tooLarge) {
                                    onOpen(path.trimEnd('/') + "/" + entry.name, !entry.directory)
                                },
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                leadingContent = { RowIcon(if (entry.directory) R.drawable.ic_files else R.drawable.ic_file) },
                                headlineContent = {
                                    Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
                                },
                                supportingContent = if (tooLarge) ({ Text(stringResource(R.string.live_too_large)) }) else null,
                                trailingContent = {
                                    if (entry.directory) Icon(painterResource(R.drawable.ic_chevron),
                                        stringResource(R.string.open_folder), Modifier.size(18.dp))
                                    else Text(Formatter.formatShortFileSize(context, entry.bytes))
                                })
                        }
                    }
                }
            }
        }
    }
}

/** This action only opens session review. Stopping anything requires a further confirmation. */
@Composable
private fun ReviewToEdit(owners: Int, review: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = review)
            .padding(horizontal = 2.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.live_review_edit), Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(pluralStringResource(R.plurals.live_context_blocker_count, owners, owners),
                Modifier.widthIn(max = 128.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp))
        }
        Text(stringResource(R.string.live_context_edit_lock), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Produce one POSIX shell argument, not a command. Only offer paths from a checked guest snapshot. */
internal fun quoteLiveGuestPath(path: String): String {
    require(path.startsWith('/') && path.none(Char::isISOControl))
    return "'" + path.replace("'", "'\\''") + "'"
}
