// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.StrokeCap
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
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
    val exitCode: Int? = null, val time: String? = null, val released: Boolean = false, val fileHandoff: Boolean = false,
) {
    override fun toString() = "BookResult(redacted)"
}
internal enum class BookEvent {
    Tools, Shell, New, Save, Target, Run, Copy, PasteResult, Console, ClearResult, Library, Files, ReviewFiles, ReviewLine, Packages, FindGit, Linux, Vm, Release, Held, Owners,
}
internal data class BookPage(
    val cell: BookCell, val target: String, val result: BookResult? = null,
    val edits: Boolean = false, val focusCommand: Int = 0, val canRun: Boolean = true, val busy: Boolean = false, val loaded: Boolean = true,
    val saved: List<BookCell> = emptyList(), val previous: List<BookResult> = emptyList(),
    val validGuest: Boolean = true, val invalidText: Boolean = false,
    val workspace: String = target, val paused: Set<BookScope> = emptySet(), val projects: List<BookCell> = emptyList(), val hasSaved: Boolean = saved.isNotEmpty(),
    val occupied: Boolean = false, val heldCount: Int = 0, val drafts: List<BookDraft> = emptyList(), val keptCount: Int = 0, val duplicate: Boolean = false,
) {
    override fun toString() = "BookPage(redacted)"
}

internal const val STATUS_CELL = "git --no-pager status --short --branch -- ."
internal const val CHANGES_CELL = "git --no-pager diff --relative --stat --no-ext-diff --no-textconv -- ."
internal const val PATCH_CELL = "git --no-pager diff --relative --no-ext-diff --no-textconv -- ."
internal fun BookCell.directCheck(): Boolean {
    if (argument.isNotEmpty() || showsArgument || rejected) return false
    return if (guest == null) directory == null && command in setOf("df -h .", SYSTEM_CELL, PHONE_TOOLS)
    else validProjectFolder(guest, directory ?: "/root") &&
        command in setOf(STATUS_CELL, CHANGES_CELL, PATCH_CELL, LINUX_TOOLS)
}
internal const val LINUX_TOOLS = "rc=0; git --version || rc=1; python3 --version || rc=1; exit \"\$rc\""
internal const val PHONE_TOOLS = "for cmd in sh ls grep tar; do command -v \"\$cmd\" || exit 1; done"

internal fun BookCell.canFinishAsText(): Boolean = guest != null && argument.isEmpty() &&
    (command == STATUS_CELL || command == CHANGES_CELL || command == LINUX_TOOLS)

internal fun BookCell.sameCommand(other: BookCell): Boolean =
    guest == other.guest && (directory ?: "/root") == (other.directory ?: "/root") &&
        command == other.command && argument == other.argument

/** This offer is for one successful, bounded built-in patch only. Never
 * synthesize a command or infer a destination path from a diff. */
internal fun BookResult.canHandOffToFiles(soleOwner: String?, room: Boolean): Boolean =
    room && soleOwner == session && !working && !released && !truncated && success && exitCode == 0 &&
        cell.command == PATCH_CELL && cell.directCheck()

/** Already executed Git checks for this folder only. Never synthesize a run
 * from display text. Callers supply runs in descending start-time order. */
internal fun BookPage.checkTrail(): List<BookResult> {
    val current = result ?: return emptyList()
    fun git(value: BookResult) = value.cell.directCheck() && value.cell.command in
        setOf(STATUS_CELL, CHANGES_CELL, PATCH_CELL)
    if (!git(current) || edits) return emptyList()
    return previous.filter { prior ->
        !prior.working && prior.success && prior.session != current.session &&
            prior.cell.command != current.cell.command && prior.cell.scopeKey() == current.cell.scopeKey() && git(prior)
    }.distinctBy { it.cell.command }.take(2).reversed()
}

internal enum class ProjectStep { Changes, Patch, FindGit, Folder }

