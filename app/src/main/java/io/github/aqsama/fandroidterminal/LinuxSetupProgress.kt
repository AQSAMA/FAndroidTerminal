// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment

/** A download percentage is not a percentage of installation. Only a ready record
 * permits launching, even after all bytes have arrived. Packages run separately. */
internal enum class SystemStep { Prepare, Download, Extract, Configure, Check }

internal data class LinuxSetupProgress(val step: SystemStep, val downloadPercent: Int? = null) {
    companion object {
        private val transfer = Regex("""Downloading [^:\r\n]+: (100|[0-9]{1,2})%""")

        /** Presentation only. Never derive permissions or a persisted state from a message. */
        fun parse(stage: String): LinuxSetupProgress? = when {
            stage == "Preparing installation…" || stage == "Installing" -> LinuxSetupProgress(SystemStep.Prepare)
            stage.startsWith("Downloading ") && stage.endsWith("…") -> LinuxSetupProgress(SystemStep.Download)
            stage.startsWith("Downloading ") -> transfer.matchEntire(stage)?.let {
                LinuxSetupProgress(SystemStep.Download, it.groupValues[1].toInt())
            }
            stage.startsWith("Extracting ") && stage.endsWith("…") -> LinuxSetupProgress(SystemStep.Extract)
            stage == "Configuring DNS, certificates and storage…" -> LinuxSetupProgress(SystemStep.Configure)
            stage == "Checking the guest runtime…" -> LinuxSetupProgress(SystemStep.Check)
            else -> null
        }
    }
}

/** Keep the installed guest (or its retry card) at the progress lane's position,
 * without changing saved ordering or guessing the target from a display name. */
internal fun List<LinuxEnvironment>.withSetupFirst(id: String?): List<LinuxEnvironment> {
    if (id == null) return this
    val index = indexOfFirst { it.id == id }
    if (index <= 0) return this
    return toMutableList().apply { add(0, removeAt(index)) }
}
