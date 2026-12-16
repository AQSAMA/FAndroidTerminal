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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
        val sideWidth = (maxWidth * .40f).coerceIn(292.dp, 392.dp)
        val narrow = (if (side) sideWidth else maxWidth) < 360.dp
        val seamWidth = if (side) maxWidth - sideWidth else maxWidth
        val panelHeight = (maxHeight * .61f).coerceAtMost((maxHeight - 116.dp).coerceAtLeast(0.dp))
        val colors = MaterialTheme.colorScheme
        val titleColor = if (mode == StudioMode.Default) colors.primaryContainer else colors.surface
        val titleInk = if (mode == StudioMode.Default) colors.onPrimaryContainer else colors.onSurface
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
                StudioMode.Sessions -> {
                    FolioPaneTitle(stringResource(R.string.folio_index), ::home) {
                        IconButton(actions.openSessions) {
                            Icon(painterResource(R.drawable.ic_list), stringResource(R.string.open_sidebar))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                        FolioLabelButton(R.drawable.ic_environments, R.string.folio_choose_environment, Modifier.weight(1.24f),
                            enabled = model.canOpen, onClick = actions.chooseSession)
                        FolioLabelButton(R.drawable.ic_add, R.string.folio_new_shell, Modifier.weight(1f),
                            enabled = model.canOpen) { home(); actions.newSession(guestId) }
                    }
                    HorizontalDivider()
                    FolioIndex(model, actions, ::home, ::browse)
                }
                StudioMode.Default -> {
                    if (!short) FolioMasthead(model, actions, narrow, ::index, ::browse)
                    if (side) Surface(Modifier.fillMaxSize()) { FolioIndex(model, actions, ::home, ::browse) }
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
                FolioSeam(model, actions, mode, side || short, short,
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
                    val browserOwnsInput = mode == StudioMode.Files && browserFocus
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
                if (!focus && (!pane || side) && !short && current?.entry?.status == SessionStatus.Running) {
                    FolioKeyboardShelf(actions)
                }
            }
        }
    }
}

