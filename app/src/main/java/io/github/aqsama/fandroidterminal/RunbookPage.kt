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
import androidx.compose.ui.platform.LocalDensity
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
    val rejectCommand: Boolean = false, val rejectArgument: Boolean = false,
) {
    val rejected get() = rejectCommand || rejectArgument
    fun commandEdit(next: String): BookCell = if (next.length > 4096) copy(rejectCommand = true)
        else copy(command = next, rejectCommand = false)
    fun argumentEdit(next: String): BookCell = if (next.length > 4096) copy(rejectArgument = true)
        else copy(argument = next, rejectArgument = false)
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
    Tools, Shell, New, Save, Target, Run, Copy, PasteResult, Console, ClearResult, Library, Files, Packages, FindGit, Linux, Vm, Release, Held, Owners,
}
internal data class BookPage(
    val cell: BookCell, val target: String, val result: BookResult? = null,
    val canRun: Boolean = true, val busy: Boolean = false, val loaded: Boolean = true,
    val saved: List<BookCell> = emptyList(), val previous: List<BookResult> = emptyList(),
    val validGuest: Boolean = true, val invalidText: Boolean = false,
    val workspace: String = target, val projects: List<BookCell> = emptyList(), val hasSaved: Boolean = saved.isNotEmpty(),
    val occupied: Boolean = false, val heldCount: Int = 0, val drafts: List<BookDraft> = emptyList(), val keptCount: Int = 0, val duplicate: Boolean = false,
) {
    override fun toString() = "BookPage(redacted)"
}

internal const val STATUS_CELL = "git status --short --branch"
internal const val CHANGES_CELL = "git diff --stat"
internal const val LINUX_TOOLS = "rc=0; git --version || rc=1; python3 --version || rc=1; exit \"\$rc\""
internal const val PHONE_TOOLS = "for cmd in sh ls grep tar; do command -v \"\$cmd\" || exit 1; done"

internal fun BookCell.canFinishAsText(): Boolean = guest != null && argument.isEmpty() &&
    (command == STATUS_CELL || command == CHANGES_CELL || command == LINUX_TOOLS)

