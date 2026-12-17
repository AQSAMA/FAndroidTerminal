// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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

@Composable
internal fun PackageReviewPanel(
    plan: PackagePlan, targets: List<PackageReviewTarget>, applying: Boolean, running: Boolean,
    canApply: Boolean, dismiss: () -> Unit, apply: () -> Unit, stop: (() -> Unit)?,
    peers: List<LinuxEnvironment> = targets.mapNotNull { it.guest }, busy: Boolean = false,
) {
    val remove = plan.intent == PackageIntent.Remove
    val title = when (plan.intent) {
        PackageIntent.Install -> if (applying) R.string.pkg_panel_install else R.string.pkg_install_preview
        PackageIntent.Remove -> if (applying) R.string.pkg_panel_remove else R.string.pkg_removal_preview
        else -> if (applying) R.string.pkg_panel_update else R.string.pkg_update_preview
    }
    val colors = MaterialTheme.colorScheme
    PackageWindowContent(stringResource(title), dismiss, running) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                val status = when {
                    !applying -> R.string.pkg_panel_preview
                    running -> R.string.pkg_panel_running
                    else -> R.string.pkg_results
                }
                Text(stringResource(status), style = MaterialTheme.typography.titleSmall,
                    color = colors.primary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (applying) {
                    SettingsHint(stringResource(R.string.pkg_panel_completed,
                        targets.count { it.outcome == "Complete" }, plan.groups.size))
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
                if (!applying) SettingsHint(stringResource(R.string.package_operation_warning))
            }
        }
        items(targets, key = { it.id }) { target ->
            PackageTargetReview(target, peers, plan.groups.getValue(target.id), applying)
        }
        // Apply belongs after the requests and the manager's actual simulation, not
        // in the pinned header or a shortcut that can bypass a later target.
        item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!applying && !running) {
                    if (!canApply) Text(stringResource(if (busy) R.string.operation_busy else R.string.pkg_need_review),
                        style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    if (remove) Text(stringResource(R.string.pkg_panel_remove_warning),
                        style = MaterialTheme.typography.bodyMedium, color = colors.error)
                    val label = when (plan.intent) {
                        PackageIntent.Install -> R.string.package_apply_install
                        PackageIntent.Remove -> R.string.package_apply_remove
                        else -> R.string.package_apply_updates
                    }
                    Button(apply, Modifier.fillMaxWidth(), enabled = canApply,
                        colors = if (remove) ButtonDefaults.buttonColors(
                            containerColor = colors.error, contentColor = colors.onError)
                        else ButtonDefaults.buttonColors()) { Text(stringResource(label)) }
                } else if (applying && !running && targets.any { it.outcome != "Complete" }) {
                    SettingsHint(stringResource(R.string.pkg_panel_partial))
                }
                TextButton(dismiss, Modifier.fillMaxWidth()) {
                    Text(stringResource(if (running) R.string.pkg_panel_close_running else R.string.close_label))
                }
            }
        }
    }
}

@Composable
private fun PackageTargetReview(
    target: PackageReviewTarget, peers: List<LinuxEnvironment>, names: List<String>, applying: Boolean,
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
            if (names.isEmpty()) Text(stringResource(R.string.pkg_update_scope), style = MaterialTheme.typography.bodyMedium)
            else Text(names.joinToString("  "), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))

            val stage = target.stage
            val outcome = target.outcome
            val complete = stage == null && outcome == "Complete"
            val pending = outcome == "Pending" || outcome == null
            val status = when {
                stage == "Reading package metadata…" -> operationLabel(stage)
                stage != null -> stringResource(if (applying) R.string.pkg_panel_running else R.string.pkg_panel_simulating)
                pending -> stringResource(R.string.pkg_panel_queued)
                complete -> stringResource(if (applying) R.string.pkg_panel_applied else R.string.pkg_panel_simulated)
                else -> operationLabel(outcome.orEmpty())
            }
            val ink = when {
                stage != null || complete -> colors.primary
                pending -> colors.onSurfaceVariant
                else -> colors.error
            }
            Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (complete) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = ink)
                Text(status, style = MaterialTheme.typography.labelLarge, color = ink)
            }
            if (target.occupied && !applying) Text(stringResource(R.string.pkg_panel_occupied),
                style = MaterialTheme.typography.bodyMedium, color = colors.error)

            val output = target.output
            if (!output.isNullOrBlank() && (!pending || stage != null)) {
                HorizontalDivider()
                SettingsHint(stringResource(if (applying) R.string.package_output else R.string.pkg_panel_simulation))
                PackageOutput(output)
            } else if (complete) SettingsHint(stringResource(R.string.pkg_panel_no_output))
        }
    }
}
