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
import androidx.compose.ui.graphics.SolidColor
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
) {
    override fun toString() = "BookCell(redacted)"
}
internal data class BookResult(
    val session: String, val cell: BookCell, val state: String, val output: String,
    val working: Boolean, val success: Boolean, val canReuse: Boolean, val truncated: Boolean = false,
    val exitCode: Int? = null, val time: String? = null, val released: Boolean = false,
) {
    override fun toString() = "BookResult(redacted)"
}
internal enum class BookEvent {
    Tools, Shell, New, Save, Target, Run, Copy, PasteResult, Console, ClearResult, Library, Files, Packages, FindGit, Linux, Vm, Release, Held,
}
internal data class BookPage(
    val cell: BookCell, val target: String, val result: BookResult? = null,
    val canRun: Boolean = true, val busy: Boolean = false, val loaded: Boolean = true,
    val saved: List<BookCell> = emptyList(), val previous: List<BookResult> = emptyList(),
    val validGuest: Boolean = true, val invalidText: Boolean = false,
    val workspace: String = target, val projects: List<BookCell> = emptyList(), val hasSaved: Boolean = saved.isNotEmpty(),
    val occupied: Boolean = false, val heldCount: Int = 0, val drafts: List<BookDraft> = emptyList(), val keptCount: Int = 0,
) {
    override fun toString() = "BookPage(redacted)"
}

internal const val STATUS_CELL = "git status --short --branch"
internal const val CHANGES_CELL = "git diff --stat"
internal enum class ProjectStep { Changes, FindGit, Folder }

