// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class BookCell(
    val title: String, val command: String = "", val argument: String = "",
    val guest: String? = null, val directory: String? = null, val showsArgument: Boolean = false,
)
internal data class BookResult(
    val session: String, val cell: BookCell, val state: String, val output: String,
    val working: Boolean, val success: Boolean, val canReuse: Boolean, val truncated: Boolean = false,
)
internal enum class BookEvent {
    Tools, Shell, New, Save, Target, Run, Copy, PasteResult, Console, ClearResult, Library, Files, Packages, Linux, Vm,
}
internal data class BookPage(
    val cell: BookCell, val target: String, val result: BookResult? = null,
    val canRun: Boolean = true, val busy: Boolean = false, val loaded: Boolean = true,
    val saved: List<BookCell> = emptyList(), val previous: List<BookResult> = emptyList(),
    val validGuest: Boolean = true, val invalidText: Boolean = false,
    val workspace: String = target, val projects: List<BookCell> = emptyList(), val hasSaved: Boolean = saved.isNotEmpty(),
)

internal const val CHECKSUM_CELL = "printf '%s' \"\$1\" | sha256sum"
internal const val COUNT_CELL = "printf '%s' \"\$1\" | wc -w"
internal const val ENCODE_CELL = "printf '%s' \"\$1\" | base64"
internal const val SYSTEM_CELL = "uname -srm"

@Composable
internal fun bookExamples(): List<BookCell> {
    val text = stringResource(R.string.book_sample)
    return listOf(BookCell(stringResource(R.string.book_hash), CHECKSUM_CELL, text, showsArgument = true),
        BookCell(stringResource(R.string.book_count), COUNT_CELL, text, showsArgument = true),
        BookCell(stringResource(R.string.book_encode), ENCODE_CELL, text, showsArgument = true),
        BookCell(stringResource(R.string.book_system), SYSTEM_CELL))
}

@Composable
internal fun BookPaper(content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val dark = base.surface.luminance() < .30f
    val colors = if (dark) base.copy(surface = Color(0xFF1B1B1A), onSurface = Color(0xFFF5F1E7),
        surfaceContainer = Color(0xFF292927), surfaceContainerHigh = Color(0xFF343430),
        onSurfaceVariant = Color(0xFFBDBCBA), outlineVariant = Color(0xFF474640),
        primary = Color(0xFFFFAC7A), onPrimary = Color(0xFF311404), primaryContainer = Color(0xFF4C301D),
        onPrimaryContainer = Color(0xFFFFCEAE), tertiary = Color(0xFF96E4BA))
    else base.copy(surface = Color(0xFFF8F6EF), onSurface = Color(0xFF20211F),
        surfaceContainer = Color(0xFFEDEBE2), surfaceContainerHigh = Color(0xFFE5E1D5),
        onSurfaceVariant = Color(0xFF575852), outlineVariant = Color(0xFFCECCC3),
        primary = Color(0xFFAB3708), onPrimary = Color.White, primaryContainer = Color(0xFFFFDBCB),
        onPrimaryContainer = Color(0xFF772405), tertiary = Color(0xFF0E6945))
    MaterialTheme(colorScheme = colors) { Surface(Modifier.fillMaxSize(), content = content) }
}

@Composable
private fun BookIcon(icon: Int, label: Int, modifier: Modifier = Modifier, enabled: Boolean = true, click: () -> Unit) {
    IconButton(click, modifier, enabled = enabled) { Icon(painterResource(icon), stringResource(label), Modifier.size(22.dp)) }
}

@Composable
private fun BookField(value: String, label: Int, hint: Int, tag: String, maximum: Int, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(label)
    BasicTextField(value, { if (it.length <= maximum) change(it) },
        Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = description },
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
            fontSize = 15.sp, lineHeight = 22.sp, color = colors.onSurface),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, autoCorrectEnabled = false),
        cursorBrush = SolidColor(colors.primary), maxLines = 5,
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(12.dp))
                .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 13.dp),
                contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
                field()
            }
        })
}

