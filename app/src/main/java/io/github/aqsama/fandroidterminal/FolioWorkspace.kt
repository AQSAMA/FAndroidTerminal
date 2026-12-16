// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.sessions.SessionStatus

/**
 * The folder and session index unfold above (or beside) one continuous emulator slot.
 * Only the seam handles vertical drags. Settle on release, never reflow the VT on every
 * pointer move. Files are browser locations, not guesses about the shell's current directory.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun FolioWorkspace(
    model: StudioModel,
    actions: StudioActions,
    initial: StudioMode = StudioMode.Default,
    directory: @Composable (close: (() -> Unit)?) -> Unit,
    files: @Composable (close: () -> Unit) -> Unit,
    terminal: @Composable (showKeys: Boolean, browserOwnsInput: Boolean) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(if (initial == StudioMode.Focus) StudioMode.Default else initial) }
    // The parent stores this preference. The local override takes effect on the same tap
    // without waiting for disk I/O; applying a preference from elsewhere supersedes it.
    var focusOverride by rememberSaveable { mutableStateOf<Boolean?>(if (initial == StudioMode.Focus) true else null) }
    var receivedPreference by rememberSaveable { mutableStateOf(model.preferFocus) }
    LaunchedEffect(model.preferFocus) {
        if (receivedPreference != model.preferFocus) focusOverride = null
        receivedPreference = model.preferFocus
    }
    val preferFocus = focusOverride ?: model.preferFocus
    val current = model.current
    val guestId = current?.entry?.environmentId
    val canSplit = current?.entry?.mode == ExecutionMode.PRoot && guestId != null
    var browserGuest by rememberSaveable { mutableStateOf(guestId) }
    val keyboard = LocalSoftwareKeyboardController.current
    val browserState = rememberSaveableStateHolder()
    var browserFocus by remember(guestId, page) { mutableStateOf(false) }
    val terminalTyping = model.typing && !browserFocus
    val focusManager = LocalFocusManager.current
    val base = if (preferFocus && current != null) StudioMode.Focus else StudioMode.Default
    val mode = when {
        terminalTyping && current != null -> StudioMode.Focus
        page == StudioMode.Files && (!canSplit || browserGuest != guestId) -> base
        page == StudioMode.Default -> base
        else -> page
    }
    fun show(target: StudioMode) {
        if (model.typing || browserFocus) keyboard?.hide()
        page = target
    }
    fun home() = show(StudioMode.Default)
    fun index() = if (mode == StudioMode.Sessions) home() else show(StudioMode.Sessions)
    LaunchedEffect(model.showDirectory) {
        if (model.showDirectory) { show(StudioMode.Sessions); actions.directoryShown() }
    }
    fun setHeader(focused: Boolean) {
        focusOverride = focused
        actions.preferFocus(focused)
        home()
    }
    fun browse() {
        if (canSplit) {
            browserGuest = guestId
            show(StudioMode.Files)
        } else actions.openFiles()
    }
    // A hardware switch can change guest while the browser is open. Do not
    // silently open a different guest's files or transfer its review state.
    LaunchedEffect(guestId, canSplit) {
        if (page == StudioMode.Files && (!canSplit || browserGuest != guestId)) page = StudioMode.Default
    }
    BackHandler(enabled = page != StudioMode.Default && !WindowInsets.isImeVisible) { home() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 700.dp || (maxWidth >= 620.dp && maxHeight < 480.dp)
        val focus = mode == StudioMode.Focus
        val pane = mode == StudioMode.Sessions || mode == StudioMode.Files
        val side = wide && !focus
        val short = !wide && maxHeight < 395.dp
        val shortWide = wide && maxHeight < 485.dp
        val lowPhone = !wide && maxHeight < 690.dp
        val sideWidth = (maxWidth * .40f).coerceIn(292.dp, 392.dp)
        val narrow = (if (side) sideWidth else maxWidth) < 360.dp
        val seamWidth = if (side) maxWidth - sideWidth else maxWidth
        val panelHeight = if (browserFocus && WindowInsets.isImeVisible) (maxHeight - 52.dp).coerceAtLeast(0.dp)
            else (maxHeight * .66f).coerceAtMost((maxHeight - 116.dp).coerceAtLeast(0.dp))
        val colors = MaterialTheme.colorScheme
        val titleColor = if (mode == StudioMode.Default) colors.primaryContainer else colors.surface
        val titleInk = if (mode == StudioMode.Default) colors.onPrimaryContainer else colors.onSurface
        val sessionsPane: @Composable ((() -> Unit)?) -> Unit = { close ->
            Surface(Modifier.fillMaxSize(), color = colors.surface) {
                Box(Modifier.fillMaxSize().onFocusChanged { browserFocus = it.hasFocus }.focusGroup()) {
                    directory(close)
                }
            }
        }
        val panel: @Composable () -> Unit = {
            when (mode) {
                StudioMode.Files -> {
                    if (guestId != null) {
                        FolioPaneTitle(stringResource(R.string.files_label), ::home, current?.environmentName) {
                            IconButton(actions.openFiles) {
                                Icon(painterResource(R.drawable.ic_focus), stringResource(R.string.folio_full_files))
                            }
                        }
                        Box(Modifier.fillMaxSize().onFocusChanged { browserFocus = it.hasFocus }.focusGroup()) {
                            browserState.SaveableStateProvider(guestId) { files(::home) }
                        }
                    }
                }
                StudioMode.Sessions -> sessionsPane(::home)
                StudioMode.Default -> {
                    if (!short && !shortWide) FolioMasthead(model, actions, narrow, side, lowPhone, ::browse)
                    if (side) sessionsPane(null)
                }
                StudioMode.Focus -> Unit
            }
        }
        Row(Modifier.fillMaxSize().background(titleColor)) {
            if (side) {
                CompositionLocalProvider(LocalContentColor provides titleInk) {
                    Column(Modifier.width(sideWidth).fillMaxHeight()) { panel() }
                }
                VerticalDivider(color = colors.outlineVariant)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (!side && !focus) {
                    CompositionLocalProvider(LocalContentColor provides titleInk) {
                        Column(if (pane) Modifier.fillMaxWidth().height(panelHeight) else Modifier.fillMaxWidth()) { panel() }
                    }
                }
                FolioSeam(model, actions, mode, side || short, short, shortWide,
                    seamWidth >= (if (focus) 480.dp else 406.dp),
                    ::home, ::index, ::browse,
                    collapse = { setHeader(true) }, restore = { setHeader(false) },
                    pullDown = {
                        when {
                            focus -> setHeader(false)
                            pane -> home()
                            canSplit -> browse()
                            else -> index()
                        }
                    })
                // Keep this one call site even across compact/expanded width and IME changes.
                Box(Modifier.weight(1f).fillMaxWidth().background(model.canvas)) {
                    // Ownership is synchronous with composition; no stale focus latch on Back.
                    val browserOwnsInput = (pane || side) && browserFocus
                    terminal(focus, browserOwnsInput)
                    if (browserOwnsInput) {
                        // The first tap returns input to the PTY, never forwards search text.
                        val resume = stringResource(R.string.folio_return_terminal)
                        Box(Modifier.matchParentSize().clickable(role = Role.Button, onClickLabel = resume) {
                            focusManager.clearFocus(force = true)
                            actions.keyboard()
                        }.semantics { contentDescription = resume })
                    }
                }
                if (!focus && (!pane || side) && !short && !shortWide && current?.entry?.status == SessionStatus.Running) {
                    FolioKeyboardShelf(actions) {
                        if (browserFocus) focusManager.clearFocus(force = true)
                        actions.keyboard()
                    }
                }
            }
        }
    }
}

@Composable
private fun FolioMasthead(model: StudioModel, actions: StudioActions, narrow: Boolean, side: Boolean, low: Boolean, browse: () -> Unit) {
    val tab = model.current
    val id = tab?.entry?.environmentId
    val compact = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = if (low) 0.dp else 6.dp, bottom = if (low) 0.dp else 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                .heightIn(min = if (low) 48.dp else 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tab != null && !compact) {
                    Icon(painterResource(contextIcon(tab.distribution)), null, Modifier.size(if (narrow) 24.dp else 32.dp))
                    Spacer(Modifier.width(if (narrow) 6.dp else 10.dp))
                }
                Column(Modifier.weight(1f, fill = false)) {
                    Text(tab?.environmentName ?: stringResource(R.string.folio_home),
                        style = MaterialTheme.typography.titleLarge, fontSize = if (narrow) 22.sp else 26.sp, fontWeight = FontWeight.Bold,
                        letterSpacing = (-.6).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (model.firstRun && tab?.entry?.mode == ExecutionMode.Android)
                        Text(stringResource(R.string.folio_phone_hint), style = MaterialTheme.typography.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else if (tab != null) FolioAuthority(tab)
                }
            }
            IconButton(onClick = { actions.navigate(Screen.Settings) }) {
                Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings_label))
            }
            if (!side) FolioNewShell(model, actions, filled = true, labeled = !narrow && !compact)
        }
        if (side && model.progress == null && model.draftName == null) return@Column
        val operation = model.progress
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (operation != null) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button,
                    onClickLabel = stringResource(R.string.view_operation)) { actions.navigate(Screen.Environments) },
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Text(operation, Modifier.padding(horizontal = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge)
                }
            } else if (id != null) {
                FolioShortcut(R.drawable.ic_files, R.string.files_label, R.string.wb_read_only, Modifier.weight(1f), browse)
                Box(Modifier.width(1.dp).height(26.dp).background(LocalContentColor.current.copy(alpha = .25f)))
                FolioShortcut(R.drawable.ic_download, R.string.packages_title, R.string.wb_browse_only, Modifier.weight(1f)) {
                    actions.navigate(Screen.Packages(id))
                }
            } else {
                if (model.firstRun) {
                    FolioShortcut(R.drawable.ic_environments,
                        if (model.supportsIntegrated) R.string.install_linux else R.string.wb_phone_fallback,
                        R.string.wb_type_hint, Modifier.weight(1f)) {
                        actions.navigate(if (model.supportsIntegrated) Screen.Environments else Screen.Unkernel)
                    }
                    IconButton({ actions.navigate(Screen.Device) }) {
                        Icon(painterResource(R.drawable.ic_phone_control), stringResource(R.string.device_tools_title))
                    }
                    IconButton(actions.dismissHint) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_linux_hint), Modifier.size(18.dp))
                    }
                } else {
                    FolioLabelButton(R.drawable.ic_environments, R.string.environments_label,
                        Modifier.weight(1.25f)) { actions.navigate(Screen.Environments) }
                    Box(Modifier.width(1.dp).height(22.dp).background(LocalContentColor.current.copy(alpha = .25f)))
                    FolioLabelButton(R.drawable.ic_phone_control, if (narrow) R.string.wb_phone_tools else R.string.device_tools_title,
                        Modifier.weight(1f)) { actions.navigate(Screen.Device) }
                }
            }
            if (id != null || operation != null) IconButton({ actions.navigate(Screen.Device) }) {
                Icon(painterResource(R.drawable.ic_phone_control), stringResource(R.string.device_tools_title), Modifier.size(21.dp))
            }
        }
        if (id != null && model.draftName != null) {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = actions.openFiles)
                .heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                Text(stringResource(R.string.folio_file_draft, "\u2066" + model.draftName + "\u2069"),
                    Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun FolioAuthority(tab: WorkspaceTab) {
    val authority = when (tab.entry.mode) {
        ExecutionMode.PRoot -> stringResource(R.string.studio_simulated)
        ExecutionMode.Shizuku -> tab.identity
        else -> tab.entry.mode.authority
    }
    Text(authority, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** An index-tab silhouette physically joins the selected session to the terminal below it. */
