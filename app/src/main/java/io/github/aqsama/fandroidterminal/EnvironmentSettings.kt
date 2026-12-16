// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.GuestSettingsFailure
import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentStartup
import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuestSettingsPage(service: TerminalService, id: String, packages: () -> Unit = {}, files: () -> Unit = {}, drafts: GuestSettingsDrafts? = null, manageSessions: () -> Unit) {
    val environments by service.environments.environments.collectAsStateWithLifecycle()
    val environment = environments.firstOrNull { it.id == id } ?: return
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val owned = sessions.filter { it.environmentId == id }
    val count = owned.size
    val localDraft = remember(id) { GuestSettingsDraft() }
    val draft = drafts?.forGuest(id) ?: localDraft
    var shells by remember(id) { mutableStateOf(emptyList<String>()) }
    val resources = androidx.compose.ui.platform.LocalResources.current
    var discoveryError by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = packages) {
                Icon(painterResource(R.drawable.ic_list), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text(stringResource(if (count > 0) R.string.routes_packages_browse_only else R.string.packages_title))
            }
            if (count == 0) OutlinedButton(onClick = files) {
                Icon(painterResource(R.drawable.ic_files), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.files_label))
            }
        }
        discoveryError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Box(Modifier.weight(1f)) {
            GuestSettingsContent(environment, count, progress, manageSessions, shells, {
                var found = emptyList<String>()
                try {
                    service.environments.fileOperation(id, service.sessions, "Discovering shells…", { failure ->
                        discoveryError = failure?.message
                        if (failure == null) shells = found
                    }) { guest ->
                        found = (runCatching { guest.read("/etc/shells").lines() }.getOrDefault(emptyList()) + listOf("/bin/sh", "/bin/bash", "/bin/zsh", "/usr/bin/fish"))
                            .map { it.trim() }.filter { it.startsWith('/') }.distinct().take(100)
                            .filter { EnvironmentStartup.acceptsExecutable(guest, it) }
                    }
                } catch (e: Exception) { discoveryError = e.message ?: resources.getString(R.string.check_values) }
            }, archivedCount = owned.count { it.archived }, draft = draft) { value, completed ->
                val latest = service.environments.environments.value.firstOrNull { it.id == id }
                check(latest != null && GuestSettingsValues.from(latest) == GuestSettingsValues.from(environment)) {
                    resources.getString(R.string.routes_guest_changed_again)
                }
                service.environments.saveSettings(GuestSettingsValues.from(value).applyTo(latest), service.sessions, completed)
            }
        }
    }
}

