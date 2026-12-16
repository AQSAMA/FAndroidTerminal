// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** A place, not a deferred command. Nothing is executed, installed, closed or written automatically. */
internal data class ToolReturn private constructor(val id: String, val screen: Screen) {
    companion object {
        fun from(source: Screen, id: String?): ToolReturn? {
            if (id == null) return null
            val destination = when (source) {
                is Screen.Files -> source.takeIf { it.id == id }
                is Screen.Environment -> source.takeIf { it.id == id }
                is Screen.Packages -> source.copy(environmentId = id)
                Screen.Environments -> Screen.Environments
                else -> null
            }
            return destination?.let { ToolReturn(id, it) }
        }
    }
}

@Composable
internal fun OwnerSheetContent(
    guest: String, entries: List<SessionListEntry>, selected: String?, target: ToolReturn?,
    dismiss: () -> Unit, select: (String) -> Unit, action: (String, String) -> Unit,
    postpone: () -> Unit, requestClose: () -> Unit,
) {
    val title = if (entries.isEmpty()) null else when (target?.screen) {
        is Screen.Files -> stringResource(R.string.live_context_edit_files)
        is Screen.Packages -> stringResource(R.string.live_context_manage_packages)
        is Screen.Environment -> stringResource(R.string.live_context_save_guest)
        else -> null
    }
    val blocker = title?.let {
        stringResource(R.string.live_context_blocker_location, closeCount(entries.size), guest)
    }
    Column(Modifier.fillMaxWidth().heightIn(max = 640.dp)) {
        SessionRecoveryList(guest, entries, selected, dismiss, select, action,
            Modifier.weight(1f, fill = false), title = title, blocker = blocker,
            explanation = if (target?.screen is Screen.Files) stringResource(R.string.owner_edit_why) else null)
        if (entries.isNotEmpty()) {
            HorizontalDivider()
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (target != null) {
                    Button(onClick = postpone, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.studio_keep_running))
                    }
                    Text(stringResource(R.string.live_context_return_shortcut, target.destinationLabel()),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (entries.size > 1) TextButton(onClick = requestClose, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.close_all_sessions, entries.size))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolReturnBanner(
    guest: String, target: ToolReturn, blockers: Int, operation: Boolean, open: () -> Unit, dismiss: () -> Unit,
) {
    // Do not shrink or redirect an active terminal when a background task finishes.
    if (WindowInsets.isImeVisible) return
    val ready = blockers == 0 && !operation
    val detail = when {
        blockers > 0 -> stringResource(R.string.live_context_blocker_location, closeCount(blockers), guest)
        operation -> stringResource(R.string.studio_pending_work, guest)
        else -> stringResource(R.string.studio_ready)
    }
    val scheme = MaterialTheme.colorScheme
    Surface(color = if (ready) scheme.secondaryContainer else scheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = open).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(target.screen.iconRes), null, Modifier.size(20.dp))
                Column(Modifier.weight(1f).padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(if (ready) stringResource(R.string.studio_open_destination, guest, target.destinationLabel())
                        else stringResource(R.string.studio_return, target.destinationLabel()),
                        style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp))
            }
            IconButton(onClick = dismiss) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.studio_clear_return))
            }
        }
    }
}

@Composable
private fun closeCount(count: Int) = pluralStringResource(R.plurals.live_context_blocker_count, count, count)

@Composable
private fun ToolReturn.destinationLabel() = stringResource(
    if (screen is Screen.Environment) R.string.live_context_guest_settings else screen.titleRes,
)
