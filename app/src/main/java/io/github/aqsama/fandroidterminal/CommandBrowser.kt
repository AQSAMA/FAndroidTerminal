// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** The shared command window keeps its target visible above the IME, even when height is scarce. */
@Composable
internal fun CommandSurface(title: String, identity: String, dismiss: () -> Unit, authority: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CommandSurfaceBody(title, identity, dismiss, authority, content)
    }
}

@Composable
internal fun CommandSurfaceBody(title: String, identity: String, dismiss: () -> Unit, authority: String? = null, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 320.dp
        Surface(Modifier.widthIn(max = 640.dp).fillMaxSize().semantics { paneTitle = title },
            color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 64.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (!compact) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        if (authority != null) CommandAuthority(authority)
                        Text(identity, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = dismiss) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.dismiss_command_surface))
                    }
                }
                content()
            }
        }
    }
}

/** Separate from the truncatable, user-editable title. Never trust a display name to convey permission. */
@Composable
internal fun CommandAuthority(authority: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.tertiary)
        Text(ltr(authority), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.tertiary)
    }
}

/** Reject hidden terminal controls and bidi overrides rather than silently executing a modified copy. */
internal fun savedCommandError(text: String): Int? = when {
    text.length > 16_384 -> R.string.boundary_command_length
    text.any { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' } ->
        R.string.boundary_command_invalid
    else -> null
}

/** Selection edits a private copy, never the session draft. [run] opens the session-bound confirmation. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommandBrowser(
    identity: String, commands: List<String>, enabled: Boolean, dismiss: () -> Unit,
    write: () -> Unit, manage: () -> Unit, run: (String) -> Unit, launchers: (() -> Unit)? = null, authority: String? = null,
) {
    // Command text stays out of saved-instance-state bundles. Never retarget a picked command.
    var draft by remember(identity, commands) { mutableStateOf<String?>(null) }
    var query by remember(identity) { mutableStateOf("") }
    val scroll = rememberLazyListState()
    val results = remember(query, commands) {
        commands.filter { it.isNotBlank() && it.contains(query.trim(), ignoreCase = true) }
    }
    fun back() { if (draft == null) dismiss() else draft = null }

    CommandSurface(stringResource(R.string.commands_title), identity, ::back, authority) {
        val current = draft
        if (current != null) {
            val error = savedCommandError(current)
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(current, { draft = it }, label = { Text(stringResource(R.string.command_label)) },
                    isError = error != null, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                if (error != null) CommandNotice(stringResource(error), error = true)
                if (!enabled) CommandNotice(stringResource(R.string.snippets_running_required), error = true)
                Text(stringResource(R.string.boundary_command_copy), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = enabled && current.isNotBlank() && error == null,
                        onClick = {
                            if (enabled && draft == current && current.isNotBlank() && savedCommandError(current) == null) run(current)
                        }) { Text(stringResource(R.string.review_and_send)) }
                    TextButton(onClick = { draft = null }) { Text(stringResource(R.string.cancel_label)) }
                }
            }
        } else {
            SearchBox(stringResource(R.string.find_saved_command), query, { query = it.take(512) })

            LaunchedEffect(query) { scroll.scrollToItem(0) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    if (launchers != null && query.isBlank()) {
                        StudioAction(R.drawable.ic_prompt, stringResource(R.string.launchers_title),
                            detail = stringResource(R.string.studio_open_launchers), click = launchers)
                    }
                    StudioHeading(stringResource(R.string.studio_open_commands))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = write, enabled = enabled) {
                            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.write_command))
                        }
                        TextButton(onClick = manage) { Text(stringResource(R.string.manage_saved_commands)) }
                    }
                    if (!enabled) CommandNotice(stringResource(R.string.snippets_running_required), error = true)
                    else if (results.isNotEmpty()) Text(stringResource(R.string.boundary_command_review),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (results.isEmpty()) item {
                    CommandNotice(stringResource(if (commands.isEmpty()) R.string.saved_commands_empty else R.string.no_matching_actions))
                }
                itemsIndexed(results) { _, command ->
                    val action = stringResource(R.string.boundary_command_edit)
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .clickable(enabled = enabled, onClickLabel = action, role = Role.Button) { draft = command }
                            .padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(painterResource(R.drawable.ic_shell), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(command, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace,
                                    textDirection = TextDirection.Ltr))
                            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandNotice(text: String, error: Boolean = false) {
    Text(text, Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}
