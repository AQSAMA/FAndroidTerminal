// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

@Composable
private fun BookCode(value: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
        Text(value, Modifier.fillMaxWidth().padding(10.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
    }
}

@Composable
private fun BookRecipeTarget(guestId: String?, directory: String?, guests: List<LinuxEnvironment>): String {
    if (guestId == null) return stringResource(R.string.book_phone)
    val guest = guests.firstOrNull { it.id == guestId }
    val label = if (guest != null) bookGuestLabel(guest, guests)
        else stringResource(R.string.book_missing) + " · " + ltr(guestId.take(8))
    return label + " · " + ltr(directory ?: "/root")
}

@Composable
internal fun BookPaperDialog(
    modal: BookPrompt, cell: BookCell, guests: List<LinuxEnvironment>, saved: List<Recipe>,
    writing: Boolean, event: (BookEvent) -> Unit, dismiss: () -> Unit, target: (String?, String?) -> Unit,
    approve: (BookPrompt.Review) -> Unit, pick: (BookCell) -> Unit, accept: (BookPrompt.Replace) -> Unit,
    save: (String) -> Unit, remove: (Recipe) -> Unit, erase: (Recipe) -> Unit,
    release: (BookPrompt.Release) -> Unit, discard: (BookPrompt.DiscardReceipt) -> Unit,
    snippets: List<String>, receipts: List<BookResult>, revisit: (BookResult) -> Unit,
    removeHeld: (String) -> Unit,
) {
    if (modal == BookPrompt.Library) {
        AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.book_library)) }, text = {
            BookLibrary(cell, guests, saved, snippets, pick, remove)
        }, confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel_label)) } })
        return
    }
    var name by remember(modal) { mutableStateOf(cell.title) }
    var id by remember(modal) { mutableStateOf(cell.guest) }
    var path by remember(modal) { mutableStateOf(cell.directory ?: "/root") }
    val heading = when (modal) {
        is BookPrompt.Release -> R.string.book_release_title
        is BookPrompt.DiscardReceipt -> R.string.book_discard_held
        BookPrompt.Held -> R.string.book_held_all
        BookPrompt.Library -> R.string.book_mine
        BookPrompt.Target -> R.string.book_target
        BookPrompt.Save -> R.string.book_save
        is BookPrompt.Review -> R.string.book_confirm
        is BookPrompt.Chain -> R.string.book_use
        is BookPrompt.Replace -> R.string.book_discard
        is BookPrompt.Remove -> R.string.book_deleted
    }
    val enabled = !writing
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(heading)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (modal) {
                    BookPrompt.Held -> {
                        Text(stringResource(R.string.book_held_note), style = MaterialTheme.typography.bodySmall)
                        receipts.forEach { receipt ->
                            val item = receipt.cell
                            HorizontalDivider()
                            Text(BookRecipeTarget(item.guest, item.directory, guests), style = MaterialTheme.typography.labelMedium)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                TextButton({ revisit(receipt) }, Modifier.weight(1f)) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(item.title)
                                        Text(listOfNotNull(receipt.time, receipt.state, ltr("#" + receipt.session.take(8)))
                                            .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                IconButton({ removeHeld(receipt.session) }) {
                                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_label))
                                }
                            }
                        }
                    }
                    is BookPrompt.Release -> {
                        Text(modal.target, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.book_release_info))
                        for (task in modal.tasks) {
                            HorizontalDivider()
                            Text(task.cell.title + " · " + ltr("#" + task.session.take(8)),
                                style = MaterialTheme.typography.labelLarge)
                            if (task.truncated) Text(stringResource(R.string.book_truncated),
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            BookCode(task.cell.command)
                            if (task.cell.argument.isNotEmpty()) {
                                Text(stringResource(R.string.book_input), style = MaterialTheme.typography.labelMedium)
                                BookCode(task.cell.argument)
                            }
                        }
                    }
                    is BookPrompt.DiscardReceipt -> {
                        Text(modal.task.cell.title + " · " + ltr("#" + modal.task.session.take(8)),
                            style = MaterialTheme.typography.titleMedium)
                        Text(BookRecipeTarget(modal.task.cell.guest, modal.task.cell.directory, guests),
                            style = MaterialTheme.typography.bodySmall)
                        BookCode(modal.task.cell.command)
                        Text(stringResource(R.string.book_discard_held_info))
                    }
                    is BookPrompt.Review -> {
                        Text(modal.target, style = MaterialTheme.typography.titleMedium)
                        if (modal.value.showsArgument || modal.value.argument.isNotEmpty()) {
                            Text(stringResource(R.string.book_input), style = MaterialTheme.typography.labelLarge)
                            BookCode(modal.value.argument)
                        }
                        Text(stringResource(R.string.book_command), style = MaterialTheme.typography.labelLarge)
                        BookCode(modal.value.command)
                        Text(stringResource(R.string.book_privacy), style = MaterialTheme.typography.bodySmall)
                    }
                    is BookPrompt.Replace -> Text(stringResource(R.string.book_discard_hint))
                    is BookPrompt.Remove -> {
                        Text(modal.item.title, style = MaterialTheme.typography.titleMedium)
                        Text(BookRecipeTarget(modal.item.guest, modal.item.directory, guests))
                        BookCode(modal.item.command)
                    }
                    BookPrompt.Save -> {
                        OutlinedTextField(name, { if (it.length <= 60) name = it },
                            Modifier.fillMaxWidth().testTag("book-name"), singleLine = true, enabled = enabled,
                            label = { Text(stringResource(R.string.book_title)) })
                        Text(BookRecipeTarget(cell.guest, cell.directory, guests))
                        BookCode(cell.command)
                        Text(stringResource(R.string.book_save_hint))
                    }
                    BookPrompt.Library -> Unit
                    is BookPrompt.Chain -> {
                        BookCode(modal.text)
                        bookExamples().filter { it.showsArgument }.forEach { example ->
                            TextButton({ pick(example.copy(argument = modal.text, guest = cell.guest,
                                directory = cell.directory)) }, Modifier.fillMaxWidth()) { Text(example.title) }
                        }
                    }
                    BookPrompt.Target -> {
                        @Composable fun choice(key: String?, label: String) {
                            val select: () -> Unit = {
                                if (key != id) { id = key; path = "/root" }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                RadioButton(id == key, select)
                                TextButton(select, Modifier.weight(1f)) { Text(label) }
                            }
                        }
                        choice(null, stringResource(R.string.book_phone))
                        guests.filter { it.ready }.forEach { choice(it.id, bookGuestLabel(it, guests)) }
                        if (id != null) OutlinedTextField(path, { if (it.length <= 4096) path = it },
                            Modifier.fillMaxWidth(), singleLine = true,
                            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                            label = { Text(stringResource(R.string.book_arg_path)) },
                            supportingText = { Text(stringResource(R.string.book_folder_hint)) })
                        HorizontalDivider()
                        TextButton({ event(BookEvent.Linux) }) { Text(stringResource(R.string.book_workspace)) }
                        TextButton({ event(BookEvent.Vm) }) { Text(stringResource(R.string.book_vm)) }
                    }
                }
            }
        },
        confirmButton = {
            when (modal) {
                is BookPrompt.Release -> Button({ release(modal) }, enabled = enabled) {
                    Text(stringResource(R.string.book_release_action))
                }
                is BookPrompt.DiscardReceipt -> TextButton({ discard(modal) }, enabled = enabled) {
                    Text(stringResource(R.string.delete_label), color = MaterialTheme.colorScheme.error)
                }
                is BookPrompt.Review -> Button({ approve(modal) }, Modifier.testTag("runbook-confirm")) {
                    Text(stringResource(R.string.book_confirm_run))
                }
                is BookPrompt.Remove -> TextButton({ erase(modal.item) }, enabled = enabled) {
                    Text(stringResource(R.string.delete_label), color = MaterialTheme.colorScheme.error)
                }
                is BookPrompt.Replace -> TextButton({ accept(modal) }) { Text(stringResource(R.string.book_replace)) }
                BookPrompt.Save -> Button({ save(name.trim()) }, enabled = enabled && name.isNotBlank() && validCellArgument(name)) {
                    Text(stringResource(R.string.save_label))
                }
                BookPrompt.Target -> Button({ target(id, if (id == null) null else path) },
                    enabled = id == null || guests.any { it.id == id && it.ready } && path.startsWith('/') &&
                        validCellArgument(path) && path.split('/').none { it == "." || it == ".." }) {
                    Text(stringResource(R.string.book_choose))
                }
                else -> Unit
            }
        }, dismissButton = {
            TextButton(dismiss, enabled = enabled) { Text(stringResource(R.string.cancel_label)) }
        })
}

