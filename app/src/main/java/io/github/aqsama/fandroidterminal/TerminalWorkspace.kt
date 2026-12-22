// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import io.github.aqsama.fandroidterminal.terminal.TerminalSurface

/** Display data for one session tab; the native session stays in the service. */
internal data class WorkspaceTab(val entry: SessionListEntry, val environmentName: String, val distribution: String?, val identity: String)

/** Everything the workspace chrome can ask for. Kept separate so the chrome renders without a live service. */
internal class WorkspaceActions(
    val openDrawer: () -> Unit,
    val newSession: (environmentId: String?, mode: ExecutionMode?) -> Unit,
    val select: (String) -> Unit,
    val sessionCommand: (String, String) -> Unit,
    val navigate: (Screen) -> Unit,
    val dismissHint: () -> Unit,
)

@Stable
private class TerminalKeyboard {
    var requested by mutableStateOf(false)
        private set
    var sequence by mutableIntStateOf(0)
        private set

    fun show() { requested = true; sequence++ }
    fun toggle(visible: Boolean) { requested = !visible; sequence++ }
    fun clear() { requested = false }
}

/** A single native surface survives opening the workbench, switching tools and hiding the keyboard. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun TerminalWorkspace(
    controller: WorkspaceController, service: TerminalService, workspace: WorkspaceState,
    selected: TerminalSession?, sessions: List<TerminalSession>, environments: List<LinuxEnvironment>,
    openDrawer: () -> Unit, drawerBlocksInput: Boolean,
    onSelection: (org.connectbot.terminal.SelectionController?) -> Unit,
) {
    val preferences = controller.preferences
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val tabs = sessions.filterNot { it.archived }.map { session ->
        key(session.id) {
            val environment = environments.firstOrNull { it.id == session.environmentId }
            WorkspaceTab(session.listEntry(), controller.environmentName(session), environment?.distribution, session.executionIdentity)
        }
    }
    val current = tabs.firstOrNull { it.entry.id == selected?.id }
    val chrootOwners = sessions.filter { it.mode == ExecutionMode.Chroot }.mapNotNull { it.environmentId }.toSet()
    val ready = environments.filter { it.ready && it.id !in progress && "workspace-backup" !in progress }
    val regular = ready.filterNot { it.id in chrootOwners }
    val guest = selected?.environmentId
    val scheme = TerminalSchemes.get(preferences.palette)
    val keyboard = remember { TerminalKeyboard() }
    var choose by remember { mutableStateOf(false) }
    var directoryRequested by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<String?>(null) }
    val actions = WorkspaceActions(openDrawer = openDrawer,
        newSession = { id, mode -> controller.open(id, mode = mode) },
        select = { id -> controller.session(id)?.takeUnless { it.archived }?.let(controller::select) },
        sessionCommand = { id, command -> controller.session(id)?.let { sessionCommand(controller, it, command) } },
        navigate = controller.navigator::push,
        dismissHint = preferences::dismissLinuxHint)
    if (current == null || selected == null) {
        EmptyWorkspace(sessions.any { it.archived }, sessions.size < SESSION_LIMIT, actions)
        return
    }
    val pending = workspace.launchSlot.busy || workspace.launchSlot.result != null
    val fileDraft = guest?.let(workspace::draft)
    val commandActions = StudioActions(
        select = actions.select,
        newSession = { id -> actions.newSession(id, null) },
        chooseSession = { choose = true }, directoryShown = { directoryRequested = false },
        commands = { controller.overlay = Overlay.Commands(selected.id) },
        draft = { controller.overlay = Overlay.ComposeCommand(selected.id) },
        keyboard = keyboard::show, more = { menu = selected.id },
        navigate = actions.navigate, dismissHint = actions.dismissHint,
        openFiles = { actions.navigate(guest?.let { Screen.Files(it) } ?: Screen.Environments) },
        preferFocus = preferences::rememberFocus,
    )
    val model = StudioModel(
        current = current, tabs = tabs, recent = workspace.recentSessionIds,
        progress = progress.values.firstOrNull()?.let { operationLabel(it) },
        canOpen = sessions.size < SESSION_LIMIT && !pending,
        typing = keyboard.requested && WindowInsets.isImeVisible,
        directory = fileDraft?.let { it.previewDirectory ?: it.directory }, draftName = fileDraft?.takeIf { it.dirty }?.path?.substringAfterLast('/'),
        firstRun = environments.isEmpty() && !preferences.linuxHintDismissed,
        canvas = Color(scheme.background), ink = Color(scheme.foreground), preferFocus = preferences.preferFocus,
        showDirectory = directoryRequested, supportsIntegrated = service.environments.supported,
        sessionCount = sessions.size,
        blockedShell = guest != null && regular.none { it.id == guest },
    )
    FolioWorkspace(model, commandActions, directory = { tools, close ->
        WorkspaceSidebar(
            Screen.Terminal, progress.keys, sessions, environments, selected.id,
            navigate = { screen -> close?.invoke(); actions.navigate(screen) },
            select = { target ->
                if (controller.session(target.id) === target) { close?.invoke(); controller.select(target) }
            },
            action = { target, command ->
                if (controller.session(target.id) === target) sessionCommand(controller, target, command)
            },
            newSession = { id -> close?.invoke(); controller.open(id) },
            launchers = preferences.launchers,
            launchTool = { launcher -> close?.invoke(); controller.launch(launcher) },
            commands = { close?.invoke(); commandActions.commands() },
            recent = workspace.recentSessionIds, chooseEnvironment = { close?.invoke(); choose = true },
            compact = true, canOpen = model.canOpen, close = close, toolsInitiallyOpen = tools,
        )
    }, files = { close ->
        if (guest != null && fileDraft != null) key(guest) {
            FilesPage(service, guest, current.environmentName, preferences, fileDraft,
                manageSessions = { controller.overlay = Overlay.Owners(guest, fromFiles = true) },
                returnToTerminal = close, editorLaunchPending = pending,
                liveActive = controller.navigator.current == Screen.Terminal,
                pin = if (workspace.canPinDraft(guest)) ({ editor ->
                    if (controller.navigator.current == Screen.Terminal && controller.service === service &&
                        controller.overlay == null && controller.selectedId == selected.id &&
                        workspace.pinDraft(guest, editor)) close()
                }) else null,
                openProject = { path ->
                    if (controller.selectedId == selected.id && controller.session(selected.id) === selected &&
                        selected.environmentId == guest && selected.mode == ExecutionMode.PRoot) {
                        controller.openProject(service, Screen.Terminal, guest, path)
                    }
                },
                sendPath = if (current.entry.status == SessionStatus.Running && selected.mode == ExecutionMode.PRoot)
                    ({ path -> controller.offerPath(selected, guest, path) }) else null,
                activeOwner = {
                    controller.navigator.current == Screen.Terminal && controller.service === service &&
                        workspace.ownsGeneration(service.sessions.generation) && controller.overlay == null &&
                        controller.selectedId == selected.id && controller.session(selected.id) === selected &&
                        selected.environmentId == guest && selected.mode == ExecutionMode.PRoot
                },
                launchEditor = { launcher, transfer ->
                    if (controller.navigator.current == Screen.Terminal && controller.service === service &&
                        workspace.ownsGeneration(service.sessions.generation) && controller.overlay == null &&
                        controller.selectedId == selected.id && controller.session(selected.id) === selected &&
                        selected.environmentId == guest && selected.mode == ExecutionMode.PRoot &&
                        launcher.environmentId == guest && (transfer == null ||
                            transfer.matches(fileDraft) && launcher.arguments.lastOrNull() == transfer.path &&
                                workspace.pinDraft(guest, fileDraft.files.editorIdentity))) {
                        close()
                        controller.launch(launcher)
                    }
                }, terminal = { id, dir -> close(); controller.open(id, dir) })
        }
    }) { showKeys, browserOwnsInput ->
        SessionBody(selected, current.entry.status, controller, workspace, drawerBlocksInput || browserOwnsInput || choose || menu != null || controller.overlay != null,
            onSelection, keyboard, showKeys, { directoryRequested = true })
    }
    if (choose) SessionChooser(regular, ready, actions) { choose = false }
    if (menu != null && menu != selected.id) LaunchedEffect(menu, selected.id) { menu = null }
    if (menu == selected.id) {
        val dismiss = { menu = null }
        ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                SheetHeader(controller.identity(selected), dismiss)
                CommandAuthority(selected.executionIdentity)
                fun open(screen: Screen) { dismiss(); actions.navigate(screen) }
                ActionMenuItem(stringResource(R.string.sessions_label), R.drawable.ic_list, modifier = Modifier.testTag("manage-session-list")) { dismiss(); directoryRequested = true }
                if (current.entry.status == SessionStatus.Running) {
                    ActionMenuItem(stringResource(R.string.write_command), R.drawable.ic_edit) { dismiss(); commandActions.draft() }
                    ActionMenuItem(stringResource(R.string.commands_title), R.drawable.ic_commands) { dismiss(); commandActions.commands() }
                }
                ActionMenuItem(stringResource(if (model.preferFocus) R.string.folio_restore_header else R.string.folio_collapse_header),
                    if (model.preferFocus) R.drawable.ic_workspace else R.drawable.ic_focus) {
                    dismiss(); commandActions.preferFocus(!model.preferFocus)
                }
                ActionMenuItem(stringResource(R.string.execution_choose), R.drawable.ic_add, enabled = model.canOpen) {
                    dismiss(); choose = true
                }
                if (guest != null) {
                    ActionMenuItem(stringResource(R.string.packages_title), R.drawable.ic_download) { open(Screen.Packages(guest)) }
                    ActionMenuItem(stringResource(R.string.guest_settings_title), R.drawable.ic_settings) { open(Screen.Environment(guest)) }
                }
                ActionMenuItem(stringResource(R.string.unkernel_title), R.drawable.ic_guest_vm) { open(Screen.Unkernel) }
                ActionMenuItem(stringResource(R.string.device_tools_title), R.drawable.ic_phone_control) { open(Screen.Device) }
                ActionMenuItem(stringResource(R.string.settings_label), R.drawable.ic_settings) { open(Screen.Settings) }
                HorizontalDivider()
                SessionMenuItems(selected.archived, if (guest != null) ({ open(Screen.Files(guest)) }) else null) { action ->
                    dismiss(); actions.sessionCommand(selected.id, action)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionChooser(ready: List<LinuxEnvironment>, eligible: List<LinuxEnvironment>, actions: WorkspaceActions, dismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SessionChooserContent(ready, actions, eligible, dismiss)
    }
}

@Composable
internal fun SessionChooserContent(ready: List<LinuxEnvironment>, actions: WorkspaceActions, eligible: List<LinuxEnvironment> = ready, dismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        SheetHeader(stringResource(R.string.folio_new_project), dismiss)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            StudioAction(R.drawable.ic_android, stringResource(R.string.folio_instant),
                detail = stringResource(R.string.folio_sandbox), tint = contextColor(null)) {
                dismiss(); actions.newSession(null, ExecutionMode.Android)
            }
            if (ready.isNotEmpty()) StudioHeading(stringResource(R.string.routes_integrated_linux))
            ready.forEach { guest ->
                StudioAction(contextIcon(guest.distribution), guest.name, detail = ExecutionMode.PRoot.identity,
                    tint = contextColor(guest.distribution)) {
                    dismiss(); actions.newSession(guest.id, ExecutionMode.PRoot)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            StudioAction(R.drawable.ic_guest_vm, stringResource(R.string.folio_vm),
                detail = stringResource(R.string.folio_vm_description)) {
                dismiss(); actions.navigate(Screen.Unkernel)
            }
            StudioAction(R.drawable.ic_environments, stringResource(if (ready.isEmpty()) R.string.folio_build else R.string.manage_environments),
                detail = stringResource(R.string.pick_manage)) {
                dismiss(); actions.navigate(Screen.Environments)
            }
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick = { expanded = !expanded }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.studio_other_modes))
                Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), null)
            }
            if (expanded) {
                listOf(ExecutionMode.Shizuku, ExecutionMode.Root).forEach { mode ->
                    StudioAction(R.drawable.ic_shield, mode.identity) { dismiss(); actions.newSession(null, mode) }
                }
                eligible.forEach { guest ->
                    StudioAction(R.drawable.ic_shield, guest.name, detail = ExecutionMode.Chroot.identity) {
                        dismiss(); actions.newSession(guest.id, ExecutionMode.Chroot)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyWorkspace(hasArchived: Boolean, canOpen: Boolean, actions: WorkspaceActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(painterResource(R.drawable.ic_terminal), null, Modifier.padding(20.dp).size(40.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Text(stringResource(if (hasArchived) R.string.archived_terminal_empty else R.string.open_terminal_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { actions.newSession(null, null) }, enabled = canOpen) { Icon(painterResource(R.drawable.ic_add), null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.new_android_shell)) }
        OutlinedButton(onClick = { actions.navigate(Screen.Environments) }) { Icon(painterResource(R.drawable.ic_environments), null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.manage_environments)) }
        FilledTonalButton(onClick = { actions.navigate(Screen.Unkernel) }) { Icon(painterResource(R.drawable.ic_guest_vm), null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.unkernel_title)) }
        TextButton(onClick = actions.openDrawer) { Text(stringResource(if (hasArchived) R.string.view_archived_sessions else R.string.sessions_label)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionBody(session: TerminalSession, status: SessionStatus, controller: WorkspaceController, workspace: WorkspaceState, drawerBlocksInput: Boolean,
    onSelection: (org.connectbot.terminal.SelectionController?) -> Unit,
    keyboard: TerminalKeyboard, showKeys: Boolean, showSessions: () -> Unit) {
    val preferences = controller.preferences
    val running = status == SessionStatus.Running
    val inputEnabled = !drawerBlocksInput && (running || status == SessionStatus.Starting)
    val modifiers = remember(session.id) { TerminalModifiers() }
    val focus = remember(session.id) { FocusRequester() }
    var selection by remember(session.id) { mutableStateOf<org.connectbot.terminal.SelectionController?>(null) }
    val activeSelection by remember(session.id) {
        derivedStateOf(structuralEqualityPolicy()) { selection?.takeIf { it.isSelectionActive } }
    }
    DisposableEffect(session.id) { onDispose { onSelection(null) } }
    // Input intent belongs to the work surface, so switching sessions keeps the IME state.
    var textSize by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    // Back can report hidden while its animation is still running. Consume that
    // edge on this commit, not in a delayed coroutine that can erase a newer tap.
    val observer = remember(session) { KeyboardEdges() }
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    SideEffect {
        if (observer.dismissed(inputEnabled, imeVisible, focused, keyboard.sequence)) keyboard.clear()
    }
    val scheme = TerminalSchemes.get(preferences.palette)
    val flash = remember { Animatable(0f) }
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(session.id, preferences.bell) {
        try {
            session.bell.collectLatest {
                when (preferences.bell) {
                    BellMode.Off -> Unit
                    BellMode.Vibrate -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
                    BellMode.Flash -> { flash.snapTo(.35f); flash.animateTo(0f, tween(220)) }
                }
            }
        } finally { flash.snapTo(0f) }
    }
    val editorActive by rememberUpdatedState(inputEnabled && running)
    fun pasteHere() {
        if (editorActive) controller.paste(session, selection)
    }
    // A focused PTY editor can see hardware keys before the Activity.
    // Keep Back on the registered AndroidX stack (including selection,
    // overlays, and the pane), never send it as a terminal keystroke.
    val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val backEligible by rememberUpdatedState(!imeVisible && focused && !drawerBlocksInput &&
        controller.navigator.current == Screen.Terminal && controller.overlay == null)
    val hardware = remember(session) { HardwareNavigation() }
    fun intercept(event: KeyEvent): Boolean {
        if (event.key == Key.Back) {
            val native = event.nativeKeyEvent
            return hardware.back(native.action, native.repeatCount, native.deviceId, native.isCanceled,
                backEligible && dispatcher?.hasEnabledCallbacks() == true) { dispatcher?.onBackPressed() }
        }
        if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) return false
        if (!editorActive || !controller.acceptsInput(session)) return false
        if (event.key == Key.Tab) { controller.cycle(session, if (event.isShiftPressed) -1 else 1); return true }
        if (!event.isShiftPressed) return false
        return when (event.key) {
            Key.K -> { showSessions(); true }
            Key.P -> { controller.overlay = Overlay.Commands(session.id); true }
            Key.N -> { controller.open(session.environmentId); true }
            Key.V -> { pasteHere(); true }
            Key.C -> { selection?.takeIf { it.isSelectionActive }?.let { it.copySelection(); it.clearSelection() }; true }
            Key.W -> { controller.overlay = Overlay.Close(session.id); true }
            Key.Equals, Key.Plus -> { preferences.setTerminalFont(preferences.font + 1); true }
            Key.Minus -> { preferences.setTerminalFont(preferences.font - 1); true }
            else -> false
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (status !is SessionStatus.Running && status != SessionStatus.Starting) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SessionStatusMark(status)
                Text(statusLabel(status), Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = { controller.open(session.environmentId) }) { Text(stringResource(R.string.open_replacement)) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            key(session.id) {
                TerminalSurface(session.emulator, modifiers, Modifier.fillMaxSize().testTag("terminal-viewport"),
                    paints = workspace.paints, onPaste = { pasteHere() }, fontSize = preferences.font, scheme = scheme, fontId = preferences.terminalFont,
                    onInterceptKey = ::intercept, onSelection = { selection = it; onSelection(it) }, focusRequester = focus,
                    showKeyboard = keyboard.requested && inputEnabled, onTap = { if (inputEnabled) keyboard.show() }, onFontSizeChanged = preferences::setTerminalFont,
                    inputEnabled = inputEnabled, keyboardRequest = keyboard.sequence, onHyperlinkClick = { controller.overlay = Overlay.OpenLink(it) })
            }
            // Read only in the draw phase, so a bell never recomposes the terminal.
            Box(Modifier.matchParentSize().drawBehind { if (flash.value > 0f) drawRect(Color(scheme.foreground).copy(alpha = flash.value)) })
        }
        val layout = remember(preferences.keys) { QuickKeyLayout.parse(preferences.keys) }
        val visibleKeys = showKeys || activeSelection != null
        // Hardware keys must never inherit a hidden sticky modifier.
        SideEffect { if (!visibleKeys || !inputEnabled) modifiers.disarm() }
        var menuOpen by remember(session.id) { mutableStateOf(false) }
        val dock = DockActions(
            paste = { if (running && inputEnabled) pasteHere() },
            commands = { controller.overlay = Overlay.Commands(session.id) },
            compose = { controller.overlay = Overlay.ComposeCommand(session.id) },
            customize = { controller.navigator.push(Screen.Keyboard) },
            textSize = { textSize = true },
            toggleKeyboard = if (inputEnabled) ({ keyboard.toggle(imeVisible) }) else null,
            imeVisible = imeVisible,
            menu = { if (inputEnabled) menuOpen = true },
        )
        if (menuOpen) {
            if (inputEnabled) SessionInputSheet(running, selection, dock) { menuOpen = false }
            else LaunchedEffect(session.id) { menuOpen = false }
        }
        if (visibleKeys) TerminalKeyControls(layout, running && inputEnabled, modifiers, activeSelection, dock, preferences.hapticKeys) { label ->
            if (!editorActive || !controller.acceptsInput(session)) return@TerminalKeyControls
            when (label) {
                "/", "-", "|", "~" -> label.forEach { session.emulator.dispatchCharacter(modifiers.mask(), it.code) }
                else -> quickKeyCode(label)?.let { session.emulator.dispatchKey(modifiers.mask(), it) }
            }
            modifiers.clearTransients()
            focus.requestFocus()
        }
    }
    if (textSize) TextSizeDialog(preferences.font, preferences::setTerminalFont) { textSize = false }
}
