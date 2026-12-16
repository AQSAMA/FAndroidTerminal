// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

/** Immutable display state. In particular, a Shizuku session carries its actual provider UID. */
internal data class SessionListEntry(
    val id: String,
    val title: String,
    val environmentId: String?,
    val archived: Boolean,
    val status: SessionStatus,
    val mode: ExecutionMode = if (environmentId == null) ExecutionMode.Android else ExecutionMode.PRoot,
    val executionIdentity: String = mode.identity,
)

@Composable
internal fun TerminalSession.listEntry(): SessionListEntry {
    val state by status.collectAsStateWithLifecycle()
    return SessionListEntry(id, title, environmentId, archived, state, mode, executionIdentity)
}

/**
 * The open target never encloses a menu or stop button. A recovery sheet already names its
 * environment, so it uses the leading space for the title and a separate stop target.
 */
@Composable
internal fun SessionRow(
    session: SessionListEntry,
    environmentName: String,
    selected: Boolean,
    select: () -> Unit,
    directClose: (() -> Unit)? = null,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    showEnvironmentTag: Boolean = false,
    enableSwipe: Boolean = directClose == null,
    distribution: String? = if (session.environmentId == null) null else "",
    newRegular: (() -> Unit)? = null,
    files: (() -> Unit)? = null,
    action: (String) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var menu by remember(session.id, session.archived) { mutableStateOf(false) }
    val open = stringResource(if (session.archived) R.string.session_restore_a11y else R.string.session_open_a11y,
        session.title, environmentName)
    val options = stringResource(R.string.session_actions_a11y, session.title, environmentName)
    val rename = stringResource(R.string.rename_label)
    val archive = stringResource(if (session.archived) R.string.restore_session else R.string.archive_session)
    val close = stringResource(R.string.close_session)
    val toggle = if (session.archived) "Restore" else "Archive"
    val status = if (session.status is SessionStatus.Failed) stringResource(R.string.sidebar_failed_short)
        else statusLabel(session.status)
    val state = if (session.archived) stringResource(R.string.live_context_archive_status, status) else status
    val authority = when (session.mode) {
        ExecutionMode.Chroot -> stringResource(R.string.directory_chroot)
        ExecutionMode.Root -> stringResource(R.string.device_root)
        ExecutionMode.Shizuku -> ltr(session.executionIdentity.removePrefix("Android · "))
        else -> ltr(session.mode.authority)
    }
    val active = selected
    val shape = MaterialTheme.shapes.medium
    ArchiveGesture(enableSwipe, session.archived, { action(toggle) }) {
        Surface(shape = shape, color = if (active) scheme.secondaryContainer else scheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f)
                    .combinedClickable(
                        role = Role.Button, onClickLabel = open, onClick = select,
                        onLongClickLabel = options, onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            menu = true
                        },
                    )
                    .semantics {
                        contentDescription = open
                        this.selected = active
                        stateDescription = "$authority · $state"
                        customActions = listOf(
                            CustomAccessibilityAction(rename) { action("Rename"); true },
                            CustomAccessibilityAction(archive) { action(toggle); true },
                            CustomAccessibilityAction(close) { action("Close"); true },
                        )
                    }
                    .heightIn(min = 56.dp)
                    .padding(start = 4.dp, top = 7.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(3.dp).height(30.dp)
                        .background(if (active) scheme.primary else Color.Transparent, CircleShape))
                    if (showEnvironmentTag) {
                        Icon(painterResource(contextIcon(distribution)), null, Modifier.padding(start = 9.dp).size(21.dp),
                            tint = accentColor)
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SessionHeadline(session, active, if (directClose == null) status else null)
                        SessionDetails(session.mode, authority,
                            if (showEnvironmentTag) environmentName else null,
                            if (directClose != null) state else null)
                    }
                }
                if (directClose != null) {
                    val stop = stringResource(R.string.close_named_session, session.title, environmentName)
                    TextButton(onClick = directClose,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = stop },
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = scheme.error)) {
                        Text(stringResource(if (session.status is SessionStatus.Exited) R.string.close_label else R.string.tabs_end_session))
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more), options, Modifier.size(21.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (newRegular != null) {
                            ActionMenuItem(stringResource(R.string.folio_new_regular, environmentName), R.drawable.ic_add) {
                                menu = false
                                newRegular()
                            }
                        }
                        SessionMenuItems(session.archived, files?.let { openFiles -> { menu = false; openFiles() } }) {
                            menu = false
                            action(it)
                        }
                    }
                }
            }
        }
    }
}

