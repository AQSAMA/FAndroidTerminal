// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/** All command editors share one IME-aware window. Its target stays outside the scrollable page. */
@Composable
internal fun CommandSurface(
    title: String, identity: String, dismiss: () -> Unit, authority: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        CommandSurfaceBody(title, identity, dismiss, authority, content)
    }
}

@Composable
internal fun CommandSurfaceBody(
    title: String, identity: String, dismiss: () -> Unit, authority: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 320.dp
        val gutter = if (maxWidth < 360.dp) 12.dp else 16.dp
        Surface(Modifier.widthIn(max = 640.dp).fillMaxSize().semantics { paneTitle = title },
            color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = gutter)) {
                Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 64.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (!compact) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        if (authority != null) CommandAuthority(authority)
                        Text(identity, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis,
                            style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary)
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

private const val SavedCommandLimit = 16_384

/** Reject controls and bidi overrides rather than executing a silently modified copy. */
internal fun savedCommandError(text: String): Int? = when {
    text.length > SavedCommandLimit -> R.string.boundary_command_length
    text.any { it.isISOControl() || it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069' } ->
        R.string.boundary_command_invalid
    else -> null
}

/** Ephemeral editor, not a session draft. A rejected paste must not leave the old text actionable. */
@Stable
internal class SavedCommandCopy(initial: String) {
    var text by mutableStateOf(initial)
        private set
    var error by mutableStateOf(savedCommandError(initial))
        private set

    fun edit(candidate: String) {
        if (candidate.length > SavedCommandLimit) {
            error = R.string.saved_commands_size_limit
            return
        }
        text = candidate
        error = savedCommandError(candidate)
    }

    fun forReview(displayed: String): String? =
        text.takeIf { error == null && it == displayed && it.isNotBlank() }
}

/** Source indices remain unique when two saved commands are identical. Never put shell text in item keys. */
internal fun savedCommandMatches(commands: List<String>, query: String): List<Int> {
    val term = query.trim()
    return commands.indices.filter { commands[it].isNotBlank() && commands[it].contains(term, ignoreCase = true) }
}

@Composable
internal fun CommandBrowser(
    identity: String, commands: List<String>, enabled: Boolean, dismiss: () -> Unit,
    write: () -> Unit, manage: () -> Unit, run: (String) -> Unit, launchers: (() -> Unit)? = null, authority: String? = null,
) {
    // Neither the selection nor the filter belongs in a Bundle or another execution context.
    var copy by remember(identity, authority, commands) { mutableStateOf<SavedCommandCopy?>(null) }
    var query by remember(identity, authority) { mutableStateOf("") }
    val scroll = rememberLazyListState()
    val matches = remember(commands, query) { savedCommandMatches(commands, query) }
    // Keep this effect outside the editor/list switch: cancelling an edit returns to the same row.
    LaunchedEffect(commands, query) { scroll.scrollToItem(0) }
    fun back() { if (copy == null) dismiss() else copy = null }

    val current = copy
    val title = stringResource(if (current == null) R.string.commands_title else R.string.boundary_command_edit)
    CommandSurface(title, identity, ::back, authority) {
        if (current != null) {
            CommandCopyEditor(current, enabled, cancel = { copy = null }) { displayed ->
                if (enabled && current === copy) current.forReview(displayed)?.let(run)
            }
            return@CommandSurface
        }

        val search = remember { FocusRequester() }
        var focusSearch by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        // Scroll the field with the list. In landscape with an IME, a second fixed header can leave
        // no usable viewport. Ctrl+F also works when the field isn't currently composed.
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).onPreviewKeyEvent { event ->
                if (event.key != Key.F || !event.isCtrlPressed) return@onPreviewKeyEvent false
                if (event.type == KeyEventType.KeyDown) {
                    focusSearch = true
                    scope.launch { scroll.scrollToItem(0) }
                }
                true
            },
            state = scroll, contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "filter") {
                SearchBox(stringResource(R.string.find_saved_command), query, { query = it.take(512) },
                    Modifier.focusRequester(search))
                LaunchedEffect(focusSearch) {
                    if (focusSearch) {
                        search.requestFocus()
                        focusSearch = false
                    }
                }
            }
            if (query.isBlank()) item(key = "actions") { CommandActions(enabled, write, manage, launchers) }
            item(key = "status") {
                if (!enabled) CommandNotice(stringResource(R.string.snippets_running_required), error = true)
                if (matches.isEmpty()) {
                    CommandNotice(stringResource(if (commands.isEmpty()) R.string.saved_commands_empty else R.string.no_matching_actions))
                } else if (enabled && query.isBlank()) {
                    SettingsHint(stringResource(R.string.boundary_command_review))
                }
            }
            items(matches, key = { it }, contentType = { "command" }) { index ->
                val command = commands[index]
                SavedCommandRow(command, enabled) { copy = SavedCommandCopy(command) }
            }
            if (query.isNotBlank()) item(key = "actions") { CommandActions(enabled, write, manage, null) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandActions(enabled: Boolean, write: () -> Unit, manage: () -> Unit, launchers: (() -> Unit)?) {
    if (launchers != null) {
        StudioAction(R.drawable.ic_prompt, stringResource(R.string.launchers_title),
            detail = stringResource(R.string.studio_open_launchers), click = launchers)
    }
    Text(stringResource(R.string.studio_open_commands), Modifier.padding(top = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = write, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.write_command))
        }
        TextButton(onClick = manage) { Text(stringResource(R.string.manage_saved_commands)) }
    }
}

@Composable
private fun SavedCommandRow(command: String, enabled: Boolean, edit: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val action = stringResource(R.string.boundary_command_edit)
    Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = enabled, onClickLabel = action, role = Role.Button, onClick = edit)
            .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(command, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace,
                    textDirection = TextDirection.Ltr))
            Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp),
                tint = if (enabled) colors.primary else colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.CommandCopyEditor(
    copy: SavedCommandCopy, enabled: Boolean, cancel: () -> Unit, review: (String) -> Unit,
) {
    val displayed = copy.text
    val error = copy.error?.let { stringResource(it) }
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            displayed, copy::edit, label = { Text(stringResource(R.string.command_label)) },
            isError = error != null, modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 8,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace,
                textDirection = TextDirection.Ltr),
        )
        if (error != null) CommandNotice(error, error = true)
        if (!enabled) CommandNotice(stringResource(R.string.snippets_running_required), error = true)
        SettingsHint(stringResource(R.string.boundary_command_copy))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = enabled && copy.forReview(displayed) != null,
                onClick = { review(displayed) }) { Text(stringResource(R.string.review_and_send)) }
            TextButton(onClick = cancel) { Text(stringResource(R.string.cancel_label)) }
        }
    }
}

@Composable
private fun CommandNotice(text: String, error: Boolean = false) {
    Text(text, Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}
