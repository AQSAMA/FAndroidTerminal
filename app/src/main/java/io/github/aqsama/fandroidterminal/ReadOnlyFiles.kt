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
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import io.github.aqsama.fandroidterminal.sessions.canBrowseLive
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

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
    var visible = false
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
    draft: EditorDraft,
    active: Boolean,
    idle: Boolean,
    manageSessions: () -> Unit,
    returnToTerminal: () -> Unit,
    editorLaunchPending: Boolean,
    launchEditor: (CliLauncher) -> Unit,
    rememberDirectory: (String) -> Unit,
    newShell: (String) -> Unit,
    sendPath: ((String) -> Unit)? = null,
    openProject: ((String) -> Unit)? = null,
) {
    // Both layouts share the navigation hint only. Every new pane and owner roster
    // re-reads through the service; neither retaining a path nor expansion lends a lease.
    val state = draft.files
    val location = state.liveLocation(id, service.sessions.generation, initialPath)
    val path = location.path
    val preview = location.preview
    var revision by remember { mutableIntStateOf(0) }
    val request = remember(service, id, sessions, path, preview, revision, active) { LiveRequest() }
    val label = stringResource(R.string.live_reading)
    LaunchedEffect(request, active, idle) {
        // Service progress includes our own read. One request gets one admission,
        // and a late callback can only update the original request object.
        if (!active || !idle || request.started) return@LaunchedEffect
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
        if (active && target.startsWith('/') && target.length < 4096) state.openLive(location.copy(path = target, preview = asText))
    }
    BackHandler(active && path != "/") { open(parentFolder(path), false) }
    var showingReview by remember(request, environmentName) { mutableStateOf(false) }
    var editorUnavailable by remember(request) { mutableStateOf<Int?>(null) }
    val folder = request.snapshot as? ReadOnlyGuestFiles.Directory
    LaunchedEffect(folder, path, active) {
        // Only a successful confined read may update the workbench location.
        if (active && folder != null && !preview) rememberDirectory(path)
    }
    val text = request.snapshot as? ReadOnlyGuestFiles.Text
    val editorBlock = when {
        text == null -> null
        sessions.size >= SESSION_LIMIT -> R.string.live_context_session_cap
        (!idle && !showingReview) || editorLaunchPending -> R.string.live_context_launch_busy
        else -> editorUnavailable
    }
    val canReview = active && text != null && editorBlock == null && !showingReview
    // The request is bound to this pane's exact lease result without retaining its bytes.
    // Disposing the pane, navigation, refreshing, or changing owner roster invalidates it.
    val proof = remember(request) { Any() }
    DisposableEffect(state, proof) {
        request.visible = active
        onDispose {
            request.visible = false
            state.revokeLiveEditor(proof)
        }
    }
    SideEffect { state.publishLiveEditor(location, proof, canReview) }
    LaunchedEffect(state.liveEditorRequest, canReview, proof) {
        if (canReview && state.takeLiveEditorRequest(location, proof)) showingReview = true
    }
    val onEdit = if (canReview) ({ showingReview = true }) else null
    val draftBlock = when {
        draft.path == path -> R.string.live_draft_same_file
        draft.path != null -> R.string.live_draft_other_file
        !draft.canStartLiveDraft -> R.string.live_draft_pending
        else -> null
    }
    // The draft borrows exactly what was rendered, even if no editor is installed
    // or the session roster is full. It does not start a second live read.
    val canDraft = active && !showingReview && draftBlock == null && editorUnavailable != R.string.live_context_editor_stale
    val source = remember(request, text, draft, canDraft) {
        if (canDraft && text != null) LiveDraft(draft, location, text) else null
    }
    DisposableEffect(source) {
        source?.present()
        onDispose { source?.dismiss() }
    }
    fun refresh() {
        request.visible = false
        source?.dismiss()
        state.revokeLiveEditor(proof)
        revision++
    }
    fun editDraft() {
        if (showingReview || source == null) return
        val current = service.sessions.sessions.value
        if (current !== sessions || service.sessions.generation != location.generation ||
            current.any { it.environmentId == id && it.status.value == SessionStatus.Closing }) {
            refresh()
            return
        }
        source.open()
    }
    // The native directory scan rejects every link. The path is a navigation target only;
    // changing the preview, roster, or pane invalidates the offered handoff.
    val projectPath = remember(folder, location) {
        if (folder != null && !preview) observedProjectFolder(path, path) else null
    }
    ReadOnlyFilesContent(environmentName, owners, path, request.snapshot, preview, request.loading,
        ::open, ::refresh, manageSessions, returnToTerminal, onEditInTerminal = onEdit, editBlockedReason = editorBlock,
        onEditDraft = if (source == null) null else ::editDraft, draftBlockedReason = draftBlock,
        openProject = if (openProject != null && projectPath != null && active && idle && !editorLaunchPending)
            ({ candidate ->
                if (candidate == projectPath && request.visible && request.snapshot === folder && !showingReview &&
                    state.liveLocation(id, service.sessions.generation, initialPath) == location &&
                    service.sessions.sessions.value === sessions && service.environments.progress.value.isEmpty() &&
                    sessions.none { it.environmentId == id && it.status.value == SessionStatus.Closing }
                ) openProject(projectPath)
            }) else null,
        onSendPath = if (active && idle && folder != null && sendPath != null) ({ candidate ->
            if (!showingReview && service.sessions.sessions.value === sessions &&
                state.liveLocation(id, service.sessions.generation, initialPath) == location &&
                request.snapshot === folder && folder.entries.any { path.trimEnd('/') + "/" + it.name == candidate }
            ) sendPath(candidate)
        }) else null,
        onNewShell = if (active && folder != null && idle && !editorLaunchPending && sessions.size < SESSION_LIMIT)
            ({ newShell(path) }) else null)
    if (active && showingReview && text != null) {
        LiveEditorReview(service, id, environmentName, path, text, editorLaunchPending,
            dismiss = { showingReview = false },
            unavailable = { editorUnavailable = it },
            launch = { launcher ->
                showingReview = false
                launchEditor(launcher)
            })
    }
}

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
    onNewShell: (() -> Unit)? = null,
    onSendPath: ((String) -> Unit)? = null,
    onEditInTerminal: (() -> Unit)? = null,
    editBlockedReason: Int? = null,
    onEditDraft: (() -> Unit)? = null,
    draftBlockedReason: Int? = null,
    openProject: ((String) -> Unit)? = null,
) {
    val directory = snapshot as? ReadOnlyGuestFiles.Directory
    val blocks = remember(snapshot) {
        if (snapshot is ReadOnlyGuestFiles.Text) previewBlocks(snapshot.text) else emptyList()
    }
    var menu by remember(path) { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable(if (preview) parentFolder(path) else path) { mutableStateOf("") }
    var searching by rememberSaveable(if (preview) parentFolder(path) else path) { mutableStateOf(false) }
    val visible = remember(directory, hidden, search) {
        directory?.entries.orEmpty().filter { (hidden || !it.name.startsWith('.')) && it.name.contains(search, true) }
    }
    val context = LocalContext.current
    val resources = LocalResources.current
    var copyFeedback by remember(path, snapshot) { mutableStateOf<Int?>(null) }
    fun copyPath(target: String = path) {
        if (snapshot == null) return
        val quoted = if (target == "/") "'/'" else InputReview.guestArgument(target)
        if (quoted == null) {
            copyFeedback = R.string.live_context_copy_failed
            return
        }
        copyFeedback = try {
            val clip = ClipData.newPlainText(resources.getString(R.string.live_context_clip_label), quoted)
            // Same key as ClipDescription.EXTRA_IS_SENSITIVE (API 33).
            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
            checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            R.string.live_context_copied
        } catch (_: IllegalArgumentException) {
            R.string.live_context_copy_failed
        } catch (_: IllegalStateException) {
            R.string.live_context_copy_failed
        } catch (_: SecurityException) {
            R.string.live_context_copy_failed
        }
    }
    LaunchedEffect(copyFeedback) {
        if (copyFeedback != null) {
            kotlinx.coroutines.delay(3000)
            copyFeedback = null
        }
    }
    Page(environmentName, showTitle = false) {
        key(path) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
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
                            if (directory != null) IconButton(onClick = {
                                searching = !searching
                                if (!searching) search = ""
                            }) {
                                Icon(painterResource(if (searching) R.drawable.ic_close else R.drawable.ic_search),
                                    stringResource(if (searching) R.string.clear_search else R.string.search_files))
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
                                    ActionMenuItem(stringResource(R.string.live_context_copy_path), R.drawable.ic_copy, snapshot != null) {
                                        menu = false; copyPath()
                                    }
                                    ActionMenuItem(stringResource(R.string.live_context_return_terminal), R.drawable.ic_terminal) {
                                        menu = false; returnToTerminal()
                                    }
                                    HorizontalDivider()
                                    ActionMenuItem(reviewSessionLabel(owners), R.drawable.ic_shell) {
                                        menu = false; manageSessions()
                                    }
                                }
                            }
                        }
                    }
                    if (preview && snapshot is ReadOnlyGuestFiles.Text) {
                        LivePreviewActions(copyFeedback ?: draftBlockedReason ?: R.string.draft_preview_hint,
                            onEditDraft, onEditInTerminal)
                    } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(copyFeedback ?: R.string.live_read_only), Modifier.weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (onNewShell != null) {
                            TextButton(onClick = onNewShell, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.new_shell_here))
                            }
                        } else {
                            IconButton(onClick = ::copyPath, enabled = snapshot != null) {
                                Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.live_context_copy_path))
                            }
                            IconButton(onClick = returnToTerminal) {
                                Icon(painterResource(R.drawable.ic_terminal), stringResource(R.string.live_context_return_terminal))
                            }
                        }
                    }
                    if (openProject != null && !loading && !preview && directory != null) ProjectFolderAction(path, openProject)
                    editBlockedReason?.let {
                        Text(if (it == R.string.live_context_session_cap) stringResource(it, SESSION_LIMIT) else stringResource(it),
                            Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
                            if (searching || search.isNotEmpty()) OutlinedTextField(search, { search = it.take(255) }, singleLine = true,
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
                            val candidate = path.trimEnd('/') + "/" + entry.name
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
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (entry.directory) Icon(painterResource(R.drawable.ic_chevron),
                                            stringResource(R.string.open_folder), Modifier.size(18.dp))
                                        else Text(Formatter.formatShortFileSize(context, entry.bytes))
                                        if (onSendPath != null) Box {
                                            var actions by remember(candidate, snapshot) { mutableStateOf(false) }
                                            IconButton(onClick = { actions = true }) {
                                                Icon(painterResource(R.drawable.ic_more),
                                                    stringResource(R.string.file_actions_a11y, entry.name))
                                            }
                                            DropdownMenu(actions, { actions = false }) {
                                                ActionMenuItem(stringResource(R.string.path_insert), R.drawable.ic_terminal) {
                                                    actions = false
                                                    onSendPath(candidate)
                                                }
                                                ActionMenuItem(stringResource(R.string.live_context_copy_path), R.drawable.ic_copy) {
                                                    actions = false
                                                    copyPath(candidate)
                                                }
                                            }
                                        }
                                    }
                                })
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LivePreviewActions(reason: Int, editDraft: (() -> Unit)?, editTerminal: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(painterResource(R.drawable.ic_file), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(reason), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (editDraft != null) FilledTonalButton(onClick = editDraft, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.live_draft_edit))
        }
        if (editTerminal != null) TextButton(onClick = editTerminal) {
            Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.live_context_edit_terminal))
        }
    }
}