/** Let either line wrap rather than letting a long label steal the space of an adjacent control. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionHeadline(session: SessionListEntry, active: Boolean, status: String?) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(session.title, Modifier.padding(end = 6.dp).align(Alignment.CenterVertically),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
        if (status != null) Row(Modifier.align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            SessionStatusMark(session.status, archived = session.archived, announce = false)
            Text(status, style = MaterialTheme.typography.labelMedium,
                color = if (session.status is SessionStatus.Failed) colors.error else colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionDetails(mode: ExecutionMode, authority: String, guest: String?, recoveryStatus: String?) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography.bodySmall
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (guest != null) Text(guest, style = type, color = colors.onSurfaceVariant)
        if (recoveryStatus != null) Text(recoveryStatus, style = type, color = colors.onSurfaceVariant)
        val tint = when (mode) {
            ExecutionMode.Root, ExecutionMode.Chroot -> colors.error
            ExecutionMode.Shizuku -> colors.tertiary
            else -> colors.onSurfaceVariant
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            if (mode.needsProvider) Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(14.dp), tint = tint)
            Text(authority, style = type, color = tint, fontWeight = FontWeight.Medium)
        }
    }
}

/** Only the reversible operation has a gesture. A swipe can never end a job. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArchiveGesture(enabled: Boolean, archived: Boolean, toggle: () -> Unit, row: @Composable () -> Unit) {
    if (!enabled) {
        row()
        return
    }
    // A partially dragged row must not replay a dismissal on rotation or after changing lists.
    val swipe = remember(archived) {
        SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, positionalThreshold = { width -> width * .58f })
    }
    LaunchedEffect(swipe.settledValue) {
        if (swipe.settledValue == SwipeToDismissBoxValue.StartToEnd) {
            swipe.snapTo(SwipeToDismissBoxValue.Settled)
            toggle()
        }
    }
    val shape = MaterialTheme.shapes.medium
    SwipeToDismissBox(state = swipe, modifier = Modifier.clip(shape), enableDismissFromEndToStart = false,
        backgroundContent = {
            if (swipe.dismissDirection == SwipeToDismissBoxValue.StartToEnd) {
                Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer)
                    .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(if (archived) R.drawable.ic_restore else R.drawable.ic_archive),
                        null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(stringResource(if (archived) R.string.restore_label else R.string.archive_label),
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }) { row() }
}

@Composable
internal fun SessionStatusMark(
    status: SessionStatus, modifier: Modifier = Modifier, archived: Boolean = false, announce: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    val tone = when (status) {
        SessionStatus.Running -> if (scheme.surface.luminance() < .5f) Color(0xFF5AD28A) else Color(0xFF167643)
        SessionStatus.Starting, SessionStatus.Closing -> scheme.tertiary
        is SessionStatus.Exited -> scheme.outline
        is SessionStatus.Failed -> scheme.error
    }.copy(alpha = if (archived) .7f else 1f)
    val label = if (announce) statusLabel(status) else null
    val base = modifier.size(8.dp).then(
        if (label == null) Modifier else Modifier.semantics { contentDescription = label },
    )
    Box(if (status is SessionStatus.Exited) base.border(1.5.dp, tone, CircleShape)
        else base.background(tone, CircleShape))
}

@Composable
internal fun ActionMenuItem(
    label: String, icon: Int, enabled: Boolean = true, destructive: Boolean = false, modifier: Modifier = Modifier, click: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) }, leadingIcon = { Icon(painterResource(icon), null) },
        enabled = enabled, onClick = click, modifier = modifier,
        colors = if (destructive) MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error,
            leadingIconColor = MaterialTheme.colorScheme.error) else MenuDefaults.itemColors(),
    )
}

@Composable
internal fun SessionActionMenu(
    expanded: Boolean, dismiss: () -> Unit, archived: Boolean, files: (() -> Unit)? = null, action: (String) -> Unit,
) {
    DropdownMenu(expanded, dismiss) { SessionMenuItems(archived, files, action) }
}

@Composable
internal fun ColumnScope.SessionMenuItems(archived: Boolean, files: (() -> Unit)? = null, action: (String) -> Unit) {
    ActionMenuItem(stringResource(R.string.rename_label), R.drawable.ic_edit) { action("Rename") }
    ActionMenuItem(stringResource(if (archived) R.string.restore_session else R.string.archive_session),
        if (archived) R.drawable.ic_restore else R.drawable.ic_archive) { action(if (archived) "Restore" else "Archive") }
    if (files != null) ActionMenuItem(stringResource(R.string.environment_files), R.drawable.ic_files, click = files)
    HorizontalDivider()
    ActionMenuItem(stringResource(R.string.close_session_menu), R.drawable.ic_delete, destructive = true) { action("Close") }
}

/** Scope remains the owning environment, including any archived sessions that still hold locks. */
@Composable
internal fun SessionRecoveryList(
    environmentName: String, sessions: List<SessionListEntry>, selectedId: String?, dismiss: () -> Unit,
    select: (String) -> Unit, action: (String, String) -> Unit, modifier: Modifier = Modifier,
    title: String? = null, blocker: String? = null, explanation: String? = null,
) {
    LazyColumn(modifier.padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SheetHeader(title ?: stringResource(R.string.owned_sessions_title, environmentName), dismiss)
                if (blocker != null) Text(blocker, style = MaterialTheme.typography.titleSmall)
                if (explanation != null) Text(explanation, style = MaterialTheme.typography.bodyMedium)
                if (sessions.isNotEmpty()) {
                    Text(stringResource(R.string.live_context_stop_warning), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (sessions.isEmpty()) item {
            Text(stringResource(R.string.no_owned_sessions))
            TextButton(onClick = dismiss) { Text(stringResource(R.string.continue_label)) }
        }
        items(sessions, key = { it.id }) { session ->
            SessionRow(session, environmentName, session.id == selectedId, { select(session.id) },
                directClose = { action(session.id, "Close") }) { action(session.id, it) }
        }
    }
}
