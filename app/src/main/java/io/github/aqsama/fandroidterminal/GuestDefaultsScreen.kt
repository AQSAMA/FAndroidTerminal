// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages
import io.github.aqsama.fandroidterminal.sessions.GuestDefaults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val GLOBAL = "global"
private val editsSaver = listSaver<DefaultsEdits, Any?>(
    save = { listOf(it.profile, it.inherit, it.shell, it.directory) },
    restore = { DefaultsEdits(it[0] as String?, it[1] as Boolean?, it[2] as String?, it[3] as String?) },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GuestDefaultsScreen(defaults: GuestDefaults, packages: () -> Unit = {}) {
    var target by rememberSaveable { mutableStateOf(GLOBAL) }
    val drafts = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    var saving by remember { mutableStateOf(false) }
    SettingsColumn {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsHeading(stringResource(R.string.lab_scope))
            FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val global = target == GLOBAL
                FilterChip(global, { focus.clearFocus(); target = GLOBAL }, enabled = !saving,
                    label = { Text(stringResource(R.string.all_environments)) })
                LinuxImages.all.forEach { image ->
                    FilterChip(image.distribution == target, { focus.clearFocus(); target = image.distribution },
                        enabled = !saving, label = { Text(image.name) },
                        leadingIcon = { ContextBadge(image.distribution, small = true) })
                }
            }
            SettingsHint(stringResource(R.string.lab_scope_note))
        }
        // The selector and scroll position stay in place; only the editable fields change scope.
        drafts.SaveableStateProvider(target) {
            DefaultsForm(defaults, target, saving) { saving = it }
        }
        SettingsGroup(stringResource(R.string.studio_installed)) {
            NavigationRow(R.drawable.ic_download, stringResource(R.string.manage_installed_packages),
                stringResource(R.string.studio_installed_summary), packages)
        }
    }
}

@Composable
private fun DefaultsForm(defaults: GuestDefaults, target: String, saving: Boolean, setSaving: (Boolean) -> Unit) {
    val image = if (target == GLOBAL) null else LinuxImages.get(target)
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var saved by remember(defaults, target) { mutableStateOf(defaults.raw(target)) }
    val fallback = remember(defaults, target) { if (image != null) defaults.resolve(GLOBAL) else null }
    var edits by rememberSaveable(stateSaver = editsSaver) { mutableStateOf(DefaultsEdits()) }
    var notice by remember { mutableStateOf<Int?>(null) }

    val base = DefaultsEdits().applyTo(saved, image == null)
    val plan = edits.applyTo(saved, image == null)
    val changed = plan != base
    val profile = plan.profile ?: fallback?.profile.orEmpty()
    val names = remember(profile) { packagePlan(profile) }
    val valid = names != null && validDefaultPath(plan.shell) && validDefaultPath(plan.directory)
    fun edit(next: DefaultsEdits) {
        edits = next
        notice = null
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsHeading(stringResource(R.string.profile_packages))
        if (image != null) SettingsGroup {
            SwitchRow(stringResource(R.string.inherit_profile), checked = plan.profile == null, enabled = !saving) {
                // Seed the first override from the effective profile, keeping any earlier manual edits.
                val initial = if (!it && saved.profile == null) profile else null
                edit(edits.copy(inherit = it, profile = edits.profile ?: initial))
            }
        }
        PackagePlanEditor(image, profile, names, plan.profile == null, !saving) {
            edit(edits.copy(profile = it, inherit = false))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsHeading(stringResource(R.string.guest_start))
        DefaultField(stringResource(R.string.guest_shell), edits.shell ?: saved.shell.orEmpty(),
            fallback?.shell ?: image?.shell, !saving, !validDefaultPath(plan.shell)) { edit(edits.copy(shell = it)) }
        DefaultField(stringResource(R.string.guest_folder), edits.directory ?: saved.directory.orEmpty(),
            fallback?.directory ?: "/root", !saving, !validDefaultPath(plan.directory)) { edit(edits.copy(directory = it)) }
        SettingsHint(stringResource(R.string.lab_default_paths))
        notice?.let { message ->
            Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (message == R.string.changes_saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        Button(modifier = Modifier.fillMaxWidth(), enabled = changed && valid && !saving, onClick = {
            if (saving) return@Button
            focus.clearFocus()
            setSaving(true)
            notice = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { defaults.save(target, plan.profile, plan.shell, plan.directory) }
                    saved = plan
                    edits = DefaultsEdits()
                    notice = R.string.changes_saved
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notice = R.string.lab_defaults_failed
                } finally {
                    setSaving(false)
                }
            }
        }) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (saving) R.string.saving_settings else R.string.save_label))
        }
        if (changed) TextButton({ edit(DefaultsEdits()) }, Modifier.fillMaxWidth(), enabled = !saving) {
            Text(stringResource(R.string.settings_use_current))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackagePlanEditor(
    image: LinuxImage?, text: String, names: List<String>?, inherited: Boolean,
    enabled: Boolean, update: (String) -> Unit,
) {
    val help = when {
        names == null -> stringResource(R.string.lab_package_error)
        names.isEmpty() -> stringResource(R.string.lab_package_empty)
        else -> stringResource(R.string.lab_package_count, names.size)
    }
    OutlinedTextField(text, { if (it.length <= 16_384) update(it) },
        modifier = Modifier.fillMaxWidth(), enabled = enabled, readOnly = inherited, maxLines = 5,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        label = { Text(stringResource(R.string.lab_package_names)) },
        supportingText = { Text(help) }, isError = names == null)
    val presets = listOf(R.string.profile_essentials to "git curl ca-certificates",
        R.string.profile_development to developmentPackages(image?.packageManager))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        presets.forEach { (label, preset) ->
            val extended = remember(text, preset) { extendPlan(text, preset) }
            FilledTonalButton(onClick = { extended?.let(update) }, enabled = enabled && extended != null) {
                Text(stringResource(label))
            }
        }
        if (text.isNotBlank()) TextButton(onClick = { update("") }, enabled = enabled) {
            Text(stringResource(R.string.profile_skip))
        }
    }
    if (image == null) SettingsHint(stringResource(R.string.lab_common_plan))
}

@Composable
private fun DefaultField(
    label: String, value: String, fallback: String?, enabled: Boolean, invalid: Boolean, update: (String) -> Unit,
) {
    val help = when {
        invalid -> stringResource(R.string.absolute_guest_path_required)
        fallback == null -> stringResource(R.string.lab_image_shell)
        else -> stringResource(R.string.lab_blank_path, ltr(fallback))
    }
    OutlinedTextField(value, { if (it.length <= 4096) update(it) }, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, singleLine = true, enabled = enabled, isError = invalid,
        supportingText = { Text(help) }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
}
