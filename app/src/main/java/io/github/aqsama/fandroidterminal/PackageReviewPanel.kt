// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxImages

/** Display only. The original PackagePlan and service still own the operation. */
internal class PackageReviewTarget(
    val id: String, val guest: LinuxEnvironment?, val outcome: String?, val output: String?,
    val occupied: Boolean = false, val stage: String? = null,
)

internal enum class PackageRecoveryStep { Sessions, Read, Checking, Review }

@Composable
internal fun PackageRecoveryCard(
    step: PackageRecoveryStep, guest: String?, busy: Boolean, dismiss: () -> Unit, next: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth().padding(bottom = 6.dp), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(start = 12.dp, end = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.pkg_recovery_title), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall)
                IconButton(dismiss) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.pkg_recovery_dismiss))
                }
            }
            if (guest != null) SettingsHint(guest)
            val message = when (step) {
                PackageRecoveryStep.Sessions -> R.string.pkg_recovery_sessions
                PackageRecoveryStep.Read -> R.string.pkg_recovery_read
                PackageRecoveryStep.Checking -> R.string.pkg_recovery_checking
                PackageRecoveryStep.Review -> R.string.pkg_recovery_review
            }
            SettingsHint(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            val action = when (step) {
                PackageRecoveryStep.Sessions -> R.string.pkg_panel_review_sessions
                PackageRecoveryStep.Read -> R.string.pkg_local
                PackageRecoveryStep.Review -> R.string.pkg_recovery_simulate
                PackageRecoveryStep.Checking -> null
            }
            if (action != null) FilledTonalButton(next, Modifier.padding(top = 4.dp), enabled = !busy) {
                Text(stringResource(action))
            }
        }
    }
}

