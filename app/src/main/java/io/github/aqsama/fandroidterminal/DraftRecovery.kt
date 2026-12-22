// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** State never goes into a Bundle. Only an explicit choice protects a specific file.
 * A recovered editor is an unsaved draft, not a lease on a path in the current root. */
internal enum class RecoveryPhase {
    New, Checking, Absent, Found, Opening, Available, Unreadable,
    Saving, Saved, WriteFailed, Removing, RemoveFailed,
}

internal class DraftRecovery(
    private val scope: CoroutineScope,
    private val exists: () -> Boolean,
    private val read: () -> RecoveryText?,
    private val put: (RecoveryText) -> Unit,
    private val clear: () -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val modified: () -> Long? = { null },
) {
    constructor(scope: CoroutineScope, vault: DraftVault, guest: String) :
        this(scope, { vault.exists(guest) }, { vault.read(guest) }, { vault.put(guest, it) }, { vault.clear(guest) },
            modified = { vault.modifiedAt(guest) })

    var phase by mutableStateOf(RecoveryPhase.New)
        private set
    var offered by mutableStateOf<RecoveryText?>(null)
        private set
    var modifiedAt by mutableStateOf<Long?>(null)
        private set
    val protectsGuest get() = phase != RecoveryPhase.Absent
    private var authorized: Any? = null
    private val lock = Mutex()
    private var revision = 0L
    private var queued: Job? = null
    private var debounced: RecoveryText? = null

    /** Probe names only when guests load. Decryption waits for the user to open Files. */
    fun inspect() {
        if (phase != RecoveryPhase.New) return
        phase = RecoveryPhase.Checking
        scope.launch {
            phase = try {
                if (withContext(io) { exists() }) RecoveryPhase.Found else RecoveryPhase.Absent
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed(RecoveryPhase.Unreadable) }
        }
    }

    fun open() {
        if (phase != RecoveryPhase.Found && phase != RecoveryPhase.Unreadable) return
        phase = RecoveryPhase.Opening
        scope.launch {
            phase = try {
                offered = withContext(io) { read() }
                modifiedAt = null
                if (offered == null) RecoveryPhase.Absent else RecoveryPhase.Available
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed(RecoveryPhase.Unreadable) }
        }
    }

    // Failure to read a timestamp must never look like absence or clear the deletion guard.
    private suspend fun failed(reason: RecoveryPhase): RecoveryPhase {
        modifiedAt = try { withContext(io) { modified() } }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
        return reason
    }

    fun restore(draft: EditorDraft) {
        val item = offered ?: return
        if (phase != RecoveryPhase.Available || !draft.canStartLiveDraft || draft.recovery !== this) return
        draft.startEditor(item.path, item.path, item.original)
        draft.text = item.edited
        offered = null
        phase = RecoveryPhase.Saved
        authorized = draft.files.editorIdentity
    }

    fun allow(draft: EditorDraft, identity: Any) {
        if (draft.files.editorIdentity !== identity || draft.recovery !== this || !draft.dirty ||
            draft.path != draft.files.canonical || phase != RecoveryPhase.Absent) return
        authorized = identity
        changed(draft, debounce = false)
    }

    /** Keep just the latest edit. A started write and a subsequent clear cannot overtake
     * each other. Only a completed, still-current write gets the saved indicator. */
    fun changed(draft: EditorDraft, debounce: Boolean = true) {
        val path = draft.path ?: return
        if (draft.recovery !== this || authorized !== draft.files.editorIdentity || path != draft.files.canonical) return
        if (!draft.dirty) { forget(); return }
        schedule(RecoveryText(path, draft.baseline, draft.text), debounce)
    }

    /** On background, start an already authorized pending edit without waiting for the timer. */
    fun flush() {
        debounced?.let { schedule(it, false) }
    }

    private fun schedule(snapshot: RecoveryText, debounce: Boolean) {
        phase = RecoveryPhase.Saving
        val token = ++revision
        queued?.cancel()
        debounced = snapshot.takeIf { debounce }
        queued = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (debounce) delay(350)
            debounced = null
            val outcome = try {
                // Once started, let the atomic write finish even if this window is destroyed.
                // Take the lock before dispatching so a subsequent explicit clear cannot pass it.
                withContext(NonCancellable) {
                    lock.withLock { if (token == revision) withContext(io) { put(snapshot) } }
                }
                RecoveryPhase.Saved
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { RecoveryPhase.WriteFailed }
            if (token == revision) phase = outcome
        }
    }

    /** Clear only on confirmed discard, successful guest save/reload or explicit opt-out.
     * Activity destruction, backgrounding and an Android document export never discard. */
    fun forget() {
        if (phase !in setOf(RecoveryPhase.Saved, RecoveryPhase.Saving, RecoveryPhase.WriteFailed,
                RecoveryPhase.Available, RecoveryPhase.Unreadable, RecoveryPhase.RemoveFailed)) return
        authorized = null
        offered = null
        revision++
        queued?.cancel()
        debounced = null
        phase = RecoveryPhase.Removing
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            phase = try {
                withContext(NonCancellable) { lock.withLock { withContext(io) { clear() } } }
                modifiedAt = null
                RecoveryPhase.Absent
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { failed(RecoveryPhase.RemoveFailed) }
        }
    }
}
