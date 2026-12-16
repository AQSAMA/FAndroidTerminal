// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.graphics.Color
import io.github.aqsama.fandroidterminal.sessions.SessionStatus

internal enum class StudioMode { Default, Focus, Sessions, Files }

/** No prompts, command text or working paths are inferred from untrusted terminal output. */
internal data class StudioModel(
    val current: WorkspaceTab?,
    val tabs: List<WorkspaceTab>,
    val recent: List<String>,
    val progress: String?,
    val canOpen: Boolean,
    val typing: Boolean,
    val directory: String?,
    val draftName: String?,
    val firstRun: Boolean,
    val canvas: Color,
    val ink: Color,
    val preferFocus: Boolean = false,
    val showDirectory: Boolean = false,
    val supportsIntegrated: Boolean = true,
    val blockedShell: Boolean = false,
    val sessionCount: Int = tabs.size,
)

/** Shell operations stay explicit and distinct from browsing, preview and navigation. */
internal class StudioActions(
    val select: (String) -> Unit,
    val newSession: (String?) -> Unit,
    val chooseSession: () -> Unit,
    val directoryShown: () -> Unit,
    val commands: () -> Unit,
    val draft: () -> Unit,
    val keyboard: () -> Unit,
    val more: () -> Unit,
    val navigate: (Screen) -> Unit,
    val dismissHint: () -> Unit,
    val openFiles: () -> Unit,
    val preferFocus: (Boolean) -> Unit = {},
)

/** The seam switches only between ordinary running peers, never across guest or authority. */
internal fun StudioModel.previousPeer(previousIds: List<String>): SessionListEntry? {
    val active = current?.entry ?: return null
    if (active.mode.needsProvider) return null
    return tabs.asSequence().map { it.entry }.filter {
        !it.archived && it.id != active.id && it.status == SessionStatus.Running &&
            it.environmentId == active.environmentId && it.mode == active.mode
    }.minByOrNull { previousIds.indexOf(it.id).takeIf { rank -> rank >= 0 } ?: Int.MAX_VALUE }
}