/** Suggestions depend on the reviewed built-in check, never on untrusted terminal output. */
internal fun BookResult.nextStep(): ProjectStep? {
    if (working || cell.guest == null || cell.command !in setOf(STATUS_CELL, CHANGES_CELL)) return null
    return when {
        exitCode == 127 -> ProjectStep.FindGit
        exitCode == 128 -> ProjectStep.Folder
        success && cell.command == STATUS_CELL -> ProjectStep.Changes
        else -> null
    }
}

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
    Surface(Modifier.fillMaxSize(), content = content)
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
private fun BookLine(icon: Int, title: String, subtitle: String?, load: Boolean = false, click: () -> Unit) {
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
        if (load) Text(stringResource(R.string.book_load_short), style = MaterialTheme.typography.labelLarge, color = colors.primary)
        else Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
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
private fun CellOutput(output: BookResult, event: (BookEvent) -> Unit, pick: (BookCell) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (output.working) CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
            else Icon(painterResource(if (output.success) R.drawable.ic_check else R.drawable.ic_info), null,
                Modifier.size(18.dp), tint = if (output.success) colors.tertiary else colors.error)
            Text(output.state, Modifier.weight(1f).padding(start = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
            output.time?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
            if (output.output.isNotEmpty()) BookIcon(R.drawable.ic_copy, R.string.copy_label) { event(BookEvent.Copy) }
        }
        if (output.released) Text(stringResource(R.string.book_kept), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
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
        when (output.nextStep()) {
            ProjectStep.Changes -> {
                val title = stringResource(R.string.book_diff)
                FilledTonalButton({ pick(BookCell(title, CHANGES_CELL, guest = output.cell.guest,
                    directory = output.cell.directory)) }) { Text(stringResource(R.string.book_load_diff)) }
            }
            ProjectStep.FindGit -> FilledTonalButton({ event(BookEvent.FindGit) }) {
                Text(stringResource(R.string.book_find_git))
            }
            ProjectStep.Folder -> FilledTonalButton({ event(BookEvent.Target) }) {
                Text(stringResource(R.string.book_check_folder))
            }
            null -> Unit
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (output.canReuse) TextButton({ event(BookEvent.PasteResult) }) { Text(stringResource(R.string.book_use)) }
            if (!output.released) TextButton({ event(BookEvent.Console) }) { Text(stringResource(R.string.book_console)) }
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
                Text(if (!page.validGuest) page.target else if (page.cell.guest != null)
                    "PRoot · " + ltr(page.cell.directory ?: "/root") else stringResource(R.string.book_permissions), Modifier.weight(1f, fill = false).padding(horizontal = 6.dp),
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
            val stored = page.saved.any { it.title == cell.title && it.command == cell.command }
            if (stored) BookIcon(R.drawable.ic_check, R.string.book_manage) { event(BookEvent.Library) }
            else BookIcon(R.drawable.ic_save, R.string.book_save, enabled = page.canRun) { event(BookEvent.Save) }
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
        if (cell.command.isBlank()) Text(stringResource(R.string.book_tip), Modifier.padding(top = 4.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (page.invalidText) Text(stringResource(R.string.book_bad), Modifier.padding(top = 6.dp),
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(5.dp))
    }
}

@Composable
private fun LogEntry(output: BookResult, event: (BookEvent) -> Unit, pick: (BookCell) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(output.cell.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(output.cell.command, Modifier.padding(top = 6.dp, bottom = 10.dp),
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        CellOutput(output, event, pick)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RunbookPage(
    page: BookPage, update: (BookCell) -> Unit = {}, event: (BookEvent) -> Unit = {},
    pick: (BookCell) -> Unit = {}, revisit: (BookResult) -> Unit = {}, resume: (BookDraft) -> Unit = {},
) = BookPaper {
    val colors = MaterialTheme.colorScheme
    val cell = page.cell
    val phone = cell.guest == null
    val checks = (if (phone) listOf(
        BookCell(stringResource(R.string.book_storage), "df -h ."),
        BookCell(stringResource(R.string.book_system), SYSTEM_CELL),
        BookCell(stringResource(R.string.book_tools), "command -v sh ls grep tar"))
    else listOf(
        BookCell(stringResource(R.string.book_git), STATUS_CELL),
        BookCell(stringResource(R.string.book_diff), CHANGES_CELL),
        BookCell(stringResource(R.string.book_tools), "git --version; python3 --version")))
        .filterNot { suggestion ->
            suggestion.command == page.result?.cell?.command ||
                (suggestion.command == CHANGES_CELL && page.result?.nextStep() == ProjectStep.Changes) ||
                page.saved.take(3).any { it.command == suggestion.command }
        }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            BookIcon(R.drawable.ic_menu, R.string.tools_label) { event(BookEvent.Tools) }
            Text(stringResource(R.string.runbook_title), Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            TextButton({ event(BookEvent.New) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(16.dp))
                Text(stringResource(R.string.book_new_short))
            }
            Row(Modifier.testTag("runbook-terminal").heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                .clickable(role = Role.Button) { event(BookEvent.Shell) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp))
                Text(stringResource(if (phone) R.string.book_shell else R.string.book_shell_here),
                    style = MaterialTheme.typography.labelLarge, maxLines = 2)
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
                    BookLine(R.drawable.ic_prompt, item.title, null, load = true) {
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
                        FilledTonalButton({ event(BookEvent.Packages) }) {
                            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.packages_title))
                        }
                    }
                    if (page.occupied) Text(stringResource(R.string.book_occupied), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                }
                page.result?.let { result ->
                    if (cell.command != result.cell.command || cell.argument != result.cell.argument) {
                        Text(stringResource(R.string.book_prev), color = colors.primary,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
                    }
                    key(result.session) { LogEntry(result, event, pick) }
                }
                if (page.heldCount > 0 || page.keptCount > 0) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (page.heldCount > 0) TextButton({ event(BookEvent.Release) }) {
                        Text(stringResource(R.string.book_release, page.heldCount))
                    }
                    if (page.keptCount > 0) TextButton({ event(BookEvent.Held) }) {
                        Text(stringResource(R.string.book_held_label, page.keptCount))
                    }
                }
                if (page.drafts.isNotEmpty()) {
                    BookSection(R.string.book_drafts)
                    page.drafts.forEach { edit ->
                        BookLine(R.drawable.ic_edit, edit.workspace, stringResource(
                            if (edit.recovery) R.string.book_recover else R.string.book_resume_edit)) { resume(edit) }
                    }
                }
                if (page.previous.isNotEmpty()) {
                    var history by remember(cell.guest, cell.directory) { mutableStateOf(false) }
                    TextButton({ history = !history }) {
                        Text(stringResource(R.string.book_recent) + " (" + page.previous.size + ")")
                        Icon(painterResource(if (history) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down),
                            null, Modifier.size(18.dp))
                    }
                    if (history) page.previous.forEach { run ->
                        val summary = listOfNotNull(run.time, run.state, ltr(run.cell.command)).joinToString(" · ")
                        BookLine(R.drawable.ic_restore, run.cell.title, summary) { revisit(run) }
                    }
                }
                val available = page.saved.filterNot { it.command == page.result?.cell?.command }
                if (available.isNotEmpty()) {
                    BookSection(R.string.book_mine)
                    available.take(3).forEach { item ->
                        BookLine(R.drawable.ic_commands, item.title, ltr(item.command), load = true) { pick(item) }
                    }
                }
                if (page.hasSaved) TextButton({ event(BookEvent.Library) }) { Text(stringResource(R.string.book_manage)) }
                else if (!page.loaded) TextButton({ event(BookEvent.Library) }) { Text(stringResource(R.string.book_retry)) }
                if (page.projects.isNotEmpty()) {
                    BookSection(R.string.book_projects)
                    page.projects.take(3).forEach { project ->
                        BookLine(R.drawable.ic_files, project.title,
                            if (project.guest == null) stringResource(R.string.book_permissions) else ltr(project.directory ?: "/root")) { pick(project) }
                    }
                }
                if (checks.isNotEmpty()) BookSection(R.string.book_checks)
                checks.forEach { item ->
                    BookLine(R.drawable.ic_prompt, item.title, ltr(item.command), load = true) {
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