/** Produce one POSIX shell argument, not a command. Only offer paths from a checked guest snapshot. */
internal fun quoteLiveGuestPath(path: String): String {
    require(path.startsWith('/') && path.none(Char::isISOControl))
    return "'" + path.replace("'", "'\\''") + "'"
}

/** Only these known guest editors may be offered. Never expand $EDITOR, a shell command, or file contents. */
internal enum class LiveGuestEditor(val executable: String, private val switches: List<String>) {
    Nano("/usr/bin/nano", listOf("--ignorercfiles", "--")),
    Vim("/usr/bin/vim", vimFlags()),
    VimBasic("/usr/bin/vim.basic", vimFlags()),
    VimTiny("/usr/bin/vim.tiny", vimFlags()),
    BusyBox("/bin/busybox", listOf("vi")),
    UsrBusyBox("/usr/bin/busybox", listOf("vi"));

    val display: String get() = if (this == BusyBox || this == UsrBusyBox) "$executable vi" else executable
    val program: String get() = when (this) {
        Nano -> "Nano"
        Vim, VimBasic, VimTiny -> "Vim"
        BusyBox, UsrBusyBox -> "BusyBox vi"
    }

    fun launcher(environmentId: String, name: String, path: String): CliLauncher {
        require(path.startsWith('/') && path.length < 4096 && path.none(Char::isISOControl) &&
            path.drop(1).split('/').none { it in listOf("", ".", "..") })
        // The path is always the last *single* argument, not parsed or pasted.
        // BusyBox vi needs an absolute path, so it cannot become an option.
        return CliLauncher(UUID.randomUUID().toString(), name, environmentId, "/",
            listOf(executable) + switches + path).validated()
    }