/** Suggestions depend on the reviewed built-in check, never on untrusted terminal output. */
internal fun BookResult.nextStep(): ProjectStep? {
    if (working || cell.guest == null || cell.command !in setOf(STATUS_CELL, CHANGES_CELL, PATCH_CELL)) return null
    return when {
        exitCode == 127 -> ProjectStep.FindGit
        exitCode == 128 -> ProjectStep.Folder
        success && cell.command == STATUS_CELL -> ProjectStep.Changes
        success && cell.command == CHANGES_CELL && output.isNotBlank() -> ProjectStep.Patch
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
private fun BookField(value: String, label: Int, hint: Int, tag: String, field: Modifier = Modifier, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(label)
    BasicTextField(value, change,
        field.fillMaxWidth().testTag(tag).semantics { contentDescription = description },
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
private fun BookLine(icon: Int, title: String, subtitle: String?, load: Boolean = false, loaded: Boolean = false, review: Boolean = false, click: () -> Unit) {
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
        else if (load) Text(stringResource(if (review) R.string.book_review_short else R.string.book_load_short), style = MaterialTheme.typography.labelLarge, color = colors.primary)
        else Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
    HorizontalDivider(color = colors.outlineVariant)
}

/** The first action is useful before a distribution or network exists.
 * The same semantics ID remains the gateway on a returning project. */
@Composable
private fun OpenAndroidShell(event: (BookEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().testTag("runbook-terminal")
        .clip(RoundedCornerShape(21.dp)).background(colors.inverseSurface)
        .clickable(role = Role.Button) { event(BookEvent.Shell) }
        .heightIn(min = 82.dp).padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(28.dp), tint = colors.inversePrimary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.book_open_android), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, color = colors.inverseOnSurface)
            Text(stringResource(R.string.book_no_download), style = MaterialTheme.typography.bodyMedium,
                color = colors.inverseOnSurface)
        }
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(19.dp), tint = colors.inverseOnSurface)
    }
}

