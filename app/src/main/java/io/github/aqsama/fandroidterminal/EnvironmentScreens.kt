// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages
import io.github.aqsama.fandroidterminal.sessions.TerminalService

/** An external picker result can only apply to the request that opened it. */
private const val RESTORE = "restore"

@Composable
internal fun EnvironmentsPage(
    service: TerminalService, open: (String?, String?) -> Unit, files: (String) -> Unit,
    settings: (String) -> Unit, resume: (String) -> Unit = { open(it, null) }, manageSessions: (String) -> Unit,
    vm: () -> Unit, device: () -> Unit, packages: (String) -> Unit, backups: (() -> Unit)? = null,
    hasDraft: (String) -> Boolean = { false }, launchPending: Boolean = false,
    project: ((String) -> Unit)? = null,
) {
    val manager = service.environments
    val environments by manager.environments.collectAsStateWithLifecycle()
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val progress by manager.progress.collectAsStateWithLifecycle()
    val prepared by manager.workspaceRestore.collectAsStateWithLifecycle()
    val batch by manager.packageBatchRunning.collectAsStateWithLifecycle()
    val targets by manager.packageBatchOutcomes.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    val resources = LocalResources.current
    val list = rememberLazyListState()
    var installing by rememberSaveable { mutableStateOf(false) }
    var prompt by remember { mutableStateOf<Pair<String, LinuxEnvironment?>?>(null) }
    var pendingPicker by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var blockedId by remember { mutableStateOf<String?>(null) }
    var draftBlockedId by remember { mutableStateOf<String?>(null) }
    var detailId by remember { mutableStateOf<String?>(null) }

    fun clearIssue() {
        error = null
        blockedId = null
        draftBlockedId = null
    }
    fun mayDelete(guest: LinuxEnvironment): Boolean {
        if (!hasDraft(guest.id)) return true
        clearIssue()
        draftBlockedId = guest.id
        error = resources.getString(R.string.distro_delete_draft, bookGuestLabel(guest, environments, false))
        return false
    }
    fun startRegular(id: String?) {
        if (launchPending || service.sessions.sessions.value.size >= SESSION_LIMIT) return
        if (id != null) {
            // The roster can change between rendering the affordance and the tap.
            if (service.sessions.sessions.value.any { it.environmentId == id && it.mode == ExecutionMode.Chroot }) {
                manageSessions(id)
                return
            }
            if (!manager.supported || !manager.canLaunch(id)) return
        }
        open(id, null) // Never reuses an elevated session mode.
    }
    fun failure(e: Throwable) { error = e.message ?: resources.getString(R.string.boundary_failed) }
    fun requireClosed(id: String): Boolean {
        if (service.sessions.sessions.value.none { it.environmentId == id }) return true
        blockedId = id
        error = resources.getString(R.string.distro_sessions_locked)
        return false
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val id = pendingPicker
        pendingPicker = null
        if (uri != null) when {
            id == null || id == RESTORE -> error = resources.getString(R.string.studio_backup_interrupted)
            requireClosed(id) -> runCatching {
                manager.snapshot(id, service.sessions) {
                    resolver.openOutputStream(uri, "wt") ?: error(resources.getString(R.string.backup_open_output_failed))
                }
            }.onFailure(::failure)
        }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = pendingPicker == RESTORE
        pendingPicker = null
        if (uri != null && !expected) error = resources.getString(R.string.studio_backup_interrupted)
        if (uri != null && expected) runCatching {
            manager.restore {
                resolver.openInputStream(uri) ?: error(resources.getString(R.string.backup_open_input_failed))
            }
        }.onFailure(::failure)
    }

    LaunchedEffect(progress.keys, error) {
        if (progress.isNotEmpty() || error != null) list.scrollToItem(0)
        detailId?.let { if (it !in progress) detailId = null }
    }
    LaunchedEffect(blockedId, sessions) {
        if (blockedId != null && sessions.none { it.environmentId == blockedId }) clearIssue()
    }
    fun action(guest: LinuxEnvironment, command: String) {
        clearIssue()
        if (command == "Delete" && !mayDelete(guest)) return
        if (command in setOf("Backup", "Clone", "Delete") && !requireClosed(guest.id)) return
        if (command == "Retry") runCatching { manager.install(guest.id) }.onFailure(::failure)
        else prompt = command to guest
    }
    if (!manager.isLoaded) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val chrootOwners = sessions.mapNotNull { if (it.mode == ExecutionMode.Chroot) it.environmentId else null }.toSet()
    val shownTask = progress.keys.singleOrNull()
    EnvironmentList(
        environments, sessions.groupingBy { it.environmentId }.eachCount(), sessions.count { it.archived },
        progress, manager.supported, list, error, blockedId, ::clearIssue,
        install = { clearIssue(); installing = true },
        restore = { clearIssue(); prompt = RESTORE to null },
        restoreDetails = { detailId = shownTask },
        open = ::startRegular, files = files, settings = settings, manageSessions = manageSessions,
        action = ::action, cancel = manager::cancel, resume = { id ->
            // Resume must not create a session or silently switch execution authority if
            // the roster changed while this action was still visible.
            val currentOwners = service.sessions.sessions.value.filter { it.environmentId == id }
            if (currentOwners.isNotEmpty()) {
                if ((id in chrootOwners) == currentOwners.any { it.mode == ExecutionMode.Chroot }) resume(id)
                else manageSessions(id)
            }
        }, vm = vm, device = device, packages = packages,
        archivedCounts = sessions.filter { it.archived }.groupingBy { it.environmentId }.eachCount(),
        batchTargets = if (batch) targets.keys else emptySet(),
        pendingRestore = prepared != null, backups = backups,
        draftBlockedId = draftBlockedId, returnToDraft = { id -> clearIssue(); files(id) },
        chrootOwners = chrootOwners, launchPending = launchPending, project = project,
    )
    detailId?.let { id ->
        progress[id]?.let { stage ->
            val guest = environments.firstOrNull { it.id == id }
            val title = guest?.let { bookGuestLabel(it, environments) } ?: operationTitle(id)
            OperationDetails(title, stage, batch = batch && id in targets && targets.size > 1) { detailId = null }
        }
    }
    if (installing) InstallEnvironmentDialog("Debian ${environments.size + 1}", { installing = false }, manager::create)
    prompt?.let { (command, guest) ->
        val label = stringResource(when (command) {
            "Rename" -> R.string.rename_label
            "Clone" -> R.string.env_clone
            "Backup" -> R.string.env_export
            RESTORE -> R.string.distro_restore
            else -> R.string.env_delete
        })
        val name = guest?.name.orEmpty()
        // The editable value and backup filename are raw. A confirmation names
        // the actual target, even for duplicate names and mixed RTL/LTR text.
        val targetLabel = guest?.let { bookGuestLabel(it, environments) }.orEmpty()
        Prompt(label, name, label = if (command == "Rename") stringResource(R.string.env_name) else "",
            message = when (command) {
                "Delete" -> stringResource(R.string.env_delete_confirm, targetLabel)
                "Clone" -> stringResource(R.string.env_clone_confirm, targetLabel)
                "Backup" -> stringResource(R.string.distro_export_warning, targetLabel)
                "Rename" -> targetLabel
                RESTORE -> stringResource(R.string.distro_import_help)
                else -> ""
            },
            confirm = if (command == RESTORE) stringResource(R.string.choose_backup) else label,
            destructive = command == "Delete", dismiss = { prompt = null },
        ) { value ->
            check(guest == null || guest in manager.environments.value) {
                resources.getString(R.string.setup_target_changed)
            }
            when (command) {
                "Rename" -> manager.rename(requireNotNull(guest).id, value)
                "Clone" -> manager.snapshot(requireNotNull(guest).id, service.sessions)
                "Delete" -> requireNotNull(guest).let { target ->
                    // A prompt is not a reservation; recheck the exact guest before submitting.
                    if (mayDelete(target) && requireClosed(target.id)) manager.delete(target.id, service.sessions)
                }
                RESTORE, "Backup" -> if (pendingPicker == null) {
                    pendingPicker = guest?.id ?: RESTORE
                    try {
                        if (command == RESTORE) restore.launch(arrayOf("*/*"))
                        else export.launch("$name.fatbackup")
                    } catch (e: Exception) {
                        pendingPicker = null
                        throw e
                    }
                }
            }
        }
    }
}