    companion object {
        fun findIn(directory: String, snapshot: ReadOnlyGuestFiles.Directory?): LiveGuestEditor? {
            val names = snapshot?.entries.orEmpty().asSequence().filterNot { it.directory }.map { it.name }.toSet()
            return entries.firstOrNull { editor ->
                editor.executable.substringBeforeLast('/') == directory && editor.executable.substringAfterLast('/') in names
            }
        }
    }
}

// Vim receives one fixed early command to disable modelines before the file loads. No guest data
// is interpolated. Disable vimrc, plugins, viminfo and automatic swap files.
private fun vimFlags() = listOf("-u", "NONE", "-i", "NONE", "-n", "--noplugin", "--cmd", "set nomodeline", "--")

@Composable
private fun LiveEditorReview(
    service: TerminalService,
    id: String,
    environmentName: String,
    path: String,
    expected: ReadOnlyGuestFiles.Text,
    launchPending: Boolean,
    dismiss: () -> Unit,
    unavailable: (Int) -> Unit,
    launch: (CliLauncher) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.live_context_check_editor)
    val sessionName = stringResource(R.string.live_context_edit_terminal)
    var candidate by remember { mutableStateOf<LiveGuestEditor?>(null) }
    var checking by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<Int?>(null) }
    var closed by remember { mutableStateOf(false) }
    val stillPending by rememberUpdatedState(launchPending)

    fun abandon() {
        // Suppress late I/O callbacks immediately, not just after recomposition.
        closed = true
        dismiss()
    }
    fun block(reason: Int) {
        if (closed) return
        failure = reason
        unavailable(reason)
    }
    LaunchedEffect(service, id, path) {
        // Probe from the same restricted directory reader. Do not resolve a
        // symlink or prepare any guest integration until a launch is approved.
        var foundDirectory = false
        for (directory in listOf("/usr/bin", "/bin")) {
            val listing = service.readEditorPath(id, directory, label) as? ReadOnlyGuestFiles.Directory
            if (listing != null) foundDirectory = true
            LiveGuestEditor.findIn(directory, listing)?.let { candidate = it }
            if (candidate != null) break
        }
        if (candidate == null) block(if (foundDirectory) R.string.live_context_no_editor else R.string.live_context_editor_unchecked)
        checking = false
    }
    AlertDialog(
        onDismissRequest = ::abandon,
        title = { Text(stringResource(R.string.live_context_edit_terminal)) },
        text = {
            val problem = failure
            when {
                problem != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (problem == R.string.live_context_session_cap) stringResource(problem, SESSION_LIMIT) else stringResource(problem))
                    Text(stringResource(R.string.live_context_editor_fallback))
                }
                candidate == null -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.live_context_check_editor))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TerminalEditorReviewContent(environmentName, path, requireNotNull(candidate))
                    if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (failure != null) TextButton(onClick = ::abandon) { Text(stringResource(R.string.close_label)) }
            else TextButton(enabled = !checking && candidate != null && !launchPending, onClick = {
                if (closed || checking) return@TextButton
                val editor = candidate ?: return@TextButton
                checking = true
                scope.launch verify@ {
                    try {
                        if (service.sessions.sessions.value.size >= SESSION_LIMIT) {
                            block(R.string.live_context_session_cap)
                            return@verify
                        }
                        if (stillPending || !service.environments.canLaunch(id)) {
                            block(R.string.live_context_launch_busy)
                            return@verify
                        }
                        // Recheck the path's confinement and contents on the live lease.
                        // Its fd never crosses into the new guest editor process.
                        if (service.readEditorPath(id, path, label, preview = true) != expected) {
                            block(R.string.live_context_editor_stale)
                            return@verify
                        }
                        val roster = service.sessions.sessions.value
                        if (roster.size >= SESSION_LIMIT) {
                            block(R.string.live_context_session_cap)
                            return@verify
                        }
                        if (stillPending || !service.environments.canLaunch(id) ||
                            !canBrowseLive(id, roster.map { it.environmentId to it.mode })) {
                            block(R.string.live_context_launch_busy)
                            return@verify
                        }
                        val shortcut = editor.launcher(id, sessionName, path)
                        currentCoroutineContext().ensureActive()
                        if (!closed) {
                            closed = true
                            launch(shortcut)
                        }
                    } finally {
                        checking = false
                    }
                }
            }) { Text(stringResource(R.string.live_context_open_editor)) }
        },
        dismissButton = if (failure == null) ({ TextButton(onClick = ::abandon) { Text(stringResource(R.string.cancel_label)) } }) else null,
    )
}

