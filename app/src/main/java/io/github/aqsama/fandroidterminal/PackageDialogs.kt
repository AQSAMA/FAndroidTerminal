// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.linux.GuestPackage
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.EnvironmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One scroll surface for the keyboard, large text, or an unusually long simulation. */
@Composable
private fun PackageWindow(title: String, dismiss: () -> Unit, body: LazyListScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.imePadding().padding(12.dp).widthIn(max = 640.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        IconButton(dismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_label)) }
                    }
                }
                body()
            }
        }
    }
}

@Composable
internal fun PackageOutput(output: String) {
    if (output.length >= 12_000) SettingsHint(stringResource(R.string.pkg_output_tail))
    SelectionContainer {
        Text(output.takeLast(12_000), style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageNamesDialog(
    guest: LinuxEnvironment, profile: Boolean, enabled: Boolean, dismiss: () -> Unit,
    review: (PackagePlan) -> Unit, provision: (String?) -> Unit,
) {
    var draft by rememberSaveable(guest.id, profile) { mutableStateOf(if (profile) guest.packagePlan else "") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(if (profile) R.string.pkg_profile else R.string.import_package_names)
    PackageWindow(title, dismiss) {
        item {
            Text(guest.name, style = MaterialTheme.typography.titleMedium)
            SettingsHint(stringResource(if (profile) R.string.pkg_profile_help else R.string.pkg_import_hint))
        }
        item {
            OutlinedTextField(draft, {
                invalid = it.length > 16_384
                if (!invalid) draft = it
            }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6, isError = invalid,
                label = { Text(stringResource(R.string.import_package_names)) },
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            if (invalid) Text(stringResource(R.string.pkg_invalid_names), color = MaterialTheme.colorScheme.error)
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = enabled && draft.isNotBlank() && !invalid, onClick = {
                    val plan = try { PackagePlan.imported(guest, draft) } catch (_: IllegalArgumentException) {
                        invalid = true
                        return@Button
                    }
                    if (profile) provision(plan.groups.getValue(guest.id).joinToString(" ")) else review(plan)
                }) {
                    Text(stringResource(if (profile) R.string.package_apply_install else R.string.pkg_review_install))
                }
                if (profile) TextButton({ provision(null) }, enabled = enabled) { Text(stringResource(R.string.profile_skip)) }
                TextButton(dismiss) { Text(stringResource(R.string.cancel_label)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PackageBasket(
    checks: Map<String, PackageCheck>, guests: Map<String, LinuxEnvironment>, snapshots: Map<String, EnvironmentManager.PackageSnapshot>,
    owners: Map<String, Int>, busy: Boolean, needsRead: Set<String>, dismiss: () -> Unit, remove: (String) -> Unit,
    manageSessions: (String) -> Unit, read: (String) -> Unit, review: (PackagePlan) -> Unit, failure: (String) -> Unit,
) {
    // Only resolve rows while inspecting the selection. Do not let a previous lookup
    // enable an action while the next snapshot or selection is still being checked.
    val selection = checks.keys.toList()
    val lookup = remember(checks, snapshots) { mutableStateOf<Map<String, GuestPackage>?>(null) }
    LaunchedEffect(lookup) {
        lookup.value = withContext(Dispatchers.Default) {
            selectedRows(selection, checks) { snapshots[it]?.packages.orEmpty() }
        }
    }
    val rows = lookup.value
    val grouped = selection.groupBy { it.substringBefore('|') }
    val changed = rows.orEmpty().filter { (key, row) ->
        val guest = guests[key.substringBefore('|')]
        guest != null && !checks.getValue(key).matches(guest, row)
    }.keys
    val options = rows?.takeIf { changed.isEmpty() }?.let { PackagePlan.options(selection, it, guests) }.orEmpty()
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.packages_title)
    val failed = stringResource(R.string.boundary_failed)
    fun export(share: Boolean) {
        if (rows == null) return
        val text = selection.joinToString("\n") { key ->
            val guest = guests.getValue(key.substringBefore('|'))
            val row = rows.getValue(key)
            "${key.substringAfter('|')}\t${row.installed ?: "—"} → ${row.candidate ?: "—"}\t${row.architecture}" +
                "\t${guest.name} ${guest.distribution} ${guest.release}\t${row.repository}"
        }
        try {
            if (share) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, null))
            } else {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(copyLabel, text))
            }
        } catch (e: Exception) { failure(e.message ?: failed) }
    }
    PackageWindow(stringResource(R.string.package_selected_count, selection.size), dismiss) {
        item {
            SettingsHint(stringResource(R.string.pkg_shelf_hint))
            when {
                rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                changed.isNotEmpty() -> Text(stringResource(R.string.pkg_shelf_changed), color = MaterialTheme.colorScheme.error)
                options.isEmpty() -> Text(stringResource(R.string.pkg_missing), color = MaterialTheme.colorScheme.error)
                else -> {
                    if (selection.any { key ->
                            guests[key.substringBefore('|')]?.distribution == "alpine" && rows[key]?.updateAvailable == true
                        }) SettingsHint(stringResource(R.string.package_alpine_full_update))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        options.forEach { plan ->
                            val removePackages = plan.intent == PackageIntent.Remove
                            val label = when (plan.intent) {
                                PackageIntent.Remove -> R.string.pkg_remove_count
                                PackageIntent.Install -> R.string.package_review_install
                                else -> R.string.pkg_update_count
                            }
                            OutlinedButton({ review(plan) }, enabled = plan.groups.keys.none { it in needsRead } &&
                                plan.available(guests, owners.keys, busy),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = if (removePackages)
                                    MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)) {
                                Text(stringResource(label, plan.count))
                            }
                        }
                    }
                    Row {
                        IconButton({ export(false) }) { Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.copy_label)) }
                        IconButton({ export(true) }) { Icon(painterResource(R.drawable.ic_share), stringResource(R.string.share_label)) }
                    }
                }
            }
        }
        grouped.forEach { (id, names) ->
            item {
                HorizontalDivider()
                Text(guests[id]?.name ?: stringResource(R.string.package_target_unavailable),
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium)
                val count = owners[id]
                if (count != null) {
                    SettingsHint(stringResource(R.string.package_close_sessions))
                    TextButton({ manageSessions(id) }) { Text(reviewSessionLabel(count)) }
                } else if (id in needsRead && id in guests) {
                    SettingsHint(stringResource(R.string.pkg_shelf_read))
                    FilledTonalButton({ read(id) }, enabled = !busy) { Text(stringResource(R.string.pkg_local)) }
                }
            }
            items(names, key = { it }) { key ->
                val name = key.substringAfter('|')
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                        val row = rows?.get(key)
                        if (row != null) SettingsHint(stringResource(R.string.package_versions,
                            ltr(row.installed ?: "—"), ltr(row.candidate ?: "—")))
                        else if (rows != null) SettingsHint(stringResource(R.string.lab_unavailable))
                        if (key in changed) Text(stringResource(R.string.pkg_shelf_reselect),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    }
                    IconButton({ remove(key) }) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.pkg_remove_item, ltr(name)))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PackageReviewDialog(
    manager: EnvironmentManager, plan: PackagePlan, guests: Map<String, LinuxEnvironment>,
    occupied: Set<String>, busy: Boolean, dismiss: () -> Unit, apply: () -> Boolean,
) {
    val outcomes by manager.packageBatchOutcomes.collectAsStateWithLifecycle()
    val reviews by manager.packageReview.collectAsStateWithLifecycle()
    val running by manager.packageBatchRunning.collectAsStateWithLifecycle()
    val progress by manager.progress.collectAsStateWithLifecycle()
    val output by manager.packageOutput.collectAsStateWithLifecycle()
    var applying by remember(plan) { mutableStateOf(false) }
    var invalid by remember(plan) { mutableStateOf(false) }
    val available = plan.available(guests, occupied, busy = false)
    if (!available) SideEffect { invalid = true }
    val canApply = !invalid && plan.canApply(guests, occupied, busy || running, reviews, outcomes)
    val previewTitle = when (plan.intent) {
        PackageIntent.Install -> R.string.pkg_install_preview
        PackageIntent.Remove -> R.string.pkg_removal_preview
        else -> R.string.pkg_update_preview
    }
    PackageWindow(stringResource(if (applying) R.string.pkg_results else previewTitle), dismiss) {
        if (!applying) item {
            SettingsHint(stringResource(R.string.package_operation_warning))
            if (plan.omitted != 0) Text(stringResource(R.string.pkg_omitted, plan.omitted),
                style = MaterialTheme.typography.bodyMedium)
        }
        if (running) item {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            SettingsHint(stringResource(R.string.pkg_working))
            val active = progress.keys.firstOrNull { it in plan.groups }
            if (active != null) TextButton({ manager.cancel(active) }) {
                Text(stringResource(if (applying) R.string.pkg_stop_batch else R.string.pkg_stop_preview))
            }
        }
        plan.groups.forEach { (id, names) ->
            item {
                Text(guests[id]?.name ?: stringResource(R.string.package_target_unavailable),
                    Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                if (names.isEmpty()) Text(stringResource(R.string.pkg_update_scope))
                else Text(names.joinToString(" "), style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                val outcome = progress[id] ?: outcomes[id]
                if (outcome != null) Text(operationLabel(outcome), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.labelLarge, color = if (id !in progress && outcome !in listOf("Complete", "Pending"))
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
            // Pending guests may still have a previous operation's output.
            if (outcomes[id] != "Pending" || id in progress) {
                output[id]?.takeIf { it.isNotBlank() }?.let { text -> item { PackageOutput(text) } }
            }
        }
        item {
            if (!applying && !running) {
                if (!canApply) Text(stringResource(R.string.pkg_need_review), color = MaterialTheme.colorScheme.error)
                val label = when (plan.intent) {
                    PackageIntent.Install -> R.string.package_apply_install
                    PackageIntent.Remove -> R.string.package_apply_remove
                    else -> R.string.package_apply_updates
                }
                Button({ if (!applying && apply()) applying = true }, Modifier.fillMaxWidth(), enabled = canApply,
                    colors = if (plan.intent == PackageIntent.Remove) ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                    else ButtonDefaults.buttonColors()) { Text(stringResource(label)) }
            }
            TextButton(dismiss, Modifier.fillMaxWidth()) { Text(stringResource(R.string.close_label)) }
        }
    }
}