internal fun BookCell.sameCommand(other: BookCell): Boolean =
    guest == other.guest && (directory ?: "/root") == (other.directory ?: "/root") &&
        command == other.command && argument == other.argument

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
private fun BookField(value: String, label: Int, hint: Int, tag: String, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(label)
    BasicTextField(value, change,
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
private fun BookLine(icon: Int, title: String, subtitle: String?, load: Boolean = false, loaded: Boolean = false, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(enabled = !loaded, role = Role.Button, onClick = click)
        .heightIn(min = 58.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(painterResource(icon), null, Modifier.size(21.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (loaded) Text(stringResource(R.string.book_loaded), style = MaterialTheme.typography.labelLarge, color = colors.tertiary)
        else if (load) Text(stringResource(R.string.book_load_short), style = MaterialTheme.typography.labelLarge, color = colors.primary)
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
            // An interactive job can wait indefinitely. There is no measurable
            // completion fraction; leave the display idle between output bursts.
            if (output.working) Icon(painterResource(R.drawable.ic_play_book), null,
                Modifier.size(18.dp), tint = colors.primary)
            else Icon(painterResource(if (output.success) R.drawable.ic_check else R.drawable.ic_info), null,
                Modifier.size(18.dp), tint = if (output.success) colors.tertiary else colors.error)
            Text(output.state, Modifier.weight(1f).padding(start = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
            output.time?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant) }
            if (output.output.isNotEmpty()) BookIcon(R.drawable.ic_copy, R.string.copy_label) { event(BookEvent.Copy) }
        }
        if (output.released) Text(stringResource(R.string.book_kept), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
        if (output.cell.guest != null && output.cell.command == CHANGES_CELL) {
            Text(stringResource(R.string.book_diff_scope), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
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
        when (output.nextStep()) {
            ProjectStep.Changes -> {
                val title = stringResource(R.string.book_diff)
                Button({ pick(BookCell(title, CHANGES_CELL, guest = output.cell.guest,
                    directory = output.cell.directory)) }) { Text(stringResource(R.string.book_load_diff)) }
            }
            ProjectStep.FindGit -> Button({ event(BookEvent.FindGit) }) {
                Text(stringResource(R.string.book_find_git))
            }
            ProjectStep.Folder -> Button({ event(BookEvent.Target) }) {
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
private fun WorkingFolder(page: BookPage, event: (BookEvent) -> Unit, compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 52.dp else 68.dp).clickable(role = Role.Button) { event(BookEvent.Target) }
        .testTag("runbook-target"), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(page.workspace, Modifier.semantics { heading() }, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                fontSize = if (compact) 19.sp else 30.sp, lineHeight = if (compact) 23.sp else 35.sp, maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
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
    val again = page.result?.cell?.sameCommand(cell) == true
    val stopping = page.result?.let { it.working && it.cell.sameCommand(cell) } == true
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(cell.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            if (cell.argument.isEmpty()) TextButton({ update(cell.copy(showsArgument = !cell.showsArgument, rejectArgument = false)) }) {
                Text(stringResource(if (cell.showsArgument) R.string.book_remove_input else R.string.book_add_input))
            }
            val stored = page.saved.any { it.title == cell.title && it.command == cell.command }
            if (stored) BookIcon(R.drawable.ic_check, R.string.book_manage) { event(BookEvent.Library) }
            else BookIcon(R.drawable.ic_save, R.string.book_save, enabled = page.canRun) { event(BookEvent.Save) }
        }
        if (cell.showsArgument) {
            Text(stringResource(R.string.book_input_note), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 5.dp))
            BookField(cell.argument, R.string.book_input, R.string.book_input_hint, "runbook-input") {
                update(cell.argumentEdit(it))
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) {
                BookField(cell.command, R.string.book_command, R.string.book_command_hint, "runbook-script") {
                    update(cell.commandEdit(it))
                }
            }
            val control = if (stopping) BookEvent.ClearResult else BookEvent.Run
            val label = when {
                stopping -> R.string.book_stop
                page.duplicate -> R.string.book_running_task
                page.result?.cell?.sameCommand(cell) == true -> R.string.book_repeat
                else -> R.string.book_review_short
            }
            Button({ event(control) }, Modifier.heightIn(min = 56.dp).widthIn(min = 74.dp, max = 104.dp)
                .testTag("runbook-run"), enabled = !page.busy && (page.canRun || stopping),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                shape = RoundedCornerShape(15.dp),
                colors = if (stopping) ButtonDefaults.buttonColors(containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer) else if (again) ButtonDefaults.filledTonalButtonColors()
                    else ButtonDefaults.buttonColors()) {
                Text(stringResource(if (page.busy) R.string.book_wait else label), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (cell.command.isBlank()) Text(stringResource(R.string.book_tip), Modifier.padding(top = 4.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (cell.rejected) Text(stringResource(if (cell.rejectCommand) R.string.book_long_script else R.string.book_long_input),
            Modifier.padding(top = 6.dp), color = colors.error, style = MaterialTheme.typography.bodySmall)
        else if (page.invalidText) Text(stringResource(R.string.book_bad), Modifier.padding(top = 6.dp),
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
        BookCell(stringResource(R.string.book_tools), PHONE_TOOLS))
    else listOf(
        BookCell(stringResource(R.string.book_git), STATUS_CELL),
        BookCell(stringResource(R.string.book_diff), CHANGES_CELL),
        BookCell(stringResource(R.string.book_tools), LINUX_TOOLS)))
        .filterNot { suggestion ->
            suggestion.command == page.result?.cell?.command ||
                (suggestion.command == CHANGES_CELL && page.result?.nextStep() == ProjectStep.Changes) ||
                page.saved.take(3).any { it.command == suggestion.command }
        }
    Column(Modifier.fillMaxSize().imePadding()) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 366.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            BookIcon(R.drawable.ic_menu, R.string.tools_label) { event(BookEvent.Tools) }
            Text(stringResource(R.string.runbook_title), Modifier.weight(1f).padding(start = 4.dp),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            if (compact) BookIcon(R.drawable.ic_add, R.string.book_new) { event(BookEvent.New) }
            else TextButton({ event(BookEvent.New) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(16.dp))
                Text(stringResource(R.string.book_new))
            }
            if (compact) BookIcon(R.drawable.ic_terminal, if (phone) R.string.book_shell else R.string.book_shell_here,
                modifier = Modifier.testTag("runbook-terminal")) { event(BookEvent.Shell) }
            else Row(Modifier.testTag("runbook-terminal").heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                .clickable(role = Role.Button) { event(BookEvent.Shell) }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(20.dp))
                Text(stringResource(if (phone) R.string.book_shell else R.string.book_shell_here),
                    style = MaterialTheme.typography.labelLarge, maxLines = 2)
            }
        }
        }
        HorizontalDivider(color = colors.outlineVariant)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val wide = maxWidth >= 720.dp
            val tiny = maxHeight < 280.dp
            val compact = maxHeight < 570.dp * LocalDensity.current.fontScale
            fun loaded(item: BookCell): Boolean = !cell.rejected && item.title == cell.title &&
                item.command == cell.command && item.argument == cell.argument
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
                    BookLine(R.drawable.ic_prompt, item.title, null, load = true, loaded = loaded(item)) {
                        pick(item.copy(guest = cell.guest, directory = cell.directory))
                    }
                }
            }
            val tasks: @Composable () -> Unit = {
                val available = page.saved.filterNot { it.command == page.result?.cell?.command }
                if (available.isNotEmpty()) {
                    BookSection(R.string.book_mine)
                    available.take(3).forEach { item ->
                        BookLine(R.drawable.ic_commands, item.title, ltr(item.command), load = true, loaded = loaded(item)) { pick(item) }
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
                    BookLine(R.drawable.ic_prompt, item.title, ltr(item.command), load = true, loaded = loaded(item)) {
                        pick(item.copy(guest = cell.guest, directory = cell.directory))
                    }
                }
                suggestions()
            }
            val log: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { WorkingFolder(page, event, compact) }
                    if (compact && !phone && page.validGuest) {
                        BookIcon(R.drawable.ic_files, R.string.files_label) { event(BookEvent.Files) }
                        BookIcon(R.drawable.ic_download, R.string.packages_title) { event(BookEvent.Packages) }
                    }
                }
                if (!phone && page.validGuest) {
                    if (!compact)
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
                    if (page.occupied) TextButton({ event(BookEvent.Owners) }, contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.book_occupied), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
                    }
                }
                page.result?.let { result ->
                    if (cell.command != result.cell.command || cell.argument != result.cell.argument) {
                        Text(stringResource(R.string.book_prev), color = colors.primary,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp))
                    }
                    key(result.session) { LogEntry(result, event, pick) }
                }
                val count = maxOf(page.keptCount, page.previous.size + if (page.result == null) 0 else 1)
                if (page.heldCount > 0 || count > 0) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (page.heldCount > 0) TextButton({ event(BookEvent.Release) }) {
                        Text(stringResource(R.string.book_release, page.heldCount))
                    }
                    if (count > 0) TextButton({ event(BookEvent.Held) }) {
                        Text(stringResource(R.string.book_history, count))
                    }
                }
                if (page.drafts.isNotEmpty()) {
                    BookSection(R.string.book_drafts)
                    page.drafts.forEach { edit ->
                        BookLine(R.drawable.ic_edit, edit.filename?.let { ltr(it) } ?: edit.workspace,
                            listOfNotNull(edit.workspace.takeIf { edit.filename != null }, stringResource(
                                if (edit.recovery) R.string.book_recover else R.string.book_resume_edit)).joinToString(" · ")) { resume(edit) }
                    }
                }
                if (!wide) tasks()
                Spacer(Modifier.height(10.dp))
            }
            val margin = if (maxWidth < 350.dp) 14.dp else 22.dp
            val space = if (compact) 2.dp else 12.dp
            val editorLimit = maxHeight * .58f
            val body: @Composable () -> Unit = {
                if (tiny) {
                    Column(Modifier.fillMaxSize().verticalScroll(stream)) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = margin, vertical = space)) { log() }
                        HorizontalDivider(color = colors.outlineVariant)
                        BookComposer(page, update, event)
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(stream)
                            .padding(horizontal = margin, vertical = space)) { log() }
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
                    .padding(horizontal = 20.dp, vertical = 10.dp)) { tasks() }
            } else body()
        }
    }
}