@Composable
internal fun PackageReviewPanel(
    plan: PackagePlan, targets: List<PackageReviewTarget>, applying: Boolean, running: Boolean,
    canApply: Boolean, dismiss: () -> Unit, apply: () -> Unit, stop: (() -> Unit)?,
    peers: List<LinuxEnvironment> = targets.mapNotNull { it.guest }, busy: Boolean = false,
    reviewSessions: ((String) -> Unit)? = null, returnToSelection: (() -> Unit)? = null,
    returnToCatalog: ((String) -> Unit)? = null, returnToTask: (() -> Unit)? = null,
    returnToTaskLabel: String? = null, reviewRefresh: ((String) -> Unit)? = null,
) {
    val remove = plan.intent == PackageIntent.Remove
    val title = when (plan.intent) {
        PackageIntent.Install -> if (applying) R.string.pkg_panel_install else R.string.pkg_install_preview
        PackageIntent.Remove -> if (applying) R.string.pkg_panel_remove else R.string.pkg_removal_preview
        else -> if (applying) R.string.pkg_panel_update else R.string.pkg_update_preview
    }
    val colors = MaterialTheme.colorScheme
    val completed = targets.count { it.outcome == "Complete" }
    val blocked = targets.any { it.occupied }
    val failed = targets.any { it.failed }
    val stopped = targets.any { it.outcome == "Cancelled" }
    val compactResult = applying && !running && targets.size == 1
    val canReturnToTask = applying && !running && completed == 1 && plan.installsGitFor(targets.singleOrNull()?.id)
    val intro: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            val status = when {
                !applying -> R.string.pkg_panel_preview
                running -> R.string.pkg_panel_running
                completed == plan.groups.size -> R.string.pkg_panel_all_completed
                completed > 0 -> R.string.pkg_panel_incomplete
                failed -> R.string.pkg_panel_apply_failed
                stopped -> R.string.stage_cancelled
                else -> R.string.pkg_results
            }
            Text(stringResource(status), style = MaterialTheme.typography.titleSmall,
                color = if (applying && !running && (failed || stopped)) colors.error else colors.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (applying) {
                SettingsHint(stringResource(R.string.pkg_panel_completed,
                    completed, plan.groups.size))
            } else {
                SettingsHint(if (plan.intent == PackageIntent.UpdateAll)
                    stringResource(R.string.pkg_panel_all, plan.groups.size)
                else stringResource(R.string.pkg_panel_count, plan.count, plan.groups.size))
            }
            if (plan.omitted > 0) Text(stringResource(R.string.pkg_omitted, plan.omitted),
                style = MaterialTheme.typography.bodyMedium,
                color = if (remove) colors.error else colors.onSurface)
            if (running) {
                SettingsHint(stringResource(R.string.pkg_working))
                if (stop != null) OutlinedButton(stop) {
                    Text(stringResource(if (applying) R.string.pkg_stop_batch else R.string.pkg_stop_preview))
                }
            }
            if (!applying && canApply) SettingsHint(stringResource(R.string.pkg_panel_review_hint))
        }
    }
    val card: @Composable (PackageReviewTarget) -> Unit = { target ->
        PackageTargetReview(target, peers, plan.groups.getValue(target.id), applying, running,
            intent = plan.intent, reviewSessions = reviewSessions?.let { review -> { review(target.id) } },
            returnToCatalog = returnToCatalog?.let { open -> { open(target.id) } },
            reviewRefresh = reviewRefresh?.takeIf { !busy }?.let { refresh -> { refresh(target.id) } })
    }
    // Apply belongs after the requests and the manager's actual simulation, not in the pinned header.
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!applying && !running && canApply) {
                if (remove) Text(stringResource(R.string.pkg_panel_remove_warning),
                    style = MaterialTheme.typography.bodyMedium, color = colors.error)
                val label = when (plan.intent) {
                    PackageIntent.Install -> R.string.package_apply_install
                    PackageIntent.Remove -> R.string.package_apply_remove
                    else -> R.string.package_apply_updates
                }
                Button(apply, Modifier.fillMaxWidth(),
                    colors = if (remove) ButtonDefaults.buttonColors(
                        containerColor = colors.error, contentColor = colors.onError)
                    else ButtonDefaults.buttonColors()) { Text(stringResource(label)) }
            } else if (!applying && !running && !blocked && !failed) {
                SettingsHint(stringResource(if (busy) R.string.operation_busy else R.string.pkg_need_review))
                if (returnToSelection != null) FilledTonalButton(returnToSelection, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.pkg_panel_back_selection))
                }
            } else if (applying && !running && completed != plan.groups.size) {
                SettingsHint(stringResource(if (stopped) R.string.pkg_panel_interrupted_write else R.string.pkg_panel_partial))
            }
            if (canReturnToTask && returnToTask != null && returnToTaskLabel != null) {
                Button(returnToTask, Modifier.fillMaxWidth()) { Text(returnToTaskLabel) }
            }
            if (!compactResult) TextButton(dismiss, Modifier.fillMaxWidth()) {
                Text(stringResource(if (running) R.string.pkg_panel_close_running else R.string.close_label))
            }
        }
    }
    val heading = stringResource(title)
    if (compactResult) {
        // Measure a one-guest receipt to its actual content height. Large text
        // or expanded output can scroll without moving the close control.
        PackageWindowFrame(heading, dismiss, running = false) {
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 6.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                card(targets.single())
                actions()
            }
        }
    } else PackageWindowContent(heading, dismiss, running) {
        item { intro() }
        items(targets, key = { it.id }) { card(it) }
        item { actions() }
    }
}