@Composable
private fun BookLine(icon: Int, title: String, subtitle: String?, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = click)
        .heightIn(min = 58.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(painterResource(icon), null, Modifier.size(21.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
private fun BookSection(title: Int) {
    Text(stringResource(title), Modifier.padding(top = 14.dp, bottom = 8.dp).semantics { heading() },
        fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellOutput(output: BookResult, event: (BookEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (output.working) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            else Icon(painterResource(if (output.success) R.drawable.ic_check else R.drawable.ic_info), null,
                Modifier.size(18.dp), tint = if (output.success) colors.tertiary else colors.error)
            Text(output.state, Modifier.weight(1f).padding(start = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
            if (output.output.isNotEmpty()) BookIcon(R.drawable.ic_copy, R.string.copy_label) { event(BookEvent.Copy) }
        }
        if (output.truncated) {
            Text(stringResource(R.string.book_truncated), style = MaterialTheme.typography.labelMedium,
                color = colors.error)
        }
        SelectionContainer {
            Text(output.output.ifEmpty { stringResource(if (output.working) R.string.book_wait else R.string.book_empty) },
                Modifier.fillMaxWidth().heightIn(max = 224.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)
                    .testTag("runbook-output"),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (output.canReuse) TextButton({ event(BookEvent.PasteResult) }) { Text(stringResource(R.string.book_use)) }
            TextButton({ event(BookEvent.Console) }) { Text(stringResource(R.string.book_console)) }
            TextButton({ event(BookEvent.ClearResult) }) {
                Text(stringResource(if (output.working) R.string.book_stop else R.string.book_close))
            }
        }
    }
}

@Composable
private fun WorkingFolder(page: BookPage, event: (BookEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable(role = Role.Button) { event(BookEvent.Target) }
        .testTag("runbook-target"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(page.workspace, Modifier.semantics { heading() }, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                fontSize = 30.sp, lineHeight = 35.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(if (page.cell.guest == null) R.drawable.ic_android else R.drawable.ic_files),
                    null, Modifier.size(15.dp), tint = colors.tertiary)
                Text(if (!page.validGuest) page.target else page.cell.directory?.let { ltr(it) }
                    ?: stringResource(R.string.book_permissions), Modifier.weight(1f, fill = false).padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.bodyMedium, color = if (page.validGuest) colors.onSurfaceVariant else colors.error,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Icon(painterResource(R.drawable.ic_chevron_down), stringResource(R.string.book_target))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookComposer(page: BookPage, update: (BookCell) -> Unit, event: (BookEvent) -> Unit) {
    val cell = page.cell
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(cell.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            if (cell.argument.isEmpty()) TextButton({ update(cell.copy(showsArgument = !cell.showsArgument)) }) {
                Text(stringResource(if (cell.showsArgument) R.string.book_remove_input else R.string.book_add_input))
            }
            BookIcon(R.drawable.ic_save, R.string.book_save, enabled = page.canRun) { event(BookEvent.Save) }
        }
        if (cell.showsArgument) {
            Text(stringResource(R.string.book_input_note), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 5.dp))
            BookField(cell.argument, R.string.book_input, R.string.book_input_hint, "runbook-input", 4096) {
                update(cell.copy(argument = it))
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                BookField(cell.command, R.string.book_command, R.string.book_command_hint, "runbook-script", 4096) {
                    update(cell.copy(command = it))
                }
            }
            IconButton({ event(BookEvent.Run) }, Modifier.size(56.dp).testTag("runbook-run")
                .background(if (page.canRun) colors.primary else colors.surfaceContainerHigh, RoundedCornerShape(15.dp)),
                enabled = page.canRun && !page.busy) {
                if (page.busy) CircularProgressIndicator(Modifier.size(20.dp), color = colors.onPrimary, strokeWidth = 2.dp)
                else Icon(painterResource(R.drawable.ic_play_book), stringResource(R.string.book_review), Modifier.size(22.dp),
                    tint = if (page.canRun) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
        if (page.invalidText) Text(stringResource(R.string.book_bad), Modifier.padding(top = 6.dp),
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(5.dp))
    }
}

@Composable
private fun LogEntry(output: BookResult, event: (BookEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(output.cell.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(output.cell.command, Modifier.padding(top = 6.dp, bottom = 10.dp),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        CellOutput(output, event)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RunbookPage(
    page: BookPage, update: (BookCell) -> Unit = {}, event: (BookEvent) -> Unit = {},
    pick: (BookCell) -> Unit = {}, revisit: (BookResult) -> Unit = {},
) = BookPaper {
    val colors = MaterialTheme.colorScheme
    val cell = page.cell
    val phone = cell.guest == null
    val checks = (if (phone) listOf(
        BookCell(stringResource(R.string.book_storage), "df -h ."),
        BookCell(stringResource(R.string.book_system), SYSTEM_CELL),
        BookCell(stringResource(R.string.book_tools), "command -v sh ls grep tar"))
    else listOf(
        BookCell(stringResource(R.string.book_git), "git status --short --branch"),
        BookCell(stringResource(R.string.book_diff), "git diff --stat"),
        BookCell(stringResource(R.string.book_tools), "git --version; python3 --version")))
        .filterNot { suggestion -> page.saved.take(3).any { it.command == suggestion.command } }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            BookIcon(R.drawable.ic_menu, R.string.tools_label) { event(BookEvent.Tools) }
            Text(stringResource(R.string.runbook_title), Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            BookIcon(R.drawable.ic_add, R.string.book_new) { event(BookEvent.New) }
            Row(Modifier.testTag("runbook-terminal").heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                .clickable(role = Role.Button) { event(BookEvent.Shell) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp))
                Text(stringResource(R.string.book_shell), style = MaterialTheme.typography.labelLarge)
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= 720.dp
            val tiny = maxHeight < 280.dp
            val stream = rememberScrollState()
            LaunchedEffect(page.result?.session, cell.guest, cell.directory) { stream.scrollTo(0) }
            val suggestions: @Composable () -> Unit = {
                if (phone) {
                    BookSection(R.string.book_linux)
                    BookLine(R.drawable.ic_environments, stringResource(R.string.book_workspace),
                        stringResource(R.string.book_workspace_info)) { event(BookEvent.Linux) }
                    BookLine(R.drawable.ic_guest_vm, stringResource(R.string.book_vm),
                        stringResource(R.string.book_vm_info)) { event(BookEvent.Vm) }
                }
                BookSection(R.string.book_examples)
                bookExamples().take(3).forEach { item ->
                    BookLine(R.drawable.ic_prompt, item.title, null) {
                        pick(item.copy(guest = cell.guest, directory = cell.directory))
                    }
                }
            }
            val log: @Composable () -> Unit = {
                WorkingFolder(page, event)
                if (!phone && page.validGuest) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton({ event(BookEvent.Files) }) {
                            Icon(painterResource(R.drawable.ic_files), null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.files_label))
                        }
                        TextButton({ event(BookEvent.Packages) }) { Text(stringResource(R.string.packages_title)) }
                    }
                }
                page.result?.let { result ->
                    if (cell.command != result.cell.command || cell.argument != result.cell.argument) {
                        Text(stringResource(R.string.book_prev), color = colors.primary,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
                    }
                    key(result.session) { LogEntry(result, event) }
                }
                if (page.previous.isNotEmpty()) {
                    BookSection(R.string.book_recent)
                    page.previous.forEach { run ->
                        BookLine(R.drawable.ic_restore, run.cell.title, run.state + " · " + ltr(run.cell.command)) { revisit(run) }
                    }
                }
                if (page.saved.isNotEmpty()) {
                    BookSection(R.string.book_mine)
                    page.saved.take(3).forEach { item -> BookLine(R.drawable.ic_commands, item.title, ltr(item.command)) { pick(item) } }
                }
                if (page.hasSaved) TextButton({ event(BookEvent.Library) }) { Text(stringResource(R.string.book_manage)) }
                else if (!page.loaded) TextButton({ event(BookEvent.Library) }) { Text(stringResource(R.string.book_retry)) }
                if (page.projects.isNotEmpty()) {
                    BookSection(R.string.book_projects)
                    page.projects.take(3).forEach { project ->
                        BookLine(R.drawable.ic_files, project.title,
                            project.directory?.let { ltr(it) } ?: stringResource(R.string.book_permissions)) { pick(project) }
                    }
                }
                if (checks.isNotEmpty()) BookSection(R.string.book_checks)
                checks.forEach { item ->
                    BookLine(R.drawable.ic_prompt, item.title, ltr(item.command)) {
                        pick(item.copy(guest = cell.guest, directory = cell.directory))
                    }
                }
                if (!wide) suggestions()
                Spacer(Modifier.height(10.dp))
            }
            val margin = if (maxWidth < 350.dp) 16.dp else 22.dp
            val editorLimit = maxHeight * .58f
            val body: @Composable () -> Unit = {
                if (tiny) {
                    Column(Modifier.fillMaxSize().verticalScroll(stream)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = margin, vertical = 12.dp)) { log() }
                        HorizontalDivider(color = colors.outlineVariant)
                        BookComposer(page, update, event)
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(stream)
                            .padding(horizontal = margin, vertical = 12.dp)) { log() }
                        HorizontalDivider(color = colors.outlineVariant)
                        Column(Modifier.fillMaxWidth().heightIn(max = editorLimit)
                            .verticalScroll(rememberScrollState())) { BookComposer(page, update, event) }
                    }
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { body() }
                VerticalDivider(color = colors.outlineVariant)
                Column(Modifier.width(304.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp)) { suggestions() }
            } else body()
        }
    }
}
