// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import java.util.UUID
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

/** The only persisted state is a recipe the user explicitly chose to save.
 * Inputs and the run ledger live only in this Activity's ViewModel. */
/** A short-lived navigation reference, never a saved screen parameter or
 * automatic retry. The exact failed session, guest and editor must still match. */
internal class GitInstallReturn(
    val route: Screen.Packages, private val generation: String, private val ticket: Any,
    private val origin: String, private val task: BookCell,
) {
    fun matches(screen: Screen, owner: String, state: RunbookState): Boolean =
        screen === route && owner == generation && route.environmentId == task.guest && task.guest != null &&
            route.query == "git" && state.editorTicket === ticket && state.cell == task && !state.changed &&
            (state.current == origin || state.current == null && state.cells[origin] == null)
    override fun toString() = "GitInstallReturn(redacted)"
}

internal class RunbookState {
    var gitReturn by mutableStateOf<GitInstallReturn?>(null)
    var cell by mutableStateOf<BookCell?>(null)
    var editorTicket by mutableStateOf(Any())
        private set
    var changed by mutableStateOf(false)
    var current by mutableStateOf<String?>(null)
    val cells = mutableStateMapOf<String, BookCell>()
    val started = mutableStateMapOf<String, Long>()
    val shelf = ResultShelf()
    private val retiring = mutableStateMapOf<String, BookCell>()
    // A workspace change is navigation, not a request to run the previous
    // project's command or transfer its input. Keep unfinished work in memory.
    private class Paused(val value: BookCell, val result: String?)
    private val paused = mutableStateMapOf<BookScope, Paused>()
    val drafts: Set<BookScope> get() = paused.keys.toSet()
    fun pending(target: BookCell): Boolean =
        if (cell?.scopeKey() == target.scopeKey()) changed && cell != target else target.scopeKey() in paused

    /** Do not evict a private draft to open another workspace. An existing
     * draft can always trade places with the foreground one, even at capacity. */
    fun switchProject(target: BookCell): Boolean {
        val key = target.scopeKey()
        // Reject an Android request that still carries a guest directory,
        // before comparing normalized keys (all Android scopes map to null).
        if (!validProjectFolder(target.guest, target.directory ?: key.directory)) return false
        val original = cell
        if (original?.scopeKey() == key) return true
        val returning = paused[key]
        if (changed && original != null && returning == null && paused.size >= SESSION_LIMIT) return false
        paused.remove(key)
        if (changed && original != null) paused[original.scopeKey()] = Paused(original, current)
        if (returning == null) load(BookCell(target.title, guest = target.guest, directory = target.directory))
        else {
            load(returning.value, returning.result?.takeIf { it in cells })
            changed = true
        }
        return true
    }

    fun choose(target: BookCell, result: String?, draft: Boolean = false): Boolean {
        if (!switchProject(target)) return false
        load(target, result)
        changed = draft
        return true
    }

    fun keepConsole(id: String) { retiring.remove(id) }
    fun requestedReceipt(id: String, value: BookCell): Boolean = retiring[id] == value

    fun load(value: BookCell, result: String? = null) {
        editorTicket = Any()
        gitReturn = null
        cell = value
        current = result
        changed = false
    }

    fun edit(value: BookCell) {
        if (cell == value) return
        cell = value
        changed = true
    }

    /** Apply only the changed field to the newest draft. Neither a stale
     * editor nor another field updated in this frame can replace the draft. */
    fun editField(ticket: Any, empty: BookCell, delta: (BookCell) -> BookCell) {
        if (ticket !== editorTicket) return
        val latest = cell ?: empty
        val next = delta(latest)
        if (next.scopeKey() == latest.scopeKey() && next != latest) edit(next)
    }

    fun record(session: String, item: BookCell, textOnly: Boolean = false) {
        if (textOnly && item.canFinishAsText()) retiring[session] = item
        started[session] = System.currentTimeMillis()
        cells[session] = item
        load(item, session)
    }

    fun retain(ids: Set<String>) {
        retiring.keys.toList().forEach { if (it !in ids) retiring.remove(it) }
        cells.keys.toList().forEach { if (it !in ids && shelf[it] == null) cells.remove(it) }
        started.keys.toList().forEach { if (it !in ids && shelf[it] == null) started.remove(it) }
        if (current !in ids && current?.let { shelf[it] } == null) current = null
    }
}