@Composable
private fun LinuxEntry(event: (BookEvent) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).clip(RoundedCornerShape(21.dp))
        .background(colors.primaryContainer).clickable(role = Role.Button) { event(BookEvent.Linux) }
        .padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.book_linux_start), fontFamily = FontFamily.Serif, fontSize = 23.sp,
                lineHeight = 27.sp, fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer)
            Text(stringResource(R.string.book_linux_intro), style = MaterialTheme.typography.bodyMedium,
                color = colors.onPrimaryContainer)
        }
        Canvas(Modifier.size(66.dp)) {
            val d = size.width / 66f
            fun p(x: Int, y: Int) = Offset(d * x, d * y)
            fun sheet(x: Int, y: Int, ink: androidx.compose.ui.graphics.Color) {
                drawRoundRect(ink, p(x, y), Size(50 * d, 36 * d), CornerRadius(6 * d))
            }
            sheet(16, 6, colors.onPrimaryContainer.copy(alpha = .18f))
            sheet(8, 15, colors.onPrimaryContainer.copy(alpha = .44f))
            sheet(0, 24, colors.onPrimaryContainer)
            for ((a,b) in listOf(p(10,35) to p(18,42), p(18,42) to p(10,49), p(24,49) to p(36,49))) {
                drawLine(colors.primaryContainer, a, b, strokeWidth = 3 * d, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun BookSection(title: Int) {
    Text(stringResource(title), Modifier.padding(top = 14.dp, bottom = 8.dp).semantics { heading() },
        fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellOutput(output: BookResult, event: (BookEvent) -> Unit, pick: (BookCell) -> Unit, previous: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(16.dp)).padding(14.dp)) {
        if (previous) Text(stringResource(R.string.book_prev), color = colors.primary,
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(bottom = 4.dp))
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
            if (!output.working) Box {
                var expanded by remember(output.session) { mutableStateOf(false) }
                BookIcon(R.drawable.ic_more, R.string.book_result_actions) { expanded = true }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.book_close)) }, onClick = {
                        expanded = false
                        event(BookEvent.ClearResult)
                    })
                }
            }
        }
        if (output.released) Text(stringResource(R.string.book_kept), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
        if (output.cell.guest != null && output.cell.command in setOf(CHANGES_CELL, PATCH_CELL)) {
            Text(stringResource(R.string.book_diff_scope), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
        }
        if (output.truncated) {
            Text(stringResource(R.string.book_truncated), style = MaterialTheme.typography.labelMedium,
                color = colors.error)
        }
        val patch = output.cell.command == PATCH_CELL && output.cell.directCheck() && output.success
        val spot = remember(output.fileHandoff, output.cell, output.output) {
            if (output.fileHandoff) PatchSpot.from(output.cell, output.output) else null
        }
        val payload = output.output.ifEmpty { stringResource(if (output.working) R.string.book_wait else R.string.book_empty) }
        val richText = remember(patch, payload, colors) {
            if (patch) patchText(payload, colors) else AnnotatedString(payload)
        }
        SelectionContainer {
            Text(richText,
                Modifier.fillMaxWidth().heightIn(max = 224.dp).verticalScroll(rememberScrollState()).padding(vertical = 8.dp)
                    .testTag("runbook-output"),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        }
        when (output.nextStep()) {
            ProjectStep.Changes -> {
                val title = stringResource(R.string.book_diff)
                val patchTitle = stringResource(R.string.book_patch)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ pick(BookCell(patchTitle, PATCH_CELL, guest = output.cell.guest,
                        directory = output.cell.directory)) }) { Text(stringResource(R.string.git_direct)) }
                    TextButton({ pick(BookCell(title, CHANGES_CELL, guest = output.cell.guest,
                        directory = output.cell.directory)) }) { Text(stringResource(R.string.git_summary)) }
                }
                Text(stringResource(R.string.git_scope), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            ProjectStep.Patch -> {
                val title = stringResource(R.string.book_patch)
                Button({ pick(BookCell(title, PATCH_CELL, guest = output.cell.guest,
                    directory = output.cell.directory)) }) { Text(stringResource(R.string.book_inspect_patch)) }
            }
            ProjectStep.FindGit -> Button({ event(BookEvent.FindGit) }) {
                Text(stringResource(R.string.book_find_git))
            }
            ProjectStep.Folder -> Button({ event(BookEvent.Target) }) {
                Text(stringResource(R.string.book_check_folder))
            }
            null -> if (output.success && output.cell.guest != null && output.cell.command in setOf(CHANGES_CELL, PATCH_CELL)) {
                if (output.fileHandoff) {
                    if (spot != null) {
                        Button({ event(BookEvent.ReviewLine) }) {
                            Text(stringResource(R.string.patch_open_line, ltr(spot.name), spot.line))
                        }
                    } else Button({ event(BookEvent.ReviewFiles) }) { Text(stringResource(R.string.book_prepare_files)) }
                    Text(stringResource(R.string.patch_memory), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                } else Button({ event(BookEvent.Files) }) { Text(stringResource(R.string.book_open_folder)) }
            }
        }
        if (!output.released || output.canReuse || output.nextStep() in setOf(ProjectStep.Patch, ProjectStep.Changes)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (spot != null) TextButton({ event(BookEvent.ReviewFiles) }) { Text(stringResource(R.string.patch_in_folder)) }
                if (output.nextStep() in setOf(ProjectStep.Patch, ProjectStep.Changes)) TextButton({ event(BookEvent.Files) }) {
                    Text(stringResource(R.string.book_open_folder))
                }
                if (output.canReuse) TextButton({ event(BookEvent.PasteResult) }) { Text(stringResource(R.string.book_use)) }
                if (!output.released) TextButton({ event(BookEvent.Console) }) { Text(stringResource(R.string.book_console)) }
                if (output.working) TextButton({ event(BookEvent.ClearResult) }) {
                    Text(stringResource(R.string.book_stop), color = colors.error)
                }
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
private fun BookComposer(page: BookPage, update: ((BookCell) -> BookCell) -> Unit, event: (BookEvent) -> Unit,
    focusTask: Boolean) {
    val cell = page.cell
    val colors = MaterialTheme.colorScheme
    val script = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var requested by remember { mutableIntStateOf(page.focusCommand) }
    val again = page.result?.cell?.sameCommand(cell) == true
    val stopping = page.result?.working == true && again
    var inspect by remember(page.result?.session) { mutableStateOf(false) }
    val stored = page.saved.any { it.title == cell.title && it.command == cell.command }
    val save: @Composable () -> Unit = {
        if (stored) TextButton({ event(BookEvent.Library) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text(stringResource(R.string.book_is_saved), style = MaterialTheme.typography.labelMedium,
                color = colors.tertiary)
        }
        else BookIcon(R.drawable.ic_save, R.string.book_save, enabled = page.canRun) { event(BookEvent.Save) }
    }
    // A result already identifies its command. Keep the edit affordance,
    // not another copy of that command and the potentially private input.
    if (again && !page.edits && !inspect && !cell.rejected) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { inspect = true }, modifier = Modifier.testTag("runbook-edit")) {
                Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.book_edit_task))
            }
            save()
            if (!stopping) FilledTonalButton({ event(BookEvent.Run) },
                Modifier.testTag("runbook-run"), enabled = !page.busy && page.canRun) {
                Text(stringResource(R.string.book_repeat))
            }
        }
        return
    }
    // Only request focus when a real field is attached. The explicit Edit
    // action may expose text, but never re-executes the task.
    LaunchedEffect(page.focusCommand, inspect) {
        if (requested != page.focusCommand || inspect) {
            requested = page.focusCommand
            script.requestFocus()
            keyboard?.show()
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        val writing = cell.command.isNotEmpty() || cell.showsArgument || cell.rejected || page.result != null
        if (writing) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(cell.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            if (cell.argument.isEmpty()) TextButton({ update { latest ->
                if (latest.argument.isEmpty()) latest.copy(showsArgument = !latest.showsArgument, rejectArgument = false)
                else latest
            } }) {
                Text(stringResource(if (cell.showsArgument) R.string.book_remove_input else R.string.book_add_input))
            }
            save()
        }
        if (focusTask && !cell.showsArgument) {
            val purpose = when {
                cell.directCheck() && cell.command == STATUS_CELL -> R.string.patch_status_help
                cell.directCheck() && cell.command in setOf(CHANGES_CELL, PATCH_CELL) -> R.string.book_diff_scope
                else -> R.string.patch_custom_help
            }
            Text(stringResource(purpose), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
        }
        if (cell.showsArgument) {
            Text(stringResource(when (cell.command) {
                CHECKSUM_CELL, COUNT_CELL, ENCODE_CELL -> R.string.book_enter_text
                else -> R.string.book_input_note
            }), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 5.dp))
            BookField(cell.argument, R.string.book_input, R.string.book_input_hint, "runbook-input") {
                val text = it
                update { latest -> latest.argumentEdit(text) }
            }
            Spacer(Modifier.height(6.dp))
        }
        BookField(cell.command, R.string.book_command, R.string.book_command_hint, "runbook-script", Modifier.focusRequester(script)) {
            val text = it
            update { latest -> latest.commandEdit(text) }
        }
        if (writing) {
            Spacer(Modifier.height(9.dp))
            val control = if (stopping) BookEvent.ClearResult else BookEvent.Run
            val label = when {
                stopping -> R.string.book_stop
                page.duplicate -> R.string.book_running_task
                page.result?.cell?.sameCommand(cell) == true -> R.string.book_repeat
                else -> R.string.book_review_short
            }
            Button({ event(control) }, Modifier.heightIn(min = 50.dp).fillMaxWidth()
                .testTag("runbook-run"), enabled = !page.busy && (page.canRun || stopping),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                shape = RoundedCornerShape(15.dp),
                colors = if (stopping) ButtonDefaults.buttonColors(containerColor = colors.errorContainer,
                    contentColor = colors.onErrorContainer) else if (again) ButtonDefaults.filledTonalButtonColors()
                    else ButtonDefaults.buttonColors()) {
                Text(stringResource(if (page.busy) R.string.book_wait else label), style = MaterialTheme.typography.labelLarge)
            }
        }
        if (cell.command.isBlank() && !cell.rejected) Text(stringResource(R.string.book_tip), Modifier.padding(top = 4.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (cell.rejected) Text(stringResource(if (cell.rejectCommand) R.string.book_long_script else R.string.book_long_input),
            Modifier.padding(top = 6.dp), color = colors.error, style = MaterialTheme.typography.bodySmall)
        else if (page.invalidText) Text(stringResource(R.string.book_bad), Modifier.padding(top = 6.dp),
            color = colors.error, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(5.dp))
    }
}

@Composable
private fun LogEntry(output: BookResult, event: (BookEvent) -> Unit, pick: (BookCell) -> Unit, previous: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        var expanded by remember(output.session) { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(output.cell.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold)
            TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(stringResource(if (expanded) R.string.git_hide_command else R.string.book_command),
                    style = MaterialTheme.typography.labelMedium)
                Icon(painterResource(R.drawable.ic_chevron_down), null,
                    Modifier.size(16.dp).rotate(if (expanded) 180f else 0f))
            }
        }
        if (expanded) SelectionContainer {
            Text(output.cell.command, Modifier.padding(bottom = 10.dp),
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
        }
        CellOutput(output, event, pick, previous)
    }
}

/** Already-owned entries, limited to this folder. The UI exposes names and status,
 * never an implicit transfer of output, a new command or another project's input. */
internal fun BookPage.projectRuns(): List<BookResult> =
    previous.filter { it.cell.scopeKey() == cell.scopeKey() && it.session != result?.session }
        .sortedByDescending { it.working }.distinctBy { it.session }.take(3)

internal fun BookPage.repositoryUnavailable(): Boolean = result?.let {
    it.cell.scopeKey() == cell.scopeKey() && it.cell.directCheck() &&
        it.nextStep() in setOf(ProjectStep.FindGit, ProjectStep.Folder)
} == true && !edits

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectWork(
    page: BookPage, runs: List<BookResult>, event: (BookEvent) -> Unit, revisit: (BookResult) -> Unit,
    pick: (BookCell) -> Unit, loaded: (BookCell) -> Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val tasks = page.saved.filterNot { loaded(it) || it.command == page.result?.cell?.command }
    val home = page.result == null && page.cell.command.isEmpty() && !page.cell.showsArgument
    val active = runs.filter { it.working }
    val recent = runs.filterNot { it.working }
    val showLibrary = page.hasSaved && page.loaded
    if (tasks.isEmpty() && runs.isEmpty() && !showLibrary) return
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        val title = if (page.cell.guest == null) R.string.project_work_here else R.string.project_work_folder
        Text(stringResource(title), Modifier.weight(1f).semantics { heading() },
            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        if (showLibrary) TextButton({ event(BookEvent.Library) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(stringResource(R.string.book_manage))
        }
    }
    if (home && active.isNotEmpty()) {
        active.forEach { item ->
            Surface(onClick = { revisit(item) }, enabled = !page.busy,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer,
                shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.ic_play_book), null, Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.cell.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(item.state, item.time).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.book_running_task), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    tasks.take(3).forEach { item ->
        val last = runs.firstOrNull { it.cell.sameCommand(item) }
        val subtitle = when {
            last != null -> listOfNotNull(last.state, last.time).joinToString(" · ")
            item.command == STATUS_CELL -> stringResource(R.string.book_status_info)
            item.command == CHANGES_CELL -> stringResource(R.string.book_stat_info)
            else -> ltr(item.command)
        }
        if (!home || last?.working != true) {
            BookLine(R.drawable.ic_save, item.title, subtitle, load = true) { pick(item) }
        }
    }
    if (home && recent.isNotEmpty()) {
        Text(stringResource(R.string.patch_history), style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            recent.forEach { past ->
                OutlinedButton({ revisit(past) }, enabled = !page.busy) {
                    Text(listOfNotNull(past.cell.title, past.time).joinToString(" · "), maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RunbookPage(
    page: BookPage, update: ((BookCell) -> BookCell) -> Unit = {}, event: (BookEvent) -> Unit = {},
    pick: (BookCell) -> Unit = {}, inspect: (BookCell) -> Unit = {}, project: (BookCell) -> Unit = {}, resume: (BookDraft) -> Unit = {},
    revisit: (BookResult) -> Unit = {},
) = BookPaper {
    val colors = MaterialTheme.colorScheme
    val cell = page.cell
    val phone = cell.guest == null
    val localRuns = page.projectRuns()
    val welcome = phone && localRuns.isEmpty() && page.projects.isEmpty() && page.saved.isEmpty() && page.drafts.isEmpty() &&
        page.result == null && cell.command.isEmpty() && !cell.showsArgument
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
                (suggestion.command in setOf(STATUS_CELL, CHANGES_CELL) && page.repositoryUnavailable()) ||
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
            if (!welcome && compact) BookIcon(if (phone) R.drawable.ic_terminal else R.drawable.ic_shell_plus,
                if (phone) R.string.book_shell else R.string.book_shell_here,
                modifier = Modifier.testTag("runbook-terminal")) { event(BookEvent.Shell) }
            else if (!welcome) Row(Modifier.testTag("runbook-terminal").heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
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
            val focusTask = !wide && (page.result != null || cell.command.isNotEmpty() || cell.showsArgument)
            val composeTask = focusTask && page.result == null
            var extraTasks by remember(focusTask, cell.scopeKey(), page.result?.session) { mutableStateOf(false) }
            LaunchedEffect(page.result?.session, cell.guest, cell.directory) { stream.scrollTo(0) }
            val suggestions: @Composable () -> Unit = {
                if (phone && !welcome) {
                    BookSection(R.string.book_linux)
                    BookLine(R.drawable.ic_environments, stringResource(R.string.book_workspace),
                        stringResource(R.string.book_workspace_info)) { event(BookEvent.Linux) }
                    BookLine(R.drawable.ic_guest_vm, stringResource(R.string.book_vm),
                        stringResource(R.string.book_vm_info)) { event(BookEvent.Vm) }
                }
                var showText by remember(cell.scopeKey()) { mutableStateOf(false) }
                if (phone) BookSection(R.string.book_examples)
                else TextButton({ showText = !showText }, contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Text(stringResource(R.string.book_examples))
                    Icon(painterResource(R.drawable.ic_chevron_down), null,
                        Modifier.size(18.dp).rotate(if (showText) 180f else 0f))
                }
                if (phone || showText) bookExamples().take(3).forEach { item ->
                    BookLine(R.drawable.ic_prompt, item.title, null, load = true, loaded = loaded(item)) {
                        pick(item.copy(guest = cell.guest, directory = cell.directory))
                    }
                }
            }
            val projects: @Composable () -> Unit = {
                if (page.projects.isNotEmpty()) {
                    BookSection(R.string.book_projects)
                    var expanded by remember(cell.guest, cell.directory) { mutableStateOf(false) }
                    page.projects.take(if (expanded) page.projects.size else 3).forEach { item ->
                        val path = if (item.guest == null) stringResource(R.string.book_permissions) else ltr(item.directory ?: "/root")
                        val unsaved = item.scopeKey() in page.paused
                        BookLine(if (unsaved) R.drawable.ic_edit else if (item.guest == null) R.drawable.ic_android else R.drawable.ic_files,
                            item.title, if (unsaved) stringResource(R.string.book_paused) + " · " + path else path) { project(item) }
                    }
                    if (page.projects.size > 3) TextButton({ expanded = !expanded }) {
                        Text(stringResource(if (expanded) R.string.book_fewer else R.string.book_more, page.projects.size))
                    }
                }
            }
            val tasks: @Composable () -> Unit = {
                if (!welcome) ProjectWork(page, localRuns, event, revisit, pick, ::loaded)
                if (phone && page.result == null && cell.command.isEmpty()) projects()
                if (!page.loaded) TextButton({ event(BookEvent.Library) }) { Text(stringResource(R.string.book_retry)) }
                if (welcome) {
                    LinuxEntry(event)
                    BookLine(R.drawable.ic_guest_vm, stringResource(R.string.book_vm),
                        stringResource(R.string.book_vm_info)) { event(BookEvent.Vm) }
                }
                if (checks.isNotEmpty()) BookSection(R.string.book_checks)
                checks.forEach { item ->
                    val glyph = when (item.command) {
                        "df -h ." -> R.drawable.ic_storage
                        PHONE_TOOLS, LINUX_TOOLS -> R.drawable.ic_tools
                        SYSTEM_CELL -> R.drawable.ic_android
                        STATUS_CELL -> R.drawable.ic_commands
                        CHANGES_CELL -> R.drawable.ic_edit
                        else -> R.drawable.ic_prompt
                    }
                    val sub = when (item.command) {
                        PHONE_TOOLS -> "sh · ls · grep · tar"
                        LINUX_TOOLS -> "Git · Python"
                        STATUS_CELL -> stringResource(R.string.book_status_info)
                        CHANGES_CELL -> stringResource(R.string.book_stat_info)
                        else -> ltr(item.command)
                    }
                    val direct = !page.edits && page.validGuest && !loaded(item)
                    BookLine(glyph, item.title, sub, load = true, loaded = loaded(item), review = direct) {
                        val next = item.copy(guest = cell.guest, directory = cell.directory)
                        if (direct) inspect(next) else pick(next)
                    }
                }
                if (!phone || page.result != null || cell.command.isNotEmpty()) projects()
                if (extraTasks || !compact || cell.command.isEmpty() || page.result != null) suggestions()
            }
            val otherTasks: @Composable () -> Unit = {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { extraTasks = !extraTasks },
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(if (extraTasks) R.string.patch_hide_tasks else R.string.patch_other_tasks),
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    Icon(painterResource(R.drawable.ic_chevron_down), null,
                        Modifier.size(18.dp).rotate(if (extraTasks) 180f else 0f))
                }
            }
            val related: @Composable () -> Unit = {
                val count = maxOf(page.keptCount, page.previous.size + if (page.result == null) 0 else 1)
                if (page.heldCount > 0 || count > 0) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (page.heldCount > 0 && page.result?.fileHandoff != true) TextButton({ event(BookEvent.Release) }) {
                        Text(stringResource(R.string.book_release, page.heldCount))
                    }
                    if (count > 0) TextButton({ event(BookEvent.Held) }) {
                        Text(stringResource(R.string.book_history, count))
                    }
                }
                if (page.drafts.isNotEmpty()) {
                    BookSection(R.string.book_drafts)
                    page.drafts.forEach { edit ->
                        val verb = if (edit.recovery) R.string.book_recover else if (edit.ready) R.string.book_finish_file else R.string.book_resume_edit
                        val wait = edit.waiting?.takeUnless { edit.ready }?.let { count ->
                            if (count == 0) stringResource(R.string.patch_checking)
                            else stringResource(R.string.patch_review_pending, count)
                        }
                        val label = if (edit.waiting == null) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        Column(label) {
                            BookLine(if (edit.recovery) R.drawable.ic_restore else R.drawable.ic_edit, stringResource(verb),
                                listOfNotNull(edit.workspace, edit.filename?.let { ltr(it) }, wait).joinToString(" · ")) { resume(edit) }
                        }
                    }
                }
            }
            val log: @Composable () -> Unit = {
                if (welcome) OpenAndroidShell(event)
                else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { WorkingFolder(page, event, compact) }
                    if (compact && !phone && page.validGuest) {
                        BookIcon(R.drawable.ic_files, R.string.files_label) { event(BookEvent.Files) }
                        BookIcon(R.drawable.ic_package_cube, R.string.packages_title) { event(BookEvent.Packages) }
                    }
                }
                if (!phone && page.validGuest) {
                    if (!compact) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton({ event(BookEvent.Files) }) {
                            Icon(painterResource(R.drawable.ic_files), null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.files_label))
                        }
                        FilledTonalButton({ event(BookEvent.Packages) }) {
                            Icon(painterResource(R.drawable.ic_package_cube), null, Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.packages_title))
                        }
                    }
                    if (page.occupied && page.result?.fileHandoff != true) TextButton({ event(BookEvent.Owners) }, contentPadding = PaddingValues(0.dp)) {
                        Text(stringResource(R.string.book_occupied), Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall)
                        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp))
                    }
                }
                page.result?.let { result ->
                    key(result.session) {
                        LogEntry(result, event, if (page.edits) pick else inspect,
                            previous = cell.command != result.cell.command || cell.argument != result.cell.argument)
                    }
                }
                if (!composeTask) related()
                if (!wide && !composeTask) {
                    if (focusTask) {
                        val trail = page.checkTrail()
                        if (trail.isNotEmpty()) {
                            Text(stringResource(R.string.patch_history), style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                trail.forEach { past ->
                                    val title = stringResource(when (past.cell.command) {
                                        STATUS_CELL -> R.string.patch_status
                                        CHANGES_CELL -> R.string.patch_summary
                                        else -> R.string.patch_diff
                                    })
                                    OutlinedButton({ revisit(past) }, enabled = !page.busy) {
                                        Text(listOfNotNull(title, past.time).joinToString(" · "))
                                    }
                                }
                            }
                        }
                        otherTasks()
                    }
                    if (!focusTask || extraTasks) tasks()
                }
                Spacer(Modifier.height(10.dp))
            }
            val margin = if (maxWidth < 350.dp) 14.dp else 22.dp
            val space = if (compact) 2.dp else 12.dp
            val editorLimit = maxHeight * .58f
            // IME insets can move a small display across the 280dp
            // breakpoint. Keep one composition for the field, edit state
            // and focus owner; only move the scrolling boundary.
            val shortScroll = rememberScrollState()
            val editorScroll = rememberScrollState()
            LaunchedEffect(page.result?.session, cell.guest, cell.directory) {
                shortScroll.scrollTo(0)
                editorScroll.scrollTo(0)
            }
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight().then(
                    if (tiny || composeTask) Modifier.verticalScroll(shortScroll) else Modifier
                )) {
                    // Keep the focused task and its script together. A long stream
                    // still scrolls above the same editor when the keyboard opens.
                    val area = if (tiny || composeTask) Modifier else Modifier.weight(1f)
                        .verticalScroll(stream)
                    Column(Modifier.fillMaxWidth().then(area).padding(horizontal = margin, vertical = space)) { log() }
                    HorizontalDivider(color = colors.outlineVariant)
                    val inputArea = if (tiny || composeTask) Modifier else Modifier.heightIn(max = editorLimit).verticalScroll(editorScroll)
                    Column(Modifier.fillMaxWidth().then(inputArea)) {
                        BookComposer(page, update, event, composeTask)
                    }
                    if (composeTask) Column(Modifier.fillMaxWidth().padding(horizontal = margin)) {
                        related()
                        otherTasks()
                        if (extraTasks) tasks()
                    }
                }
                if (wide) {
                    VerticalDivider(color = colors.outlineVariant)
                    Column(Modifier.width(304.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 10.dp)) { tasks() }
                }
            }
        }
    }
}