@Composable
private fun PackageTargetReview(
    target: PackageReviewTarget, peers: List<LinuxEnvironment>, names: List<String>, applying: Boolean,
    running: Boolean, intent: PackageIntent, reviewSessions: (() -> Unit)?,
    returnToCatalog: (() -> Unit)?, reviewRefresh: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val guest = target.guest
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (guest == null) {
                Text(stringResource(R.string.package_target_unavailable) + " " + ltr(target.id),
                    Modifier.semantics { heading() }, color = colors.error)
            } else {
                val image = LinuxImages.get(guest.distribution)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ContextBadge(guest.distribution, small = true)
                    Column(Modifier.weight(1f)) {
                        Text(bookGuestLabel(guest, peers), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium)
                        SettingsHint(ltr("${image.name} ${guest.release} · ${image.packageManager}"))
                    }
                }
            }
            val stage = target.stage
            val outcome = target.outcome
            val blocked = target.occupied && (!applying || target.failed)
            val completed = stage == null && outcome == "Complete"
            val installed = completed && applying && intent == PackageIntent.Install && names.isNotEmpty()
            if (!installed) {
                if (names.isEmpty()) Text(stringResource(R.string.pkg_update_scope), style = MaterialTheme.typography.bodyMedium)
                else Text(names.joinToString("  "), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            }
            val pending = outcome == "Pending" || outcome == null
            val exit = packageExitCode(outcome)
            val missing = target.failed && packageMissingDiagnostic(outcome, target.output)
            val missingName = if (missing) requestedMissingPackage(outcome, target.output, names) else null
            val status = when {
                blocked -> stringResource(R.string.pkg_panel_in_use)
                stage == "Reading package metadata…" -> operationLabel(stage)
                stage != null -> stringResource(if (applying) R.string.pkg_panel_running else R.string.pkg_panel_simulating)
                pending -> stringResource(if (running) R.string.pkg_panel_queued else R.string.pkg_panel_not_reviewed)
                installed -> stringResource(R.string.pkg_panel_installed, ltr(names.joinToString(", ")))
                completed -> stringResource(if (applying) R.string.pkg_panel_applied else R.string.pkg_panel_simulated)
                missingName != null -> stringResource(R.string.pkg_panel_missing_name, ltr(missingName))
                missing -> stringResource(R.string.pkg_panel_missing_unknown)
                target.failed -> stringResource(if (applying) R.string.pkg_panel_apply_failed else R.string.pkg_panel_preview_failed)
                else -> operationLabel(outcome.orEmpty())
            }
            val ink = when {
                blocked -> colors.error
                stage != null || completed -> colors.primary
                pending -> colors.onSurfaceVariant
                else -> colors.error
            }
            Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (completed && !blocked) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = ink)
                Text(status, style = MaterialTheme.typography.labelLarge, color = ink)
            }
            if (blocked) {
                SettingsHint(stringResource(R.string.pkg_panel_occupied))
                if (reviewSessions != null && !running) FilledTonalButton(reviewSessions) {
                    Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pkg_panel_review_sessions))
                }
            } else if (target.failed) {
                SettingsHint(stringResource(if (missing) R.string.pkg_panel_missing_hint else R.string.pkg_panel_failed_hint))
                if (!running && guest?.ready == true) {
                    // Recovery availability depends on the actual request, never on diagnostic text.
                    val canRefresh = reviewRefresh != null && exit != null && intent != PackageIntent.Remove && !target.occupied
                    if (canRefresh) FilledTonalButton(requireNotNull(reviewRefresh)) {
                        Text(stringResource(R.string.pkg_panel_review_refresh))
                    }
                    if (returnToCatalog != null && !canRefresh) FilledTonalButton(returnToCatalog) {
                        Text(stringResource(R.string.pkg_panel_back_catalog))
                    }
                }
            }

            val output = target.output?.takeIf { (!pending || stage != null) && it.isNotBlank() }
            // Keep a valid preview's entire available simulation visible before Apply.
            // Diagnostics and old previews of blocked requests need not compete with recovery.
            val showSimulation = !applying && !blocked && !target.failed && output != null
            if (showSimulation) {
                HorizontalDivider()
                SettingsHint(stringResource(R.string.pkg_panel_simulation))
                PackageOutput(requireNotNull(output))
            } else if (output != null || target.failed && !blocked) {
                var details by rememberSaveable(target.id, applying, outcome) { mutableStateOf(false) }
                TextButton({ details = !details }) {
                    Text(stringResource(if (details) R.string.pkg_panel_hide_details else R.string.pkg_panel_details))
                    Spacer(Modifier.width(6.dp))
                    Icon(painterResource(if (details) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down),
                        null, Modifier.size(18.dp))
                }
                if (details) {
                    if (exit != null) SettingsHint(stringResource(R.string.boundary_package_exit, ltr(exit)))
                    else if (target.failed && outcome != null) SettingsHint(operationLabel(outcome))
                    if (output != null) {
                        SettingsHint(stringResource(if (applying) R.string.package_output else R.string.pkg_panel_simulation))
                        PackageOutput(output)
                    }
                    if (exit != null) SettingsHint(stringResource(R.string.pkg_panel_recovery_details))
                }
            } else if (completed && !blocked) SettingsHint(stringResource(R.string.pkg_panel_no_output))
        }
    }
}

private val PackageReviewTarget.failed: Boolean
    get() = stage == null && outcome != null && outcome !in listOf("Complete", "Cancelled", "Pending")