internal sealed interface BookPrompt {
    class Release(
        val tasks: List<HeldResult>, val target: String, val openFiles: Boolean = false, val openLine: Boolean = false,
    ) : BookPrompt {
        val spot = tasks.singleOrNull()?.takeIf { openFiles && !it.truncated && it.exit == 0 }
            ?.let { PatchSpot.from(it.cell, it.text) }
    }
    data class DiscardReceipt(val task: HeldResult) : BookPrompt
    class Review(
        val value: BookCell, val target: String, val epoch: Long,
        val canRetain: Boolean = false, val source: BookCell = value,
        private val fromCheck: Boolean = false,
    ) : BookPrompt {
        // Matching a script string does not make a user edit a built-in.
        val keepByDefault get() = fromCheck && canRetain && value.directCheck() && value.canFinishAsText()
        /** A shortcut never retargets a command, carries user input, or
         * bypasses a dirty draft. Recheck on approval and after async setup. */
        fun matches(active: BookCell, dirty: Boolean): Boolean =
            source == active && value.scopeKey() == source.scopeKey() && !value.rejected &&
                validCell(value.command) && validCellArgument(value.argument) &&
                (value == source || (!dirty && value.directCheck()))
    }
    data class Replace(val value: BookCell, val result: String?, val draft: Boolean = false) : BookPrompt
    data class Remove(val item: Recipe) : BookPrompt
    class Chain(val text: String) : BookPrompt
    data object Held : BookPrompt
    data object Target : BookPrompt
    data object Library : BookPrompt
    data object Save : BookPrompt
}

@Composable
private fun readRun(owner: TerminalSession, cell: BookCell, time: Long?, visible: Boolean): BookResult {
    val status by owner.status.collectAsStateWithLifecycle()
    val working = status == SessionStatus.Starting || status == SessionStatus.Running
    val observed = if (visible && working) owner.noteOutput?.collectAsStateWithLifecycle()?.value else null
    val preview = if (working || !visible) observed else owner.finalNotePreview()
    val text = preview?.text.orEmpty().trimEnd('\r', '\n')
    val truncated = preview?.truncated == true
    val code = (status as? SessionStatus.Exited)?.code
    val state = when {
        code == 0 -> stringResource(R.string.book_success)
        code != null -> stringResource(R.string.book_failed, code)
        status == SessionStatus.Starting -> stringResource(R.string.book_waiting)
        status == SessionStatus.Running -> stringResource(R.string.book_live)
        status is SessionStatus.Failed -> stringResource(R.string.book_failed_start)
        else -> stringResource(R.string.book_finished)
    }
    val clock = remember(time) { time?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } }
    return BookResult(owner.id, cell, state, text, working, code == 0,
        !truncated && code == 0 && text.isNotBlank() && validCellArgument(text), truncated, code, clock)
}

internal fun Recipe.asCell() = BookCell(title, command, guest = guest, directory = directory,
    showsArgument = command.contains("\$1") || command.contains("\${1}"))

/** The owner may open Files or Packages while a reviewed check is finishing.
 * Watch only explicitly opted-in jobs, never the active page or every shell. */
@Composable
internal fun ReceiptEffect(
    state: RunbookState, service: TerminalService?, controller: WorkspaceController, sessions: List<TerminalSession>,
) {
    if (service == null) return
    for (owner in sessions) {
        val item = state.cells[owner.id] ?: continue
        if (!state.requestedReceipt(owner.id, item)) continue
        key(owner) {
            val status by owner.status.collectAsStateWithLifecycle()
            LaunchedEffect(service, controller.service, status, item) {
                if (status !is SessionStatus.Exited || controller.service !== service ||
                    controller.session(owner.id) !== owner || !state.requestedReceipt(owner.id, item)) return@LaunchedEffect
                state.keepConsole(owner.id)
                if (controller.navigator.current == Screen.Terminal && controller.selectedId == owner.id) return@LaunchedEffect
                val receipt = terminalReceipt(owner, item) ?: return@LaunchedEffect
                if (!receipt.truncated && state.shelf.place(listOf(receipt))) controller.close(owner)
            }
        }
    }
}

