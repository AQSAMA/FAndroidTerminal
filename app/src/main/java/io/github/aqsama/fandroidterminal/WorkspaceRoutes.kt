// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService

/** Tool destinations share one top bar, so Back and titles behave the same everywhere. */
@Composable
internal fun Destination(screen: Screen, controller: WorkspaceController, service: TerminalService, workspace: WorkspaceState, preferences: Preferences, display: DeviceWindowControls) {
    val navigator = controller.navigator
    val environments by service.environments.environments.collectAsStateWithLifecycle()
    fun project(id: String, folder: String) = controller.openProject(service, screen, id, folder)
    val environment = (screen as? Screen.Environment)?.id ?: (screen as? Screen.Files)?.id
    val guest = environments.firstOrNull { it.id == environment }
    val title = when (screen) {
        is Screen.Environment -> guest?.name ?: stringResource(R.string.guest_settings_title)
        is Screen.Files -> guest?.name?.let { stringResource(R.string.files_in, it) } ?: stringResource(R.string.files_label)
        else -> stringResource(screen.titleRes)
    }
    // The previous page is not necessarily Terminal. Name the actual return route, not a
    // session or PackageScreen's initial guest (its target can change while it's open).
    // AnimatedContent retains the outgoing page briefly after pop; don't collapse its tab.
    val previous = remember(navigator, screen) { navigator.stack.getOrNull(navigator.stack.indexOf(screen) - 1) }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(title, screen.iconRes, back = { if (navigator.current == screen) navigator.pop() },
            parent = previous?.let { stringResource(it.titleRes) })
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            if (environment != null && guest == null) {
                if (!service.environments.isLoaded) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else Column(Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.startup_unavailable), style = MaterialTheme.typography.titleMedium)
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
                    packages = { navigator.push(Screen.Packages(it)) }, backups = { navigator.push(Screen.Backup) }, hasDraft = workspace::hasDirtyDraft,
                    launchPending = workspace.launchSlot.busy || workspace.launchSlot.result != null,
                    project = { project(it, "/root") })
                is Screen.Environment -> if (guest != null) GuestSettingsPage(service, guest.id, packages = { navigator.push(Screen.Packages(guest.id)) },
                    files = { navigator.push(Screen.Files(guest.id)) }, drafts = workspace.guestSettingsDrafts) {
                    controller.overlay = Overlay.Owners(guest.id)
                }
                is Screen.Files -> if (guest != null) FilesPage(service, guest.id, guest.name, preferences, workspace.draft(guest.id),
                    { controller.overlay = Overlay.Owners(guest.id) }, { controller.returnFromFiles(guest.id) },
                    editorLaunchPending = workspace.launchSlot.busy || workspace.launchSlot.result != null,
                    liveActive = navigator.current == screen, openProject = { path -> project(guest.id, path) },
                    pin = if (workspace.canPinDraft(guest.id)) ({ editor ->
                        if (navigator.current == screen && controller.service === service && controller.overlay == null &&
                            workspace.pinDraft(guest.id, editor)) {
                            if (previous == Screen.Terminal) navigator.pop() else navigator.push(Screen.Runbook)
                        }
                    }) else null,
                    activeOwner = {
                        navigator.current === screen && controller.service === service && controller.overlay == null &&
                            workspace.ownsGeneration(service.sessions.generation)
                    },
                    launchEditor = { launcher, transfer ->
                        val draft = workspace.draft(guest.id)
                        if (navigator.current == screen && controller.service === service && controller.overlay == null &&
                            launcher.environmentId == guest.id && workspace.ownsGeneration(service.sessions.generation) &&
                            (transfer == null || transfer.matches(draft) && launcher.arguments.lastOrNull() == transfer.path &&
                                workspace.pinDraft(guest.id, draft.files.editorIdentity))) {
                            controller.launch(launcher)
                        }
                    }) { id, dir -> controller.open(id, dir) }
                is Screen.Packages -> {
                    val book = workspace.runbook
                    val resume = book.gitReturn?.takeIf {
                        previous == Screen.Runbook && it.matches(screen, service.sessions.generation, book)
                    }
                    val subject = when (book.cell?.command) {
                        STATUS_CELL -> R.string.book_git
                        CHANGES_CELL -> R.string.book_diff
                        else -> R.string.book_patch
                    }
                    PackageScreen(service, screen.environmentId, screen.query, environmentsPage = { navigator.push(Screen.Environments) },
                    manageSessions = { controller.overlay = Overlay.Owners(it) }, vm = { navigator.push(Screen.Unkernel) },
                    shelf = workspace.packageShelf,
                    current = { navigator.current == screen && controller.service === service &&
                        workspace.ownsGeneration(service.sessions.generation) },
                    changeScope = { id, query ->
                        if (navigator.current == screen) navigator.replace(Screen.Packages(id, query))
                    },
                    manageSessionsWithQuery = { id, query ->
                        if (navigator.current == screen) controller.overlay = Overlay.Owners(
                            id, packageQuery = query, keepPackageScope = true)
                    }, returnToTask = resume?.let { point ->
                        {
                            if (controller.overlay == null && controller.service === service && navigator.current === screen &&
                                book.gitReturn === point && point.matches(screen, service.sessions.generation, book)) {
                                book.gitReturn = null
                                navigator.push(Screen.Runbook)
                            }
                        }
                    }, returnToTaskLabel = if (resume != null)
                        stringResource(R.string.git_return, stringResource(subject)) else null)
                }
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
                Screen.Unkernel, Screen.Runbook, Screen.Terminal -> Unit
            }
        }
    }
}

@Composable
internal fun ScreenBar(
    title: String, icon: Int?, back: () -> Unit, parent: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    // A mounted VM owns its exit/sync control. Keep that action on an uninterrupted bar.
    if (icon == null) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back_label)) }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            actions()
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.primaryContainer).semantics { paneTitle = title }) {
        val density = LocalDensity.current
        val short = maxHeight < 320.dp
        val compact = maxWidth < 360.dp || density.fontScale > 1.2f || short
        val label = MaterialTheme.typography.labelLarge
        val measure = rememberTextMeasurer()
        val labelSpace = with(density) { (maxWidth * .36f - 48.dp).roundToPx() }
        val showParent = !compact && parent != null &&
            measure.measure(parent, style = label, softWrap = false).size.width <= labelSpace
        val titleStyle = if (compact) MaterialTheme.typography.titleMedium
            else MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = back)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back_label),
                    Modifier.size(20.dp), tint = colors.onPrimaryContainer)
                if (showParent) Text(parent, style = label, color = colors.onPrimaryContainer)
            }
            Row(Modifier.weight(1f).folioShoulder(colors.surface).heightIn(min = 48.dp)
                .padding(start = 16.dp, end = 36.dp, top = 5.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (density.fontScale <= 1.3f) Icon(painterResource(icon), null,
                    Modifier.size(21.dp), tint = colors.primary)
                Text(title, Modifier.weight(1f).semantics { heading() }, style = titleStyle,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis)
            }
            CompositionLocalProvider(LocalContentColor provides colors.onPrimaryContainer) { actions() }
        }
    }
}

internal val Screen.titleRes: Int get() = when (this) {
    Screen.Runbook -> R.string.runbook_title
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
    Screen.Runbook -> R.drawable.ic_commands
    Screen.Unkernel -> R.drawable.ic_guest_vm
    Screen.Device -> R.drawable.ic_phone_control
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
