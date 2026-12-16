// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

private val download = Regex("""Downloading [^:]+: (100|[0-9]{1,2})%""")
private val packageFailure = Regex("""Package (?:command|manager) exited (-?[0-9]+).*""")

/** Presentation only: persisted state and the installer's stage/progress contract stay unchanged. */
@Composable
internal fun operationLabel(value: String): String {
    val retrySuffix = when {
        value.endsWith(". Check storage and retry.") -> ". Check storage and retry." to R.string.operation_retry_storage
        value.endsWith(". Check storage/network and retry.") -> ". Check storage/network and retry." to R.string.operation_retry_network
        else -> null
    }
    val label = stageLabel(if (retrySuffix == null) value else value.removeSuffix(retrySuffix.first))
    return if (retrySuffix != null) label + "\n" + stringResource(retrySuffix.second) else label
}

@Composable
private fun stageLabel(value: String): String = when (value) {
    "Failed" -> stringResource(R.string.boundary_failed)
    "Reading external document…" -> stringResource(R.string.boundary_read_external)
    "Resolving starting directory…" -> stringResource(R.string.boundary_resolve_folder)
    "Installing OpenCode…" -> stringResource(R.string.boundary_opencode_installing)
    "Authorization required" -> stringResource(R.string.boundary_shizuku_grant)
    "Shizuku is not running. Start it in the Shizuku app." -> stringResource(R.string.boundary_shizuku_down)
    "Shizuku authorization denied", "Device root authorization denied" -> stringResource(R.string.boundary_denied)
    "Root authorization timed out" -> stringResource(R.string.boundary_timeout)
    "App ownership restored" -> stringResource(R.string.boundary_repaired)
    "Ownership recovery failed or root-chroot is still running" -> stringResource(R.string.boundary_repair_failed)
    "Launchers changed. Review and retry." -> stringResource(R.string.boundary_launcher_conflict)
    "Could not save launchers" -> stringResource(R.string.boundary_launcher_save)
    "Packages: Read" -> stringResource(R.string.package_read)
    "Packages: Refresh" -> stringResource(R.string.package_refresh)
    "Packages: Repair" -> stringResource(R.string.package_repair)
    "Packages: Review" -> stringResource(R.string.boundary_package_review)
    "Packages: Review removal" -> stringResource(R.string.package_remove_review)
    "Packages: Review upgrades" -> stringResource(R.string.package_upgrade)
    "Packages: Upgrade" -> stringResource(R.string.boundary_package_upgrade)
    "Packages: Install" -> stringResource(R.string.provision_running)
    "Packages: Details" -> stringResource(R.string.package_details)
    "Packages: Remove" -> stringResource(R.string.boundary_package_remove)
    "Pending" -> stringResource(R.string.provision_pending)
    "Installing packages", "Provisioning packages…" -> stringResource(R.string.provision_running)
    "Complete" -> stringResource(R.string.provision_complete)
    "Skipped" -> stringResource(R.string.provision_skipped)
    "Failed; rootfs ready. Retry or edit packages." -> stringResource(R.string.provision_failed)
    "Cancelled" -> stringResource(R.string.stage_cancelled)
    "Cancelled; rootfs ready. Retry or skip packages." -> stringResource(R.string.provision_cancelled)
    "Reading package metadata…" -> stringResource(R.string.package_read)
    "Discovering shells…" -> stringResource(R.string.discover_shells)
    "Exporting workspace backup…" -> stringResource(R.string.stage_backup)
    "Restoring workspace backup…" -> stringResource(R.string.stage_restore)
    "Ready" -> stringResource(R.string.stage_ready)
    "Installing", "Preparing installation…" -> stringResource(R.string.stage_preparing)
    "Deleting", "Deleting environment files…" -> stringResource(R.string.stage_deleting)
    "Configuring DNS, certificates and storage…" -> stringResource(R.string.stage_configuring)
    "Checking the guest runtime…" -> stringResource(R.string.stage_checking)
    "Saving settings…", "Saving name…" -> stringResource(R.string.saving_settings)
    "Cloning…" -> stringResource(R.string.stage_cloning)
    "Exporting backup…" -> stringResource(R.string.stage_backup)
    "Restoring backup…" -> stringResource(R.string.stage_restore)
    "Interrupted", "Interrupted — retry installation" -> stringResource(R.string.stage_interrupted)
    "Cancelled — retry when ready" -> stringResource(R.string.stage_cancelled)
    "Operation cancelled. Completed deletions cannot be undone; partial exports can be discarded." -> stringResource(R.string.operation_cancelled)
    else -> when {
        value.startsWith("Authorized · UID ") -> stringResource(R.string.boundary_uid, ltr(value.substringAfter(" · ")))
        packageFailure.matches(value) -> {
            val code = packageFailure.matchEntire(value)?.groupValues?.get(1).orEmpty()
            stringResource(R.string.boundary_package_exit, ltr(code)) + "\n" + stringResource(R.string.package_failed_help)
        }
        value.startsWith("Close this environment") -> stringResource(R.string.package_close_sessions)
        value.startsWith("Close selected environments") -> stringResource(R.string.backup_close_sessions)
        value.startsWith("Environment is busy") || value.startsWith("Wait for the current operation") -> stringResource(R.string.operation_busy)
        value.startsWith("Tool unavailable") || value.startsWith("Launcher directory unavailable") ||
            value.startsWith("Launcher environment unavailable") -> stringResource(R.string.launcher_repair_help)
        download.matches(value) -> stringResource(R.string.stage_download_progress, ltr(value.substringAfter(": ")))
        value.startsWith("Extracting ") && value.endsWith("…") -> stringResource(R.string.stage_extracting)
        value.startsWith("Downloading ") && value.endsWith("…") -> stringResource(R.string.stage_downloading)
        value.startsWith("Backing up ") -> stringResource(R.string.stage_backup_file, ltr(value.removePrefix("Backing up ")))
        value.startsWith("Restoring ") -> stringResource(R.string.stage_restore_file, ltr(value.removePrefix("Restoring ")))
        else -> value // Unknown technical diagnostics remain available verbatim.
    }
}
