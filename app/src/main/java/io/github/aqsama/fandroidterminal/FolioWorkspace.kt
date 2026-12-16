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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    directory: @Composable (tools: Boolean, close: (() -> Unit)?) -> Unit,
    files: @Composable (close: () -> Unit) -> Unit,
    terminal: @Composable (showKeys: Boolean, browserOwnsInput: Boolean) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(if (initial == StudioMode.Focus) StudioMode.Default else initial) }
    var tools by rememberSaveable { mutableStateOf(false) }
    var directoryRequest by rememberSaveable { mutableIntStateOf(0) }
    var expandedPane by rememberSaveable { mutableStateOf(false) }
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
        if (browserFocus) focusManager.clearFocus(force = true)
        if (page != target) expandedPane = false
        page = target
    }
    fun home() = show(StudioMode.Default)
    fun openDirectory(openTools: Boolean) {
        // A hardware or menu request for Sessions must work even if the user
        // manually switched the already visible directory to its Tools tab.
        if (mode == StudioMode.Sessions) directoryRequest++
        tools = openTools
        show(StudioMode.Sessions)
    }
    fun index() = if (mode == StudioMode.Sessions) home() else openDirectory(false)
    LaunchedEffect(model.showDirectory) {
        if (model.showDirectory) { openDirectory(false); actions.directoryShown() }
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
        val sideWidth = (maxWidth * .40f).coerceIn(292.dp, 392.dp)
        val seamWidth = if (side) maxWidth - sideWidth else maxWidth
        val editing = browserFocus && WindowInsets.isImeVisible
        val panelHeight = folioPaneHeight(maxHeight, LocalDensity.current.fontScale,
            visibleSessions = if (mode == StudioMode.Sessions && !tools) model.tabs.size else null,
            hasArchive = model.sessionCount > model.tabs.size, expanded = expandedPane, editing = editing)
        val colors = MaterialTheme.colorScheme
        val titleColor = if (mode == StudioMode.Default) colors.primaryContainer else colors.surface
        val titleInk = if (mode == StudioMode.Default) colors.onPrimaryContainer else colors.onSurface
        val sessionsPane: @Composable ((() -> Unit)?) -> Unit = { close ->
            Surface(Modifier.fillMaxSize(), color = colors.surface) {
                Box(Modifier.fillMaxSize().onFocusChanged { browserFocus = it.hasFocus }.focusGroup()) {
                    key(directoryRequest) { directory(mode == StudioMode.Sessions && tools, close) }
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
                    if (!short && !shortWide) {
                        FolioMasthead(model, actions, side, ::browse, openTools = { openDirectory(true) })
                    }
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
                FolioSeam(model, actions, mode, side, short, shortWide, seamWidth,
                    ::home, ::index, ::browse,
                    resize = if (pane && !side && !editing) ({ expandedPane = !expandedPane }) else null,
                    expanded = expandedPane,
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

/**
 * A short directory should yield its spare space to the shell. The session list
 * scrolls if titles wrap or the archive opens. Neither scrolling nor filtering it
 * resizes the PTY. The user can give either list extra space in one settled step.
 */
internal fun folioPaneHeight(
    height: Dp, fontScale: Float, visibleSessions: Int?, hasArchive: Boolean,
    expanded: Boolean, editing: Boolean,
): Dp {
    if (editing) return (height - 56.dp).coerceAtLeast(0.dp)
    val balanced = height * .56f
    // Also give short (e.g. split-screen) windows a real step, not a no-op.
    if (expanded) return (height - 160.dp).coerceIn(height * .68f, height * .78f)
    if (visibleSessions == null) return balanced
    val rows = (58.dp * visibleSessions) + (if (hasArchive) 48.dp else 0.dp)
    return (116.dp + rows * fontScale.coerceAtLeast(1f)).coerceIn(minOf(208.dp, balanced), balanced)
}

@Composable
private fun FolioMasthead(
    model: StudioModel, actions: StudioActions, side: Boolean, browse: () -> Unit, openTools: () -> Unit,
) {
    val tab = model.current
    val id = tab?.entry?.environmentId
    val firstShell = model.firstRun && tab?.entry?.mode == ExecutionMode.Android
    val operation = model.progress
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val compact = maxWidth < 386.dp * scale
        val labelNew = maxWidth >= 460.dp * scale
        Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                when {
                    operation != null -> {
                        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button,
                            onClickLabel = stringResource(R.string.view_operation)) { actions.navigate(Screen.Environments) }
                            .padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                            Text(operation, Modifier.padding(horizontal = 10.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    id != null -> {
                        // Root-chroot owners do not lend the confined live reader a PRoot lease.
                        val canDraft = tab.entry.mode == ExecutionMode.PRoot
                        FolioShortcut(R.drawable.ic_files, R.string.files_label,
                            if (canDraft) R.string.folio_private_edit else R.string.folio_review,
                            Modifier.weight(1f), showIcon = !compact, open = browse)
                        FolioDivider()
                        FolioShortcut(R.drawable.ic_download, R.string.packages_title,
                            R.string.folio_browse_busy, Modifier.weight(1.2f), showIcon = !compact) {
                            actions.navigate(Screen.Packages(id))
                        }
                    }
                    firstShell -> {
                        Row(Modifier.weight(1f).padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (scale <= 1.25f) Icon(painterResource(R.drawable.ic_android), null, Modifier.size(26.dp))
                            Column {
                                Text(stringResource(R.string.android_shell), style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.folio_phone_hint), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    else -> {
                        FolioLabelButton(R.drawable.ic_environments, R.string.environments_label,
                            Modifier.weight(1f)) { actions.navigate(Screen.Environments) }
                        IconButton({ actions.navigate(Screen.Settings) }) {
                            Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings_label))
                        }
                    }
                }
                // Large screens already have the same Tools tab and New control in the directory.
                if (!side) {
                    Row(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button, onClick = openTools).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (!compact) Icon(painterResource(R.drawable.ic_tools), null, Modifier.size(19.dp))
                        Text(stringResource(R.string.tools_label), style = MaterialTheme.typography.labelLarge)
                    }
                    FolioNewShell(model, actions, filled = true, labeled = labelNew)
                }
            }
            if (firstShell && operation == null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (model.supportsIntegrated) {
                        FolioShortcut(R.drawable.ic_environments, R.string.install_linux, R.string.folio_recommended,
                            Modifier.weight(1f), showIcon = !compact) { actions.navigate(Screen.Environments) }
                        FolioDivider()
                    }
                    FolioShortcut(R.drawable.ic_guest_vm, R.string.folio_offline_vm, R.string.folio_vm_optional,
                        Modifier.weight(1.08f), showIcon = !compact || !model.supportsIntegrated) {
                        actions.navigate(Screen.Unkernel)
                    }
                    IconButton(actions.dismissHint) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_linux_hint), Modifier.size(18.dp))
                    }
                }
            }
            if (id != null && model.draftName != null) {
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = actions.openFiles)
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                    Text(stringResource(R.string.folio_file_draft, ltr(model.draftName)),
                        Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun FolioDivider() {
    Box(Modifier.width(1.dp).height(26.dp).background(LocalContentColor.current.copy(alpha = .25f)))
}

@Composable
private fun folioAuthority(tab: WorkspaceTab): String = when (tab.entry.mode) {
    ExecutionMode.Root -> stringResource(R.string.device_root)
    ExecutionMode.Chroot -> stringResource(R.string.directory_chroot)
    ExecutionMode.Shizuku -> ltr(tab.identity.removePrefix("Android · "))
    else -> ltr(tab.entry.mode.authority)
}

/** An index-tab silhouette physically joins the selected session to the terminal below it. */
@Composable
private fun FolioSeam(
    model: StudioModel, actions: StudioActions, mode: StudioMode, side: Boolean, short: Boolean, shortWide: Boolean, width: Dp,
    home: () -> Unit, index: () -> Unit, browse: () -> Unit, resize: (() -> Unit)?, expanded: Boolean,
    collapse: () -> Unit, restore: () -> Unit, pullDown: () -> Unit,
) {
    val focus = mode == StudioMode.Focus
    val homePage = mode == StudioMode.Default
    val tab = model.current
    val flat = side || short
    val compactBar = flat || !homePage
    val roomForName = width >= (if (focus) 504.dp else 448.dp)
    val ink = if (compactBar) model.ink else MaterialTheme.colorScheme.onPrimaryContainer
    val threshold = with(LocalDensity.current) { 30.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    val gesture = rememberDraggableState { delta -> drag += delta }
    val switchLabel = stringResource(R.string.pick_switch_session)
    val title = tab?.entry?.title ?: stringResource(R.string.terminal_label)
    val status = tab?.entry?.status?.let {
        if (it is SessionStatus.Failed) stringResource(R.string.sidebar_failed_short) else statusLabel(it)
    }.orEmpty()
    val sessionLabel = tab?.let { stringResource(R.string.session_tab_a11y, title, it.environmentName) } ?: title
    val environment = tab?.environmentName
    val authority = tab?.let { folioAuthority(it) }.orEmpty()
    val countLabel = stringResource(R.string.folio_session_count, model.sessionCount)
    val homeLabel = stringResource(R.string.folio_return_terminal)
    val focusLabel = stringResource(R.string.folio_collapse_header)
    val actionsLabel = stringResource(R.string.session_actions)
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
                            when {
                                homePage -> collapse()
                                expanded && resize != null -> resize()
                                !focus -> home()
                            }
                        } else if (drag > threshold || velocity > 900f) {
                            if (resize != null && !expanded) resize() else pullDown()
                        }
                    }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (focus) IconButton(restore) {
                Icon(painterResource(R.drawable.ic_workspace), stringResource(R.string.folio_restore_header))
            } else if (!homePage && resize == null) IconButton(home) {
                Icon(painterResource(R.drawable.ic_terminal), homeLabel)
            }
            val shoulder = if (compactBar) Modifier else Modifier.folioShoulder(model.canvas)
            CompositionLocalProvider(LocalContentColor provides model.ink) {
                Box(Modifier.weight(1f).then(shoulder)
                    .combinedClickable(role = Role.Button,
                        onClickLabel = if (mode == StudioMode.Sessions) homeLabel else switchLabel,
                        onClick = index, onLongClickLabel = actionsLabel, onLongClick = actions.more)
                    .semantics {
                        contentDescription = sessionLabel
                        stateDescription = if (compactBar) "$authority · $status" else "$authority · $status · $countLabel"
                    }
                    .heightIn(min = 48.dp)
                    .padding(start = if (focus || !homePage && resize == null) 0.dp else 12.dp,
                        end = if (compactBar) 2.dp else 34.dp, top = 5.dp, bottom = 5.dp)
                    .graphicsLayer { alpha = chrome.value },
                    contentAlignment = Alignment.CenterStart) {
                    if (tab == null) Text(title, style = MaterialTheme.typography.titleSmall)
                    else if (compactBar) FolioCompactTab(tab, status, authority)
                    else FolioSessionTab(tab, status, authority, countLabel, model.firstRun && model.progress == null)
                }
            }
            if (resize != null) {
                val label = stringResource(if (expanded) R.string.folio_more_terminal else R.string.folio_more_browser)
                IconButton(resize, modifier = Modifier.testTag("resize-pane")) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (!expanded) Box(Modifier.width(22.dp).height(2.dp).background(model.ink))
                        Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down), label)
                        if (expanded) Box(Modifier.width(22.dp).height(2.dp).background(model.ink))
                    }
                }
            }
            if (((focus && roomForName) || (short && width >= 400.dp || shortWide) && homePage) &&
                tab != null && tab.entry.environmentId != null) {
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
private fun FolioCompactTab(tab: WorkspaceTab, status: String, authority: String) {
    val detail = MaterialTheme.typography.labelMedium
    val ink = LocalContentColor.current.copy(alpha = .88f)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f, fill = false)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tab.entry.title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FolioStatus(tab, status)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tab.environmentName, Modifier.weight(1f, fill = false), style = detail,
                    maxLines = 1, color = ink, overflow = TextOverflow.Ellipsis)
                Text("·", Modifier.padding(horizontal = 4.dp), style = detail, color = ink)
                Text(authority, style = detail, color = ink)
            }
        }
        Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp))
    }
}

