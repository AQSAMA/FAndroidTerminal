// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Per visible Files pane. Rotation/disposal cancels the export attempt, not the draft.
 * Use a unique registry key per tap so an abandoned picker can never satisfy a newer one. */
@Composable
internal fun rememberDraftAndroidCopy(files: GuestFileWork, active: Boolean): (LiveDraftCopySource) -> Unit {
    val context = LocalContext.current.applicationContext
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry
    val scope = rememberCoroutineScope()
    val pane = remember(files, registry, active) { DraftCopyPane(active) }
    val state = files.state

    fun release(copy: LiveDraftAndroidCopy, feedback: Int? = null) {
        if (pane.copy !== copy) return
        pane.launcher?.unregister()
        pane.launcher = null
        pane.copy = null
        pane.writer = null
        if (state.androidCopy === copy) {
            state.androidCopy = null
            state.androidCopyFeedback = feedback
        }
    }
    DisposableEffect(pane) {
        onDispose {
            pane.active = false
            pane.writer?.cancel()
            pane.copy?.let { release(it) }
        }
    }

    fun current(copy: LiveDraftAndroidCopy) =
        pane.active && pane.copy === copy && state.androidCopy === copy &&
            copy.picker.matches(files.service, files.id) && copy.source.matches(files.draft) &&
            !state.browsingLiveWithDraft && state.form == null && state.running == null

    return tap@{ source ->
        if (!pane.active || state.androidCopy != null || state.picker != null || state.form != null ||
            state.running != null || state.browsingLiveWithDraft || !source.matches(files.draft)) return@tap
        if (registry == null) {
            state.androidCopyFeedback = R.string.live_draft_android_failed
            return@tap
        }
        val service = files.service
        val copy = LiveDraftAndroidCopy(FilePicker(files.id, service.sessions.generation,
            service.launchGeneration, source.path), source)
        pane.copy = copy
        state.androidCopy = copy
        state.androidCopyFeedback = null

        try {
            pane.launcher = registry.register("draft-copy:${UUID.randomUUID()}",
                ActivityResultContracts.CreateDocument("text/plain")) result@{ uri ->
                if (pane.copy !== copy || copy.writing) return@result
                if (uri == null) {
                    release(copy)
                    return@result
                }
                if (!current(copy) || !copy.claim(files.draft)) {
                    release(copy, R.string.live_draft_android_stale)
                    return@result
                }
                val authority = context.packageName + ".documents"
                if (!isDraftCopyDestination(uri, authority)) {
                    release(copy, R.string.live_draft_android_failed)
                    return@result
                }
                pane.writer = scope.launch {
                    var feedback: Int? = null
                    try {
                        val written = withContext(Dispatchers.IO) {
                            // No truncation, even if a provider returns an unexpected target.
                            // Check the already-open descriptor, not metadata fetched by pathname.
                            check(DocumentsContract.isDocumentUri(context, uri))
                            val bytes = source.text.encodeToByteArray(throwOnInvalidSequence = true)
                            require(bytes.size <= MAX_DRAFT_BYTES)
                            ensureActive()
                            val descriptor = checkNotNull(context.contentResolver.openFileDescriptor(uri, "rw"))
                            ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                                val stat = Os.fstat(descriptor.fileDescriptor)
                                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == 0L && stat.st_nlink == 1L)
                                // A slow picker/provider must not commit to a closed, changed, or
                                // replaced draft. Validate again on the UI owner before the write.
                                if (!withContext(Dispatchers.Main.immediate) { current(copy) }) return@withContext false
                                ensureActive()
                                output.channel.position(0)
                                ensureActive()
                                output.write(bytes)
                                true
                            }
                        }
                        feedback = if (written) R.string.live_draft_android_saved else R.string.live_draft_android_stale
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        feedback = R.string.live_draft_android_failed
                    } finally {
                        if (current(copy)) release(copy, feedback) else release(copy)
                    }
                }
            }
            val name = source.path.substringAfterLast('/').takeIf(::validGuestName) ?: "Draft.txt"
            checkNotNull(pane.launcher).launch(name)
        } catch (_: Exception) {
            release(copy, R.string.live_draft_android_failed)
        }
    }
}

internal fun isDraftCopyDestination(uri: Uri, ownAuthority: String): Boolean =
    uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority?.let { authority ->
        authority.isNotBlank() && !authority.substringAfterLast('@').equals(ownAuthority, ignoreCase = true)
    } == true

private class DraftCopyPane(var active: Boolean) {
    var copy: LiveDraftAndroidCopy? = null
    var launcher: ActivityResultLauncher<String>? = null
    var writer: Job? = null
}