/** Scope is never inferred from a foreground terminal. Loading a snippet creates
 * an editable copy; launching still requires Runbook's ordinary foreground review. */
internal fun snippetTask(value: String, origin: BookCell, title: String): BookCell? {
    if (!validCell(value)) return null
    return BookCell(title, value, guest = origin.guest, directory = origin.directory,
        showsArgument = value.contains("\$1") || value.contains("\${1}"))
}

@Composable
internal fun BookLibrary(
    cell: BookCell, guests: List<LinuxEnvironment>, saved: List<Recipe>, snippets: List<String>,
    pick: (BookCell) -> Unit, remove: (Recipe) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val term = query.trim()
    val recipes = remember(saved, term) {
        saved.filter { it.title.contains(term, true) || it.command.contains(term, true) ||
            it.directory?.contains(term, true) == true }
    }
    val title = stringResource(R.string.book_snippet)
    val reusable = remember(snippets, cell, title) {
        snippets.mapNotNull { snippetTask(it, cell, title) }
    }
    val filtered = remember(reusable, term) { reusable.filter { it.command.contains(term, true) } }
    val style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 500.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            OutlinedTextField(query, { query = it.take(160) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.book_search)) }, singleLine = true)
            Text(stringResource(R.string.book_reusable), Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        if (recipes.isNotEmpty()) item {
            Text(stringResource(R.string.book_mine), style = MaterialTheme.typography.titleMedium)
        }
        items(recipes, key = { it.id }) { recipe ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton({ pick(recipe.asCell()) }, Modifier.weight(1f)) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(recipe.title, style = MaterialTheme.typography.titleSmall)
                        Text(BookRecipeTarget(recipe.guest, recipe.directory, guests),
                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(recipe.command, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton({ remove(recipe) }) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete_label))
                }
            }
        }
        if (filtered.isNotEmpty()) item {
            HorizontalDivider()
            Text(stringResource(R.string.book_snippets), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.book_selected, BookRecipeTarget(cell.guest, cell.directory, guests)),
                style = MaterialTheme.typography.bodySmall)
        }
        items(filtered) { item ->
            TextButton({ pick(item) }, Modifier.fillMaxWidth()) {
                Text(item.command, Modifier.fillMaxWidth(), style = style, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (snippets.size != reusable.size) item {
            Text(stringResource(R.string.book_snippet_limit), style = MaterialTheme.typography.bodySmall)
        }
        if (recipes.isEmpty() && filtered.isEmpty()) item { Text(stringResource(R.string.no_matching_actions)) }
    }
}
