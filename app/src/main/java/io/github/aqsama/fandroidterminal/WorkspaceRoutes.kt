// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService

/** Non-terminal destinations share one top bar, so Back and titles behave the same everywhere. */
@Composable
internal fun Destination(screen: Screen, controller: WorkspaceController, service: TerminalService, workspace: WorkspaceState, preferences: Preferences, display: DeviceWindowControls) {
    val navigator = controller.navigator
    if (screen == Screen.Unkernel) {
        UnkernelScreen(onBack = { if (navigator.current == Screen.Unkernel) navigator.pop() })
        return
    }
    val environments by service.environments.environments.collectAsStateWithLifecycle()
    val environment = (screen as? Screen.Environment)?.id ?: (screen as? Screen.Files)?.id
    val guest = environments.firstOrNull { it.id == environment }
    val title = when (screen) {
        is Screen.Environment -> guest?.name ?: stringResource(R.string.guest_settings_title)
        is Screen.Files -> guest?.name?.let { stringResource(R.string.files_in, it) } ?: stringResource(R.string.files_label)
        else -> stringResource(screen.titleRes)
    }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(title, screen.iconRes, back = { navigator.pop() })
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (environment != null && guest == null) {
                if (!service.environments.isLoaded) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                    Text(stringResource(R.string.startup_unavailable))
                    Button(onClick = { navigator.replace(Screen.Environments) }) {
                        Text(stringResource(R.string.manage_environments))
                    }
                }
                return@Box
            }
            when (screen) {
                Screen.Environments -> EnvironmentsPage(service, { id, dir -> controller.open(id, dir) }, { navigator.push(Screen.Files(it)) },
                    { navigator.push(Screen.Environment(it)) }, controller::resume,
                    manageSessions = { controller.overlay = Overlay.Owners(it) },
                    vm = { navigator.push(Screen.Unkernel) }, device = { navigator.push(Screen.Device) },
                    packages = { navigator.push(Screen.Packages(it)) })
                is Screen.Environment -> if (guest != null) GuestSettingsPage(service, guest.id, packages = { navigator.push(Screen.Packages(guest.id)) },
                    files = { navigator.push(Screen.Files(guest.id)) }, drafts = workspace.guestSettingsDrafts) {
                    controller.overlay = Overlay.Owners(guest.id)
                }
                is Screen.Files -> if (guest != null) FilesPage(service, guest.id, guest.name, preferences, workspace.draft(guest.id),
                    { controller.overlay = Overlay.Owners(guest.id) }, { controller.returnFromFiles(guest.id) }) { id, dir -> controller.open(id, dir) }
                is Screen.Packages -> PackageScreen(service, screen.environmentId, screen.query, environmentsPage = { navigator.push(Screen.Environments) },
                    manageSessions = { controller.overlay = Overlay.Owners(it) }, vm = { navigator.push(Screen.Unkernel) })
                Screen.Launchers -> LauncherScreen(preferences, environments, controller::launch, { launcher ->
                    try { service.environments.launcherSpecification(launcher); true } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                }, installer = { OpenCodeInstaller(service, preferences) }) { launcher ->
                    navigator.push(Screen.Packages(launcher?.environmentId, launcher?.arguments?.firstOrNull()?.substringAfterLast('/').orEmpty()))
                }
                Screen.Device -> DeviceToolsScreen(onBack = { navigator.pop() }, display = display,
                    terminalKeepAwake = preferences.keepAwake)
                Screen.Backup -> BackupScreen(service, preferences, workspace)
                Screen.GuestDefaults -> GuestDefaultsScreen(service.environments.defaults) { navigator.push(Screen.Packages()) }
                Screen.Settings -> SettingsHome(preferences, environments.size, navigator::push)
                Screen.Appearance -> AppearanceSettings(preferences)
                Screen.Keyboard -> KeyboardSettings(preferences)
                Screen.TerminalBehavior -> TerminalBehaviorSettings(preferences, environments)
                Screen.Access -> {
                    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
                    val occupied = sessions.mapNotNullTo(mutableSetOf()) { it.environmentId }
                    SettingsColumn { WorkingModeSettings(environments, occupied) }
                }
                Screen.About -> AboutSettings { controller.overlay = Overlay.Licenses }
                Screen.Unkernel, Screen.Terminal -> Unit
            }
        }
    }
}

@Composable
internal fun ScreenBar(title: String, icon: Int?, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back_label)) }
        Text(title, Modifier.weight(1f).padding(start = 6.dp, end = 12.dp), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (icon != null) Icon(painterResource(icon), null, Modifier.padding(end = 6.dp).size(22.dp), tint = MaterialTheme.colorScheme.primary)
        actions()
    }
}

internal val Screen.titleRes: Int get() = when (this) {
    Screen.Unkernel -> R.string.unkernel_title
    Screen.Device -> R.string.device_tools_title
    Screen.Terminal -> R.string.terminal_label
    Screen.Environments, is Screen.Environment -> R.string.environments_label
    is Screen.Files -> R.string.files_label
    is Screen.Packages -> R.string.packages_title
    Screen.Launchers -> R.string.launchers_title
    Screen.Backup -> R.string.backup_title
    Screen.Settings -> R.string.settings_label
    Screen.Appearance -> R.string.settings_appearance
    Screen.Keyboard -> R.string.settings_extra_keys
    Screen.TerminalBehavior -> R.string.terminal_tools
    Screen.Access -> R.string.working_mode
    Screen.GuestDefaults -> R.string.guest_defaults_title
    Screen.About -> R.string.settings_about
}

internal val Screen.iconRes: Int get() = when (this) {
    Screen.Unkernel -> R.drawable.ic_guest_vm
    Screen.Device -> R.drawable.ic_tools
    Screen.Terminal -> R.drawable.ic_shell
    Screen.Environments, is Screen.Environment, Screen.GuestDefaults -> R.drawable.ic_environments
    is Screen.Files -> R.drawable.ic_files
    is Screen.Packages -> R.drawable.ic_download
    Screen.Launchers -> R.drawable.ic_prompt
    Screen.Backup -> R.drawable.ic_storage
    Screen.Appearance -> R.drawable.ic_palette
    Screen.Keyboard -> R.drawable.ic_keyboard
    Screen.TerminalBehavior -> R.drawable.ic_terminal
    Screen.Access -> R.drawable.ic_shield
    Screen.About -> R.drawable.ic_info
    Screen.Settings -> R.drawable.ic_settings
}