@Composable
internal fun TerminalEditorReviewContent(environmentName: String, path: String, editor: LiveGuestEditor) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.live_context_editor_guest, "\u2068$environmentName\u2069"), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.live_context_editor_mode), style = MaterialTheme.typography.bodyMedium)
        Column {
            Text(stringResource(R.string.live_draft_program, "\u2066${editor.program}\u2069"), style = MaterialTheme.typography.labelMedium)
            Text(editor.display, fontFamily = FontFamily.Monospace, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
        }
        Column {
            Text(stringResource(R.string.full_path), style = MaterialTheme.typography.labelMedium)
            Text(path, fontFamily = FontFamily.Monospace, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
        }
        Text(stringResource(R.string.live_draft_terminal_warning), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(if (editor == LiveGuestEditor.Nano) R.string.live_draft_nano else R.string.live_draft_vi),
            style = MaterialTheme.typography.bodyMedium)
    }
}

/** Back/dismiss abandons the request even if the service's bounded read finishes later. */
private suspend fun TerminalService.readEditorPath(
    id: String, path: String, label: String, preview: Boolean = false,
): ReadOnlyGuestFiles.Snapshot? = suspendCancellableCoroutine { result ->
    try {
        environments.browseLive(id, sessions, label, path, preview) { result.resume(it.getOrNull()) }
    } catch (_: IllegalStateException) {
        result.resume(null)
    }
}
