// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.net.Uri
import androidx.compose.runtime.*
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles.Entry
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import kotlinx.coroutines.CancellationException
import java.nio.file.Files

internal enum class FileCommand(val title: Int) {
    Menu(R.string.file_actions_a11y), Go(R.string.go_to_folder), Folder(R.string.new_folder),
    New(R.string.new_text_file), Import(R.string.import_file), Move(R.string.rename_move),
    Copy(R.string.copy_label), Delete(R.string.delete_label), Discard(R.string.discard_edits),
    SaveCopy(R.string.ff_save_copy),
}

internal enum class GuestLink { Checking, File, Folder, Unavailable }

internal class FileForm(
    val command: FileCommand,
    val path: String,
    val entry: Entry? = null,
    val uri: Uri? = null,
) {
    var link by mutableStateOf(GuestLink.Checking)
    var replace by mutableStateOf(false)
    var input by mutableStateOf(when (command) {
        FileCommand.Move, FileCommand.Go -> path
        FileCommand.Copy, FileCommand.SaveCopy -> "$path.copy"
        else -> ""
    })
}

internal data class FilePicker(
    val id: String, val generation: String, val epoch: Long, val path: String,
    val entry: Entry? = null, val external: Boolean = false,
) {
    fun matches(service: TerminalService, guest: String) =
        id == guest && generation == service.sessions.generation && epoch == service.launchGeneration
}

/** A navigation hint only, never a snapshot or permission to modify files. */
internal data class LiveFilesLocation(val guest: String, val generation: String, val path: String, val preview: Boolean)

/** Retained by the same per-guest ViewModel draft. No Activity, service, open descriptors,
 * callbacks, file listing, or sensitive saved-state bundle are held here. */
internal class GuestFilesState {
    var canonical: String? = null
    var editorIdentity by mutableStateOf(Any())
    var conflict by mutableStateOf(false)
    var review by mutableStateOf<DraftReview?>(null)
    var mergeUndo by mutableStateOf<DraftMergeUndo?>(null)
    var androidCopy by mutableStateOf<LiveDraftAndroidCopy?>(null)
    var androidCopyFeedback by mutableStateOf<Int?>(null)
    var reviewPinned by mutableStateOf(false)
    var spot by mutableStateOf<PatchSpot?>(null)
    var reviewedFolder by mutableStateOf<String?>(null)
    var page by mutableIntStateOf(0)
    var offset = 0
    var running by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
    var problem by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var form by mutableStateOf<FileForm?>(null)
    var details by mutableStateOf<String?>(null)
    var usage by mutableStateOf<Pair<Long, Long>?>(null)
    var picker by mutableStateOf<FilePicker?>(null)
    var ticket = 0

    private var liveLocation by mutableStateOf<LiveFilesLocation?>(null)
    var draftProof: Any? = null
    private var editorProof by mutableStateOf<Any?>(null)
    var liveEditorRequest by mutableStateOf<Any?>(null)
        private set
    val canRequestLiveEditor: Boolean get() = editorProof != null && liveEditorRequest == null

    fun liveLocation(guest: String, generation: String, home: String): LiveFilesLocation =
        liveLocation?.takeIf { it.guest == guest && it.generation == generation }
            ?: LiveFilesLocation(guest, generation, home.takeIf { it.startsWith('/') && it.length < 4096 } ?: "/root", false)

    fun openLive(location: LiveFilesLocation) {
        require(location.path.startsWith('/') && location.path.length < 4096)
        if (liveLocation == location) return
        liveLocation = location
        draftProof = null
        revokeLiveReview()
    }

    fun isLivePreview(location: LiveFilesLocation) = location.preview && liveLocation == location

    /** [proof] carries no contents. Each fresh service read and visible pane uses a new identity. */
    fun publishLiveEditor(location: LiveFilesLocation, proof: Any, available: Boolean) {
        if (available && isLivePreview(location)) {
            if (editorProof !== proof) {
                revokeLiveReview()
                editorProof = proof
            }
        } else revokeLiveEditor(proof)
    }

    fun requestLiveEditor(): Boolean {
        if (!canRequestLiveEditor) return false
        liveEditorRequest = editorProof
        return true
    }

    fun takeLiveEditorRequest(location: LiveFilesLocation, proof: Any): Boolean {
        if (liveEditorRequest !== proof) return false
        liveEditorRequest = null
        return editorProof === proof && isLivePreview(location)
    }

    fun revokeLiveEditor(proof: Any) {
        if (editorProof === proof) revokeLiveReview()
    }