@Composable
private fun FolioSeam(
    model: StudioModel, actions: StudioActions, mode: StudioMode, flat: Boolean, short: Boolean, shortWide: Boolean, roomForName: Boolean,
    home: () -> Unit, index: () -> Unit, browse: () -> Unit,
    collapse: () -> Unit, restore: () -> Unit, pullDown: () -> Unit,
) {
    val focus = mode == StudioMode.Focus
    val homePage = mode == StudioMode.Default
    val tab = model.current
    val compactBar = flat || focus || !homePage
    val ink = if (compactBar) model.ink else MaterialTheme.colorScheme.onPrimaryContainer
    val threshold = with(LocalDensity.current) { 30.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    val gesture = rememberDraggableState { delta -> drag += delta }
    val switchLabel = stringResource(R.string.pick_switch_session)
    val title = tab?.entry?.title ?: stringResource(R.string.terminal_label)
    val sessionState = tab?.entry?.status?.let { statusLabel(it) }.orEmpty()
    val sessionLabel = tab?.let { stringResource(R.string.session_tab_a11y, title, it.environmentName) } ?: title
    val environment = tab?.environmentName
    val homeLabel = stringResource(R.string.folio_return_terminal)
    val focusLabel = stringResource(R.string.folio_collapse_header)
    val actionsLabel = stringResource(R.string.session_actions)
    val showAuthority = tab != null && (focus || !homePage || short || shortWide)
    // A direct peer jump leaves the keyboard alone. Never silently jump from an ordinary
    // terminal to a privileged provider or a different guest; those need the full index.
    // One service-generation-scoped ordering feeds both the full index and this shortcut.
    val peer = if (focus || homePage) model.previousPeer(model.recent) else null
    val chrome = remember { Animatable(1f) }
    LaunchedEffect(mode) {
        // Only the seam pigments fade. Layout settles on one frame; no IME or grid-size animation.
        chrome.snapTo(.86f)
        chrome.animateTo(1f, tween(155))
    }
    CompositionLocalProvider(LocalContentColor provides ink) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (compactBar) Modifier.background(model.canvas) else Modifier)
                .draggable(state = gesture, orientation = Orientation.Vertical, enabled = (!flat || focus) && !model.typing,
                    onDragStarted = { drag = 0f },
                    onDragStopped = { velocity ->
                        if (drag < -threshold || velocity < -900f) {
                            if (homePage) collapse() else if (!focus) home()
                        }
                        else if (drag > threshold || velocity > 900f) pullDown()
                    }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (focus) IconButton(restore) {
                Icon(painterResource(R.drawable.ic_workspace), stringResource(R.string.folio_restore_header))
            } else if (!homePage) IconButton(home) {
                Icon(painterResource(R.drawable.ic_terminal), homeLabel)
            }
            val shoulder = if (compactBar) Modifier else Modifier.folioShoulder(model.canvas)
            CompositionLocalProvider(LocalContentColor provides model.ink) {
                Row(Modifier.weight(1f).then(shoulder)
                    .combinedClickable(role = Role.Button, onClickLabel = switchLabel, onClick = index,
                        onLongClickLabel = actionsLabel, onLongClick = actions.more)
                    .semantics {
                        contentDescription = sessionLabel
                        stateDescription = sessionState
                    }
                    .heightIn(min = 48.dp)
                    .padding(start = if (compactBar && !homePage) 0.dp else 14.dp, end = if (compactBar) 2.dp else 20.dp)
                    .graphicsLayer { alpha = chrome.value },
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!showAuthority) {
                        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Column(Modifier.weight(1f, fill = false)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        if (showAuthority && tab != null) {
                            val authority = if (tab.entry.mode == ExecutionMode.Shizuku) tab.identity
                                else tab.entry.mode.authority
                            val detailColor = model.ink.copy(alpha = .84f)
                            val detailType = MaterialTheme.typography.labelSmall
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (!tab.entry.mode.needsProvider) {
                                    Text(tab.environmentName, Modifier.weight(1f, fill = false), style = detailType,
                                        maxLines = 1, color = detailColor, overflow = TextOverflow.Ellipsis)
                                    Text("·", Modifier.padding(horizontal = 3.dp), style = detailType, color = detailColor)
                                }
                                Text(authority, style = detailType, maxLines = 1,
                                    color = detailColor, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Spacer(Modifier.width(3.dp))
                    Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(16.dp))
                }
            }
            if (((focus && roomForName) || (short || shortWide) && homePage) && tab != null && tab.entry.environmentId != null) {
                IconButton(browse) {
                    Icon(painterResource(R.drawable.ic_files), stringResource(R.string.files_in, tab.environmentName))
                }
            }
            if (peer != null && environment != null) {
                val open = stringResource(R.string.folio_back_peer, peer.title, environment)
                Row(Modifier.testTag("session-" + peer.id)
                    .widthIn(min = 48.dp, max = if (roomForName) 112.dp else 48.dp)
                    .heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                    .clickable(role = Role.Button, onClickLabel = open) { actions.select(peer.id) }
                    .semantics { contentDescription = open }
                    .padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_peer_swap), null, Modifier.size(20.dp))
                    if (roomForName) Text(peer.title, Modifier.padding(start = 6.dp),
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (focus || short && homePage) FolioNewShell(model, actions)
            if (homePage && tab != null) {
                IconButton(collapse) { Icon(painterResource(R.drawable.ic_focus), focusLabel, Modifier.size(22.dp)) }
            }
            if (!focus || roomForName) IconButton(actions.more) {
                Icon(painterResource(R.drawable.ic_more), actionsLabel)
            }
        }
    }
}

@Composable
private fun FolioNewShell(model: StudioModel, actions: StudioActions, filled: Boolean = false, labeled: Boolean = false) {
    val newShell = stringResource(if (model.blockedShell) R.string.folio_choose_environment else R.string.folio_new_shell)
    val chooser = stringResource(R.string.folio_choose_environment)
    val primary = MaterialTheme.colorScheme.primary
    val ink = if (filled) MaterialTheme.colorScheme.onPrimary else LocalContentColor.current
    Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).testTag("new-session").clip(MaterialTheme.shapes.medium)
        .combinedClickable(enabled = model.canOpen, role = Role.Button,
            onClickLabel = newShell, onClick = { if (model.blockedShell) actions.chooseSession() else actions.newSession(model.current?.entry?.environmentId) },
            onLongClickLabel = chooser, onLongClick = actions.chooseSession)
        .semantics {
            contentDescription = newShell
            if (model.canOpen) customActions = listOf(CustomAccessibilityAction(chooser) { actions.chooseSession(); true })
        }, contentAlignment = Alignment.Center) {
        Row(Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
            .then(if (filled) Modifier.background(primary.copy(alpha = if (model.canOpen) 1f else .34f),
                MaterialTheme.shapes.medium) else Modifier).padding(horizontal = if (labeled) 10.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(if (labeled) 18.dp else 24.dp),
                tint = ink.copy(alpha = if (model.canOpen) 1f else .38f))
            if (labeled) Text(stringResource(R.string.directory_new), Modifier.padding(start = 4.dp),
                color = ink, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun FolioShortcut(icon: Int, title: Int, summary: Int, modifier: Modifier, open: () -> Unit) {
    Row(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = open)
        .heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (LocalDensity.current.fontScale < 1.25f) Icon(painterResource(icon), null, Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.labelLarge)
            Text(stringResource(summary), style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current.copy(alpha = .86f))
        }
    }
}

@Composable
private fun FolioLabelButton(
    icon: Int, text: Int, modifier: Modifier, enabled: Boolean = true, a11y: String? = null, onClick: () -> Unit,
) {
    Row(modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, role = Role.Button,
        onClickLabel = a11y, onClick = onClick).semantics { a11y?.let { contentDescription = it } }
        .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (LocalDensity.current.fontScale <= 1.25f) {
            Icon(painterResource(icon), null, Modifier.size(20.dp),
                tint = LocalContentColor.current.copy(alpha = if (enabled) 1f else .38f))
            Spacer(Modifier.width(7.dp))
        }
        Text(stringResource(text), style = MaterialTheme.typography.labelLarge,
            color = LocalContentColor.current.copy(alpha = if (enabled) 1f else .38f),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun FolioKeyboardShelf(actions: StudioActions, type: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow, contentColor = colors.onSurface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            FolioLabelButton(R.drawable.ic_commands, R.string.commands_title, Modifier.weight(1.35f), onClick = actions.commands)
            FolioLabelButton(R.drawable.ic_edit, R.string.folio_draft, Modifier.weight(1f), onClick = actions.draft)
            Spacer(Modifier.width(4.dp))
            Box(Modifier.weight(1f).background(colors.primary, RoundedCornerShape(24.dp))) {
                CompositionLocalProvider(LocalContentColor provides colors.onPrimary) {
                    FolioLabelButton(R.drawable.ic_keyboard, R.string.folio_type, Modifier.fillMaxWidth(),
                        a11y = stringResource(R.string.show_keyboard), onClick = type)
                }
            }
        }
    }
}

@Composable
private fun FolioPaneTitle(title: String, home: () -> Unit, context: String? = null, controls: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp)
        .semantics { paneTitle = title }, verticalAlignment = Alignment.CenterVertically) {
        IconButton(home) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.folio_return_terminal)) }
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (context != null) Text(context, style = MaterialTheme.typography.labelMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        controls()
    }
}
