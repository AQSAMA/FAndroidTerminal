// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalSession

@Composable
internal fun WorkspaceSidebar(
    screen: Screen, busy: Set<String>, sessions: List<TerminalSession>, environments: List<LinuxEnvironment>, selectedId: String?,
    navigate: (Screen) -> Unit, select: (TerminalSession) -> Unit, action: (TerminalSession, String) -> Unit, newSession: (String?) -> Unit,
    launchers: List<CliLauncher> = emptyList(), launchTool: (CliLauncher) -> Unit = {}, commands: () -> Unit,
    recent: List<String> = emptyList(), chooseEnvironment: (() -> Unit)? = null,
    compact: Boolean = false, canOpen: Boolean = true, close: (() -> Unit)? = null, toolsInitiallyOpen: Boolean = false,
    toolsScope: BookScope? = null,
) {
    val entries = sessions.map { session -> key(session.id) { session.listEntry() } }
    WorkspaceSidebarContent(
        screen, busy, entries, environments, selectedId, navigate,
        select = { id -> sessions.firstOrNull { it.id == id }?.let(select) },
        action = { id, command -> sessions.firstOrNull { it.id == id }?.let { action(it, command) } },
        newSession = newSession, launchers = launchers, launchTool = launchTool, commands = commands,
        recent = recent, chooseEnvironment = chooseEnvironment, compact = compact, canOpen = canOpen, close = close, toolsInitiallyOpen = toolsInitiallyOpen,
        toolsScope = toolsScope,
    )
}