@Composable
internal fun GuestSettingsContent(environment: LinuxEnvironment, count: Int,
    progress: Map<String, String>, manageSessions: () -> Unit, shells: List<String> = emptyList(), discover: (() -> Unit)? = null,
    archivedCount: Int? = null, draft: GuestSettingsDraft? = null, save: (LinuxEnvironment, (Exception?) -> Unit) -> Unit) {
    val id = environment.id
    val localDraft = remember(id) { GuestSettingsDraft() }
    val retained = draft ?: localDraft
    val baseline = GuestSettingsValues.from(environment)
    val proposal = retained.pending?.mergeWith(baseline) ?: baseline
    var message by remember(id) { mutableStateOf<String?>(null) }
    var dnsError by remember(id) { mutableStateOf<String?>(null) }
    var directoryError by remember(id) { mutableStateOf<String?>(null) }
    var shellError by remember(id) { mutableStateOf<String?>(null) }
    var confirmDiscard by remember(id) { mutableStateOf(false) }
    var conflictBaseline by remember(id) { mutableStateOf<GuestSettingsValues?>(null) }
    val dirty = proposal != baseline
    val saving = progress[id] == "Saving settings…"
    fun edit(transform: GuestSettingsValues.() -> GuestSettingsValues) {
        val previous = retained.pending ?: GuestSettingsProposal(baseline, baseline)
        val next = previous.copy(edited = previous.edited.transform())
        retained.pending = next.takeUnless { it.mergeWith(baseline) == baseline }
        message = null
    }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    fun apply(confirmed: GuestSettingsValues? = null) {
        val pending = retained.pending ?: return
        if (count != 0 || progress.isNotEmpty()) return
        if (confirmed != baseline && pending.conflictsWith(baseline)) {
            conflictBaseline = baseline
            return
        }
        val submitted = pending.mergeWith(baseline)
        if (submitted == baseline) { retained.pending = null; return }
        message = null
        dnsError = runCatching { EnvironmentFiles.validateDns(submitted.dns) }.exceptionOrNull()?.message
        directoryError = if (!submitted.directory.startsWith('/') || submitted.directory.length > 4096 || submitted.directory.any(Char::isISOControl)) resources.getString(R.string.absolute_guest_path_required) else null
        shellError = if (!submitted.shell.startsWith('/') || submitted.shell.length > 4096 || submitted.shell.any(Char::isISOControl)) resources.getString(R.string.absolute_guest_path_required) else null
        val completed: (Exception?) -> Unit = { failure ->
            when ((failure as? GuestSettingsFailure)?.field) {
                GuestSettingsFailure.Field.StartingFolder -> directoryError = failure?.message
                GuestSettingsFailure.Field.ShellProgram -> shellError = failure?.message
                null -> Unit
            }
            if (failure == null) {
                val latestDraft = retained.pending
                retained.pending = if (latestDraft == null || latestDraft == pending) null else {
                    val laterEdits = latestDraft.mergeWith(baseline)
                    GuestSettingsProposal(submitted, laterEdits).takeUnless { laterEdits == submitted }
                }
            }
            message = if (failure == null) "Changes saved" else if (failure is GuestSettingsFailure) resources.getString(R.string.check_values) else failure.message ?: resources.getString(R.string.check_values)
        }
        if (dnsError == null && directoryError == null && shellError == null) {
            try { save(submitted.applyTo(environment), completed) }
            catch (failure: Exception) { completed(failure) }
        } else message = resources.getString(R.string.check_values)
    }
    Page(environment.name, stringResource(R.string.guest_settings_title), showTitle = false) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).animateContentSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ContextBadge(environment.distribution)
                        Column { Text("${io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages.get(environment.distribution).name} ${environment.release}", style = MaterialTheme.typography.titleMedium); Text(stringResource(R.string.routes_integrated_linux), style = MaterialTheme.typography.labelMedium, color = contextColor(environment.distribution)) }
                    }
                    Text("${environment.shell}  •  ${environment.startDirectory}", style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.guest_network), style = MaterialTheme.typography.titleMedium)
                if (count > 0) Text(stringResource(R.string.routes_guest_draft_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(proposal.dns, { text -> edit { copy(dns = text) }; dnsError = null },
                label = { Text(stringResource(R.string.guest_dns)) }, isError = dnsError != null,
                supportingText = dnsError?.let { error -> ({ Text(error) }) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
            Text(stringResource(R.string.guest_start), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(proposal.directory, { text -> edit { copy(directory = text) }; directoryError = null },
                enabled = !proposal.inheritDirectory, label = { Text(stringResource(R.string.guest_folder)) }, isError = directoryError != null,
                supportingText = directoryError?.let { error -> ({ Text(error) }) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
            InheritanceChoice(proposal.inheritDirectory, R.string.studio_inherit_folder) { choice -> edit { copy(inheritDirectory = choice) } }
            discover?.let { action -> TextButton(enabled = count == 0 && progress.isEmpty(), onClick = action) { Text(stringResource(R.string.discover_shells)) } }
            shells.forEach { candidate ->
                TextButton(onClick = { edit { copy(shell = candidate, inheritShell = false) }; shellError = null }) { Text(candidate) }
            }
            OutlinedTextField(proposal.shell, { text -> edit { copy(shell = text) }; shellError = null },
                enabled = !proposal.inheritShell, label = { Text(stringResource(R.string.guest_shell)) }, isError = shellError != null,
                supportingText = shellError?.let { error -> ({ Text(error) }) }, singleLine = true,
                modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
            InheritanceChoice(proposal.inheritShell, R.string.studio_inherit_shell) { choice -> edit { copy(inheritShell = choice) } }
            Text(stringResource(R.string.guest_compatibility), style = MaterialTheme.typography.titleMedium)
            SettingsGroup {
                SwitchRow(stringResource(R.string.guest_compatibility_mode), stringResource(R.string.guest_compatibility_help),
                    checked = proposal.compatibility, icon = R.drawable.ic_shield) { choice -> edit { copy(compatibility = choice) } }
            }
            SettingsDetails(stringResource(R.string.guest_advanced)) {
                SelectionContainer {
                    Text(java.io.File(androidx.compose.ui.platform.LocalContext.current.filesDir, "environments/$id/rootfs").path,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
                }
                OutlinedTextField(proposal.variables, { value -> if (value.length <= 16384) edit { copy(variables = value) } },
                    label = { Text(stringResource(R.string.guest_variables)) },
                    supportingText = { Text(stringResource(R.string.guest_variables_help), style = MaterialTheme.typography.bodyMedium) },
                    minLines = 3, modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
            Spacer(Modifier.height(16.dp))
        }
        SettingsSaveArea(dirty, saving, message?.takeIf { it != "Changes saved" }, message == "Changes saved",
            stringResource(R.string.guest_save), enabled = count == 0 && progress.isEmpty(),
            reviewSessions = if (count > 0) ({ focus.clearFocus(); manageSessions() }) else null,
            sessionCount = count, archivedCount = archivedCount,
            discard = { confirmDiscard = true }) { apply() }
        Spacer(Modifier.height(8.dp))
    }
    if (confirmDiscard) Prompt(stringResource(R.string.routes_discard_guest_draft), label = "",
        message = stringResource(R.string.routes_discard_guest_draft_prompt),
        confirm = stringResource(R.string.routes_discard_guest_draft), destructive = true,
        dismiss = { confirmDiscard = false }) {
        retained.pending = null
        message = null
        dnsError = null
        directoryError = null
        shellError = null
    }
    conflictBaseline?.let { confirmed -> AlertDialog(
        onDismissRequest = { conflictBaseline = null },
        title = { Text(stringResource(R.string.routes_guest_conflict_title)) },
        text = { Text(stringResource(R.string.routes_guest_conflict_body)) },
        confirmButton = { TextButton(enabled = count == 0 && progress.isEmpty(), onClick = {
            conflictBaseline = null
            apply(confirmed)
        }) { Text(stringResource(R.string.routes_guest_replace_values)) } },
        dismissButton = { TextButton(onClick = { conflictBaseline = null }) { Text(stringResource(R.string.routes_keep_guest_draft)) } },
    ) }
}

/** Shared edit feedback keeps app and environment settings consistent, including blocked saves. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSaveArea(dirty: Boolean, saving: Boolean, error: String?, saved: Boolean, label: String,
    enabled: Boolean, reviewSessions: (() -> Unit)?, sessionCount: Int, archivedCount: Int?, discard: () -> Unit, save: () -> Unit) {
    if (dirty || saving || error != null || reviewSessions != null) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                when {
                    saving -> Text(stringResource(R.string.saving_settings), style = MaterialTheme.typography.labelMedium)
                    sessionCount > 0 -> Text(blockedSessionsLabel(sessionCount, archivedCount), style = MaterialTheme.typography.labelLarge)
                    dirty -> Text(stringResource(R.string.unsaved_changes), style = MaterialTheme.typography.labelMedium)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (sessionCount > 0 && reviewSessions != null) {
                        FilledTonalButton(onClick = reviewSessions) { Text(reviewSessionLabel(sessionCount)) }
                    }
                    if (dirty || saving) {
                        Button(enabled = dirty && !saving && enabled, onClick = save) {
                            if (saving) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(label)
                        }
                        TextButton(enabled = !saving, onClick = discard) { Text(stringResource(R.string.routes_discard_guest_draft)) }
                    }
                }
            }
        }
    } else if (saved) Text(stringResource(R.string.changes_saved), style = MaterialTheme.typography.bodyMedium)
}

/** Proposals live in the workspace ViewModel, not in persisted state or environment files. */
internal class GuestSettingsDrafts {
    private val guests = mutableMapOf<String, GuestSettingsDraft>()
    fun forGuest(id: String): GuestSettingsDraft = guests.getOrPut(id, ::GuestSettingsDraft)
}

internal class GuestSettingsDraft {
    var pending by mutableStateOf<GuestSettingsProposal?>(null)
}

/** Only edited fields can overwrite current values, with a separate confirmation for conflicts. */
internal data class GuestSettingsProposal(val base: GuestSettingsValues, val edited: GuestSettingsValues) {
    fun mergeWith(current: GuestSettingsValues): GuestSettingsValues {
        fun <T> value(original: T, draft: T, latest: T) = if (draft == original) latest else draft
        return GuestSettingsValues(
            value(base.dns, edited.dns, current.dns),
            value(base.compatibility, edited.compatibility, current.compatibility),
            value(base.inheritShell, edited.inheritShell, current.inheritShell),
            value(base.inheritDirectory, edited.inheritDirectory, current.inheritDirectory),
            value(base.directory, edited.directory, current.directory),
            value(base.shell, edited.shell, current.shell),
            value(base.variables, edited.variables, current.variables),
        )
    }

    fun conflictsWith(current: GuestSettingsValues): Boolean {
        fun <T> conflict(original: T, draft: T, latest: T) = draft != original && latest != original && latest != draft
        return conflict(base.dns, edited.dns, current.dns) ||
            conflict(base.compatibility, edited.compatibility, current.compatibility) ||
            conflict(base.inheritShell, edited.inheritShell, current.inheritShell) ||
            conflict(base.inheritDirectory, edited.inheritDirectory, current.inheritDirectory) ||
            conflict(base.directory, edited.directory, current.directory) ||
            conflict(base.shell, edited.shell, current.shell) ||
            conflict(base.variables, edited.variables, current.variables)
    }
}

internal data class GuestSettingsValues(
    val dns: String, val compatibility: Boolean, val inheritShell: Boolean, val inheritDirectory: Boolean,
    val directory: String, val shell: String, val variables: String,
) {
    fun applyTo(environment: LinuxEnvironment): LinuxEnvironment = environment.copy(
        dns = dns, compatibility = compatibility, inheritShell = inheritShell, inheritDirectory = inheritDirectory,
        startDirectory = directory, shell = shell, variables = variables,
    )

    companion object {
        fun from(environment: LinuxEnvironment) = GuestSettingsValues(environment.dns, environment.compatibility,
            environment.inheritShell, environment.inheritDirectory, environment.startDirectory, environment.shell, environment.variables)
    }
}

@Composable
private fun InheritanceChoice(checked: Boolean, label: Int, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = set).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Checkbox(checked, onCheckedChange = null)
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}
