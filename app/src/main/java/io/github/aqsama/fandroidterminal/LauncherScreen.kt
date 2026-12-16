// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LauncherScreen(preferences: Preferences, environments: List<LinuxEnvironment>, launch: (CliLauncher) -> Unit, checkTool: suspend (CliLauncher) -> Boolean, installer: (@Composable () -> Unit)? = null, packages: (CliLauncher?) -> Unit) {
    var editing by remember { mutableStateOf<CliLauncher?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmingRemoval by remember { mutableStateOf<CliLauncher?>(null) }
    var checkRevision by remember { mutableIntStateOf(0) }
    val hasReadyEnvironment = environments.any { it.ready }
    val scope = rememberCoroutineScope()
    var availableTools by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(preferences.launchers, environments, checkRevision) {
        availableTools = emptyMap()
        preferences.launchers.forEach { item -> availableTools = availableTools + (item.id to checkTool(item)) }
    }
    val saved = stringResource(R.string.changes_saved)
    fun save(rows: List<CliLauncher>, done: () -> Unit = {}) {
        saving = true
        scope.launch {
            try { preferences.saveLaunchers(rows); result = saved; done() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { result = e.message }
            finally { saving = false }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.launcher_saved_heading), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    FilledTonalIconButton(enabled = !saving && hasReadyEnvironment, onClick = { adding = true }) {
                        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.launcher_add))
                    }
                }
            }
            result?.let { item { Text(operationLabel(it), style = MaterialTheme.typography.bodySmall) } }
            if (preferences.launchers.isEmpty()) item {
                FeatureEmptyState(R.drawable.ic_prompt, stringResource(R.string.launcher_empty),
                    stringResource(if (hasReadyEnvironment) R.string.launcher_empty_hint else R.string.launcher_install_environment))
                if (hasReadyEnvironment) Button(onClick = { adding = true }, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.launcher_add))
                }
            }
            if (preferences.launchers.isNotEmpty() && !hasReadyEnvironment) item {
                Text(stringResource(R.string.launcher_install_environment), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(preferences.launchers, key = { _, it -> it.id }) { index, item ->
                val environment = environments.firstOrNull { it.id == item.environmentId && it.ready }
                val toolReady = availableTools[item.id] == true
                val checking = environment != null && availableTools[item.id] == null
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(Modifier.fillMaxWidth().padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ContextBadge(environment?.distribution)
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(environment?.name ?: stringResource(R.string.launcher_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Box {
                                var menu by remember { mutableStateOf(false) }
                                IconButton({ menu = true }) { Icon(painterResource(R.drawable.ic_more), stringResource(R.string.session_actions)) }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.edit_label)) }, enabled = !saving, onClick = { editing = item; menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.launcher_install_repair)) }, enabled = !saving && environment != null, onClick = { packages(item); menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.launcher_check_again)) }, enabled = !saving && environment != null && !checking, onClick = { checkRevision++; menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.move_key_up, item.name)) }, enabled = !saving && index > 0, onClick = { save(preferences.launchers.toMutableList().apply { add(index - 1, removeAt(index)) }); menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.move_key_down, item.name)) }, enabled = !saving && index < preferences.launchers.lastIndex, onClick = { save(preferences.launchers.toMutableList().apply { add(index + 1, removeAt(index)) }); menu = false })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.launcher_remove), color = MaterialTheme.colorScheme.error) }, enabled = !saving, onClick = { confirmingRemoval = item; menu = false })
                                }
                            }
                        }
                        Text(item.arguments.joinToString(" "), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, textDirection = androidx.compose.ui.text.style.TextDirection.Ltr), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(item.directory, style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Ltr), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val status = when {
                            environment == null -> R.string.launcher_missing_environment
                            checking -> R.string.launcher_checking
                            toolReady -> R.string.launcher_ready
                            else -> R.string.launcher_needs_setup
                        }
                        Text(stringResource(status), style = MaterialTheme.typography.labelMedium,
                            color = if (toolReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (environment != null && !toolReady && !checking) {
                                OutlinedButton(enabled = !saving, onClick = { packages(item) }) {
                                    Text(stringResource(R.string.packages_title))
                                }
                            }
                            val open = when {
                                environment == null || !toolReady && !checking -> R.string.edit_label
                                else -> R.string.run_label
                            }
                            FilledTonalButton(enabled = !saving && !checking, onClick = { if (toolReady && environment != null) launch(item) else editing = item }) {
                                Icon(painterResource(if (open == R.string.run_label) R.drawable.ic_terminal else R.drawable.ic_edit), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(open))
                            }
                        }
                    }
                }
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
    confirmingRemoval?.let { item ->
        Prompt(stringResource(R.string.launcher_remove), label = "",
            message = stringResource(R.string.launcher_remove_detail, item.name),
            confirm = stringResource(R.string.launcher_remove), destructive = true,
            dismiss = { confirmingRemoval = null }) {
            save(preferences.launchers.filterNot { it.id == item.id })
        }
    }
    if (adding || editing != null) key(editing?.id) {
        var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
        var environment by rememberSaveable { mutableStateOf(editing?.environmentId ?: environments.firstOrNull { it.ready }?.id.orEmpty()) }
        var directory by rememberSaveable { mutableStateOf(editing?.directory ?: environments.firstOrNull { it.ready }?.startDirectory ?: "/root") }
        var argv by rememberSaveable { mutableStateOf(editing?.arguments?.joinToString("\n").orEmpty()) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(onDismissRequest = { if (!saving) { adding = false; editing = null } }, title = { Text(stringResource(if (editing == null) R.string.launcher_add else R.string.launcher_edit_title)) },
            text = { LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { OutlinedTextField(name, { if (it.length <= 60) name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.launcher_name)) }) }
                item {
                    val choices = environments.filter { it.ready }
                    if (choices.isEmpty()) Text(stringResource(R.string.launcher_install_environment))
                    else ChoiceRow(stringResource(R.string.launcher_environment), R.drawable.ic_environments,
                        choices.map { it.id to it.name }, environment) { next ->
                        val previous = choices.firstOrNull { it.id == environment }
                        if (editing == null || directory == previous?.startDirectory) directory = choices.first { it.id == next }.startDirectory
                        environment = next
                    }
                }
                item { OutlinedTextField(directory, { if (it.length <= 4096) directory = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.default_guest_directory)) }, textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)) }
                item {
                    OutlinedTextField(argv, { if (it.length <= 16384) argv = it }, Modifier.fillMaxWidth(),
                        minLines = 3, maxLines = 6, label = { Text(stringResource(R.string.launcher_command)) },
                        placeholder = { Text("/usr/bin/htop") }, supportingText = { Text(stringResource(R.string.launcher_argv_help)) },
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            } },
            confirmButton = { TextButton(enabled = !saving && name.isNotBlank() && directory.startsWith("/") && argv.startsWith("/") && environments.any { it.id == environment && it.ready }, onClick = {
                try {
                    val value = CliLauncher(editing?.id ?: UUID.randomUUID().toString(), name, environment, directory, argv.lines()).validated()
                    save(if (editing == null) preferences.launchers + value else preferences.launchers.map { if (it.id == value.id) value else it }) { editing = null; adding = false }
                } catch (e: Exception) { error = e.message }
            }) { Text(stringResource(R.string.save_label)) } },
            dismissButton = { TextButton(enabled = !saving, onClick = { editing = null; adding = false }) { Text(stringResource(R.string.cancel_label)) } })
    }
}
