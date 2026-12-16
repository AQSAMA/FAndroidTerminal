// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A destination picker, not a shell. A query can only narrow the list, never execute input. */
internal fun matchesTool(query: String, label: String): Boolean =
    query.trim().split(' ').all { label.contains(it, ignoreCase = true) }

internal fun studioTools(environmentId: String?): List<Screen> = buildList {
    if (environmentId != null) add(Screen.Files(environmentId))
    add(Screen.Environments)
    add(Screen.Unkernel)
    add(Screen.Packages(environmentId))
    add(Screen.Device)
    add(Screen.Launchers)
    add(Screen.Backup)
    add(Screen.Settings)
    add(Screen.Appearance)
    add(Screen.Keyboard)
    add(Screen.TerminalBehavior)
    add(Screen.Access)
    add(Screen.GuestDefaults)
    add(Screen.About)
}

@Composable
internal fun SearchBox(label: String, query: String, update: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(query, update, singleLine = true, shape = MaterialTheme.shapes.medium,
        placeholder = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { update("") }) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
        } },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = label })
}

/** Default picker lists alternatives only: the current target already appears above search. */
internal fun orderedSessions(
    sessions: List<SessionListEntry>, selectedId: String?, recent: List<String>, quick: Boolean,
): List<SessionListEntry> {
    val live = sessions.filterNot { it.archived || quick && it.id == selectedId }
    if (!quick) return live
    val priority = recent.withIndex().associate { it.value to it.index }
    return live.asReversed().sortedBy { priority[it.id] ?: Int.MAX_VALUE }
}

@Composable
internal fun Switchboard(sessions: List<SessionListEntry>, selectedId: String?, environmentId: String?,
    select: (String) -> Unit, navigate: (Screen) -> Unit, commands: () -> Unit, environments: List<LinuxEnvironment>,
    toolsPage: Screen? = null, recent: List<String> = emptyList(), manageSessions: () -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    val scroll = rememberLazyListState()
    LaunchedEffect(query) { scroll.scrollToItem(0) }
    val quick = toolsPage == null && query.isBlank()
    val tools = if (quick) emptyList() else studioTools(environmentId).map { it to stringResource(it.titleRes) }
        .filter { (screen, label) -> matchesTool(query, label + " " + screen.encode().substringBefore('\u0000') + if (screen == Screen.Unkernel) " Alpine Linux VM" else "") }
    val guests = environments.associateBy { it.id }
    val currentName = guests[environmentId]?.name
    val occupied = environmentId != null && sessions.any { it.environmentId == environmentId }
    val ordered = if (toolsPage != null) emptyList() else orderedSessions(sessions, selectedId, recent, quick)
    val matches = if (quick) ordered else ordered.filter {
        matchesTool(query, it.title + " " + it.mode.identity + " " + guests[it.environmentId]?.name.orEmpty())
    }
    val commandLabel = stringResource(R.string.settings_saved_commands)
    val showCommands = matchesTool(query, commandLabel)
    SearchBox(stringResource(if (toolsPage == null) R.string.jump_hint else R.string.find_tools_only), query, { query = it.take(256) })
    // Do not push destinations off-screen by opening a software keyboard on first display.
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = 20.dp)) {
        if (matches.isNotEmpty()) {
            item { StudioHeading(stringResource(if (quick) R.string.pick_recent else R.string.pick_switch_session)) }
            items(matches, key = { "session:" + it.id }) { entry ->
                val guest = guests[entry.environmentId]
                val mode = entry.mode.identity.substringAfter(" · ")
                val name = guest?.name ?: stringResource(if (entry.environmentId == null) R.string.android_shell else R.string.linux_environments)
                val status = if (entry.status == SessionStatus.Running) "" else " · " + statusLabel(entry.status)
                StudioAction(contextIcon(guest?.distribution), entry.title, entry.id == selectedId, "$name · $mode$status", tint = contextColor(guest?.distribution)) { select(entry.id) }
            }
        }
        if (quick) item {
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            StudioAction(R.drawable.ic_list, stringResource(R.string.pick_manage_sessions),
                detail = stringResource(R.string.sidebar_session_capacity, sessions.size, SESSION_LIMIT),
                click = manageSessions)
        }
        val launchers = tools.firstOrNull { it.first == Screen.Launchers }
        if (!quick && (showCommands || launchers != null)) item { StudioHeading(stringResource(R.string.pick_execute)) }
        if (showCommands) item { StudioAction(R.drawable.ic_commands, commandLabel, detail = stringResource(R.string.studio_open_commands), click = commands) }
        if (launchers != null) item {
            StudioAction(Screen.Launchers.iconRes, launchers.second, detail = stringResource(R.string.studio_open_launchers)) {
                navigate(Screen.Launchers)
            }
        }
        val destinations = tools.filterNot { it.first == Screen.Launchers }
        if (destinations.isNotEmpty()) item { StudioHeading(stringResource(R.string.tools_label)) }
        items(destinations, key = { it.first.encode() }) { (screen, label) ->
            val scope = when (screen) {
                is Screen.Files -> if (occupied) stringResource(R.string.studio_restricted_files, currentName.orEmpty()) else currentName
                is Screen.Packages -> if (occupied) stringResource(R.string.studio_restricted_packages, currentName.orEmpty()) else currentName
                Screen.Unkernel -> stringResource(R.string.studio_vm_summary)
                Screen.Device -> stringResource(R.string.device_tools_summary)
                else -> null
            }
            StudioAction(screen.iconRes, label, active = screen == toolsPage, detail = scope) { navigate(screen) }
        }
        if (tools.isEmpty() && matches.isEmpty() && !showCommands) item {
            Text(stringResource(R.string.no_matching_actions), Modifier.padding(vertical = 16.dp))
        }
    }
}

@Composable
internal fun StudioHeading(title: String) {
    Text(title, Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun StudioAction(icon: Int, title: String, active: Boolean = false, detail: String? = null,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary, click: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, color = if (active) MaterialTheme.colorScheme.secondaryContainer
        else androidx.compose.ui.graphics.Color.Transparent) {
        Row(Modifier.fillMaxWidth().clickable(onClick = click).heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(21.dp), tint = tint)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(if (active) R.drawable.ic_check else R.drawable.ic_chevron), null,
                Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
