// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages
import io.github.aqsama.fandroidterminal.sessions.GuestDefaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only one primary path. Machines without the native runtime get a working Linux choice instead. */
@Composable
internal fun DistroStart(supported: Boolean, next: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = colors.secondaryContainer
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(if (supported) R.string.routes_recommended else R.string.distro_fallback),
            Modifier.folioShoulder(tint).padding(start = 18.dp, end = 42.dp, top = 9.dp, bottom = 3.dp),
            style = MaterialTheme.typography.labelLarge, color = colors.onSecondaryContainer)
        Surface(shape = RoundedCornerShape(topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 24.dp), color = tint) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(if (supported) R.string.folio_build else R.string.folio_vm),
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold)
                if (supported) {
                    DistroNames()
                    Text(stringResource(R.string.distro_tools), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(stringResource(R.string.distro_vm_summary), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.distro_arm_only), style = MaterialTheme.typography.bodySmall)
                }
                Button(onClick = next, modifier = Modifier.heightIn(min = 48.dp)) {
                    DistroActionLabel(if (supported) R.drawable.ic_add else R.drawable.ic_guest_vm,
                        stringResource(if (supported) R.string.distro_choose else R.string.routes_open_alpine_vm))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DistroNames() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LinuxImages.all.forEach { image ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(painterResource(contextIcon(image.distribution)), null, Modifier.size(18.dp))
                Text(image.name, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** The whole form scrolls together so the keyboard or large type cannot hide a choice or the submit action. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InstallEnvironmentDialog(initialName: String, dismiss: () -> Unit, install: (String, String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var automaticName by rememberSaveable { mutableStateOf(true) }
    var distribution by rememberSaveable { mutableStateOf("debian") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitted by remember { mutableStateOf(false) }
    val image = LinuxImages.get(distribution)
    val context = LocalContext.current.applicationContext
    val profiles by produceState<Map<String, String>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val defaults = GuestDefaults(context)
            LinuxImages.all.associate { it.distribution to defaults.profile(it.distribution) }
        }
    }
    val plan = profiles?.get(distribution)
    val validName = remember(name) { runCatching { EnvironmentFiles.validateName(name) }.isSuccess }
    val failed = stringResource(R.string.boundary_failed)
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.imePadding().padding(12.dp).widthIn(max = 520.dp).fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.distro_choose), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                SettingsHint(stringResource(R.string.distro_native))
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinuxImages.all.forEach { entry ->
                        DistroOption(entry, entry.distribution == distribution) {
                            distribution = entry.distribution
                            error = null
                            if (automaticName) name = "${entry.name} ${initialName.substringAfterLast(' ')}"
                        }
                    }
                }
                OutlinedTextField(name, { name = it; automaticName = false; error = null },
                    singleLine = true, shape = MaterialTheme.shapes.medium,
                    label = { Text(stringResource(R.string.env_name)) }, isError = !validName,
                    supportingText = if (!validName) ({ Text(stringResource(R.string.distro_name_rule)) }) else null,
                    modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.install_storage_required, image.minimumFreeMiB),
                    style = MaterialTheme.typography.bodyMedium)
                if (plan == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (plan.isNotBlank()) SettingsHint(stringResource(R.string.install_package_plan, ltr(plan)))
                else SettingsHint(stringResource(R.string.distro_base_only))
                error?.let {
                    Text(operationLabel(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) }
                    Button(enabled = validName && plan != null && !submitted, onClick = {
                        if (!submitted) {
                            submitted = true
                            try {
                                install(name.trim(), distribution)
                                dismiss()
                            } catch (e: Exception) {
                                error = e.message ?: failed
                                submitted = false
                            }
                        }
                    }) {
                        DistroActionLabel(R.drawable.ic_download,
                            stringResource(R.string.install_named_distribution, image.name))
                    }
                }
            }
        }
    }
}

@Composable
private fun DistroOption(image: LinuxImage, selected: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = select).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (LocalDensity.current.fontScale <= 1.2f) {
                Icon(painterResource(contextIcon(image.distribution)), null, Modifier.size(23.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(ltr("${image.name} ${image.version}"), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(when (image.distribution) {
                    "debian" -> R.string.distro_debian
                    "ubuntu" -> R.string.distro_ubuntu
                    else -> R.string.distro_alpine
                }), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.distro_image_size, ltr(image.packageManager), (image.bytes + 1048575) / 1048576),
                    style = MaterialTheme.typography.labelMedium)
            }
            RadioButton(selected = selected, onClick = null)
        }
    }
}
