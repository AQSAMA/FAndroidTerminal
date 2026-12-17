// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import org.connectbot.terminal.SelectionController

/** Owned by the session, not a key page which could leave composition when the IME closes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionInputSheet(
    enabled: Boolean, selection: SelectionController?, actions: DockActions, dismiss: () -> Unit,
) {
    fun open(action: () -> Unit) {
        dismiss()
        action()
    }
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            SheetHeader(stringResource(R.string.terminal_input_menu), dismiss)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                ActionMenuItem(stringResource(R.string.write_command), R.drawable.ic_edit, enabled) { open(actions.compose) }
                ActionMenuItem(stringResource(R.string.commands_title), R.drawable.ic_commands) { open(actions.commands) }
                ActionMenuItem(stringResource(R.string.paste_label), R.drawable.ic_paste, enabled) { open(actions.paste) }
                ActionMenuItem(stringResource(R.string.select_visible_text), R.drawable.ic_copy, selection != null) {
                    open { selection?.selectAllVisible() }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                ActionMenuItem(stringResource(R.string.terminal_text_size), R.drawable.ic_text_size) { open(actions.textSize) }
                ActionMenuItem(stringResource(R.string.customize_quick_keys), R.drawable.ic_keyboard) { open(actions.customize) }
            }
        }
    }
}

@Composable
internal fun TextSizeDialog(size: Int, change: (Int) -> Unit, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.terminal_text_size)) },
        text = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton({ change(size - 1) }, enabled = size > 8) {
                    Icon(painterResource(R.drawable.ic_minus), stringResource(R.string.smaller_terminal_text))
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(ltr("$size sp"), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace)
                }
                FilledTonalIconButton({ change(size + 1) }, enabled = size < 28) {
                    Icon(painterResource(R.drawable.ic_add), stringResource(R.string.larger_terminal_text))
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close_label)) } },
    )
}

private const val DraftByteLimit = 8192

/** Do not allocate a second copy of an arbitrarily long clipboard paste just to reject it. */
internal fun fitsDockDraft(text: String): Boolean =
    text.length <= DraftByteLimit && text.toByteArray(Charsets.UTF_8).size <= DraftByteLimit

@Composable
internal fun CommandDraftSheet(
    draft: CommandDraft, identity: String, enabled: Boolean, dismiss: () -> Unit, authority: String,
    send: (String) -> Unit,
) {
    val focus = remember(draft) { FocusRequester() }
    var rejected by remember(draft) { mutableStateOf(false) }
    CommandSurface(stringResource(R.string.write_command), identity, dismiss, authority) {
        val text = draft.text
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            OutlinedTextField(
                value = text,
                onValueChange = { candidate ->
                    rejected = !fitsDockDraft(candidate)
                    if (!rejected) draft.text = candidate
                },
                label = { Text(stringResource(R.string.command_label)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp).focusRequester(focus),
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
                minLines = 3,
                isError = rejected,
            )
            if (rejected || !enabled) {
                Text(stringResource(if (rejected) R.string.command_too_large else R.string.snippets_running_required),
                    Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        // A rejected paste leaves the old draft intact, but must not submit that stale text.
        Button(
            onClick = { send(text) },
            enabled = enabled && !rejected && text.isNotBlank(),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) { Text(stringResource(R.string.review_and_send)) }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}
