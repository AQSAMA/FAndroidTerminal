// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp

@Composable
private fun RecoveryConsent(erase: Boolean, dismiss: () -> Unit, confirm: () -> Unit) {
    val text = stringResource(if (erase) R.string.recovery_forget else R.string.recovery_enable)
    AlertDialog(onDismissRequest = dismiss, title = { Text(text) },
        text = { Text(stringResource(if (erase) R.string.recovery_forget_hint else R.string.recovery_policy)) },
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
    RecoveryGateContent(guest, recovery.offered?.path, active,
        if (phase == RecoveryPhase.RemoveFailed) R.string.recovery_remove_error else R.string.recovery_unreadable,
        resume = { if (ready) recovery.restore(draft) else if (phase == RecoveryPhase.RemoveFailed) recovery.forget() else recovery.open() },
        forget = { erase = true }, later = later)
    if (erase && active) RecoveryConsent(true, { erase = false }) {
        erase = false
        if (recovery.phase == phase) recovery.forget()
    }
}

@Composable
internal fun RecoveryGateContent(
    guest: String, path: String?, active: Boolean, error: Int,
    resume: () -> Unit, forget: () -> Unit, later: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(30.dp),
            tint = if (path == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text(stringResource(if (path == null) error else R.string.recovery_found),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(guest, style = MaterialTheme.typography.titleMedium)
        if (path != null) {
            Text(path, style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr,
                fontFamily = FontFamily.Monospace))
            Text(stringResource(R.string.recovery_found_detail), style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = resume, enabled = active) {
            Text(stringResource(if (path != null) R.string.recovery_resume else R.string.retry_label))
        }
        TextButton(onClick = later, enabled = active) { Text(stringResource(R.string.return_to_terminal)) }
        if (path != null || error != R.string.recovery_remove_error) TextButton(onClick = forget, enabled = active) {
            Text(stringResource(R.string.recovery_forget), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun RecoveryControls(draft: EditorDraft, active: Boolean) {
    val recovery = draft.recovery ?: return
    val phase = recovery.phase
    val identity = draft.files.editorIdentity
    if (!draft.dirty && phase != RecoveryPhase.RemoveFailed) return
    if (draft.path != draft.files.canonical) {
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
    Column(Modifier.fillMaxWidth()) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            if (phase == RecoveryPhase.Absent) TextButton({ dialog = false }, enabled = active) {
                Text(stringResource(R.string.recovery_enable))
            }
            if (failed) TextButton({
                if (phase == RecoveryPhase.RemoveFailed) recovery.forget()
                else recovery.changed(draft, debounce = false)
            }, enabled = active) { Text(stringResource(R.string.retry_label)) }
            if (canStop) TextButton({ dialog = true }, enabled = active) {
                Text(stringResource(R.string.recovery_stop))
            }
        }
    }
    dialog?.let { erase ->
        RecoveryConsent(erase, { dialog = null }) {
            dialog = null
            if (active && draft.files.editorIdentity === identity && recovery.phase == phase) {
                if (erase && canStop) recovery.forget()
                else if (!erase && phase == RecoveryPhase.Absent) recovery.allow(draft, identity)
            }
        }
    }
}
