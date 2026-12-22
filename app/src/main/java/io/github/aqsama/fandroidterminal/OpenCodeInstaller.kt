// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService

private val prerequisites = listOf("ca-certificates", "curl", "tar")
private const val REVIEW = "Packages: Review"
private const val INSTALL = "Installing OpenCode…"

/** The service owns execution. Only a review initiated here for the current target can enable Install. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OpenCodeInstaller(service: TerminalService, preferences: Preferences) {
    val manager = service.environments
    val environments by manager.environments.collectAsStateWithLifecycle()
    val progress by manager.progress.collectAsStateWithLifecycle()
    val batch by manager.packageBatchRunning.collectAsStateWithLifecycle()
    val sessions by service.sessions.sessions.collectAsStateWithLifecycle()
    val reviewed by manager.packageReview.collectAsStateWithLifecycle()
    val output by manager.packageOutput.collectAsStateWithLifecycle()
    val outcomes by manager.operationResults.collectAsStateWithLifecycle()
    val compatible = environments.filter { it.ready && it.distribution in listOf("debian", "ubuntu") && manager.supported }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var step by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val selected = compatible.firstOrNull { it.id == target }
    val id = selected?.id
    val blocked = id != null && sessions.any { it.environmentId == id }
    val full = preferences.launchers.size >= 50 && preferences.launchers.none {
        it.environmentId == id && it.arguments == listOf("/usr/local/bin/opencode")
    }
    val idle = progress.isEmpty() && !batch
    val active = id != null && step != null && progress[id] == step
    val result = if (id != null && idle && step != null) outcomes[id] else null
    val reviewedHere = id != null && step == REVIEW && result == "Complete" && reviewed[id] == prerequisites
    val ready = id != null && idle && !blocked && !full
    val failure = stringResource(R.string.boundary_failed)

    fun select(value: String?) {
        target = value
        step = null
        error = null
    }
    fun run(action: String) {
        if (!ready || id == null) return
        error = null
        try {
            if (action == REVIEW) manager.packageAction(id, service.sessions, "Review", prerequisites)
            else if (reviewedHere) manager.installOpenCode(id, service.sessions, preferences::addLauncherIfMissing)
            else return
            step = action
        } catch (e: Exception) {
            step = null
            error = e.message ?: failure
        }
    }

    LaunchedEffect(blocked, id, progress[id]) {
        if (blocked || id == null || (progress[id] != null && progress[id] != step)) step = null
    }

    @Composable fun Status() {
        Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                active -> {
                    Text(operationLabel(requireNotNull(step)))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = {
                        if (id != null && manager.progress.value[id] == step) manager.cancel(id)
                    }) { Text(stringResource(R.string.cancel_label)) }
                }
                !idle -> Text(stringResource(R.string.operation_busy))
                blocked -> Text(stringResource(R.string.package_close_sessions))
                full -> Text(stringResource(R.string.boundary_launcher_limit))
                error != null -> Text(operationLabel(error.orEmpty()), color = MaterialTheme.colorScheme.error)
                reviewedHere -> Text(stringResource(R.string.boundary_opencode_ready))
                result != null && (step == INSTALL || result != "Complete") ->
                    Text(operationLabel(result), color = if (result == "Complete") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
        }
    }

    if (compatible.isEmpty()) {
        Text(stringResource(R.string.boundary_opencode_empty), style = MaterialTheme.typography.bodyMedium)
        return
    }
    FilledTonalButton(enabled = idle || active, onClick = {
        if (!active) select(id ?: compatible.singleOrNull()?.id)
        choosing = true
    }) { Text(stringResource(R.string.opencode_install)) }
    if (!choosing) {
        if (step != null || !idle) Status()
        return
    }
    AlertDialog(onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.opencode_install)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text(stringResource(R.string.opencode_install_help)) }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        compatible.forEach { env ->
                            FilterChip(selected = id == env.id, onClick = { select(env.id) }, enabled = idle,
                                label = { Text(env.name) })
                        }
                    }
                }
                item {
                    Text(ltr(prerequisites.joinToString(", ")), fontFamily = FontFamily.Monospace)
                    TextButton(enabled = ready, onClick = { run(REVIEW) }) {
                        Text(stringResource(R.string.boundary_opencode_review))
                    }
                    Status()
                }
                if (id != null && step != null && !output[id].isNullOrEmpty()) item {
                    SelectionContainer {
                        Text(output[id].orEmpty(), style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ready && reviewedHere, onClick = { run(INSTALL) }) { Text(stringResource(R.string.install_label)) }
        },
        dismissButton = {
            TextButton({ choosing = false }) {
                Text(stringResource(if (active || step == INSTALL) R.string.dismiss_panel else R.string.cancel_label))
            }
        })
}