@Composable
private fun FolioMasthead(model: StudioModel, actions: StudioActions, narrow: Boolean, index: () -> Unit, browse: () -> Unit) {
    val tab = model.current
    val id = tab?.entry?.environmentId
    val compact = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.folio_index), onClick = index)
                .heightIn(min = 58.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (tab != null && !compact) {
                    Icon(painterResource(contextIcon(tab.distribution)), null, Modifier.size(if (narrow) 24.dp else 32.dp))
                    Spacer(Modifier.width(if (narrow) 6.dp else 10.dp))
                }
                Column(Modifier.weight(1f, fill = false)) {
                    Text(tab?.environmentName ?: stringResource(R.string.folio_home),
                        style = MaterialTheme.typography.titleLarge, fontSize = if (narrow) 22.sp else 26.sp, fontWeight = FontWeight.Bold,
                        letterSpacing = (-.6).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (tab != null) FolioAuthority(tab)
                }
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.padding(start = 6.dp).size(16.dp))
            }
            IconButton(onClick = { actions.navigate(Screen.Settings) }) {
                Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings_label))
            }
            FolioNewShell(model, actions, filled = true)
        }
        val operation = model.progress
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (operation != null) {
                Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button,
                    onClickLabel = stringResource(R.string.view_operation)) { actions.navigate(Screen.Environments) },
                    verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                    Text(operation, Modifier.padding(horizontal = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge)
                }
            } else if (id != null) {
                Row(Modifier.weight(1f).clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = stringResource(
                        if (tab?.entry?.mode == ExecutionMode.PRoot) R.string.folio_split else R.string.environment_files
                    ), onClick = browse)
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_files), null, Modifier.size(21.dp))
                    Column(Modifier.weight(1f).padding(start = 8.dp)) {
                        Text(stringResource(R.string.files_label), style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        model.directory?.let {
                            Text(it, style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr),
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Box(Modifier.width(1.dp).height(22.dp).background(LocalContentColor.current.copy(alpha = .25f)))
                FolioLabelButton(R.drawable.ic_download, R.string.packages_title, Modifier.weight(1f)) {
                    actions.navigate(Screen.Packages(id))
                }
            } else {
                FolioLabelButton(R.drawable.ic_environments,
                    if (model.firstRun) R.string.folio_add_linux else R.string.folio_linux,
                    Modifier.weight(1f)) { actions.navigate(Screen.Environments) }
                Box(Modifier.width(1.dp).height(22.dp).background(LocalContentColor.current.copy(alpha = .25f)))
                FolioLabelButton(R.drawable.ic_tools, if (narrow) R.string.folio_device else R.string.device_tools_title,
                    Modifier.weight(1f)) {
                    actions.navigate(Screen.Device)
                }
                if (model.firstRun) IconButton(actions.dismissHint) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_linux_hint), Modifier.size(18.dp))
                }
            }
            if (id != null || operation != null) IconButton({ actions.navigate(Screen.Device) }) {
                Icon(painterResource(R.drawable.ic_tools), stringResource(R.string.device_tools_title), Modifier.size(21.dp))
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
    model: StudioModel, actions: StudioActions, mode: StudioMode, flat: Boolean, short: Boolean, roomForName: Boolean,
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
    val showAuthority = tab != null && compactBar
    // A direct peer jump leaves the keyboard alone. Never silently jump from an ordinary
    // terminal to a privileged provider or a different guest; those need the full index.
    // Saved ranking has IDs only and matches the authoritative visible roster below.
    var recents by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val liveIds = model.tabs.map { it.entry.id }
    LaunchedEffect(tab?.entry?.id) {
        val active = tab?.entry?.id ?: return@LaunchedEffect
        recents = ArrayList((listOf(active) + recents.filter { it != active && it in liveIds }).take(SESSION_LIMIT))
    }
    val peer = if (focus || homePage) model.previousPeer(recents) else null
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
            if ((focus || short && homePage) && tab != null && tab.entry.environmentId != null) {
                IconButton(browse) {
                    Icon(painterResource(R.drawable.ic_files), stringResource(R.string.files_in, tab.environmentName))
                }
            }
            if (peer != null && environment != null) {
                val open = stringResource(R.string.session_open_a11y, peer.title, environment)
                Row(Modifier.testTag("session-" + peer.id)
                    .widthIn(min = 48.dp, max = if (roomForName) 112.dp else 48.dp)
                    .heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                    .clickable(role = Role.Button, onClickLabel = open) { actions.select(peer.id) }
                    .semantics { contentDescription = open }
                    .padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_restore), null, Modifier.size(20.dp))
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
private fun FolioNewShell(model: StudioModel, actions: StudioActions, filled: Boolean = false) {
    val newShell = stringResource(R.string.folio_new_shell)
    val chooser = stringResource(R.string.folio_choose_environment)
    val primary = MaterialTheme.colorScheme.primary
    val ink = if (filled) MaterialTheme.colorScheme.onPrimary else LocalContentColor.current
    Box(Modifier.size(48.dp).testTag("new-session").clip(MaterialTheme.shapes.medium)
        .combinedClickable(enabled = model.canOpen, role = Role.Button,
            onClickLabel = newShell, onClick = { actions.newSession(model.current?.entry?.environmentId) },
            onLongClickLabel = chooser, onLongClick = actions.chooseSession)
        .semantics {
            contentDescription = newShell
            if (model.canOpen) customActions = listOf(CustomAccessibilityAction(chooser) { actions.chooseSession(); true })
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp)
            .then(if (filled) Modifier.background(primary.copy(alpha = if (model.canOpen) 1f else .34f),
                MaterialTheme.shapes.medium) else Modifier),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_add), null, tint = ink.copy(alpha = if (model.canOpen) 1f else .38f))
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
private fun FolioKeyboardShelf(actions: StudioActions) {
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
                        a11y = stringResource(R.string.show_keyboard), onClick = actions.keyboard)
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

/** One row per actual session; installed guests not currently open have an explicit launch action. */
@Composable
private fun FolioIndex(model: StudioModel, actions: StudioActions, home: () -> Unit, browse: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val current = model.current
    val grouped = model.tabs.groupBy { it.entry.environmentId }
    val available = model.ready.filterNot { grouped.containsKey(it.id) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        if (model.tabs.size + model.archived >= SESSION_LIMIT) item {
            Text(stringResource(R.string.session_limit_hint, model.archived), Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = actions.openSessions).padding(16.dp),
                style = MaterialTheme.typography.bodyMedium, color = colors.error)
        }
        for ((id, tabs) in grouped.entries.sortedByDescending { it.key == current?.entry?.environmentId }) {
            val environment = tabs.first().environmentName
            item {
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(contextIcon(tabs.first().distribution)), null,
                        Modifier.size(20.dp), tint = contextColor(tabs.first().distribution))
                    Text(environment, Modifier.weight(1f).padding(start = 10.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (id != null) {
                        IconButton({ if (id == current?.entry?.environmentId) browse() else actions.navigate(Screen.Files(id)) }) {
                            Icon(painterResource(R.drawable.ic_files), stringResource(R.string.files_in, environment), Modifier.size(20.dp))
                        }
                    }
                    IconButton({ home(); actions.newSession(id) }, enabled = model.canOpen) {
                        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.folio_new_regular, environment))
                    }
                }
            }
            items(tabs, key = { it.entry.id }) { tab ->
                val active = current?.entry?.id == tab.entry.id
                val title = tab.entry.title
                val open = stringResource(R.string.session_open_a11y, title, environment)
                Row(Modifier.fillMaxWidth()
                    .background(if (active) colors.secondaryContainer else colors.surface)
                    .clickable(role = Role.Button, onClickLabel = open) { home(); actions.select(tab.entry.id) }
                    .semantics { selected = active }
                    .heightIn(min = 52.dp).padding(start = 20.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(3.dp).height(26.dp)
                        .background(if (active) colors.primary else colors.outlineVariant, CircleShape))
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        FolioAuthority(tab)
                    }
                    Text(statusLabel(tab.entry.status), Modifier.weight(.68f, fill = false),
                        style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (tab.entry.status is SessionStatus.Failed) colors.error else colors.onSurfaceVariant)
                    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.padding(start = 6.dp).size(16.dp))
                }
            }
            item { HorizontalDivider() }
        }
        if (model.archived > 0) item {
            FolioIndexAction(R.drawable.ic_archive, stringResource(R.string.folio_archived, model.archived),
                onClick = actions.openSessions)
        }
        if (model.canOpen) {
            if (null !in grouped) item {
                FolioIndexAction(R.drawable.ic_android, stringResource(R.string.new_android_shell)) {
                    home(); actions.newSession(null)
                }
            }
            items(available, key = { "ready:" + it.id }) { guest ->
                FolioIndexAction(contextIcon(guest.distribution), stringResource(R.string.new_session_in, guest.name)) {
                    home(); actions.newSession(guest.id)
                }
            }
        }
        item {
            FolioIndexAction(R.drawable.ic_environments, stringResource(R.string.environments_label)) {
                actions.navigate(Screen.Environments)
            }
            FolioIndexAction(R.drawable.ic_guest_vm, stringResource(R.string.unkernel_title)) {
                actions.navigate(Screen.Unkernel)
            }
            FolioIndexAction(R.drawable.ic_list, stringResource(R.string.pick_manage_sessions),
                a11y = stringResource(R.string.open_sidebar), onClick = actions.openSessions)
        }
    }
}

@Composable
private fun FolioIndexAction(icon: Int, title: String, a11y: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
        .semantics { a11y?.let { contentDescription = it } }
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, Modifier.weight(1f).padding(horizontal = 12.dp),
            style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
    }
}
