// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.linux.*
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.canBrowseLive

@Composable
internal fun Page(title: String, subtitle: String = "", showTitle: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (showTitle) Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge.copy(textDirection = if (title.startsWith('/')) TextDirection.Ltr else TextDirection.Content))
        if (subtitle.isNotEmpty()) Text(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
internal fun Prompt(title: String, initial: String = "", label: String = stringResource(R.string.name_label), message: String = "", confirm: String = stringResource(R.string.save_label), destructive: Boolean = false, codeInput: Boolean = false, dismiss: () -> Unit, action: (String) -> Unit) {
    var value by rememberSaveable(title) { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (message.isNotEmpty()) Text(message)
            if (label.isNotEmpty()) OutlinedTextField(value, { value = it }, label = { Text(label) }, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(textDirection = if (codeInput) TextDirection.Ltr else TextDirection.Content))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(colors = ButtonDefaults.textButtonColors(contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary), onClick = { try { action(value); dismiss() } catch (e: Exception) { error = e.message } }) { Text(confirm) } }, dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) } })
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun FilesPage(
    service: TerminalService, id: String, environmentName: String, preferences: Preferences,
    draft: EditorDraft, manageSessions: () -> Unit, returnToTerminal: () -> Unit,
    editorLaunchPending: Boolean, launchEditor: (CliLauncher, DraftHandoff?) -> Unit,
    activeOwner: () -> Boolean, liveActive: Boolean = true, sendPath: ((String) -> Unit)? = null,
    openProject: ((String) -> Unit)? = null, pin: ((Any) -> Unit)? = null, terminal: (String, String?) -> Unit,
) {
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val guestOwners = sessions.filter { it.environmentId == id }
    val owners = guestOwners.size
    val occupied = owners > 0
    val closing = guestOwners.map { it.status.collectAsStateWithLifecycle().value }.any { it == SessionStatus.Closing }
    val live = occupied && !closing && canBrowseLive(id, sessions.map { it.environmentId to it.mode })
    val files = remember(service, id, draft) { GuestFileWork(service, id, draft) }
    val state = draft.files
    val pickers = guestPickers(files, active = liveActive)
    val editing = draft.path != null
    if (!editing && draft.recovery != null && draft.recovery?.phase != RecoveryPhase.Absent) {
        RecoveryGate(draft, environmentName, liveActive, returnToTerminal)
        return
    }
    LaunchedEffect(live, editing, liveActive) {
        if (liveActive && (!live || !editing)) state.browsingLiveWithDraft = false
    }

    LaunchedEffect(occupied) {
        if (occupied) {
            // A picked URI is not a write grant. Keep it pending for explicit review after
            // sessions close, but invalidate every selection derived from an old listing.
            if (state.form?.command !in listOf(FileCommand.Import, FileCommand.Discard)) state.form = null
            state.details = null
            state.usage = null
        }
    }
    if (occupied && (!editing || live && state.browsingLiveWithDraft)) {
        if (!editing && state.reviewedFolder == draft.directory) {
            // An arriving owner must not turn a reviewed request into a live
            // read through an unrelated folder under the original label.
            SettingsColumn {
                FeatureEmptyState(R.drawable.ic_shield, stringResource(R.string.files_paused),
                    stringResource(R.string.patch_owner))
                SettingsGroup {
                    NavigationRow(R.drawable.ic_files, stringResource(R.string.patch_home), onClick = {
                        if (liveActive) {
                            draft.previewDirectory = "/root"
                            files.navigate("/root")
                        }
                    })
                    NavigationRow(R.drawable.ic_shell, reviewSessionLabel(owners), onClick = manageSessions)
                }
            }
        } else if (live) {
            Column(Modifier.fillMaxSize()) {
                draft.path?.let { draftPath ->
                    TextButton(onClick = { state.browsingLiveWithDraft = false }, enabled = liveActive) {
                        Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.draft_back_named, ltr(draftDisplayPath(draftPath.substringAfterLast('/')))),
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                ReadOnlyFilesPage(service, id, environmentName, owners, sessions, draft.previewDirectory ?: draft.directory,
                    draft, liveActive, progress.isEmpty(), manageSessions, returnToTerminal, editorLaunchPending,
                    { launchEditor(it, null) },
                    rememberDirectory = { draft.previewDirectory = it }, newShell = { terminal(id, it) }, sendPath = sendPath,
                    openProject = openProject)
            }
        } else {
            SettingsColumn {
                FeatureEmptyState(R.drawable.ic_shield, stringResource(R.string.files_paused),
                    stringResource(if (closing) R.string.files_wait_for_close else R.string.live_elevated))
                SettingsGroup {
                    NavigationRow(R.drawable.ic_terminal, stringResource(R.string.return_to_terminal), onClick = returnToTerminal)
                    NavigationRow(R.drawable.ic_shell, reviewSessionLabel(owners), onClick = manageSessions)
                }
            }
        }
        return
    }

    val busy = state.running ?: if (progress.isNotEmpty()) stringResource(R.string.files_workspace_busy) else null
    val path = draft.directory
    fun closeEditor() {
        if (state.androidCopy != null) return
        if (draft.dirty) state.form = FileForm(FileCommand.Discard, requireNotNull(draft.path))
        else files.closeEditor()
    }
    BackHandler(liveActive && state.form == null && (editing || path != "/")) {
        if (editing) closeEditor() else if (busy == null) files.navigate(guestParent(path))
    }
    if (editing) {
        val editor = state.editorIdentity
        var requested by remember(service, id, editor, liveActive, live, sessions) { mutableStateOf<DraftHandoff?>(null) }
        val eligible = liveActive && live && !editorLaunchPending && owners > 0 &&
            sessions.size < SESSION_LIMIT && !state.conflict && draft.dirty && state.canonical == draft.path &&
            remember(draft.baseline, draft.path) {
                draft.baseline.length <= ReadOnlyGuestFiles.TEXT_LIMIT &&
                    draft.baseline.toByteArray().size <= ReadOnlyGuestFiles.TEXT_LIMIT &&
                    draft.path?.let(InputReview::guestArgument) != null
            }
        requested?.let { transfer ->
            val startingRoster = remember(transfer) { sessions }
            val peers by service.environments.environments.collectAsStateWithLifecycle()
            // A rename or replacement while this window is open invalidates
            // consent. Never retarget the existing window to a new guest.
            val guest = remember(transfer) { peers.singleOrNull { it.id == id && it.ready } }
            val available = guest != null && guest in peers && eligible && sessions === startingRoster &&
                transfer.matches(draft) && activeOwner()
            fun current() = available && activeOwner() && transfer.matches(draft) &&
                service.environments.environments.value.any { it == guest } &&
                service.sessions.sessions.value === startingRoster &&
                sessions.none { it.environmentId == id && it.status.value == SessionStatus.Closing }
            if (!available) LaunchedEffect(transfer) { if (requested === transfer) requested = null }
            else LiveEditorReview(service, id, bookGuestLabel(requireNotNull(guest), peers), transfer.path,
                ReadOnlyGuestFiles.Text(transfer.baseline), editorLaunchPending,
                dismiss = { requested = null }, unavailable = {},
                launch = { launcher ->
                    if (requested === transfer && current()) {
                        requested = null
                        launchEditor(launcher, transfer)
                    }
                }, handoff = transfer, current = { requested === transfer && current() })
        }
        val readBack = draftReadBackAction(service, id, draft, sessions,
            live = liveActive && live && requested == null && !editorLaunchPending,
            idle = busy == null, visibleOwner = activeOwner)
        GuestFilesEditor(draft, busy, state.problem?.let { operationLabel(it) }, state.notice, owners,
            active = liveActive, reload = files::reloadDraft, compare = files::compareDraft, androidCopy = pickers.copyDraftToAndroid,
            browse = if (live) ({ state.browsingLiveWithDraft = true }) else null,
            manage = manageSessions, terminal = returnToTerminal, pathInfo = { state.details = draft.path },
            checkAgainstLinux = readBack,
            continueInTerminal = if (eligible) ({
                if (requested == null && activeOwner() && state.editorIdentity === editor &&
                    service.sessions.sessions.value === sessions) {
                    requested = DraftHandoff.offer(draft)
                    if (requested == null) state.problem = service.getString(R.string.live_context_editor_stale)
                }
            }) else null,
            save = { files.save() }, copy = {
                state.clearFeedback()
                state.form = FileForm(FileCommand.SaveCopy, requireNotNull(draft.path))
            }, close = ::closeEditor, guest = environmentName,
            pinForLater = if (liveActive && owners > 0 && draft.dirty && pin != null) ({
                if (state.editorIdentity === editor) pin(editor)
            }) else null)
    } else {
        val guarded = state.reviewedFolder == path
        val listing = remember(files, path, state.revision, guarded) { GuestListing() }
        DisposableEffect(listing, liveActive) {
            listing.visible = liveActive
            onDispose { listing.visible = false }
        }
        LaunchedEffect(listing, busy == null) {
            if (busy != null || listing.started) return@LaunchedEffect
            listing.started = true
            var entries = emptyList<GuestFiles.Entry>()
            var projectPath: String? = null
            fun done(failure: Exception?) {
                if (failure == null) {
                    listing.projectPath = projectPath
                    listing.rows = entries
                    if (draft.directory == path) preferences.visit(path)
                } else listing.problem = if (guarded && failure is GuestFileChanged)
                    service.getString(R.string.patch_folder_changed)
                else failure.message ?: service.getString(R.string.boundary_failed)
            }
            try {
                service.environments.fileOperation(id, service.sessions, service.getString(R.string.files_working),
                    ::done) {
                    entries = it.reviewedListing(path, guarded)
                    // Bind the handoff to this exact successful listing, not user input, a
                    // selected row, or the target of a symlink with another name.
                    if (openProject != null) projectPath = observedProjectFolder(path, it.canonicalPath(path))
                }
            } catch (failure: Exception) { done(failure) }
        }
        val error = listing.problem ?: state.problem
        val loading = listing.rows == null && listing.problem == null
        val stage = busy ?: if (loading) stringResource(R.string.files_working) else null
        val folder = listing.projectPath
        val revision = state.revision
        Column(Modifier.fillMaxSize()) {
            val spot = state.spot
            if (liveActive && spot != null && stage == null && folder == path && owners == 0) {
                val row = listing.rows?.singleOrNull { spot.matches(path, it) }
                if (row != null) PatchShortcut(spot, open = {
                    if (listing.visible && state.revision == revision && draft.directory == path &&
                        service.sessions.sessions.value === sessions) files.openSpot(row, spot)
                }, clear = { if (state.spot === spot) state.spot = null })
            }
            Box(Modifier.weight(1f)) {
                GuestFilesBrowser(path, listing.rows.orEmpty(), listing.rows != null, stage,
                    error?.let { operationLabel(it) }, state.notice, sessions.size < SESSION_LIMIT && !editorLaunchPending,
                    cancel = if (state.running != null && id in progress) ({ service.environments.cancel(id) }) else null,
                    clearNotice = state::clearFeedback, navigate = files::navigate,
                    open = files::open, actions = files::inspect,
                    openProject = if (openProject != null && liveActive && folder != null && stage == null && !editorLaunchPending)
                        ({ candidate ->
                            if (listing.visible && candidate == folder && draft.directory == folder && state.revision == revision &&
                                draft.canStartLiveDraft && state.details == null && state.usage == null &&
                                service.sessions.sessions.value === sessions && service.environments.progress.value.isEmpty()
                            ) openProject(folder)
                        }) else null,
                    task = { task ->
                        state.clearFeedback()
                        when (task) {
                            FolderTask.Terminal -> terminal(id, path)
                            FolderTask.Path -> state.details = path
                            FolderTask.Refresh -> state.revision++
                            FolderTask.Import -> pickers.importFile()
                            FolderTask.External -> pickers.external()
                            FolderTask.NewFolder -> state.form = FileForm(FileCommand.Folder, path)
                            FolderTask.NewText -> state.form = FileForm(FileCommand.New, path)
                            FolderTask.GoTo -> state.form = FileForm(FileCommand.Go, path)
                            FolderTask.Storage -> {
                                var usage = 0L to 0L
                                files.submit(R.string.storage_usage, completed = { state.usage = usage }) {
                                    usage = it.usage() to service.filesDir.usableSpace
                                }
                            }
                        }
                    })
            }
        }
    }

    val form = state.form
    when {
        state.details != null -> FilePathDialog(requireNotNull(state.details)) { state.details = null }
        state.usage != null -> {
            val context = LocalContext.current
            val (used, free) = requireNotNull(state.usage)
            AlertDialog(onDismissRequest = { state.usage = null }, title = { Text(stringResource(R.string.storage_usage)) },
                text = { Text(stringResource(R.string.storage_usage_result,
                    android.text.format.Formatter.formatShortFileSize(context, used),
                    android.text.format.Formatter.formatShortFileSize(context, free))) },
                confirmButton = { TextButton({ state.usage = null }) { Text(stringResource(R.string.close_label)) } })
        }
        form == null -> Unit
        form.command == FileCommand.Discard -> FileConfirmation(files, form, state.running == null)
        occupied -> Unit
        form.command == FileCommand.Menu -> EntryActions(files, form, pickers, busy == null)
        else -> FileConfirmation(files, form, busy == null)
    }
}

private class GuestListing {
    var started = false
    var visible = false
    var projectPath: String? = null
    var rows by mutableStateOf<List<GuestFiles.Entry>?>(null)
    var problem by mutableStateOf<String?>(null)
}

@Composable
private fun FilePathDialog(path: String, dismiss: () -> Unit) {
    val clipboardTitle = stringResource(R.string.full_path)
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.full_path)) },
        text = {
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(path, style = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                }
                if (failed) Text(stringResource(R.string.live_context_copy_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                try {
                    val clip = ClipData.newPlainText(clipboardTitle, path)
                    clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                    checkNotNull(context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                    dismiss()
                } catch (_: RuntimeException) { failed = true }
            }) { Text(stringResource(R.string.copy_label)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close_label)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntryActions(files: GuestFileWork, form: FileForm, pickers: GuestPickers, idle: Boolean) {
    val state = files.state
    val entry = requireNotNull(form.entry)
    val link = entry.link
    val target = form.link
    fun dismiss() { state.form = null }
    fun choose(command: FileCommand) { state.form = FileForm(command, form.path, entry) }
    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SheetHeader(entry.name, ::dismiss, Modifier.padding(horizontal = 24.dp))
            if (link) {
                Text(stringResource(R.string.link_actions_help), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium)
                if (target != GuestLink.File) SettingsHint(stringResource(when (target) {
                    GuestLink.Checking -> if (idle) R.string.link_unavailable else R.string.link_checking
                    GuestLink.Folder -> R.string.link_export_folder
                    else -> R.string.link_unavailable
                }), Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            }
            SheetAction(stringResource(when {
                link -> R.string.follow_link
                entry.directory -> R.string.open_folder
                else -> R.string.edit_text
            }), if (entry.directory) R.drawable.ic_files else R.drawable.ic_edit,
                enabled = idle && (!link || target == GuestLink.File || target == GuestLink.Folder)) {
                dismiss()
                files.open(entry)
            }
            SheetAction(stringResource(if (link) R.string.move_link else R.string.rename_move), R.drawable.ic_edit, idle) {
                choose(FileCommand.Move)
            }
            SheetAction(stringResource(if (link) R.string.copy_link else R.string.copy_label), R.drawable.ic_copy, idle) {
                choose(FileCommand.Copy)
            }
            if (!entry.directory) SheetAction(stringResource(if (link) R.string.export_target_file else R.string.export_file),
                R.drawable.ic_upload, idle && (!link || target == GuestLink.File)) {
                dismiss()
                pickers.export(form)
            }
            SheetAction(stringResource(R.string.full_path), R.drawable.ic_info) { dismiss(); state.details = form.path }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SheetAction(stringResource(if (link) R.string.delete_link else R.string.delete_menu),
                R.drawable.ic_delete, idle, destructive = true) { choose(FileCommand.Delete) }
        }
    }
}

@Composable
private fun FileConfirmation(files: GuestFileWork, form: FileForm, idle: Boolean) {
    val state = files.state
    val command = form.command
    val link = form.entry?.link == true
    val absolute = command in listOf(FileCommand.Go, FileCommand.Copy, FileCommand.Move, FileCommand.SaveCopy)
    val editing = command != FileCommand.Discard && command != FileCommand.Delete
    val destructive = !editing || form.replace
    val title = when {
        command == FileCommand.Delete && link -> R.string.delete_link
        command == FileCommand.Move && link -> R.string.move_link
        command == FileCommand.Copy && link -> R.string.copy_link
        else -> command.title
    }
    val valid = when {
        !editing -> true
        absolute -> form.input.startsWith('/') && form.input.none(Char::isISOControl) &&
            (command == FileCommand.Go || form.input != form.path && validGuestName(form.input.substringAfterLast('/')))
        else -> validGuestName(form.input)
    }
    fun dismiss() { if (state.running == null) state.form = null }
    AlertDialog(onDismissRequest = ::dismiss, title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (command) {
                    FileCommand.Delete -> Text(stringResource(if (link) R.string.delete_link_details else R.string.file_delete_details, ltr(form.path)))
                    FileCommand.Discard -> {
                        Text(draftDisplayPath(form.path), style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                        Text(stringResource(if (files.draft.recovery?.protectsGuest == true) R.string.draft_discard_recovery
                            else R.string.discard_edits_details))
                    }
                    FileCommand.Import -> Text(stringResource(R.string.file_import_destination, ltr(form.path)))
                    FileCommand.SaveCopy -> Text(stringResource(if (state.conflict) R.string.conflict_copy_hint else R.string.ff_copy_hint))
                    FileCommand.Go -> Unit
                    else -> SettingsHint(ltr(form.path))
                }
                if (editing) {
                    OutlinedTextField(form.input, {
                        if (it.length <= 4096) { form.input = it; form.replace = false; state.clearFeedback() }
                    }, Modifier.fillMaxWidth(), enabled = idle, singleLine = true,
                        isError = !valid && form.input.isNotEmpty(),
                        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr, fontFamily = FontFamily.Monospace),
                        label = { Text(stringResource(if (absolute) R.string.absolute_guest_path else R.string.name_label)) })
                    if (!valid && form.input.isNotEmpty()) SettingsHint(stringResource(
                        if (absolute) R.string.ff_absolute else R.string.single_file_name_required))
                }
                if (command == FileCommand.Import) SettingsGroup {
                    SwitchRow(stringResource(R.string.file_allow_replace), stringResource(R.string.ff_replace_hint),
                        form.replace, enabled = idle && valid) { form.replace = it }
                }
                if (state.running != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (command != FileCommand.Discard) state.problem?.let { Text(operationLabel(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { files.commit(form) }, enabled = idle && valid,
                colors = ButtonDefaults.textButtonColors(contentColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)) {
                Text(stringResource(when {
                    command == FileCommand.Delete -> R.string.delete_permanently
                    form.replace -> R.string.import_replace
                    command == FileCommand.Go -> R.string.open_folder
                    else -> title
                }))
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (state.running != null) files.service.environments.cancel(files.id) else dismiss()
            }) { Text(stringResource(R.string.cancel_label)) }
        })
}
