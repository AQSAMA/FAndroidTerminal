// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel

/** Drafts survive screen changes and Activity recreation, without putting large text in Bundles. */
class WorkspaceState : ViewModel() {
    private var storedPreferences: Preferences? = null
    fun preferences(context: android.content.Context): Preferences = storedPreferences ?: Preferences(context.applicationContext).also { storedPreferences = it }
    internal var pendingBackup by mutableStateOf<BackupRequest?>(null)
    // Unlock prompts and completion notices follow asynchronous service callbacks across
    // recreation. Password text remains local to the dialog, never in a Bundle.
    internal var unlockUri by mutableStateOf<String?>(null)
    internal var unlockError by mutableStateOf<String?>(null)
    internal var backupResult by mutableStateOf<String?>(null)
    /** Service generation whose startup preference was already applied (survives recreation). */
    var startupHandled: String? = null
    /** Visible session; kept here so rotation and theme changes do not jump to another tab. */
    var selectedSessionId: String? = null
    private val commands = mutableMapOf<String, CommandDraft>()
    fun command(id: String) = commands.getOrPut(id) { CommandDraft() }
    fun retainSessions(ids: Set<String>) { commands.keys.retainAll(ids) }
    private val drafts = mutableMapOf<String, EditorDraft>()
    fun draft(id: String) = drafts.getOrPut(id) { EditorDraft() }
}
class CommandDraft { var text by mutableStateOf("") }
class EditorDraft {
    var directory by mutableStateOf("/root")
    var path by mutableStateOf<String?>(null)
    var text by mutableStateOf("")
    var baseline by mutableStateOf("")
    val dirty get() = path != null && text != baseline
}

internal data class BackupRequest(val groups: List<String>, val environments: List<String>, val password: String?, val restoreEnvironments: Boolean)