/** The single service operation has its own lane, distinct from installed or recoverable instances. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EnvironmentList(
    environments: List<LinuxEnvironment>, sessionCounts: Map<String?, Int>, archivedCount: Int,
    progress: Map<String, String>, supported: Boolean, list: LazyListState = rememberLazyListState(),
    error: String? = null, blockedId: String? = null, dismissError: () -> Unit, install: () -> Unit, restore: () -> Unit,
    restoreDetails: () -> Unit, open: (String?) -> Unit, files: (String) -> Unit, settings: (String) -> Unit,
    manageSessions: (String) -> Unit, action: (LinuxEnvironment, String) -> Unit, cancel: (String) -> Unit,
    resume: (String) -> Unit = { open(it) }, vm: () -> Unit = {}, device: () -> Unit = {}, packages: (String) -> Unit = {},
    archivedCounts: Map<String?, Int>? = null, batchTargets: Set<String> = emptySet(),
    pendingRestore: Boolean = false, backups: (() -> Unit)? = null,
    draftBlockedId: String? = null, returnToDraft: (String) -> Unit = files,
    chrootOwners: Set<String> = emptySet(), launchPending: Boolean = false,
    project: ((String) -> Unit)? = null,
) {
    val task = progress.entries.firstOrNull()
    val active = environments.firstOrNull { it.id == task?.key }
    var setupId by rememberSaveable { mutableStateOf<String?>(null) }
    val setup = task?.value?.let { LinuxSetupProgress.parse(it) }
    val provisioning = task?.value == "Provisioning packages…"
    LaunchedEffect(task?.key, setup != null, provisioning) {
        if (task != null && (setup != null || provisioning)) setupId = task.key
    }
    val guests = environments.filterNot { it.id == active?.id }.withSetupFirst(setupId)
    val busy = task != null || batchTargets.isNotEmpty()
    val firstUse = environments.isEmpty() && !busy
    val limit = sessionCounts.values.sum() >= SESSION_LIMIT
    Page(stringResource(R.string.environments_label), showTitle = false) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Never pin so much UI that a short landscape pane or enlarged text loses its scroll area.
            val pin = maxHeight >= 420.dp && maxWidth >= 300.dp && LocalDensity.current.fontScale <= 1.2f
            LazyColumn(
                Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (task != null) {
                    val lane: @Composable () -> Unit = {
                        TaskLane(active, task.key, task.value, restoreDetails, { cancel(task.key) },
                            title = active?.let { bookGuestLabel(it, environments, false) } ?: operationTitle(task.key),
                            setup = setup, batch = task.key in batchTargets && batchTargets.size > 1)
                    }
                    if (pin) stickyHeader(key = "task:${task.key}") { lane() }
                    else item(key = "task:${task.key}") { lane() }
                }
                if (error != null) item(key = "issue") {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.errorContainer) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(operationLabel(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            FlowRow {
                                if (draftBlockedId != null) TextButton(onClick = { returnToDraft(draftBlockedId) }) {
                                    Text(stringResource(R.string.live_return_draft))
                                }
                                val count = sessionCounts[blockedId] ?: 0
                                if (blockedId != null && count > 0) TextButton(onClick = { manageSessions(blockedId) }) {
                                    Text(reviewSessionLabel(count))
                                }
                                TextButton(onClick = dismissError) { Text(stringResource(R.string.dismiss_error)) }
                            }
                        }
                    }
                }
                if (pendingRestore) item(key = "pending") {
                    if (backups != null) NavigationRow(R.drawable.ic_restore, stringResource(R.string.backup_restore_review),
                        stringResource(R.string.distro_pending), backups)
                    else SettingsHint(stringResource(R.string.distro_pending))
                }
                if (limit) item(key = "limit") { SettingsHint(stringResource(R.string.session_limit_hint, archivedCount)) }

                if (firstUse) item(key = "start") {
                    DistroStart(supported, if (supported) install else vm)
                }
                if (!firstUse && !busy && supported) item(key = "add") {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        FilledTonalButton(onClick = install) {
                            DistroActionLabel(R.drawable.ic_add, stringResource(R.string.folio_add_linux))
                        }
                        TextButton(onClick = restore) {
                            DistroActionLabel(R.drawable.ic_restore, stringResource(R.string.distro_restore))
                        }
                    }
                }
                if (busy) item(key = "busy") { SettingsHint(stringResource(R.string.operations_busy_hint)) }
                if (!supported && !firstUse) item(key = "requirements") { SettingsHint(stringResource(R.string.env_arm64)) }

                items(guests, key = { "guest:${it.id}" }) { guest ->
                    val count = sessionCounts[guest.id] ?: 0
                    val chrootOwned = guest.id in chrootOwners
                    EnvironmentCard(guest, count, null, busy,
                        { if (count > 0) resume(guest.id) else open(guest.id) }, { files(guest.id) }, { settings(guest.id) },
                        { command -> action(guest, command) }, {}, atSessionLimit = limit,
                        reviewSessions = { manageSessions(guest.id) }, newSession = { open(guest.id) },
                        packages = { packages(guest.id) }, archivedCount = archivedCounts?.getOrDefault(guest.id, 0),
                        launchAllowed = supported && !launchPending && "workspace-backup" !in progress && guest.id !in batchTargets,
                        supported = supported, chrootOwned = chrootOwned,
                        displayName = bookGuestLabel(guest, environments, false),
                        project = if (supported && !chrootOwned && project != null) ({ project(guest.id) }) else null)
                }
                item(key = "tools") {
                    Column {
                        if (!firstUse) SettingsHeading(stringResource(R.string.distro_other))
                        SettingsRow(
                            stringResource(R.string.folio_instant),
                            Modifier.clickable(enabled = !limit && !launchPending, role = Role.Button) { open(null) },
                            stringResource(R.string.folio_sandbox), R.drawable.ic_android, enabled = !limit && !launchPending,
                            container = MaterialTheme.colorScheme.surface,
                        ) { Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp)) }
                        if (!firstUse || supported) NavigationRow(R.drawable.ic_guest_vm, stringResource(R.string.folio_vm),
                            stringResource(R.string.distro_vm_summary), vm)
                        NavigationRow(R.drawable.ic_tools, stringResource(R.string.device_tools_title),
                            stringResource(R.string.device_tools_summary), device)
                    }
                }
                if ((firstUse && supported) || (backups != null && !pendingRestore)) item(key = "recovery") {
                    Column {
                        SettingsHeading(stringResource(R.string.distro_recovery))
                        if (firstUse && supported) NavigationRow(R.drawable.ic_restore, stringResource(R.string.distro_restore),
                            stringResource(R.string.distro_restore_summary), restore)
                        if (backups != null && !pendingRestore) NavigationRow(R.drawable.ic_storage, stringResource(R.string.backup_title),
                            stringResource(R.string.distro_workspace_summary), backups)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DistroActionLabel(icon: Int, label: String) {
    Icon(painterResource(icon), null, Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(label)
}

@Composable
private fun operationTitle(id: String) = stringResource(when (id) {
    "workspace-backup" -> R.string.backup_title
    RESTORE -> R.string.distro_restore
    else -> R.string.environments_label
})

@Composable
private fun TaskLane(
    guest: LinuxEnvironment?, id: String, stage: String, details: () -> Unit, cancel: () -> Unit,
    title: String, setup: LinuxSetupProgress?, batch: Boolean = false,
) {
    var cancelling by remember(id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val percent = setup?.downloadPercent
    val message = when {
        cancelling -> stringResource(R.string.distro_cancelling)
        setup != null -> setupLabel(setup)
        stage == "Provisioning packages…" && guest?.ready == true -> stringResource(R.string.setup_packages_after)
        else -> operationLabel(stage)
    }
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            val compact = maxWidth < 330.dp || LocalDensity.current.fontScale > 1.2f || batch
            val controls: @Composable () -> Unit = {
                IconButton(onClick = details) {
                    Icon(painterResource(R.drawable.ic_info), stringResource(R.string.operation_details))
                }
                TextButton(enabled = !cancelling, onClick = { cancelling = true; cancel() }) {
                    Text(stringResource(if (batch) R.string.setup_cancel_batch else R.string.cancel_label))
                }
            }
            Column(Modifier.fillMaxWidth().semantics { isTraversalGroup = true },
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (guest != null && !compact) ContextBadge(guest.distribution, small = true)
                    Column(Modifier.weight(1f)) {
                        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (setup != null && !cancelling) {
                            // Announce phase transitions, not each byte count or archive path.
                            Text(stringResource(R.string.setup_system_step, setup.step.ordinal + 1, SystemStep.entries.size),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        }
                        Text(message, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (!compact) controls()
                }
                if (percent == null || cancelling) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
                if (compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically) { controls() }
            }
        }
    }
}

@Composable
private fun OperationDetails(title: String, value: String, batch: Boolean = false, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.operation_details)) },
        text = {
            SelectionContainer(Modifier.verticalScroll(rememberScrollState())) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(operationLabel(value))
                    if (batch) Text(stringResource(R.string.setup_batch_warning))
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close_label)) } })
}

@Composable
internal fun EnvironmentCard(
    environment: LinuxEnvironment, count: Int, stage: String?, managementBusy: Boolean,
    open: () -> Unit, files: () -> Unit, settings: () -> Unit, action: (String) -> Unit, cancel: () -> Unit,
    atSessionLimit: Boolean = false, reviewSessions: () -> Unit = files, newSession: () -> Unit = open,
    packages: (() -> Unit)? = null, archivedCount: Int? = null, launchAllowed: Boolean = true, supported: Boolean = true,
    chrootOwned: Boolean = false, displayName: String = environment.name, project: (() -> Unit)? = null,
) {
    var menu by remember(environment.id, managementBusy) { mutableStateOf(false) }
    var details by remember(environment.id, stage != null) { mutableStateOf(false) }
    val image = LinuxImages.get(environment.distribution)
    val colors = MaterialTheme.colorScheme
    if (stage != null) TaskLane(environment, environment.id, stage, { details = true }, cancel,
        displayName, LinuxSetupProgress.parse(stage))
    else Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // In a narrow pane two 48dp actions would crowd the project name and its ID.
                val stacked = maxWidth < 270.dp || LocalDensity.current.fontScale > 1.25f
                val tools: @Composable () -> Unit = {
                    if (environment.ready) IconButton(onClick = settings) {
                        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.distro_settings, displayName),
                            Modifier.size(21.dp))
                    }
                    if (!managementBusy) Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(painterResource(R.drawable.ic_more), stringResource(R.string.env_manage, displayName))
                        }
                        EnvironmentActionMenu(menu, { menu = false }, environment.ready) { menu = false; action(it) }
                    }
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ContextBadge(environment.distribution, small = stacked)
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                            Text(displayName, style = MaterialTheme.typography.titleMedium)
                            Text(ltr("${image.name} ${environment.release} · ${image.packageManager}"),
                                style = MaterialTheme.typography.labelMedium, color = contextColor(environment.distribution))
                        }
                        if (!stacked) tools()
                    }
                    if (stacked) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { tools() }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (environment.ready) {
                if (project != null) Button(project, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    DistroActionLabel(R.drawable.ic_commands, stringResource(R.string.book_open_project))
                }
                ReadyActions(environment, displayName, count, archivedCount, open, newSession, files, packages, reviewSessions,
                    allowNew = launchAllowed && !atSessionLimit && !chrootOwned, chrootOwned = chrootOwned)
            } else {
                RecoveryActions(environment, managementBusy, supported, action) { details = true }
            }
        }
    }
    if (details) OperationDetails(displayName, stage ?: environment.state) { details = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyActions(
    guest: LinuxEnvironment, displayName: String, count: Int, archived: Int?, open: () -> Unit, newSession: () -> Unit,
    files: () -> Unit, packages: (() -> Unit)?, reviewSessions: () -> Unit, allowNew: Boolean, chrootOwned: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val owned = count > 0
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = open, enabled = owned || allowNew, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
            DistroActionLabel(R.drawable.ic_terminal, stringResource(when {
                owned && chrootOwned -> R.string.distro_resume_chroot
                owned -> R.string.resume_terminal
                else -> R.string.open_terminal
            }))
        }
        if (owned && !chrootOwned) FilledTonalIconButton(onClick = newSession, enabled = allowNew) {
            Icon(painterResource(R.drawable.ic_add), stringResource(R.string.folio_new_regular, displayName))
        }
    }
    if (owned) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = reviewSessions)
            .heightIn(min = 52.dp).padding(vertical = 6.dp, horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(reviewSessionLabel(count), style = MaterialTheme.typography.labelLarge, color = colors.primary)
                SettingsHint(blockedSessionsLabel(count, archived))
                if (chrootOwned) SettingsHint(stringResource(R.string.distro_chroot_locked))
            }
            Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.primary)
        }
    }
    if (guest.provisioning.isNotBlank() && guest.provisioning != "Complete" && guest.provisioning != "Skipped") {
        SettingsHint(stringResource(R.string.distro_packages_incomplete), Modifier.padding(6.dp))
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = files) {
            DistroActionLabel(R.drawable.ic_files, stringResource(R.string.files_label))
        }
        if (packages != null) TextButton(onClick = packages) {
            DistroActionLabel(R.drawable.ic_list, stringResource(if (owned) R.string.routes_packages_browse_only else R.string.packages_title))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecoveryActions(
    guest: LinuxEnvironment, busy: Boolean, supported: Boolean, action: (String) -> Unit, details: () -> Unit,
) {
    val state = guest.state
    val deleting = state.startsWith("Delet")
    val interrupted = state.startsWith("Cancelled") || state.startsWith("Interrupted")
    Text(stringResource(when {
        deleting -> R.string.distro_delete_incomplete
        interrupted -> R.string.installation_paused
        else -> R.string.environment_needs_attention
    }), style = MaterialTheme.typography.titleSmall,
        color = if (interrupted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
    if (!deleting && !interrupted) Text(operationLabel(state), maxLines = 3, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (supported || deleting) FilledTonalButton(onClick = { action(if (deleting) "Delete" else "Retry") }, enabled = !busy) {
            DistroActionLabel(if (deleting) R.drawable.ic_delete else R.drawable.ic_refresh,
                stringResource(if (deleting) R.string.retry_delete else R.string.env_retry))
        }
        TextButton(onClick = details) { Text(stringResource(R.string.operation_details)) }
    }
}

@Composable
internal fun EnvironmentActionMenu(expanded: Boolean, dismiss: () -> Unit, ready: Boolean, action: (String) -> Unit) {
    DropdownMenu(expanded, dismiss) { EnvironmentMenuItems(ready, action) }
}

@Composable
internal fun ColumnScope.EnvironmentMenuItems(ready: Boolean, action: (String) -> Unit) {
    ActionMenuItem(stringResource(R.string.rename_label), R.drawable.ic_edit) { action("Rename") }
    ActionMenuItem(stringResource(R.string.env_clone), R.drawable.ic_copy, enabled = ready) { action("Clone") }
    ActionMenuItem(stringResource(R.string.env_export), R.drawable.ic_upload, enabled = ready) { action("Backup") }
    HorizontalDivider()
    ActionMenuItem(stringResource(R.string.env_delete), R.drawable.ic_delete, destructive = true) { action("Delete") }
}

@Composable
internal fun reviewSessionLabel(count: Int): String =
    androidx.compose.ui.res.pluralStringResource(R.plurals.routes_review_sessions, count, count)

@Composable
internal fun blockedSessionsLabel(count: Int, archivedCount: Int? = null): String {
    val blocking = androidx.compose.ui.res.pluralStringResource(R.plurals.routes_blocking_sessions, count, count)
    if (archivedCount == null || archivedCount <= 0) return blocking
    val archived = androidx.compose.ui.res.pluralStringResource(R.plurals.routes_archived_sessions, archivedCount, archivedCount)
    return stringResource(R.string.routes_blocker_with_archived, blocking, archived)
}