@Composable
private fun FolioStatus(tab: WorkspaceTab, status: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        SessionStatusMark(tab.entry.status, announce = false)
        Text(status, style = MaterialTheme.typography.labelMedium)
    }
}

/** A renamed shell cannot replace (or hide) the execution context. The whole
 * shoulder, including the visible session count, is one switcher target. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolioSessionTab(
    tab: WorkspaceTab, status: String, authority: String, countLabel: String, firstRun: Boolean,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val stacked = maxWidth < 181.dp * scale || tab.entry.mode.needsProvider
        val showGuest = !firstRun || tab.entry.mode != ExecutionMode.Android
        val showIcon = maxWidth >= 213.dp * scale && showGuest
        val nameWidth = (maxWidth - if (showIcon) 26.dp else 0.dp) * .52f
        val detail = MaterialTheme.typography.labelMedium
        Column {
            if (stacked && showGuest) Text(tab.environmentName, style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (showIcon) Icon(painterResource(contextIcon(tab.distribution)), null, Modifier.size(19.dp))
                if (!stacked && showGuest) {
                    Text(tab.environmentName, Modifier.widthIn(max = nameWidth),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("·", style = MaterialTheme.typography.titleSmall)
                }
                Text(tab.entry.title, Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (stacked && !tab.entry.mode.needsProvider) Text(authority, style = detail)
            }
            if (tab.entry.mode.needsProvider) Text(authority, style = detail, fontWeight = FontWeight.SemiBold)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.align(Alignment.CenterVertically), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (!stacked) Text(authority, style = detail)
                    FolioStatus(tab, status)
                }
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    Text(countLabel, style = detail, fontWeight = FontWeight.Bold)
                    Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(16.dp))
                }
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
private fun FolioShortcut(
    icon: Int, title: Int, summary: Int, modifier: Modifier, showIcon: Boolean, open: () -> Unit,
) {
    Column(modifier.clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = open)
        .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showIcon) Icon(painterResource(icon), null, Modifier.size(18.dp))
            Text(stringResource(title), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
        Text(stringResource(summary), style = MaterialTheme.typography.bodySmall,
            color = LocalContentColor.current.copy(alpha = .88f))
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
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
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
