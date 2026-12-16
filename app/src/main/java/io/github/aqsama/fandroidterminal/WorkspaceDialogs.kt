// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import io.github.aqsama.fandroidterminal.sessions.SessionStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Overlays(controller: WorkspaceController, workspace: WorkspaceState, sessions: List<io.github.aqsama.fandroidterminal.sessions.TerminalSession>,
    environments: List<io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment>, selected: io.github.aqsama.fandroidterminal.sessions.TerminalSession?) {
    val context = LocalContext.current
    val dismiss = { controller.overlay = null }
    when (val overlay = controller.overlay) {
        null -> Unit
        is Overlay.ReturnOwner -> ModalBottomSheet(onDismissRequest = dismiss) {
            // Returning from a guest file must never silently select an unrelated or privileged shell.
            val guest = environments.firstOrNull { it.id == overlay.guestId }
            val candidates = sessions.filter { session ->
                session.environmentId == overlay.guestId &&
                    session.mode == io.github.aqsama.fandroidterminal.runtime.ExecutionMode.PRoot
            }.mapNotNull { session ->
                key(session.id) {
                    session.takeIf { session.status.collectAsStateWithLifecycle().value == SessionStatus.Running }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
                SheetHeader(guest?.name ?: stringResource(R.string.environment_files), dismiss)
                if (candidates.isEmpty()) Text(stringResource(R.string.pick_owner_gone), Modifier.padding(bottom = 16.dp))
                candidates.forEach { owner ->
                    StudioAction(R.drawable.ic_terminal, owner.title, detail = if (owner.archived)
                        stringResource(R.string.pick_resume_archived) else owner.executionIdentity) {
                        if (owner.status.value == SessionStatus.Running && controller.session(owner.id) === owner) {
                            controller.select(owner)
                        } else dismiss()
                    }
                }
                TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) }
            }
        }
        is Overlay.Owners -> ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            val owned = sessions.filter { it.environmentId == overlay.environmentId }
            val name = environments.firstOrNull { it.id == overlay.environmentId }?.name ?: stringResource(R.string.android_shell)
            val returnTo = ToolReturn.from(controller.navigator.current, overlay.environmentId)
                ?: workspace.returnPoint?.takeIf { it.id == overlay.environmentId }
            val entries = owned.map { key(it.id) { it.listEntry() } }
            // Confirm a snapshot, not the environment: a later session cannot accidentally be closed.
            var closeIds by remember(overlay) { mutableStateOf<Set<String>>(emptySet()) }
            OwnerSheetContent(name, entries, selected?.id, returnTo, dismiss,
                select = { id ->
                    sessions.firstOrNull { it.id == id }?.let { session ->
                        if (returnTo != null) workspace.returnPoint = returnTo
                        controller.select(session)
                    }
                },
                action = { id, command ->
                    owned.firstOrNull { it.id == id }?.let {
                        if (command == "Close") closeIds = setOf(id) else sessionCommand(controller, it, command)
                    }
                },
                postpone = {
                    workspace.returnPoint = returnTo
                    dismiss()
                    controller.navigator.home()
                },
                requestClose = { closeIds = entries.map { it.id }.toSet() })
            val closing = owned.filter { it.id in closeIds }
            if (closing.isNotEmpty()) {
                val snapshot = closing.toList()
                Prompt(stringResource(R.string.studio_close_selected, name), label = "",
                    message = stringResource(R.string.studio_close_consequence,
                        snapshot.joinToString(" · ") { it.title }),
                    confirm = stringResource(R.string.close_label), destructive = true,
                    dismiss = { closeIds = emptySet() }) {
                    snapshot.forEach(controller::close)
                    closeIds = emptySet()
                }
            }
        }
        is Overlay.Close -> controller.session(overlay.sessionId)?.let { session ->
            Prompt(stringResource(R.string.close_named_session, session.title, controller.environmentName(session)), label = "",
                message = stringResource(R.string.close_named_details, session.title, controller.environmentName(session)),
                confirm = stringResource(R.string.close_session), destructive = true, dismiss = dismiss) { controller.close(session) }
        } ?: LaunchedEffect(overlay) { dismiss() }
        is Overlay.Rename -> controller.session(overlay.sessionId)?.let { session ->
            Prompt(stringResource(R.string.rename_label), initial = session.title, dismiss = dismiss) { name ->
                session.title = io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles.validateName(name)
            }
        } ?: LaunchedEffect(overlay) { dismiss() }
        Overlay.Switchboard -> CommandSurface(stringResource(R.string.jump_title),
            selected?.let(controller::identity) ?: stringResource(R.string.no_selected_session), dismiss) {
            Switchboard(sessions.map { key(it.id) { it.listEntry() } }, selected?.id,
                selected?.environmentId, { id -> sessions.firstOrNull { it.id == id }?.let { dismiss(); controller.select(it) } },
                { screen -> dismiss(); controller.navigator.push(screen) }, { controller.overlay = Overlay.Commands(selected?.id) }, environments,
                recent = workspace.recentSessionIds, manageSessions = { dismiss(); controller.drawerRequests++ })
        }
        is Overlay.Commands -> key(overlay.sessionId) {
            // A launch completion or reconnection must never re-target a command being edited.
            val owner = selected?.takeIf { it.id == overlay.sessionId }
            CommandBrowser(owner?.let(controller::identity) ?: stringResource(R.string.no_selected_session),
                controller.preferences.snippetList, owner?.status?.collectAsStateWithLifecycle()?.value == SessionStatus.Running, dismiss,
                { owner?.let { controller.overlay = Overlay.ComposeCommand(it.id) } },
                { dismiss(); controller.navigator.push(Screen.TerminalBehavior) },
                { command -> owner?.let { controller.overlay = Overlay.Send(it.id, command, run = true, fromDraft = false) } },
                launchers = { dismiss(); controller.navigator.push(Screen.Launchers) }, authority = owner?.executionIdentity)
        }
        is Overlay.ComposeCommand -> if (selected != null && overlay.sessionId == selected.id) {
            CommandDraftSheet(workspace.command(selected.id), controller.identity(selected),
                selected.status.collectAsStateWithLifecycle().value == SessionStatus.Running, dismiss, selected.executionIdentity) { command ->
                controller.overlay = Overlay.Send(selected.id, command, run = true, fromDraft = true)
            }
        } else LaunchedEffect(overlay) { dismiss() }
        Overlay.Licenses -> {
            val notices by produceState("") { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.assets.open("open-source-notices.txt").bufferedReader().use { it.readText() } } }
            AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.licenses_label)) },
                text = { Text(notices, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close_label)) } })
        }
        is Overlay.OpenLink -> {
            val link = remember(overlay.url) { InputReview.link(overlay.url) }
            val invalid = stringResource(R.string.review_invalid_link)
            AlertDialog(
                onDismissRequest = dismiss,
                icon = { Icon(painterResource(R.drawable.ic_share), null) },
                title = { Text(stringResource(R.string.review_link)) },
                text = {
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(link?.host ?: invalid, color = if (link == null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                        if (link != null) Text(link.toASCIIString(), fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
                    }
                },
                confirmButton = {
                    Button(enabled = link != null, onClick = {
                        if (link != null) {
                            dismiss()
                            val uri = android.net.Uri.parse(link.toASCIIString())
                            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
                                .onFailure { controller.error = it.message ?: invalid }
                        }
                    }) { Text(stringResource(R.string.open_label)) }
                },
                dismissButton = {
                    Row {
                        if (link != null) TextButton(onClick = {
                            runCatching {
                                context.getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("URL", link.toASCIIString()))
                            }.onFailure { controller.error = it.message ?: invalid }
                            dismiss()
                        }) { Text(stringResource(R.string.copy_label)) }
                        TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) }
                    }
                })
        }
        is Overlay.Send -> {
            val target = controller.session(overlay.sessionId)
            val canSend = target?.status?.collectAsStateWithLifecycle()?.value == SessionStatus.Running
            val previewLimit = if (overlay.run) 16384 else 1000
            AlertDialog(onDismissRequest = dismiss,
                title = { Text(stringResource(if (!overlay.run) R.string.paste_multiple_lines else if (overlay.fromDraft) R.string.run_command else R.string.run_saved_command)) },
                text = {
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (target != null) CommandAuthority(target.executionIdentity)
                        Text(target?.let(controller::identity) ?: stringResource(R.string.no_selected_session), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                            Text(overlay.text.take(previewLimit), Modifier.fillMaxWidth().padding(12.dp), fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr))
                        }
                        if (overlay.text.length > previewLimit) Text(stringResource(R.string.paste_preview_truncated, previewLimit, overlay.text.length), style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = { Button(enabled = canSend, onClick = { controller.send(overlay, workspace) }) { Text(stringResource(if (overlay.run) R.string.run_label else R.string.paste_label)) } },
                dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) } })
        }
    }
}