@Composable
internal fun Runbook(
    service: TerminalService, workspace: WorkspaceState, controller: WorkspaceController,
    preferences: Preferences, openTools: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state = workspace.runbook
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val guests by service.environments.environments.collectAsStateWithLifecycle()
    val library = remember(context) { RecipeLibrary(context) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var prompt by remember(service) { mutableStateOf<BookPrompt?>(null) }
    var writeRequest by remember(service) { mutableIntStateOf(0) }
    var launching by remember(service) { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<List<Recipe>>(emptyList()) }
    var loaded by remember { mutableStateOf<Boolean?>(null) }
    val name = stringResource(R.string.book_new_title)
    val phone = stringResource(R.string.book_phone)
    val example = BookCell(name)
    val cell = state.cell ?: example
    val guest = guests.firstOrNull { it.id == cell.guest && it.ready }
    val target = if (cell.guest == null) phone else guest?.let { bookGuestLabel(it, guests) + " · PRoot · " + ltr(cell.directory ?: "/root") }
        ?: stringResource(R.string.book_missing)
    val liveRuns = sessions.asReversed().mapNotNull { owner ->
        if (state.shelf[owner.id] != null) return@mapNotNull null
        val original = state.cells[owner.id]
        if (original != null && owner.noteOutput != null) key(owner.id) { readRun(owner, original, state.started[owner.id], owner.id == state.current) } else null
    }
    val receipts = state.shelf.released().map { receipt ->
        val entered = state.started[receipt.session]
        val time = remember(entered) { entered?.let { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) } }
        val success = receipt.exit == 0
        val label = if (success) stringResource(R.string.book_success) else stringResource(R.string.book_failed, receipt.exit)
        val reuse = !receipt.truncated && success && receipt.text.isNotBlank() && validCellArgument(receipt.text)
        BookResult(receipt.session, receipt.cell, label, receipt.text, false, success, reuse,
            receipt.truncated, receipt.exit, time, released = true)
    }
    val runs = (liveRuns + receipts).sortedByDescending { state.started[it.session] ?: 0L }
    val result = runs.firstOrNull { it.session == state.current && it.cell.scopeKey() == cell.scopeKey() }
    val phoneTitle = stringResource(R.string.android_shell)
    val workspaceName = guest?.let { bookGuestLabel(it, guests, verifyId = false) } ?: if (cell.guest == null) phoneTitle else stringResource(R.string.book_missing)
    fun sameProject(value: BookCell) = value.guest == cell.guest &&
        (value.directory ?: "/root") == (cell.directory ?: "/root")
    val candidates = liveRuns.filter { it.exitCode != null && sameProject(it.cell) &&
        sessions.any { owner -> owner.id == it.session && !owner.archived } }.take(state.shelf.available)
    val progress by service.environments.progress.collectAsStateWithLifecycle()
    val drafts = guests.filter { it.ready }.mapNotNull { env ->
        val draft = workspace.draft(env.id)
        val needsAttention = when (draft.recovery?.phase) {
            RecoveryPhase.Found, RecoveryPhase.Opening, RecoveryPhase.Available,
            RecoveryPhase.Unreadable, RecoveryPhase.RemoveFailed -> true
            else -> false
        }
        if (needsAttention || draft.dirty) BookDraft(env.id, bookGuestLabel(env, guests, false), needsAttention,
            draft.path?.substringAfterLast('/')?.takeIf(::validCellArgument),
            ready = !needsAttention && progress.isEmpty() && sessions.none { it.environmentId == env.id } &&
                draft.dirty && !draft.files.conflict && draft.files.review == null &&
                draft.files.running == null && draft.files.androidCopy == null, identity = draft.files.editorIdentity,
            waiting = if (!needsAttention && draft.files.reviewPinned)
                sessions.count { it.environmentId == env.id } else null)
        else null
    }.sortedByDescending { it.waiting != null }
    val draftScopes = state.drafts
    val recentProjects = (draftScopes.map { BookCell(name, guest = it.guest, directory = it.directory) } +
        runs.map { it.cell } + saved.map { it.asCell() } +
        guests.filter { it.ready }.map { BookCell(bookGuestLabel(it, guests), guest = it.id, directory = "/root") } +
        BookCell(phoneTitle)).distinctBy { it.guest to (it.directory ?: "/root") }
        .filterNot(::sameProject).mapNotNull { item ->
            val project = if (item.guest == null) phoneTitle else guests.firstOrNull { it.id == item.guest && it.ready }?.let { bookGuestLabel(it, guests, verifyId = false) }
            val label = project ?: resources.getString(R.string.book_missing).takeIf { item.scopeKey() in draftScopes }
            label?.let { BookCell(it, guest = item.guest, directory = item.directory) }
        }
    val snippets = remember(preferences.snippets) { preferences.snippetList }
    val active = controller.navigator.current == Screen.Runbook && controller.service === service
    val correct = cell.guest == null || guest != null
    val valid = !cell.rejected && validCell(cell.command) && validCellArgument(cell.argument)
    val duplicate = liveRuns.firstOrNull { it.working && it.cell.sameCommand(cell) }
    val soleOwner = guest?.let { env -> sessions.singleOrNull { it.environmentId == env.id }?.id }
    val offerFiles = result != null && result.canHandOffToFiles(soleOwner, state.shelf.available > 0) &&
        !state.changed && result.cell == cell && result in candidates && guest != null &&
        workspace.draft(guest.id).canAcceptBookFolder(cell.directory, progress.isNotEmpty())
    val page = BookPage(cell, target, if (offerFiles) result.copy(fileHandoff = true) else result,
        edits = state.changed, focusCommand = writeRequest, canRun = active && valid && correct, busy = launching, loaded = loaded != false, saved = saved.map { it.asCell() }.filter(::sameProject),
        previous = runs.filter { it.session != result?.session }, validGuest = correct,
        workspace = workspaceName, projects = recentProjects, paused = draftScopes, hasSaved = saved.isNotEmpty() || snippets.isNotEmpty(),
        occupied = guest != null && sessions.any { it.environmentId == guest.id },
        heldCount = candidates.size, drafts = drafts, keptCount = receipts.size, duplicate = duplicate != null,
        invalidText = cell.command.isNotBlank() && !valid)
    LaunchedEffect(loaded) {
        if (loaded == null) {
            try {
                saved = withContext(Dispatchers.IO) { library.read() }
                loaded = true
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { loaded = false }
        }
    }

    fun visible() = controller.navigator.current == Screen.Runbook && controller.service === service &&
        controller.overlay == null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun problem(reason: Int = R.string.book_run_error) { controller.error = resources.getString(reason) }
    fun change(item: BookCell, session: String? = null) {
        if (!visible()) return
        keyboard?.hide()
        val next = if (item.command.isEmpty() && item.title != name) item.copy(title = name) else item
        val chained = prompt is BookPrompt.Chain
        if (state.pending(next)) prompt = BookPrompt.Replace(next, session, chained)
        else {
            if (!state.choose(next, session, draft = chained)) problem(R.string.book_draft_limit)
            prompt = null
        }
    }
    fun switch(id: String?, path: String?) {
        if (!visible() || writing || launching) return
        val destination = BookCell(name, guest = id, directory = path)
        if (id != null && destination.scopeKey() !in state.drafts &&
            service.environments.environments.value.none { it.id == id && it.ready }) {
            problem(R.string.book_missing)
        } else if (!state.switchProject(destination)) problem(R.string.book_draft_limit)
        else keyboard?.hide()
        prompt = null
    }
    fun store(item: Recipe, delete: Boolean) {
        if (!visible() || writing || loaded != true) return
        writing = true
        scope.launch {
            try {
                saved = withContext(Dispatchers.IO) { if (delete) library.remove(item) else library.save(item) }
                if (!delete && state.cell == cell) {
                    state.cell = cell.copy(title = item.title)
                    state.changed = cell.argument.isNotEmpty()
                }
                prompt = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { prompt = null; problem(R.string.book_error) }
            finally { writing = false }
        }
    }
    fun inspectCheck(next: BookCell) {
        if (!visible() || launching || writing || prompt != null || !correct ||
            next.scopeKey() != cell.scopeKey() || !next.directCheck()) return
        keyboard?.hide()
        val duplicateCheck = liveRuns.firstOrNull { it.working && it.cell.sameCommand(next) }
        if (duplicateCheck != null) change(duplicateCheck.cell, duplicateCheck.session)
        else if (state.changed || (state.cell ?: example) != cell) change(next)
        else prompt = BookPrompt.Review(next, target, service.launchGeneration,
            next.canFinishAsText() && state.shelf.available > 0, source = cell, fromCheck = true)
    }
    fun run(review: BookPrompt.Review, textOnly: Boolean) {
        if (!visible() || launching || prompt !== review) return
        prompt = null
        val job = review.value
        if (!review.matches(state.cell ?: example, state.changed) || review.target != target || !correct ||
            liveRuns.any { it.working && it.cell.sameCommand(job) } ||
            review.epoch != service.launchGeneration || sessions.size >= SESSION_LIMIT) {
            if (sessions.size >= SESSION_LIMIT) {
                controller.error = resources.getString(R.string.session_limit_reached, SESSION_LIMIT)
                controller.drawerRequests++
            } else problem()
            return
        }
        launching = true
        scope.launch {
            try {
                runNotebookCell(context, service, job.guest, job.directory, job.command, job.argument,
                    onCreated = { owner -> state.record(owner.id, review.value, review.canRetain && textOnly) }) {
                    visible() && review.epoch == service.launchGeneration &&
                        review.matches(state.cell ?: example, state.changed)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: io.github.aqsama.fandroidterminal.sessions.SessionManager.DuplicateTask) { problem(R.string.book_duplicate) }
            catch (_: Exception) { problem() }
            finally { launching = false }
        }
    }
    fun finishTasks(dialog: BookPrompt.Release) {
        if (!visible() || prompt !== dialog) return
        prompt = null
        if (target != dialog.target || !correct) { problem(); return }
        // Check every original ID again at consent. Never close a newly arrived
        // session or a still-running, newly archived or unrelated process.
        val owners = dialog.tasks.map { task ->
            val owner = controller.session(task.session)
            val fresh = owner?.let { terminalReceipt(it, task.cell) }
            if (owner == null || state.cells[task.session] != task.cell || !sameProject(task.cell) ||
                fresh == null || fresh.exit != task.exit || fresh.text != task.text ||
                fresh.truncated != task.truncated) { problem(R.string.book_closed); return }
            owner
        }
        if (dialog.openFiles) {
            val original = owners.singleOrNull()
            val only = service.sessions.sessions.value.singleOrNull { it.environmentId == guest?.id }
            if (!offerFiles || original == null || original !== only ||
                original.id != state.current || dialog.tasks.single().truncated ||
                state.changed || state.cell != dialog.tasks.single().cell ||
                !workspace.draft(guest.id).canAcceptBookFolder(cell.directory, service.environments.progress.value.isNotEmpty())) {
                problem(R.string.book_closed)
                return
            }
        }
        if (!state.shelf.place(dialog.tasks)) { problem(); return }
        owners.forEach(controller::close)
        // Files independently enforces its lease. An arriving shell or active
        // operation can still make it read-only; this shortcut never writes.
        if (dialog.openFiles && guest != null) openBookFiles(controller, workspace, service, guest.id, cell.directory,
            dialog.spot, openLine = dialog.openLine)
    }
    fun event(action: BookEvent) {
        if (!visible() || launching || writing) return
        keyboard?.hide()
        val owner = result?.let { controller.session(it.session) }
        when (action) {
            BookEvent.Tools -> openTools()
            BookEvent.New -> {
                change(BookCell(name, guest = cell.guest, directory = cell.directory))
                if (prompt == null && state.cell?.command == "") writeRequest++
            }
            BookEvent.Shell -> {
                if (!correct) prompt = BookPrompt.Target
                else openBookShell(controller, cell.guest, cell.directory)
            }
            BookEvent.Save -> if (loaded == true) prompt = BookPrompt.Save else { loaded = null; problem(R.string.book_error) }
            BookEvent.Target -> prompt = BookPrompt.Target
            BookEvent.Run -> if (valid && correct) {
                if (duplicate != null) change(duplicate.cell, duplicate.session)
                else prompt = BookPrompt.Review(cell, target, service.launchGeneration,
                    cell.canFinishAsText() && state.shelf.available > 0)
            }
            BookEvent.Owners -> if (guest != null) controller.overlay = Overlay.Owners(guest.id)
            BookEvent.Library -> if (loaded == false) loaded = null else prompt = BookPrompt.Library
            BookEvent.Console -> if (owner != null) {
                state.keepConsole(owner.id)
                controller.select(owner)
            } else problem(R.string.book_closed)
            BookEvent.Held -> if (runs.isNotEmpty()) prompt = BookPrompt.Held
            BookEvent.Release -> {
                val list = candidates.mapNotNull { job ->
                    controller.session(job.session)?.let { terminalReceipt(it, job.cell) }
                }
                if (list.isNotEmpty()) prompt = BookPrompt.Release(list, target) else problem(R.string.book_closed)
            }
            BookEvent.ClearResult -> {
                val held = result?.session?.let { state.shelf[it] }
                if (held != null) prompt = BookPrompt.DiscardReceipt(held)
                else if (owner != null) controller.overlay = Overlay.Close(owner.id)
            }
            BookEvent.Copy -> if (result != null && result.output.isNotEmpty()) {
                try {
                    val clip = ClipData.newPlainText(resources.getString(R.string.book_result), result.output)
                    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                        ?: problem(R.string.book_copy_error)
                } catch (_: Exception) { problem(R.string.book_copy_error) }
            }
            BookEvent.PasteResult -> if (result?.canReuse == true) prompt = BookPrompt.Chain(result.output)
            BookEvent.ReviewFiles, BookEvent.ReviewLine -> {
                val receipt = if (offerFiles && owner != null) terminalReceipt(owner, result.cell) else null
                if (receipt != null && !receipt.truncated && receipt.exit == 0)
                    prompt = BookPrompt.Release(listOf(receipt), target, openFiles = true, openLine = action == BookEvent.ReviewLine)
                else problem(R.string.book_closed)
            }
            BookEvent.Files -> if (guest != null) {
                openBookFiles(controller, workspace, service, guest.id, cell.directory)
            }
            BookEvent.FindGit -> if (guest != null && result?.nextStep() == ProjectStep.FindGit) {
                val route = Screen.Packages(guest.id, "git")
                state.gitReturn = if (!state.changed && state.cell == result.cell && result.cell.directCheck())
                    GitInstallReturn(route, service.sessions.generation, state.editorTicket, result.session, result.cell)
                else null
                controller.navigator.push(route)
            }
            BookEvent.Packages -> if (guest != null) controller.navigator.push(Screen.Packages(guest.id))
            BookEvent.Linux -> { prompt = null; controller.navigator.push(Screen.Environments) }
            BookEvent.Vm -> { prompt = null; controller.navigator.push(Screen.Unkernel) }
        }
    }

    val ticket = state.editorTicket
    RunbookPage(page, update = { delta ->
        if (!launching && !writing && visible() && prompt == null) state.editField(ticket, example, delta)
    }, event = ::event,
        pick = { change(it) }, inspect = ::inspectCheck, project = { switch(it.guest, it.directory) },
        revisit = { past ->
            if (visible() && !launching && !writing && prompt == null && state.editorTicket === ticket &&
                (past in page.checkTrail() || past in page.projectRuns()) &&
                past.cell.scopeKey() == cell.scopeKey() && state.cells[past.session] == past.cell &&
                (state.shelf[past.session] != null || controller.session(past.session) != null)) {
                change(past.cell, past.session)
            }
        },
        resume = { item ->
            if (visible() && !launching && !writing && item in drafts &&
                service.environments.environments.value.any { it.ready && it.id == item.guest } &&
                item.prepare(workspace.draft(item.guest))) {
                keyboard?.hide()
                val resumed = workspace.draft(item.guest)
                resumed.files.reviewPinned = false
                workspace.returnPoint?.takeIf { it.draftFor(workspace) === resumed }?.let(workspace::clearReturn)
                controller.navigator.push(Screen.Files(item.guest))
            }
        })
    val modal = prompt
    if (modal != null && active) BookPaperDialog(modal, cell, guests, saved, writing, ::event,
        dismiss = { if (!writing) prompt = null }, snippets = snippets,
        receipts = runs, revisit = { change(it.cell, it.session) },
        removeHeld = { id -> state.shelf[id]?.let { prompt = BookPrompt.DiscardReceipt(it) } },
        target = ::switch,
        approve = ::run, pick = { change(it) }, release = ::finishTasks,
        discard = { approval ->
            if (visible() && prompt === approval) {
                prompt = null
                val savedTask = approval.task
                if (state.shelf.remove(savedTask)) {
                    state.cells.remove(savedTask.session)
                    state.started.remove(savedTask.session)
                    if (state.current == savedTask.session) state.current = null
                }
            }
        },
        accept = { if (visible() && prompt === it) {
            if (!state.choose(it.value, it.result, draft = it.draft)) problem(R.string.book_draft_limit)
            else if (it.value.command.isEmpty() && it.result == null) writeRequest++
            prompt = null
        } },
        save = { title -> store(Recipe(UUID.randomUUID().toString(), title, cell.guest, cell.directory, cell.command), false) },
        remove = { prompt = BookPrompt.Remove(it) }, erase = { store(it, true) })
}