    fun revokeLiveReview() {
        editorProof = null
        liveEditorRequest = null
    }

    var browsingLiveWithDraft by mutableStateOf(false)

    fun clearFeedback() {
        problem = null
        notice = null
    }

    fun reset() {
        ticket++
        running = null
        canonical = null
        resetEditorIdentity()
        page = 0
        offset = 0
        form = null
        details = null
        usage = null
        picker = null
        liveLocation = null
        draftProof = null
        revokeLiveReview()
        browsingLiveWithDraft = false
        reviewedFolder = null
        clearFeedback()
    }

    fun resetEditorIdentity() {
        reviewPinned = false
        mergeUndo = null
        spot = null
        editorIdentity = Any()
        androidCopy = null
        androidCopyFeedback = null
        conflict = false
        review = null
    }
}

/** Service admission is the only entry to writable guest files, also for reads and picker results. */
internal class GuestFileWork(
    val service: TerminalService,
    val id: String,
    val draft: EditorDraft,
) {
    val state get() = draft.files
    private val app = service.applicationContext
    private val generation = service.sessions.generation

    fun submit(
        label: Int,
        reload: Boolean = false,
        success: Int? = null,
        completed: () -> Unit = {},
        originalDraft: Boolean = false,
        work: (GuestFiles) -> Unit,
    ) {
        if (state.running != null) return
        val current = ++state.ticket
        val stage = app.getString(label)
        state.clearFeedback()
        state.running = stage
        fun finish(failure: Exception?) {
            if (current != state.ticket || generation != service.sessions.generation) return
            state.running = null
            if (reload) state.revision++ // even a cancelled recursive delete may have changed the list
            when (failure) {
                null -> {
                    state.notice = success?.let { app.getString(it) }
                    completed()
                }
                is CancellationException -> state.problem = app.getString(R.string.operation_cancelled)
                is GuestFileChanged -> {
                    if (originalDraft && draft.path != null) state.conflict = true
                    state.problem = app.getString(when {
                        state.form?.command == FileCommand.SaveCopy -> R.string.conflict_name_taken
                        originalDraft && !reload -> R.string.conflict_unavailable
                        originalDraft -> R.string.conflict_detected
                        else -> R.string.ff_changed
                    })
                }
                else -> state.problem = failure.message ?: app.getString(R.string.boundary_failed)
            }
        }
        try {
            service.environments.fileOperation(id, service.sessions, stage, ::finish, work)
        } catch (failure: Exception) {
            finish(failure)
        }
    }

    fun navigate(path: String) {
        state.reviewedFolder = null
        state.spot = null
        state.clearFeedback()
        draft.directory = path.trimEnd('/').ifEmpty { "/" }
        state.revision++
    }

    fun closeEditor() {
        if (state.running != null || state.androidCopy != null) return
        draft.recovery?.forget()
        draft.path = null
        draft.baseline = ""
        draft.text = ""
        state.canonical = null
        state.resetEditorIdentity()
        state.form = null
        state.clearFeedback()
        state.revision++
    }

    fun compareDraft() = readVersion(replace = false)
    fun reloadDraft() = readVersion(replace = true)

    private fun readVersion(replace: Boolean) {
        if (state.androidCopy != null || state.form != null || draft.path == null) return
        val source = DraftSnapshot(draft)
        val shown = state.review
        lateinit var result: DraftReview
        submit(R.string.ff_opening, completed = {
            val loaded = source.finishRead(draft, result, replace, shown)
            if (!loaded && replace && state.review === result && shown != null) {
                state.problem = app.getString(R.string.conflict_changed_again)
            }
        }, originalDraft = true) { guest ->
            result = DraftReview(source, guest.readDraft(source.path, source.canonical))
        }
    }

    fun save(copy: String? = null) {
        if (state.androidCopy != null || draft.path == null ||
            copy == null && (state.conflict || state.review != null || state.form != null)) return
        val source = DraftSnapshot(draft)
        val keepBoth = copy != null && state.conflict
        var resolved = ""
        val message = when {
            keepBoth -> R.string.conflict_saved_both
            copy != null -> R.string.ff_copied
            else -> null
        }
        submit(R.string.ff_saving, reload = true, success = message,
            completed = {
                if (copy != null) {
                    state.form = null
                    if (keepBoth) source.finishKeepBoth(draft, copy, resolved)
                } else if (source.matches(draft)) {
                    state.reviewPinned = false
                    state.mergeUndo = null
                    draft.baseline = source.local
                    // An earlier export may still say "Linux unchanged". Announce only this
                    // exact editor's successful Linux write, never a different pending draft.
                    state.androidCopyFeedback = null
                    state.notice = app.getString(R.string.draft_saved_linux)
                    draft.recovery?.forget()
                }
            }, originalDraft = copy == null) { guest ->
            if (copy == null) guest.saveDraft(source.path, source.canonical, source.original, source.local)
            else resolved = guest.saveDraftCopy(copy, source.path, source.canonical, source.local)
        }
    }

    fun openSpot(entry: Entry, spot: PatchSpot) = readSpot(spot, entry)

    fun openReviewedSpot(spot: PatchSpot) = readSpot(spot, null)

    private fun readSpot(spot: PatchSpot, selected: Entry?) {
        val directory = draft.directory
        if (state.spot !== spot || directory != spot.folder || (selected != null && !spot.matches(directory, selected)) ||
            !draft.canAcceptBookFolder(directory, service.environments.progress.value.isNotEmpty())) return
        val original = state.editorIdentity
        var result: PatchLanding? = null
        submit(R.string.ff_opening, completed = {
            if (state.editorIdentity === original && draft.path == null && state.spot === spot &&
                draft.directory == directory && draft.recovery?.protectsGuest != true) {
                state.spot = null
                val landing = result
                if (landing == null) state.problem = app.getString(R.string.patch_changed)
                else {
                    draft.startEditor(landing.path, landing.path, landing.source)
                    state.page = landing.page
                    state.offset = landing.offset
                    state.notice = app.getString(R.string.patch_position, spot.line)
                }
            }
        }) { result = spot.readFrom(it, selected) }
    }

    fun open(entry: Entry) {
        val target = childPath(draft.directory, entry.name)
        var contents: String? = null
        var canonical = ""
        submit(R.string.ff_opening, completed = {
            if (draft.path == null) {
                val text = contents
                if (text == null) navigate(target) else draft.startEditor(target, canonical, text)
            }
        }) { guest ->
            guest.requireRow(target, entry)
            canonical = guest.canonicalPath(target)
            if (!Files.isDirectory(guest.resolve(target))) contents = guest.read(target)
        }
    }

    fun inspect(entry: Entry) {
        val selected = FileForm(FileCommand.Menu, childPath(draft.directory, entry.name), entry)
        state.form = selected
        if (!entry.link) return
        var link = GuestLink.Unavailable
        submit(R.string.link_checking, completed = { selected.link = link }) { guest ->
            try {
                val target = guest.resolve(selected.path)
                link = when {
                    Files.isRegularFile(target) -> GuestLink.File
                    Files.isDirectory(target) -> GuestLink.Folder
                    else -> GuestLink.Unavailable
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Broken links are still selectable for move, copy or delete.
            }
        }
    }

    fun commit(form: FileForm) {
        if (state.form !== form || state.running != null) return
        val source = form.path
        val value = form.input
        val replace = form.replace
        val command = form.command
        when (command) {
            FileCommand.Menu -> return
            FileCommand.Discard -> closeEditor()
            FileCommand.Go -> { state.form = null; navigate(value) }
            FileCommand.SaveCopy -> save(value)
            FileCommand.Folder, FileCommand.New, FileCommand.Import -> {
                val target = childPath(source, value)
                var canonical = ""
                submit(command.title, reload = true, success = R.string.ff_done, completed = {
                    state.form = null
                    if (command == FileCommand.New && draft.path == null) draft.startEditor(target, canonical, "")
                }) { guest ->
                    require(validGuestName(value))
                    when (command) {
                        FileCommand.Folder -> guest.mkdir(target)
                        FileCommand.New -> {
                            canonical = guest.canonicalPath(target)
                            guest.putFile(target, "".byteInputStream())
                        }
                        else -> requireNotNull(app.contentResolver.openInputStream(requireNotNull(form.uri))) {
                            app.getString(R.string.file_import_open_failed)
                        }.use { guest.putFile(target, it, replace) }
                    }
                }
            }
            FileCommand.Move, FileCommand.Copy, FileCommand.Delete -> {
                submit(command.title, reload = true, success = R.string.ff_done, completed = { state.form = null }) { guest ->
                    guest.requireRow(source, requireNotNull(form.entry))
                    if (command == FileCommand.Delete) guest.delete(source)
                    else guest.transfer(source, value, command == FileCommand.Move)
                }
            }
        }
    }
}
