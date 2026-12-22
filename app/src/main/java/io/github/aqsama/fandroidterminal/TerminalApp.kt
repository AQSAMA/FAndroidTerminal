// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import kotlinx.coroutines.launch

/**
 * App shell: drawer, typed back stack, the current destination and the modal overlays.
 * Session logic lives in [WorkspaceController]; the terminal surface lives in [TerminalWorkspace].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalApp(service: TerminalService?, workspace: WorkspaceState, preferences: Preferences, retryLink: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navigator = rememberNavigator()
    // Session launches run in the ViewModel scope so rotation does not cancel a half-started session.
    val controller = remember { WorkspaceController(context.applicationContext, workspace.viewModelScope, preferences, navigator, workspace) }
    SideEffect { controller.service = service }
    val pageState = rememberSaveableStateHolder()
    val previousRoutes = remember { mutableSetOf<String>() }
    val activeRoutes = navigator.stack.map { it.encode() }.toSet()
    LaunchedEffect(activeRoutes) {
        (previousRoutes - activeRoutes).forEach { route ->
            if (route.startsWith("Packages")) pageState.removeState(route)
        }
        previousRoutes.clear()
        previousRoutes.addAll(activeRoutes)
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val view = androidx.compose.ui.platform.LocalView.current
    val display = rememberDeviceWindowControls()

    val sessions = service?.sessions?.sessions?.collectAsStateWithLifecycle()?.value.orEmpty()
    val environments = service?.environments?.environments?.collectAsStateWithLifecycle()?.value.orEmpty()
    LaunchedEffect(workspace, environments) {
        environments.forEach { workspace.draft(it.id).recovery?.inspect() }
    }
    val operationError = service?.environments?.error?.collectAsStateWithLifecycle()?.value
    val selected = controller.selected(sessions)
    // Publishing a fresh, inactive selection controller must not
    // invalidate the whole shell or retain the old PTY.
    val selection = remember(selected?.id) { mutableStateOf<org.connectbot.terminal.SelectionController?>(null) }
    val screen = navigator.current

    // Keep the remembered selection valid; wait for the service so recreation does not forget it.
    val slot = workspace.launchSlot
    val launchEpoch = service?.launchEpoch?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(service, sessions, selected?.id, slot.result, launchEpoch) {
        val owner = service ?: return@LaunchedEffect
        slot.checkEpoch(owner.launchGeneration)
        // Reconcile the actual live roster, then consume a late launch. Never replay a stale
        // selected value from the composition that preceded the service reattachment.
        val current = owner.sessions.sessions.value
        workspace.retainSessions(current.mapTo(mutableSetOf()) { it.id })
        controller.selectedId = controller.selected(current)?.id
        slot.result?.let(controller::receive)
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(view, screen, preferences.keepAwake, selected?.id, display.keepAwakeActive) {
        view.keepScreenOn = display.keepAwakeActive ||
            (screen == Screen.Terminal && selected != null && preferences.keepAwake)
        onPauseOrDispose { view.keepScreenOn = false }
    }
    StartupEffect(service, controller, workspace)
    ReceiptEffect(workspace.runbook, service, controller, sessions)

    // Back: overlay → drawer → text selection → previous screen → system Back at Runbook.
    WorkspaceBack(screen, controller, selection)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // The VM owns Back while its disk is mounted. A persistent rail must not bypass
            // its confirmation and sync path, even when a foldable changes width.
            val wide = service != null && maxWidth >= 1080.dp &&
                screen != Screen.Runbook && screen != Screen.Unkernel && screen != Screen.Terminal
            val drawer = remember { SessionNavigatorState() }
            var toolsRequested by remember { mutableStateOf(false) }
            fun openDrawer(tools: Boolean = false) {
                toolsRequested = tools
                scope.launch { drawer.open() }
            }
            fun closeDrawer() { scope.launch { drawer.close() } }
            val toolsScope = if (screen == Screen.Runbook) BookScope(workspace.runbook.cell?.guest, workspace.runbook.cell?.directory) else null
            fun currentScope(): BookScope? = if (navigator.current == Screen.Runbook) {
                BookScope(workspace.runbook.cell?.guest, workspace.runbook.cell?.directory)
            } else null
            fun scopeReady(owner: TerminalService, id: String?): Boolean {
                if (id == null || owner.environments.environments.value.any { it.id == id && it.ready }) return true
                controller.error = owner.getString(R.string.book_missing)
                return false
            }
            fun openTerminal() {
                // The Tools shortcut is not permission to resume a provider, a reviewed
                // command, or another guest. The Sessions tab can explicitly select those.
                if (navigator.current != screen || controller.service !== service) return
                val owner = service ?: return
                val book = currentScope()
                if (book != null) {
                    if (scopeReady(owner, book.guest)) openBookShell(controller, book.guest, book.directory)
                    return
                }
                val roster = owner.sessions.sessions.value
                val current = controller.selected(roster)
                val guest = current?.environmentId
                val terminal = bookShellSession(roster, guest, current)
                if (terminal == null) {
                    if (scopeReady(owner, guest)) controller.open(guest)
                } else controller.select(terminal)
            }
            LaunchedEffect(controller.drawerRequests) { if (controller.drawerRequests > 0 && !wide) openDrawer() }
            val sidebar: @Composable () -> Unit = {
                WorkspaceSidebar(
                    screen, service?.environments?.progress?.collectAsStateWithLifecycle()?.value?.keys.orEmpty(), sessions, environments, selected?.id,
                    toolsInitiallyOpen = !wide && toolsRequested,
                    toolsScope = toolsScope,
                    navigate = { target ->
                        keyboard?.hide()
                        closeDrawer()
                        if (navigator.current == screen && controller.service === service) {
                            val book = currentScope()
                            when {
                                target == Screen.Terminal -> openTerminal()
                                book == null -> navigator.push(target)
                                target is Screen.Files -> if (service != null && target.id == book.guest && scopeReady(service, target.id)) {
                                    openBookFiles(controller, workspace, service, target.id, book.directory)
                                }
                                target is Screen.Packages -> if (service != null && target.environmentId == book.guest &&
                                    scopeReady(service, book.guest)) navigator.push(target)
                                else -> navigator.push(target)
                            }
                        }
                    },
                    select = { controller.select(it); closeDrawer() },
                    action = { session, command -> sessionCommand(controller, session, command) },
                    newSession = { id -> controller.open(id); closeDrawer() },
                    launchers = preferences.launchers, launchTool = { controller.launch(it); closeDrawer() },
                    commands = {
                        closeDrawer()
                        if (navigator.current == screen && controller.service === service) {
                            val book = currentScope()
                            val current = service?.sessions?.sessions?.value?.let(controller::selected)
                            // An existing ordinary session must already be selected; opening
                            // Commands never activates another shell, a provider or a task PTY.
                            val recipient = if (book == null) current else current?.takeIf { it.isBookShell(book.guest) }
                            controller.overlay = Overlay.Commands(recipient?.id)
                        }
                    },
                    recent = workspace.recentSessionIds, canOpen = !slot.busy && slot.result == null,
                )
            }
            val content: @Composable () -> Unit = {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        (controller.error ?: operationError)?.let { message ->
                            ErrorBanner(operationLabel(message)) { if (controller.error != null) controller.error = null else service?.environments?.dismissError() }
                        }
                        if (screen == Screen.Terminal && service != null) {
                            workspace.returnPoint?.let { target ->
                                val guest = environments.firstOrNull { it.id == target.id }
                                if (guest == null && service.environments.isLoaded) {
                                    LaunchedEffect(target) { workspace.clearReturn(target) }
                                } else if (guest != null) {
                                    val progress by service.environments.progress.collectAsStateWithLifecycle()
                                    val batch by service.environments.packageBatchRunning.collectAsStateWithLifecycle()
                                    ToolReturnBanner(guest.name, target,
                                        blockers = sessions.count { it.environmentId == target.id },
                                        operation = batch || target.id in progress || "workspace-backup" in progress ||
                                            (target.draftFor(workspace) != null && progress.isNotEmpty()),
                                        open = {
                                            workspace.clearReturn(target)
                                            navigator.push(target.screen)
                                        }, dismiss = { workspace.clearReturn(target) }, workspace = workspace)
                                }
                            }
                        }
                        AnimatedContent(screen, Modifier.weight(1f), label = "destination", contentKey = { it.encode() },
                            transitionSpec = {
                                (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 12 }) togetherWith fadeOut(tween(90))
                            }) { destination ->
                            if (destination == Screen.Unkernel) UnkernelScreen {
                                if (navigator.current == Screen.Unkernel) navigator.pop()
                            }
                            else if (service == null) ConnectionPane(retryLink)
                            else if (destination == Screen.Terminal) TerminalWorkspace(controller, service, workspace, selected, sessions, environments,
                                openDrawer = { openDrawer() }, drawerBlocksInput = screen != Screen.Terminal || (!wide && drawer.inputBlocked),
                                onSelection = { selection.value = it })
                            else pageState.SaveableStateProvider(destination.encode()) {
                                if (destination == Screen.Runbook) {
                                    Runbook(service, workspace, controller, preferences, openTools = { openDrawer(tools = true) })
                                } else Destination(destination, controller, service, workspace, preferences, display)
                            }
                        }
                    }
                    // Overlay progress without shrinking a live terminal grid.
                    if (slot.busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
                }
            }
            if (wide) PermanentNavigationDrawer(drawerContent = { PermanentDrawerSheet(Modifier.width(320.dp)) { sidebar() } }, content = content)
            else SessionNavigator(drawer, gesturesEnabled = false,
                sidebar = { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) { sidebar() } }, content = content)
        }
    }
    if (service != null && screen != Screen.Unkernel) Overlays(controller, workspace, sessions, environments, selected)
}

@Composable
private fun WorkspaceBack(
    screen: Screen, controller: WorkspaceController, selection: State<org.connectbot.terminal.SelectionController?>,
) {
    val navigator = controller.navigator
    val clearing = screen == Screen.Terminal && selection.value?.isSelectionActive == true
    BackHandler(screen != Screen.Unkernel && controller.overlay == null && (clearing || navigator.canGoBack)) {
        if (clearing) selection.value?.clearSelection() else navigator.pop()
    }
}

@Composable
internal fun ConnectionPane(retry: (() -> Unit)?) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        if (retry == null) CircularProgressIndicator()
        else Column(Modifier.widthIn(max = 440.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.link_failed), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.link_failed_detail), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = retry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.link_retry))
            }
        }
    }
}

@Composable
private fun StartupEffect(service: TerminalService?, controller: WorkspaceController, workspace: WorkspaceState) {
    val loaded = service?.environments?.isLoaded == true
    val environments = service?.environments?.environments?.collectAsStateWithLifecycle()?.value.orEmpty()
    val resources = androidx.compose.ui.platform.LocalResources.current
    LaunchedEffect(service, loaded, environments) {
        if (service == null || !loaded || workspace.startupHandled == service.sessions.generation) return@LaunchedEffect
        workspace.startupHandled = service.sessions.generation
        // A saved Terminal route can outlive its service. It is not itself permission to
        // start a shell. Honor an explicit shell preference without hijacking a tool page.
        val navigator = controller.navigator
        val startup = controller.preferences.startup
        val restoreShell = navigator.current == Screen.Terminal && (startup == "Android" || startup !in startupTargets)
        if ((navigator.current != Screen.Runbook && !restoreShell) || controller.overlay != null ||
            workspace.launchSlot.busy || workspace.launchSlot.result != null) return@LaunchedEffect
        val empty = service.sessions.sessions.value.isEmpty()
        when {
            startup == DEFAULT_STARTUP -> Unit
            startup == "Environments" -> navigator.push(Screen.Environments)
            startup == "Sessions" -> controller.drawerRequests++
            !empty -> navigator.home()
            startup == "Android" || environments.any { it.id == startup && it.ready } -> {
                navigator.home()
                service.initializeSession(startup.takeUnless { it == "Android" })
            }
            else -> {
                navigator.replace(Screen.Environments)
                controller.error = resources.getString(R.string.startup_unavailable)
            }
        }
    }
}

internal fun sessionCommand(controller: WorkspaceController, session: io.github.aqsama.fandroidterminal.sessions.TerminalSession, command: String) {
    when (command) {
        "Archive" -> controller.archive(session, true)
        "Restore" -> controller.archive(session, false)
        "Close" -> controller.overlay = Overlay.Close(session.id)
        "Rename" -> controller.overlay = Overlay.Rename(session.id)
    }
}

@Composable
private fun ErrorBanner(message: String, dismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_info), null, Modifier.padding(start = 16.dp).size(18.dp))
            Text(message, Modifier.weight(1f).heightIn(max = 96.dp).verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodySmall)
            IconButton(onClick = dismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_error)) }
        }
    }
}

@Composable
internal fun statusLabel(status: SessionStatus) = when (status) {
    SessionStatus.Starting -> stringResource(R.string.status_starting)
    SessionStatus.Running -> stringResource(R.string.status_running)
    SessionStatus.Closing -> stringResource(R.string.status_closing)
    is SessionStatus.Exited -> stringResource(R.string.status_exited, status.code)
    is SessionStatus.Failed -> stringResource(R.string.status_failed, status.message)
}

@Composable
internal fun SheetAction(label: String, icon: Int, enabled: Boolean = true, destructive: Boolean = false, description: String? = null, click: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled, onClick = click),
        headlineContent = { Text(label, color = color.copy(alpha = if (enabled) 1f else .38f)) },
        leadingContent = { Icon(painterResource(icon), null, tint = color.copy(alpha = if (enabled) 1f else .38f)) },
        supportingContent = { description?.let { Text(it) } })
}

@Composable
internal fun SheetHeader(title: String, dismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = dismiss) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_panel)) }
    }
}
