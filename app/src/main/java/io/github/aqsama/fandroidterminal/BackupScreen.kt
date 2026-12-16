// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.linux.BackupPasswordRequired
import io.github.aqsama.fandroidterminal.runtime.linux.WorkspaceBackup
import io.github.aqsama.fandroidterminal.sessions.TerminalService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupScreen(service: TerminalService, preferences: Preferences, workspace: WorkspaceState) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val environments by service.environments.environments.collectAsStateWithLifecycle()
    val prepared by service.environments.workspaceRestore.collectAsStateWithLifecycle()
    val outcomes by service.environments.operationResults.collectAsStateWithLifecycle()
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    var restoreMode by rememberSaveable { mutableStateOf(false) }
    var groups by rememberSaveable { mutableStateOf(PortableSettings.groups.keys.toList()) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var includeEnvironments by rememberSaveable { mutableStateOf(true) }
    var encrypt by rememberSaveable { mutableStateOf(true) }
    // Deliberately not saveable: passwords do not enter saved-instance state.
    var password by remember { mutableStateOf("") }
    var restoreUri by workspace::unlockUri
    var restorePassword by remember { mutableStateOf("") }
    var restoreError by workspace::unlockError
    var result by workspace::backupResult
    val failed = stringResource(R.string.studio_backup_failed)
    val interrupted = stringResource(R.string.studio_backup_interrupted)
    val partial = stringResource(R.string.studio_backup_partial)
    val completed = stringResource(R.string.backup_completed)
    val omitted = stringResource(R.string.studio_settings_omitted)
    val restoreComplete = stringResource(R.string.backup_restore_complete)
    val ready = environments.filter { it.ready }
    val chosen = if (includeEnvironments) selected.filter { id -> ready.any { it.id == id } } else emptyList()
    val blocked = chosen.any { id -> sessions.any { it.environmentId == id } }
    val busy = progress.isNotEmpty() || workspace.pendingBackup != null
    val restoreAvailable by key(prepared?.reviewId) { produceState<List<String>>(emptyList(), prepared) {
        value = prepared?.let { staged ->
            withContext(Dispatchers.Default) {
                val json = org.json.JSONObject(staged.settings.toString(Charsets.UTF_8))
                PortableSettings.groups.filterValues { keys -> keys.any { json.has(it) } }.keys.toList()
            }
        }.orEmpty()
    } }
    val portable = remember { PortableSettings(context.applicationContext) }
    val availableGroups = portable.availableGroups()
    val exportGroups = groups.filter { it in availableGroups }
    // Snapshot chooser intent; later edits cannot silently retarget the reviewed operation.

    fun prepare(): BackupRequest {
        require(!encrypt || password.length in 8..1024) { resources.getString(R.string.backup_password_help) }
        return BackupRequest(exportGroups, chosen, if (encrypt) password else null, includeEnvironments)
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val plan = workspace.pendingBackup; workspace.pendingBackup = null
        if (uri != null && plan == null) result = interrupted
        if (uri != null && plan != null) try {
            val target = environments.filter { it.id in plan.environments }
            check(target.size == plan.environments.size && target.all { it.ready })
            check(service.sessions.sessions.value.none { it.environmentId in plan.environments }) { resources.getString(R.string.backup_close_sessions) }
            result = null
            var omittedSettings = false
            service.environments.operation("workspace-backup", "Exporting workspace backup…", { failure ->
                result = when {
                    failure != null -> failure.message ?: failed
                    omittedSettings -> omitted
                    else -> completed
                }
            }, targets = plan.environments.toSet()) { files, cancel, report ->
                val settings = portable.export(plan.groups.toSet()) { omittedSettings = it.isNotEmpty() }
                val secret = plan.password?.toCharArray()
                try { requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { resources.getString(R.string.backup_open_output_failed) }.use { out ->
                    WorkspaceBackup(files, context.cacheDir, cancel, report).export(settings, target, out, secret)
                } } finally { secret?.fill('\u0000') }
            }
        } catch (e: Exception) { result = e.message }
        password = ""
    }
    fun readBackup(uri: String, passwordText: String? = null) {
        result = null
        var incoming: WorkspaceBackup.PreparedRestore? = null
        try {
            service.environments.operation("workspace-backup", "Restoring workspace backup…", { failure ->
                when (failure) {
                    is BackupPasswordRequired -> { restoreUri = uri; restoreError = null }
                    null -> {
                        val staged = incoming
                        if (staged != null) {
                            service.environments.closePreparedRestore()
                            service.environments.workspaceRestore.value = staged
                        }
                        restoreUri = null; restoreError = null
                    }
                    else -> {
                        runCatching { incoming?.close() }
                        if (restoreUri != null) restoreError = failure.message ?: failed else result = failure.message ?: failed
                    }
                }
            }, targets = emptySet()) { files, cancel, report ->
                val secret = passwordText?.toCharArray()
                try {
                    incoming = requireNotNull(context.contentResolver.openInputStream(android.net.Uri.parse(uri))) {
                        resources.getString(R.string.backup_open_input_failed)
                    }.use { input ->
                        WorkspaceBackup(files, context.cacheDir, cancel, report).prepare(input, secret) { portable.validate(it) }
                    }
                } finally { secret?.fill('\u0000') }
            }
        } catch (e: Exception) { if (restoreUri != null) restoreError = e.message else result = e.message }
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val plan = workspace.pendingBackup; workspace.pendingBackup = null
        if (uri != null && plan == null) result = interrupted
        if (uri != null && plan != null) readBackup(uri.toString())
    }
    if (prepared == null && restoreUri != null) AlertDialog(onDismissRequest = { if (progress.isEmpty()) { restoreUri = null; restorePassword = "" } },
        title = { Text(stringResource(R.string.backup_unlock)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(restorePassword, { if (it.length <= 1024) restorePassword = it; restoreError = null },
                label = { Text(stringResource(R.string.backup_password)) }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true, isError = restoreError != null,
                modifier = Modifier.fillMaxWidth())
            restoreError?.let { Text(operationLabel(it), color = MaterialTheme.colorScheme.error) }
            if ("workspace-backup" in progress) LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = { TextButton(enabled = progress.isEmpty() && restorePassword.length in 8..1024, onClick = {
            val secret = restorePassword; restorePassword = ""; restoreError = null
            restoreUri?.let { readBackup(it, secret) }
        }) { Text(stringResource(R.string.backup_unlock)) } },
        dismissButton = { TextButton(onClick = { if ("workspace-backup" in progress) service.environments.cancel("workspace-backup") else { restoreUri = null; restorePassword = "" } }) { Text(stringResource(R.string.cancel_label)) } })
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp)) {
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!restoreMode, { restoreMode = false }, SegmentedButtonDefaults.itemShape(0, 2)) {
                        Text(stringResource(R.string.backup_mode_export))
                    }
                    SegmentedButton(restoreMode, { restoreMode = true }, SegmentedButtonDefaults.itemShape(1, 2)) {
                        Text(stringResource(R.string.backup_mode_restore))
                    }
                }
            }
            if ("workspace-backup" in progress) item {
                SettingsGroup {
                    ListItem(colors = backupRowColors(), headlineContent = { Text(operationLabel(progress["workspace-backup"].orEmpty())) },
                        supportingContent = { LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp)) })
                    NavigationRow(R.drawable.ic_close, stringResource(R.string.cancel_label)) { service.environments.cancel("workspace-backup") }
                }
            }
            val message = result ?: outcomes["workspace-backup"]?.takeUnless { it == "Complete" }
            if (message != null) item { Text(operationLabel(message), style = MaterialTheme.typography.bodyMedium) }
            if (restoreMode) {
                item {
                    FeatureEmptyState(R.drawable.ic_restore, stringResource(R.string.backup_restore_heading), stringResource(R.string.backup_restore_intro))
                    Button(enabled = !busy && prepared == null, modifier = Modifier.fillMaxWidth(), onClick = {
                        try {
                            workspace.pendingBackup = BackupRequest(PortableSettings.groups.keys.toList(), emptyList(), null, true)
                            restore.launch(arrayOf("application/octet-stream", "*/*"))
                        } catch (e: Exception) { workspace.pendingBackup = null; result = e.message }
                    }) { Text(stringResource(R.string.backup_choose_file)) }
                }
                item { SettingsDetails(stringResource(R.string.backup_compatibility)) { Text(stringResource(R.string.backup_scope_help)) } }
            } else {
                item {
                    FeatureEmptyState(R.drawable.ic_storage, stringResource(R.string.backup_export_heading), stringResource(R.string.backup_export_intro))
                }
                item {
                    SettingsGroup(stringResource(R.string.backup_settings_title)) {
                        if (availableGroups.isEmpty()) {
                            ListItem(colors = backupRowColors(), headlineContent = { Text(stringResource(R.string.studio_no_custom_settings)) })
                        }
                        availableGroups.forEach { group ->
                            BackupChoice(stringResource(backupGroupLabel(group)), group in groups, enabled = !busy) { checked ->
                                groups = if (checked) groups + group else groups - group
                            }
                        }
                    }
                }
                item {
                    SettingsGroup(stringResource(R.string.backup_environment_files)) {
                        SwitchRow(stringResource(R.string.backup_include_environment_files),
                            summary = stringResource(R.string.backup_environment_files_hint), checked = includeEnvironments && ready.isNotEmpty(),
                            icon = R.drawable.ic_environments, enabled = !busy && ready.isNotEmpty()) { includeEnvironments = it }
                        if (ready.isEmpty()) {
                            ListItem(colors = backupRowColors(), headlineContent = { Text(stringResource(R.string.backup_no_environments)) })
                        }
                        if (includeEnvironments) ready.forEach { environment ->
                            BackupChoice(environment.name, environment.id in selected, enabled = !busy,
                                summary = if (sessions.any { it.environmentId == environment.id }) stringResource(R.string.backup_close_sessions)
                                else "${environment.distribution} ${environment.release}") { checked ->
                                selected = if (checked) selected + environment.id else selected - environment.id
                            }
                        }
                    }
                }
                item {
                    SettingsGroup(stringResource(R.string.backup_security_heading)) {
                        SwitchRow(stringResource(R.string.backup_encrypt), checked = encrypt, icon = R.drawable.ic_shield,
                            enabled = !busy) { encrypt = it; if (!it) password = "" }
                    }
                    if (encrypt) OutlinedTextField(password, { if (it.length <= 1024) password = it }, label = { Text(stringResource(R.string.backup_password)) },
                        supportingText = { Text(stringResource(R.string.backup_password_help)) }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    else Text(stringResource(R.string.backup_unencrypted_warning), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.backup_content_summary, exportGroups.size, chosen.size),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (blocked) Text(stringResource(R.string.backup_close_sessions), color = MaterialTheme.colorScheme.error)
                        Button(modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && !blocked && (exportGroups.isNotEmpty() || chosen.isNotEmpty()) && (!encrypt || password.length in 8..1024),
                            onClick = {
                                try { workspace.pendingBackup = prepare(); export.launch("FAndroidTerminal-workspace.fatworkspace") }
                                catch (e: Exception) { workspace.pendingBackup = null; result = e.message }
                            }) {
                            Icon(painterResource(R.drawable.ic_upload), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.backup_export))
                        }
                        SettingsDetails(stringResource(R.string.backup_what_is_included)) { Text(stringResource(R.string.backup_portability_help)) }
                    }
                }
            }
        }
    }
    prepared?.let { staged -> key(staged.reviewId) {
        // Settings overwrite local values. A review always starts with them unselected. Only an
        // Activity recreation showing the same staged file may restore previous choices.
        var restoreSelection by rememberSaveable { mutableStateOf(staged.environments.map { it.originalId }) }
        var restoreGroups by rememberSaveable { mutableStateOf(listOf<String>()) }
        val withinCapacity = environments.size + restoreSelection.size <= 20
        AlertDialog(onDismissRequest = { if (progress.isEmpty()) service.environments.closePreparedRestore() },
            title = { Text(stringResource(R.string.backup_restore_review)) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(stringResource(R.string.backup_restore_intro)) }
                    if (result != null && progress.isEmpty()) item { Text(result.orEmpty(), color = MaterialTheme.colorScheme.error) }
                    if ("workspace-backup" in progress) item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(operationLabel(progress["workspace-backup"].orEmpty()), style = MaterialTheme.typography.bodySmall)
                    }
                    if (staged.environments.isEmpty() && restoreAvailable.isEmpty()) item {
                        Text(stringResource(R.string.studio_empty_restore), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!withinCapacity) item {
                        Text(stringResource(R.string.backup_restore_capacity), color = MaterialTheme.colorScheme.error)
                    }
                    if (staged.environments.isNotEmpty()) item {
                        SettingsGroup(stringResource(R.string.backup_new_environment_copies)) {
                            staged.environments.forEach { entry ->
                                BackupChoice(entry.name, entry.originalId in restoreSelection, enabled = progress.isEmpty(),
                                    summary = "${entry.distribution} ${entry.release}") { checked ->
                                    restoreSelection = if (checked) restoreSelection + entry.originalId else restoreSelection - entry.originalId
                                }
                            }
                        }
                    }
                    if (restoreAvailable.isNotEmpty()) item {
                        Text(stringResource(R.string.backup_restore_settings_warning), style = MaterialTheme.typography.bodySmall)
                        SettingsGroup(stringResource(R.string.backup_settings_title)) {
                            restoreAvailable.forEach { group ->
                                BackupChoice(stringResource(backupGroupLabel(group)), group in restoreGroups, enabled = progress.isEmpty()) { checked ->
                                    restoreGroups = if (checked) restoreGroups + group else restoreGroups - group
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = withinCapacity && progress.isEmpty() && (restoreSelection.isNotEmpty() || restoreGroups.any { it in restoreAvailable }), onClick = {
                val ids = restoreSelection.toSet(); val chosenGroups = restoreGroups.filter { it in restoreAvailable }.toSet()
                try {
                    var settingsFailed = false
                    check(service.environments.workspaceRestore.value === staged)
                    service.environments.operation("workspace-backup", "Restoring workspace backup…", { failure ->
                        if (!staged.isAvailable && service.environments.workspaceRestore.value === staged) {
                            service.environments.closePreparedRestore()
                        }
                        if (failure == null) preferences.reload()
                        result = when {
                            settingsFailed -> partial
                            failure != null -> failure.message ?: failed
                            else -> restoreComplete
                        }
                    }, targets = emptySet()) { files, cancel, report ->
                        val restored = staged.restore(ids, cancel, report)
                        try {
                            if (chosenGroups.isNotEmpty()) portable.restore(restored.settings, chosenGroups,
                                restored.identities, files.load().map { it.id }.toSet())
                        } catch (failure: Exception) {
                            if (restored.identities.isEmpty()) throw failure
                            // The new copies are committed. Consume this plan and let the service
                            // reload the environment list instead of duplicating them on Retry.
                            settingsFailed = true
                        }
                    }
                } catch (e: Exception) { result = e.message }
            }) { Icon(painterResource(R.drawable.ic_restore), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.backup_restore_selected)) } },
            dismissButton = { TextButton(onClick = { if ("workspace-backup" in progress) service.environments.cancel("workspace-backup") else service.environments.closePreparedRestore() }) { Text(stringResource(R.string.cancel_label)) } })
    } }

}

private fun backupGroupLabel(group: String): Int = when (group) {
    "appearance" -> R.string.settings_appearance
    "input" -> R.string.backup_input
    "startup" -> R.string.backup_startup
    else -> R.string.guest_defaults_title
}

@Composable
private fun backupRowColors() = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)

@Composable
private fun BackupChoice(title: String, checked: Boolean, enabled: Boolean, summary: String? = null, change: (Boolean) -> Unit) {
    ListItem(colors = backupRowColors(), modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        headlineContent = { Text(title) }, supportingContent = summary?.let { { Text(it) } },
        trailingContent = { Checkbox(checked, onCheckedChange = null, enabled = enabled) })
}
