// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
private fun RecoveryIdentity(guest: String?, path: String?, modifiedAt: Long?) {
    guest?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
    if (path != null) {
        Text(draftDisplayPath(path), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr,
            fontFamily = FontFamily.Monospace))
    } else {
        val locale = LocalResources.current.configuration.locales[0]
        val date = remember(locale, modifiedAt) {
            modifiedAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(it)) }
        }
        Text(if (date != null) stringResource(R.string.draft_copy_modified, date)
            else stringResource(R.string.draft_copy_unknown), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun RecoveryConsent(
    erase: Boolean, guest: String?, path: String?, modifiedAt: Long?, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val text = stringResource(if (erase) R.string.recovery_forget else R.string.recovery_enable)
    AlertDialog(onDismissRequest = dismiss, title = { Text(text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RecoveryIdentity(guest, path, modifiedAt)
                Text(stringResource(if (erase) R.string.recovery_forget_hint else R.string.recovery_policy))
            }
        },
        confirmButton = { TextButton(onClick = confirm) {
            Text(text, color = if (erase) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel_label)) } })
}

@Composable
internal fun RecoveryGate(draft: EditorDraft, guest: String, active: Boolean, later: () -> Unit) {
    val recovery = draft.recovery ?: return
    val phase = recovery.phase
    LaunchedEffect(recovery, phase, active) {
        if (active) when (phase) {
            RecoveryPhase.New -> recovery.inspect()
            RecoveryPhase.Found -> recovery.open()
            else -> Unit
        }
    }
    val ready = phase == RecoveryPhase.Available
    if (!ready && phase != RecoveryPhase.Unreadable && phase != RecoveryPhase.RemoveFailed) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    var erase by remember(recovery, phase, active) { mutableStateOf(false) }
    val path = recovery.offered?.path
    RecoveryGateContent(guest, path, active,
        if (phase == RecoveryPhase.RemoveFailed) R.string.recovery_remove_error else R.string.recovery_unreadable,
        resume = { if (ready) recovery.restore(draft) else recovery.open() },
        forget = { erase = true }, later = later, modifiedAt = recovery.modifiedAt)
    if (erase && active) RecoveryConsent(true, guest, path, recovery.modifiedAt, { erase = false }) {
        erase = false
        if (draft.recovery === recovery && draft.path == null && recovery.phase == phase) recovery.forget()
    }
}

@Composable
internal fun RecoveryGateContent(
    guest: String, path: String?, active: Boolean, error: Int,
    resume: () -> Unit, forget: () -> Unit, later: () -> Unit,
    modifiedAt: Long? = null,
) {
    val removing = path == null && error == R.string.recovery_remove_error
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(if (path == null) R.drawable.ic_info else R.drawable.ic_restore), null, Modifier.size(30.dp),
            tint = if (path == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text(stringResource(if (path == null) error else R.string.recovery_found),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RecoveryIdentity(guest, path, modifiedAt)
            }
        }
        if (!removing) Text(stringResource(if (path != null) R.string.recovery_found_detail
            else R.string.draft_copy_locked), style = MaterialTheme.typography.bodyMedium)
        if (!removing) Button(onClick = resume, enabled = active) {
            Text(stringResource(if (path != null) R.string.recovery_resume else R.string.retry_label))
        }
        TextButton(onClick = later, enabled = active) { Text(stringResource(R.string.return_to_terminal)) }
        HorizontalDivider()
        TextButton(onClick = forget, enabled = active) {
            Text(stringResource(if (removing) R.string.draft_retry_delete else R.string.recovery_forget),
                color = MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecoveryControls(draft: EditorDraft, active: Boolean, guest: String? = null) {
    val recovery = draft.recovery ?: return
    val phase = recovery.phase
    val identity = draft.files.editorIdentity
    if (!draft.dirty && phase != RecoveryPhase.RemoveFailed) return
    if (draft.path != draft.files.canonical && phase != RecoveryPhase.RemoveFailed) {
        SettingsHint(stringResource(R.string.recovery_link))
        return
    }
    var dialog by remember(identity, active) { mutableStateOf<Boolean?>(null) }
    val label = when (phase) {
        RecoveryPhase.Saving -> R.string.recovery_saving
        RecoveryPhase.Saved -> R.string.recovery_saved
        RecoveryPhase.WriteFailed -> R.string.recovery_write_error
        RecoveryPhase.Removing -> R.string.recovery_removing
        RecoveryPhase.RemoveFailed -> R.string.recovery_remove_error
        RecoveryPhase.Absent -> R.string.recovery_off
        else -> return
    }
    val failed = phase == RecoveryPhase.WriteFailed || phase == RecoveryPhase.RemoveFailed
    val canStop = phase in setOf(RecoveryPhase.Saved, RecoveryPhase.Saving, RecoveryPhase.WriteFailed)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        if (phase == RecoveryPhase.Absent) TextButton({ dialog = false }, enabled = active) {
            Text(stringResource(R.string.recovery_enable))
        }
        if (phase == RecoveryPhase.WriteFailed) TextButton({
            recovery.changed(draft, debounce = false)
        }, enabled = active) { Text(stringResource(R.string.retry_label)) }
        if (canStop || phase == RecoveryPhase.RemoveFailed) TextButton({ dialog = true }, enabled = active) {
            Text(stringResource(if (canStop) R.string.draft_stop_recovery else R.string.draft_retry_delete))
        }
    }
    dialog?.let { erase ->
        // A failed removal can refer to the previous file after Keep both.
        val path = draft.path.takeUnless { phase == RecoveryPhase.RemoveFailed }
        RecoveryConsent(erase, guest, path, recovery.modifiedAt, { dialog = null }) {
            dialog = null
            if (active && draft.recovery === recovery && draft.files.editorIdentity === identity && recovery.phase == phase) {
                if (erase && (canStop || phase == RecoveryPhase.RemoveFailed)) recovery.forget()
                else if (!erase && phase == RecoveryPhase.Absent) recovery.allow(draft, identity)
            }
        }
    }
}
