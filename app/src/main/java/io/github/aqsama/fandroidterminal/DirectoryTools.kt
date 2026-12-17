// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

/** Part of Tools' own search and scroll, never another session picker. */
internal fun LazyListScope.directoryLaunchers(
    query: String, sessions: List<SessionListEntry>, environments: List<LinuxEnvironment>,
    launchers: List<CliLauncher>, launchTool: (CliLauncher) -> Unit, busy: Set<String>,
    canOpen: Boolean, navigate: (Screen) -> Unit,
): Boolean {
    val shortcuts = directoryShortcuts(environments, launchers, busy, query)
    items(shortcuts, key = { "launchers:" + it.guest.id }) { group ->
        val guest = group.guest
        val working = guest.id in busy || "workspace-backup" in busy
        val blocked = when {
            working && guest.ready -> stringResource(R.string.sidebar_env_busy)
            !guest.ready -> operationLabel(guest.state).ifBlank { stringResource(R.string.environment_needs_attention) }
            !canStartRegular(guest, sessions, busy) -> stringResource(R.string.chroot_switch_blocked)
            sessions.size >= SESSION_LIMIT -> stringResource(R.string.session_limit_reached, SESSION_LIMIT)
            else -> null
        }
        LauncherGroup(group, working, blocked, canOpen, launchTool) {
            navigate(if (working || !guest.ready) Screen.Environments else Screen.Environment(guest.id))
        }
    }
    return shortcuts.isNotEmpty()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LauncherGroup(
    group: DirectoryShortcuts, working: Boolean, blocked: String?, canOpen: Boolean,
    launch: (CliLauncher) -> Unit, inspect: () -> Unit,
) {
    val guest = group.guest
    val colors = MaterialTheme.colorScheme
    val tint = contextColor(guest.distribution)
    Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp),
        shape = MaterialTheme.shapes.medium, color = colors.surfaceContainer) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = inspect)
                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(contextIcon(guest.distribution)), null, Modifier.size(21.dp), tint = tint)
                Column(Modifier.weight(1f)) {
                    Text(guest.name, style = MaterialTheme.typography.titleSmall)
                    if (blocked != null) Text(blocked, style = MaterialTheme.typography.bodySmall,
                        color = if (working) colors.onSurfaceVariant else colors.error)
                }
                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
            }
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (group.tools.isNotEmpty()) {
                FlowRow(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.tools.forEach { tool ->
                        key(tool.id) {
                            val label = stringResource(R.string.sidebar_launch_tool, tool.name, guest.name)
                            AssistChip(
                                onClick = { launch(tool) },
                                enabled = canOpen && blocked == null,
                                modifier = Modifier.semantics { contentDescription = label },
                                label = { Text(stringResource(R.string.studio_run_tool, tool.name)) },
                                leadingIcon = { Icon(painterResource(R.drawable.ic_prompt), null, Modifier.size(16.dp)) },
                            )
                        }
                    }
                }
            }
        }
    }
}
