// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.aqsama.fandroidterminal.runtime.SharedWorkspace
import io.github.aqsama.fandroidterminal.runtime.WorkspaceGrant
import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.ExecutionAccess
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlinx.coroutines.*

private data class AccessSnapshot(
    val rootAvailable: Boolean = false,
    val shizuku: String? = null,
    val pending: Set<String> = emptySet(),
    val permitted: Boolean = false,
    val folderReady: Boolean = false,
    val grants: Map<String?, WorkspaceGrant> = emptyMap(),
)

private fun sharedFolderReady(): Boolean = with(SharedWorkspace.folder) {
    isDirectory && canRead() && canWrite()
}

private fun needsRecovery(files: EnvironmentFiles, id: String): Boolean =
    Files.exists(File(files.instance(id), "root-access.pending").toPath(), LinkOption.NOFOLLOW_LINKS)

private enum class AccessArea { Providers, Storage }

@Composable
internal fun WorkingModeSettings(
    installed: List<LinuxEnvironment>,
    occupied: Set<String> = emptySet(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val inspecting = LocalInspectionMode.current
    val access = remember(context) { ExecutionAccess(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf<AccessArea?>(null) }
    var notice by remember { mutableStateOf<Pair<AccessArea, String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var verified by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<String?>(null) }
    val ids = installed.map { it.id }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    LifecycleResumeEffect(Unit) {
        revision++
        onPauseOrDispose { verified = false }
    }

    // Probes only: never launch su, prompt Shizuku, create a folder or request permissions on entry.
    var snapshot by remember(context, ids, occupied, revision) { mutableStateOf<AccessSnapshot?>(null) }
    LaunchedEffect(context, ids, occupied, revision) {
        snapshot = if (inspecting) AccessSnapshot() else withContext(Dispatchers.IO) {
            val workspace = SharedWorkspace(context)
            val permitted = workspace.permitted()
            val pending = runCatching {
                val files = EnvironmentFiles(File(context.filesDir, "environments"))
                ids.filter { needsRecovery(files, it) }.toSet()
            }.getOrDefault(emptySet())
            AccessSnapshot(
                rootAvailable = access.rootBinary() != null,
                shizuku = runCatching { access.shizukuStatus() }.getOrNull(),
                pending = pending,
                permitted = permitted,
                folderReady = permitted && sharedFolderReady(),
                grants = (listOf<String?>(null) + ids).associateWith { workspace.grant(it) },
            )
        }
    }

    fun task(area: AccessArea, work: suspend () -> String?) {
        if (busy != null) return
        busy = area
        failed = false
        notice = null
        scope.launch {
            try {
                work()?.let { notice = area to it }
            } catch (timeout: TimeoutCancellationException) {
                failed = true
                notice = area to resources.getString(R.string.boundary_timeout)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failed = true
                notice = area to (error.message ?: resources.getString(R.string.boundary_failed))
            } finally {
                busy = null
                revision++
            }
        }
    }

    @Composable fun Feedback(area: AccessArea) {
        if (busy == area) LinearProgressIndicator(Modifier.fillMaxWidth())
        notice?.takeIf { it.first == area }?.let {
            Text(operationLabel(it.second), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }

    val status = snapshot ?: AccessSnapshot()
    val enabled = busy == null && snapshot != null && !inspecting
    SettingsPanel(stringResource(R.string.execution_access), R.drawable.ic_shield) {
        Text(stringResource(R.string.boundary_authority), style = MaterialTheme.typography.bodyMedium)
        if (snapshot == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        SettingsGroup {
            ProviderRow(stringResource(R.string.device_root),
                stringResource(when {
                    !status.rootAvailable -> R.string.root_unavailable
                    verified -> R.string.root_authorized
                    else -> R.string.root_not_authorized
                }), stringResource(R.string.root_check), enabled && status.rootAvailable) {
                verified = false
                task(AccessArea.Providers) { access.authorizeRoot(); verified = true; null }
            }
            ProviderRow("Shizuku", operationLabel(status.shizuku ?: stringResource(R.string.boundary_shizuku_down)),
                stringResource(R.string.connect_shizuku_short), enabled && status.shizuku == "Authorization required") {
                task(AccessArea.Providers) { access.authorizeShizuku(); null }
            }
        }
        Feedback(AccessArea.Providers)
        SettingsDetails(stringResource(R.string.mode_details)) {
            Text(stringResource(R.string.execution_boundary), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.android_bridge_help), style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Text("/android/system/bin/env -i PATH=/system/bin:/vendor/bin ANDROID_ROOT=/system ANDROID_DATA=/data /android/system/bin/sh",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
        }
        if (status.pending.isNotEmpty()) SettingsDetails(stringResource(R.string.ownership_recovery)) {
            Text(stringResource(R.string.boundary_repair_help), style = MaterialTheme.typography.bodySmall)
            installed.filter { it.id in status.pending }.forEach { env ->
                OutlinedButton(onClick = { confirming = env.id }, enabled = enabled && status.rootAvailable && env.id !in occupied) {
                    Text(stringResource(R.string.root_recover, env.name))
                }
            }
        }
    }
    LaunchedEffect(occupied, ids) {
        confirming?.let { if (it in occupied || it !in ids) confirming = null }
    }
    installed.firstOrNull { it.id == confirming && it.id !in occupied && it.id in status.pending }?.let { env ->
        AlertDialog(onDismissRequest = { confirming = null },
            title = { Text(stringResource(R.string.root_recover, env.name)) },
            text = { Text(stringResource(R.string.boundary_repair_help)) },
            confirmButton = {
                TextButton(enabled = enabled && status.rootAvailable, onClick = {
                    confirming = null
                    task(AccessArea.Providers) {
                        withContext(Dispatchers.IO) {
                            val files = EnvironmentFiles(File(context.filesDir, "environments"))
                            check(needsRecovery(files, env.id)) { resources.getString(R.string.boundary_repair_clear) }
                            access.repairOwnership(env)
                        }
                    }
                }) { Text(stringResource(R.string.repair_short)) }
            },
            dismissButton = { TextButton({ confirming = null }) { Text(stringResource(R.string.cancel_label)) } })
    }

    fun save(id: String?, share: Boolean, start: Boolean) = task(AccessArea.Storage) {
        withContext(Dispatchers.IO) {
            val workspace = SharedWorkspace(context)
            if (share) check(workspace.permitted() && sharedFolderReady()) {
                resources.getString(R.string.boundary_storage_missing)
            }
            workspace.save(id, share, start)
        }
        resources.getString(R.string.shared_next_sessions)
    }

    SettingsPanel(stringResource(R.string.shared_workspace), R.drawable.ic_files) {
        Text(stringResource(R.string.shared_short_help), style = MaterialTheme.typography.bodyMedium)
        if (!status.permitted) {
            Text(stringResource(if (Build.VERSION.SDK_INT >= 30) R.string.boundary_all_files else R.string.boundary_legacy_storage),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = enabled, onClick = {
                task(AccessArea.Storage) {
                    if (Build.VERSION.SDK_INT >= 30) context.startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")))
                    else permission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    null
                }
            }) { Text(stringResource(R.string.shared_permission)) }
        } else if (!status.folderReady) {
            Text(stringResource(R.string.boundary_storage_missing), style = MaterialTheme.typography.bodySmall)
            FilledTonalButton(enabled = enabled, onClick = {
                task(AccessArea.Storage) {
                    withContext(Dispatchers.IO) {
                        SharedWorkspace(context).create()
                        check(sharedFolderReady()) { resources.getString(R.string.boundary_storage_missing) }
                    }
                    null
                }
            }) { Text(stringResource(R.string.shared_create)) }
        } else Text(stringResource(R.string.shared_ready), color = MaterialTheme.colorScheme.primary)
        Feedback(AccessArea.Storage)
        val recipients = listOf(null to stringResource(R.string.android_shell)) + installed.map { it.id to it.name }
        SettingsGroup {
            recipients.forEach { (id, name) ->
                key(id) {
                    val grant = status.grants[id] ?: WorkspaceGrant()
                    val available = status.folderReady && (id == null || installed.any { it.id == id && it.ready })
                    // Revocation must remain possible even after Android revokes all-files access.
                    SwitchRow(name, stringResource(R.string.shared_enable), grant.enabled,
                        enabled = enabled && (available || grant.enabled)) { save(id, it, false) }
                    if (grant.enabled) SwitchRow(stringResource(R.string.shared_start), name, grant.start,
                        enabled = enabled && available) { save(id, true, it) }
                }
            }
        }
        SettingsDetails(stringResource(R.string.shared_details)) {
            Text(SharedWorkspace.folder.path, style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
            Text(stringResource(R.string.shared_boundary), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ProviderRow(name: String, status: String, action: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FilledTonalButton(enabled = enabled, onClick = onClick) { Text(action) }
        }
    }
}
