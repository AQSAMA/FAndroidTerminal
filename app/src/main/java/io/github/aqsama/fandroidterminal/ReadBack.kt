// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxLaunch
import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import io.github.aqsama.fandroidterminal.sessions.canBrowseLive

internal enum class ReadBackOutcome(val message: Int) {
    MatchesDraft(R.string.readback_matches_draft),
    MatchesOriginal(R.string.readback_matches_original),
    Differs(R.string.readback_differs),
    Unverified(R.string.readback_unverified),
}

/** An immutable app editor snapshot. No Linux bytes survive beyond classification. */
internal class ReadBackDraft private constructor(private val source: DraftSnapshot) {
    val path: String get() = source.path

    fun matches(draft: EditorDraft): Boolean = source.matches(draft) && available(draft)

    fun classify(observed: ReadOnlyGuestFiles.Snapshot?): ReadBackOutcome =
        when ((observed as? ReadOnlyGuestFiles.Text)?.text) {
            null -> ReadBackOutcome.Unverified
            source.local -> ReadBackOutcome.MatchesDraft
            source.original -> ReadBackOutcome.MatchesOriginal
            else -> ReadBackOutcome.Differs
        }

    companion object {
        fun available(draft: EditorDraft): Boolean {
            val path = draft.path ?: return false
            return path == draftDisplayPath(path) && draft.dirty && draft.files.run {
                path == canonical && InputReview.guestArgument(path) != null && LinuxLaunch.privateFolder(path) &&
                    running == null && form == null && details == null && usage == null && picker == null &&
                    review == null && androidCopy == null && !browsingLiveWithDraft
            }
        }

        fun offer(draft: EditorDraft): ReadBackDraft? =
            if (available(draft)) ReadBackDraft(DraftSnapshot(draft)) else null
    }
}

private class ReadBackCheck(
    val source: ReadBackDraft, val guest: LinuxEnvironment, val roster: List<TerminalSession>,
    val generation: String, val epoch: Long, val visibleOwner: () -> Boolean,
) {
    fun matches(service: TerminalService, id: String, draft: EditorDraft): Boolean =
        visibleOwner() && id == guest.id && service.sessions.generation == generation &&
            service.launchGeneration == epoch && service.sessions.sessions.value === roster &&
            service.environments.environments.value.any { it == guest && it.ready } &&
            roster.none { it.environmentId == id && it.status.value == SessionStatus.Closing } &&
            canBrowseLive(id, roster.map { it.environmentId to it.mode }) && source.matches(draft)
}

/** Both panes use the same admission. The dialog belongs to the foreground pane,
 * not the shared per-guest draft, and an invalidated result is never published. */
@Composable
internal fun draftReadBackAction(
    service: TerminalService, id: String, draft: EditorDraft, sessions: List<TerminalSession>,
    live: Boolean, idle: Boolean, visibleOwner: () -> Boolean,
): (() -> Unit)? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val peers by service.environments.environments.collectAsStateWithLifecycle()
    var request by remember(service, id, draft, lifecycle) { mutableStateOf<ReadBackCheck?>(null) }
    DisposableEffect(lifecycle, service, id, draft) {
        val observer = LifecycleEventObserver { _, _ ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) request = null
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            request = null
        }
    }

    val available = live && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && ReadBackDraft.available(draft)
    val stillVisible by rememberUpdatedState(visibleOwner)
    val check = request
    if (check != null) {
        fun current() = request === check && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            stillVisible() && check.matches(service, id, draft)
        // Track Compose roster/guest state as well as re-reading it synchronously at admission
        // and completion. No result is shown after the editor or native lease changes.
        if (available && sessions === check.roster && check.guest in peers && current()) key(check) {
            var outcome by remember { mutableStateOf<ReadBackOutcome?>(null) }
            val label = stringResource(R.string.readback_checking)
            LaunchedEffect(check) {
                if (!current()) return@LaunchedEffect
                val result = if (service.environments.progress.value.isEmpty())
                    service.readEditorPath(id, check.source.path, label, preview = true) else null
                if (current()) outcome = check.source.classify(result)
            }
            DraftReadBackDialog(bookGuestLabel(check.guest, peers), check.source.path, outcome) {
                if (request === check) request = null
            }
        } else SideEffect { if (request === check) request = null }
    }

    val guest = peers.singleOrNull { it.id == id && it.ready }
    return if (available && idle && guest != null && check == null) ({
        if (request == null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            service.environments.progress.value.isEmpty()) {
            val source = ReadBackDraft.offer(draft)
            if (source != null) {
                val next = ReadBackCheck(source, guest, sessions, service.sessions.generation,
                    service.launchGeneration, visibleOwner)
                if (next.matches(service, id, draft)) request = next
            }
        }
    }) else null
}

@Composable
internal fun DraftReadBackDialog(guest: String, path: String, outcome: ReadBackOutcome?, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.readback_action)) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(guest, style = MaterialTheme.typography.labelLarge)
                Text(draftDisplayPath(path), style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                Text(stringResource(outcome?.message ?: R.string.readback_checking),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (outcome == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) {
                Text(stringResource(if (outcome == null) R.string.cancel_label else R.string.close_label))
            }
        })
}
