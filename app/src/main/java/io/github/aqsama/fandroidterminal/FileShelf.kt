// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Only navigation is shared. Each browser supplies its own menu and admission checks. */
@Composable
internal fun FileLocationBar(
    path: String,
    navigate: (String) -> Unit,
    refresh: () -> Unit,
    refreshEnabled: Boolean,
    navigationEnabled: Boolean = true,
    showPath: (() -> Unit)? = null,
    options: @Composable () -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = navigationEnabled && path != "/", onClick = { navigate(guestParent(path)) }) {
                Icon(painterResource(R.drawable.ic_chevron_up), stringResource(R.string.file_parent_folder))
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                val scroll = rememberScrollState()
                LaunchedEffect(path, scroll.maxValue) {
                    if (scroll.maxValue != Int.MAX_VALUE) scroll.scrollTo(scroll.maxValue)
                }
                Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
                    // Keep literal separators and ".." intact. Only the guest can resolve links.
                    val stops = remember(path) { path.indices.filter { path[it] == '/' && it > 0 } + path.length }
                    if (path != "/") FileCrumb("/", navigationEnabled) { navigate("/") }
                    stops.forEachIndexed { index, stop ->
                        if (index != 0) SettingsHint("/")
                        val start = if (index == 0) 1 else stops[index - 1] + 1
                        val label = if (path == "/") "/" else path.substring(start, stop)
                        if (stop == path.length) FileCrumb(label, navigationEnabled, current = true, click = showPath)
                        else if (label.isNotEmpty()) FileCrumb(label, navigationEnabled) { navigate(path.take(stop)) }
                    }
                }
            }
            IconButton(onClick = refresh, enabled = refreshEnabled) {
                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh_label))
            }
            options()
        }
    }
}

@Composable
private fun FileCrumb(label: String, enabled: Boolean, current: Boolean = false, click: (() -> Unit)?) {
    val target = if (click != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = click)
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp) else Modifier
    Box(target.padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, fontFamily = FontFamily.Monospace, maxLines = 1,
            fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
            color = when {
                current -> MaterialTheme.colorScheme.onSurface
                enabled -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FileActionStrip(
    searchOpen: Boolean,
    query: String,
    update: (String) -> Unit,
    toggleSearch: (() -> Unit)?,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    var focusSearch by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            leading()
            trailing()
        }
        if (toggleSearch != null) IconButton(onClick = {
            focusSearch = !searchOpen
            toggleSearch()
        }) {
            Icon(painterResource(if (searchOpen) R.drawable.ic_close else R.drawable.ic_search),
                stringResource(if (searchOpen) R.string.clear_search else R.string.search_files))
        }
    }
    if (toggleSearch != null && (searchOpen || query.isNotEmpty())) {
        val focus = remember { FocusRequester() }
        FileSearch(query, update, Modifier.focusRequester(focus))
        // A returning lazy item must not steal focus from the terminal.
        LaunchedEffect(focusSearch) {
            if (focusSearch) {
                focusSearch = false
                focus.requestFocus()
            }
        }
    }
}

@Composable
internal fun FileShellButton(enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled, contentPadding = PaddingValues(horizontal = 6.dp)) {
        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.file_terminal_short))
    }
}

@Composable
private fun FileSearch(query: String, update: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(query, update, modifier.fillMaxWidth(),
        singleLine = true, shape = MaterialTheme.shapes.large,
        label = { Text(stringResource(R.string.search_files), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { update("") }) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_search))
            }
        }))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FileSummary(count: Int, path: String, openProject: ((String) -> Unit)?) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically) {
        Text(pluralStringResource(R.plurals.file_shelf_count, count, count), Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (openProject != null) FilledTonalButton(onClick = { openProject(path) },
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(painterResource(R.drawable.ic_files), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.draft_project_folder))
        }
    }
}

@Composable
internal fun FileShelfRow(
    name: String,
    directory: Boolean,
    details: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().heightIn(min = 58.dp).padding(start = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(painterResource(if (directory) R.drawable.ic_files else R.drawable.ic_file), null, Modifier.size(22.dp),
            tint = if (directory) colors.primary else colors.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            SettingsHint(details)
        }
        trailing()
    }
    HorizontalDivider(color = colors.outlineVariant)
}