/** Phone, drawer and two-pane layouts share one directory, one selection and the same row actions. */
@Composable
internal fun WorkspaceSidebarContent(
    screen: Screen, busy: Set<String>, sessions: List<SessionListEntry>, environments: List<LinuxEnvironment>,
    selectedId: String?, navigate: (Screen) -> Unit, select: (String) -> Unit, action: (String, String) -> Unit,
    newSession: (String?) -> Unit, launchers: List<CliLauncher> = emptyList(), launchTool: (CliLauncher) -> Unit = {},
    archivedInitiallyExpanded: Boolean = false, commands: () -> Unit = {}, toolsInitiallyOpen: Boolean = false,
    recent: List<String> = emptyList(), chooseEnvironment: (() -> Unit)? = null,
    compact: Boolean = false, canOpen: Boolean = true, close: (() -> Unit)? = null,
    toolsScope: BookScope? = null,
) {
    var tools by rememberSaveable(toolsInitiallyOpen) { mutableStateOf(toolsInitiallyOpen) }
    var query by rememberSaveable { mutableStateOf("") }
    val allArchived = sessions.isNotEmpty() && sessions.all { it.archived }
    var archived by rememberSaveable(allArchived) { mutableStateOf(archivedInitiallyExpanded || allArchived) }
    // A search also reveals archived matches, without changing the user's unfiltered disclosure.
    var archivedResults by rememberSaveable(query) { mutableStateOf(true) }
    val searching = query.isNotBlank()
    val scroll = rememberLazyListState()
    val focus = LocalFocusManager.current
    val title = stringResource(if (tools) R.string.tools_label else R.string.sessions_label)
    val side = if (compact) 8.dp else 12.dp
    val canCreate = canOpen && sessions.size < SESSION_LIMIT
    fun open(id: String) {
        focus.clearFocus()
        query = ""
        select(id)
    }
    fun route(target: Screen) {
        focus.clearFocus()
        navigate(target)
    }

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        DirectoryTabs(tools, sessions.size, close) { next ->
            if (tools != next) {
                focus.clearFocus()
                tools = next
            }
        }
        if (tools) {
            val target = if (toolsScope == null) sessions.firstOrNull { it.id == selectedId }?.environmentId else toolsScope.guest
            Column(Modifier.weight(1f).padding(horizontal = side, vertical = 5.dp)) {
                Switchboard(sessions, target, ::route, { focus.clearFocus(); commands() },
                    environments, toolsPage = screen, launchers = launchers,
                    launchTool = { focus.clearFocus(); launchTool(it) }, busy = busy, canOpen = canCreate)
            }
            return@Column
        }

        val android = stringResource(R.string.android_shell)
        val missing = stringResource(R.string.directory_unavailable)
        val index = remember(sessions, environments, selectedId, recent, android, missing, query) {
            sidebarIndex(sessions, environments, selectedId, recent, android, missing, query)
        }
        LaunchedEffect(query, selectedId) { scroll.scrollToItem(0) }
        Row(Modifier.fillMaxWidth().padding(horizontal = side, vertical = if (compact) 4.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DirectorySearch(query, { query = it.take(256) }, Modifier.weight(1f))
            DirectoryCreate(canCreate, chooseEnvironment, newSession, android,
                environments.filter { canStartRegular(it, sessions, busy) })
        }

        val expanded = if (searching) archivedResults else archived
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(start = side, end = side, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)) {
            if (!searching && sessions.size >= SESSION_LIMIT) item(key = "limit") {
                Text(stringResource(R.string.session_limit_hint, index.archived.size), Modifier.padding(8.dp),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (index.open.isEmpty() && index.archived.isEmpty()) item(key = "empty") {
                Text(stringResource(if (searching) R.string.directory_no_match else R.string.directory_empty),
                    Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Insert a single disclosure between the live and archived parts of the same list.
            fun sessionRows(entries: List<DirectoryEntry>) {
                items(entries, key = { "session:" + it.session.id }) { entry ->
                    val session = entry.session
                    val guest = entry.guest
                    val regular = session.environmentId == null || guest != null && canStartRegular(guest, sessions, busy)
                    SessionRow(
                        session, entry.name, selectedId == session.id, { open(session.id) },
                        accentColor = contextColor(entry.distribution), showEnvironmentTag = true,
                        distribution = entry.distribution,
                        newRegular = if (canCreate && regular) ({ focus.clearFocus(); newSession(session.environmentId) }) else null,
                        files = if (guest != null && guest.ready && guest.id !in busy) ({ route(Screen.Files(guest.id)) }) else null,
                        action = { command -> focus.clearFocus(); action(session.id, command) },
                    )
                }
            }
            sessionRows(index.open)
            if (index.archived.isNotEmpty()) {
                item(key = "archive") {
                    ArchiveDisclosure(index.archived.size,
                        index.archived.count { it.session.status == SessionStatus.Running }, expanded) {
                        if (searching) archivedResults = !expanded else archived = !expanded
                    }
                }
                if (expanded) sessionRows(index.archived)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DirectoryTabs(tools: Boolean, total: Int, close: (() -> Unit)?, choose: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (close != null) IconButton(onClick = close) {
            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.folio_return_terminal))
        }
        PrimaryTabRow(selectedTabIndex = if (tools) 1 else 0, modifier = Modifier.weight(1f),
            containerColor = Color.Transparent, contentColor = colors.primary) {
            Tab(selected = !tools, onClick = { choose(false) }, unselectedContentColor = colors.onSurfaceVariant) {
                Row(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sessions_label), style = MaterialTheme.typography.titleSmall)
                    if (LocalDensity.current.fontScale <= 1.2f) {
                        val capacity = stringResource(R.string.sidebar_session_capacity, total, SESSION_LIMIT)
                        Text(ltr("$total/$SESSION_LIMIT"), Modifier.clearAndSetSemantics { contentDescription = capacity },
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Tab(selected = tools, onClick = { choose(true) }, unselectedContentColor = colors.onSurfaceVariant) {
                Row(Modifier.heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_tools), null, Modifier.size(18.dp))
                    Text(stringResource(R.string.tools_label), style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

/** The whole field, not just its text baseline, accepts focus; opening the pane never requests it. */
@Composable
private fun DirectorySearch(query: String, update: (String) -> Unit, modifier: Modifier) {
    val label = stringResource(R.string.find_session)
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    Row(modifier.clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerHigh),
        verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = query, onValueChange = update, singleLine = true,
            modifier = Modifier.weight(1f).semantics { contentDescription = label },
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { input ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_search), null, Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(stringResource(R.string.directory_search),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        input()
                    }
                }
            },
        )
        if (query.isNotEmpty()) IconButton(onClick = { update("") }) {
            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search), Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DirectoryCreate(
    enabled: Boolean, choose: (() -> Unit)?, create: (String?) -> Unit, android: String, guests: List<LinuxEnvironment>,
) {
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val label = stringResource(R.string.directory_choose)
    Box {
        Button(onClick = {
            focus.clearFocus()
            if (choose != null) choose() else expanded = true
        }, enabled = enabled, shape = MaterialTheme.shapes.medium, contentPadding = PaddingValues(12.dp),
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) {
            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(20.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.directory_new))
        }
        // A standalone drawer need not own the full provider chooser. Never inherit root.
        if (choose == null) DropdownMenu(expanded && enabled, { expanded = false }) {
            ActionMenuItem(android, R.drawable.ic_android) { expanded = false; create(null) }
            guests.forEach { guest ->
                ActionMenuItem(guest.name, contextIcon(guest.distribution)) { expanded = false; create(guest.id) }
            }
        }
    }
}

@Composable
private fun ArchiveDisclosure(total: Int, running: Int, expanded: Boolean, toggle: () -> Unit) {
    val label = if (expanded) stringResource(R.string.sidebar_archived_collapse)
        else stringResource(R.string.sidebar_archived_expand, total)
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .clickable(role = Role.Button, onClickLabel = label, onClick = toggle)
        .semantics { contentDescription = label }
        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(R.drawable.ic_archive), null, Modifier.size(20.dp))
        Text(stringResource(R.string.folio_archived, total), Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall)
        if (running > 0) Text(stringResource(R.string.directory_running, running),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(painterResource(if (expanded) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down),
            null, Modifier.size(20.dp))
    }
}
