// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_SHORTCUTS = 50
private const val CHANGED = "Launchers changed. Review and retry."

/** A successful probe belongs to exactly this command and guest, not just a shortcut ID. */
internal data class ShortcutTarget(val command: CliLauncher, val guest: LinuxEnvironment?) {
    suspend fun available(check: suspend (CliLauncher) -> Boolean): Boolean {
        if (guest == null || !guest.ready || guest.id != command.environmentId) return false
        return try {
            check(command.validated())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun matches(rows: List<CliLauncher>, installed: List<LinuxEnvironment>): Boolean =
        guest?.ready == true && guest.id == command.environmentId &&
            rows.singleOrNull { it.id == command.id } == command &&
            installed.singleOrNull { it.id == command.environmentId } == guest
}

/** Merge unrelated installer additions; never overwrite, move or delete a replaced shortcut. */
internal fun List<CliLauncher>.updateShortcut(
    before: CliLauncher?, after: CliLauncher?, move: Int = 0,
): List<CliLauncher> {
    if (before == null) {
        require(after != null && move == 0)
        check(none { it.id == after.id }) { CHANGED }
        return this + after
    }
    val index = indexOf(before)
    check(index >= 0 && (index + move) in indices) { CHANGED }
    require(after == null || after.id == before.id)
    return toMutableList().apply {
        removeAt(index)
        if (after != null) add(index + move, after)
    }
}

// Restore the reviewed value, not whichever command now occupies the same ID.
private val editingSaver = listSaver<CliLauncher?, String>(
    save = { row -> row?.let { listOf(it.id, it.name, it.environmentId, it.directory) + it.arguments }.orEmpty() },
    restore = { CliLauncher(it[0], it[1], it[2], it[3], it.drop(4)) },
)

@Composable
internal fun LauncherScreen(
    preferences: Preferences, environments: List<LinuxEnvironment>, launch: (CliLauncher) -> Unit,
    checkTool: suspend (CliLauncher) -> Boolean, installer: (@Composable () -> Unit)? = null,
    packages: (CliLauncher?) -> Unit,
) {
    val rows = preferences.launchers
    val installed by rememberUpdatedState(environments)
    val ready = environments.filter { it.ready }
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable(stateSaver = editingSaver) { mutableStateOf<CliLauncher?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<CliLauncher?>(null) }
    var saving by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val saved = stringResource(R.string.changes_saved)
    val limit = stringResource(R.string.boundary_launcher_limit)
    val missing = stringResource(R.string.launcher_missing_environment)
    val canAdd = ready.isNotEmpty() && rows.size < MAX_SHORTCUTS && !saving

    fun dismiss() {
        adding = false
        editing = null
        notice = null
    }

    fun save(before: CliLauncher?, after: CliLauncher?, move: Int = 0) {
        if (saving) return
        saving = true
        notice = null
        scope.launch {
            try {
                val latest = preferences.launchers
                if (before == null) check(latest.size < MAX_SHORTCUTS) { limit }
                if (after != null && move == 0) {
                    check(installed.singleOrNull { it.id == after.environmentId }?.ready == true) { missing }
                }
                preferences.saveLaunchers(latest.updateShortcut(before, after, move))
                dismiss()
                notice = saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = failure.message ?: "Could not save launchers"
            } finally {
                saving = false
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 720.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        ) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.launcher_saved_heading), Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge)
                    if (rows.isNotEmpty() && canAdd) FilledTonalIconButton(onClick = {
                        notice = null
                        adding = true
                    }) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.launcher_add)) }
                }
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (!adding && editing == null) notice?.let {
                    SettingsHint(operationLabel(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (rows.size >= MAX_SHORTCUTS) SettingsHint(limit)
                if (rows.isNotEmpty() && ready.isEmpty()) SettingsHint(stringResource(R.string.launcher_install_environment))
            }
            if (rows.isEmpty()) item {
                FeatureEmptyState(R.drawable.ic_prompt, stringResource(R.string.launcher_empty),
                    stringResource(if (ready.isEmpty()) R.string.launcher_install_environment else R.string.launcher_empty_hint))
                if (canAdd) Button(onClick = { notice = null; adding = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.launcher_add))
                }
            }
            itemsIndexed(rows, key = { _, row -> row.id }) { index, row ->
                val target = ShortcutTarget(row, environments.singleOrNull { it.id == row.environmentId })
                ShortcutCard(
                    target, index, rows.lastIndex, !saving, checkTool,
                    run = {
                        if (!saving && target.matches(preferences.launchers, installed)) launch(row)
                        else notice = CHANGED
                    },
                    edit = { notice = null; editing = row },
                    packages = { packages(row) },
                    move = { save(row, row, it) },
                    remove = { removing = row },
                )
            }
            item {
                SettingsGroup(stringResource(R.string.launcher_discover_heading)) {
                    NavigationRow(R.drawable.ic_download, stringResource(R.string.packages_title),
                        stringResource(R.string.launcher_packages_hint)) { packages(null) }
                }
            }
            if (installer != null) item {
                SettingsDetails(stringResource(R.string.launcher_optional_installer)) { installer() }
            }
        }
    }
    removing?.let { row ->
        Prompt(stringResource(R.string.launcher_remove), label = "",
            message = stringResource(R.string.launcher_remove_detail, row.name),
            confirm = stringResource(R.string.launcher_remove), destructive = true,
            dismiss = { removing = null }) { save(row, null) }
    }
    if (adding || editing != null) key(editing?.id) {
        ShortcutEditor(editing, ready, saving, notice, ::dismiss) { save(editing, it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortcutCard(
    target: ShortcutTarget, index: Int, last: Int, enabled: Boolean,
    checkTool: suspend (CliLauncher) -> Boolean,
    run: () -> Unit, edit: () -> Unit, packages: () -> Unit, move: (Int) -> Unit, remove: () -> Unit,
) {
    val row = target.command
    val guest = target.guest?.takeIf { it.ready }
    // Only check visible rows. A retry or edit invalidates the previous result synchronously.
    var revision by remember(target) { mutableIntStateOf(0) }
    var available by remember(target, revision) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(target, revision) { available = target.available(checkTool) }
    var menu by remember(target) { mutableStateOf(false) }
    val checking = guest != null && available == null
    val runnable = guest != null && available == true
    val status = when {
        guest == null -> R.string.launcher_missing_environment
        checking -> R.string.launcher_checking
        runnable -> R.string.launcher_ready
        else -> R.string.launcher_needs_setup
    }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ContextBadge(target.guest?.distribution.orEmpty())
                Column(Modifier.weight(1f)) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium)
                    target.guest?.let { SettingsHint(stringResource(R.string.entry_guest, it.name)) }
                }
                Box {
                    IconButton(onClick = { menu = true }, enabled = enabled) {
                        Icon(painterResource(R.drawable.ic_more), stringResource(R.string.entry_actions, row.name))
                    }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.edit_label)) },
                            onClick = { menu = false; edit() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.launcher_install_repair)) },
                            enabled = guest != null, onClick = { menu = false; packages() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.launcher_check_again)) },
                            enabled = guest != null && !checking, onClick = { menu = false; revision++ })
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_key_up, row.name)) },
                            enabled = index > 0, onClick = { menu = false; move(-1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_key_down, row.name)) },
                            enabled = index < last, onClick = { menu = false; move(1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.launcher_remove),
                            color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; remove() })
                    }
                }
            }
            val code = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)
            Text(row.arguments.firstOrNull().orEmpty(), style = code, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(row.directory, style = code.copy(fontSize = MaterialTheme.typography.bodySmall.fontSize),
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (row.arguments.size > 1) SettingsDetails(stringResource(R.string.entry_args, row.arguments.size - 1)) {
                row.arguments.drop(1).forEachIndexed { i, arg ->
                    Text("${i + 1}  ⟦$arg⟧", style = code)
                }
            }
            Text(stringResource(status), style = MaterialTheme.typography.labelMedium,
                color = if (runnable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    runnable -> FilledTonalButton(onClick = run, enabled = enabled) {
                        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.entry_run))
                    }
                    else -> {
                        FilledTonalButton(onClick = edit, enabled = enabled) { Text(stringResource(R.string.edit_label)) }
                        if (guest != null) {
                            OutlinedButton(onClick = packages, enabled = enabled) { Text(stringResource(R.string.packages_title)) }
                            IconButton(onClick = { revision++ }, enabled = enabled) {
                                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.launcher_check_again))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutEditor(
    original: CliLauncher?, choices: List<LinuxEnvironment>, saving: Boolean, saveError: String?,
    dismiss: () -> Unit, save: (CliLauncher) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(original?.name.orEmpty()) }
    var guest by rememberSaveable { mutableStateOf(original?.environmentId ?: choices.firstOrNull()?.id.orEmpty()) }
    var directory by rememberSaveable { mutableStateOf(original?.directory ?: choices.firstOrNull()?.startDirectory ?: "/root") }
    var argv by rememberSaveable { mutableStateOf(original?.arguments?.joinToString("\n").orEmpty()) }
    var validation by remember { mutableStateOf<String?>(null) }
    val selected = choices.singleOrNull { it.id == guest }
    val code = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(stringResource(if (original == null) R.string.launcher_add else R.string.launcher_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { if (it.length <= 60) name = it }, Modifier.fillMaxWidth(),
                    singleLine = true, enabled = !saving, label = { Text(stringResource(R.string.launcher_name)) })
                if (choices.isEmpty()) SettingsHint(stringResource(R.string.launcher_install_environment))
                else ChoiceRow(stringResource(R.string.launcher_environment), R.drawable.ic_environments,
                    choices.map { it.id to stringResource(R.string.entry_guest, it.name) }, guest) { next ->
                    if (!saving) {
                        if (directory == selected?.startDirectory) directory = choices.first { it.id == next }.startDirectory
                        guest = next
                    }
                }
                OutlinedTextField(directory, { if (it.length <= 4096) directory = it }, Modifier.fillMaxWidth(),
                    singleLine = true, enabled = !saving, textStyle = code,
                    label = { Text(stringResource(R.string.default_guest_directory)) })
                OutlinedTextField(argv, { if (it.length <= 16384 + 63) argv = it }, Modifier.fillMaxWidth(),
                    enabled = !saving, minLines = 3, maxLines = 6, textStyle = code,
                    label = { Text(stringResource(R.string.launcher_command)) },
                    placeholder = { Text("/usr/bin/htop") },
                    supportingText = { Text(stringResource(R.string.launcher_argv_help)) })
                if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
                (validation ?: saveError)?.let {
                    Text(operationLabel(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && selected != null && name.isNotBlank() && argv.isNotEmpty(), onClick = {
                validation = null
                try {
                    val id = original?.id ?: UUID.randomUUID().toString()
                    save(CliLauncher(id, name.trim(), guest, directory, argv.lines()).validated())
                } catch (failure: IllegalArgumentException) {
                    validation = failure.message
                }
            }) { Text(stringResource(R.string.save_label)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(R.string.cancel_label)) }
        },
    )
}
