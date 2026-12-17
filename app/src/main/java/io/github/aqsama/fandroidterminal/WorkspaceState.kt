// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

/** Private drafts and SAF state survive rotation in memory; they are not Android saved state. */
class WorkspaceState : ViewModel() {
    private var draftVault: DraftVault? = null
    private var storedPreferences: Preferences? = null
    fun preferences(context: Context): Preferences =
        storedPreferences ?: Preferences(context.applicationContext).also {
            draftVault = DraftVault(context.applicationContext)
            storedPreferences = it
        }

    internal var pendingBackup by mutableStateOf<BackupRequest?>(null)
    internal var unlockUri by mutableStateOf<String?>(null)
    internal var unlockError by mutableStateOf<String?>(null)
    internal var backupResult by mutableStateOf<String?>(null)

    internal val runbook = RunbookState()
    internal val paints = io.github.aqsama.fandroidterminal.terminal.TerminalPaints()
    private var serviceGeneration: String? = null
    internal var lastOwner by mutableStateOf<SessionScope?>(null)
    internal val launchSlot = LaunchSlot()
    internal fun ownsGeneration(generation: String) = serviceGeneration == generation
    var startupHandled: String? = null
    // Ephemeral ranking only. IDs are scoped to one service generation and never persisted.
    internal var recentSessionIds by mutableStateOf<List<String>>(emptyList())
        private set
    private var activeId by mutableStateOf<String?>(null)
    var selectedSessionId: String?
        get() = activeId
        set(value) {
            activeId = value
            if (value != null && recentSessionIds.firstOrNull() != value) {
                recentSessionIds = (listOf(value) + recentSessionIds.filterNot { it == value }).take(SESSION_LIMIT)
            }
        }
    private val commands = mutableMapOf<String, CommandDraft>()
    private val drafts = mutableMapOf<String, EditorDraft>()
    internal val guestSettingsDrafts = GuestSettingsDrafts()
    internal val packageShelf = PackageShelf()
    internal var returnPoint by mutableStateOf<ToolReturn?>(null)

    /** Call only when an authoritative service is connected, never with a transient empty UI. */
    internal fun bindServiceGeneration(generation: String, liveIds: Set<String>) {
        if (serviceGeneration != generation) {
            selectedSessionId = null
            recentSessionIds = emptyList()
            startupHandled = null
            lastOwner = null
            launchSlot.invalidate()
            dropCommands()
            packageShelf.bind(generation)
            serviceGeneration = generation
        }
        retainSessions(liveIds)
    }

    fun command(id: String): CommandDraft = commands.getOrPut(id, ::CommandDraft)

    fun retainSessions(ids: Set<String>) {
        runbook.retain(ids)
        val iterator = commands.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in ids) {
                entry.value.text = ""
                iterator.remove()
            }
        }
        if (selectedSessionId?.let { it !in ids } == true) selectedSessionId = null
        if (recentSessionIds.any { it !in ids }) recentSessionIds = recentSessionIds.filter { it in ids }
    }

    internal fun hasDirtyDraft(id: String): Boolean {
        val entry = draft(id)
        return entry.dirty || entry.recovery?.protectsGuest == true
    }

    fun draft(id: String): EditorDraft = drafts.getOrPut(id) {
        EditorDraft().also { draft ->
            draftVault?.let { draft.recovery = DraftRecovery(viewModelScope, it, id) }
        }
    }

    internal fun flushDraftRecovery() {
        drafts.values.forEach { it.recovery?.flush() }
    }

    private fun dropCommands() {
        commands.values.forEach { it.text = "" }
        commands.clear()
    }

    override fun onCleared() {
        recentSessionIds = emptyList()
        selectedSessionId = null
        dropCommands()
        packageShelf.bind(null)
        drafts.values.forEach(EditorDraft::clear)
        drafts.clear()
        pendingBackup = null
        unlockUri = null
        unlockError = null
        backupResult = null
        super.onCleared()
    }
}

class CommandDraft { var text by mutableStateOf("") }

class EditorDraft {
    internal var recovery: DraftRecovery? = null
    internal val files = GuestFilesState()
    var directory by mutableStateOf("/root")
    // A live preview location is never an authorization for a subsequent writable file operation.
    internal var previewDirectory by mutableStateOf<String?>(null)
    var path by mutableStateOf<String?>(null)
    private var contents by mutableStateOf("")
    var text: String
        get() = contents
        set(value) {
            contents = value
            if (files.reviewPinned && !dirty) files.reviewPinned = false
        }
    var baseline by mutableStateOf("")
    val dirty get() = path != null && text != baseline

    internal fun clear() {
        files.reset()
        path = null
        text = ""
        baseline = ""
        previewDirectory = null
        directory = "/root"
    }
}

/** The SAF callback needs the password across rotation, not across process death or logging. */
internal class BackupRequest(
    val groups: List<String>,
    val environments: List<String>,
    val password: String?,
    val restoreEnvironments: Boolean,
)
