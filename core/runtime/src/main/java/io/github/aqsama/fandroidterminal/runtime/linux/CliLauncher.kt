// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.util.UUID

/** Arguments are individual values, not shell syntax. No tokenization or interpolation occurs. */
data class CliLauncher(val id: String, val name: String, val environmentId: String, val directory: String, val arguments: List<String>) {
    fun validated(): CliLauncher {
        require(UUID.fromString(id).toString() == id && UUID.fromString(environmentId).toString() == environmentId) {
            "Invalid launcher or environment identity"
        }
        EnvironmentFiles.validateName(name)
        require(directory.startsWith('/') && directory.length <= 4096 && directory.none(Char::isISOControl)) {
            "Use an absolute guest directory"
        }
        require(arguments.size in 1..64) { "Provide an executable and at most 63 arguments" }
        val snapshot = arguments.toList()
        require(snapshot.first().startsWith('/')) { "Use an absolute guest executable" }
        var remaining = 16384
        for (argument in snapshot) {
            require(argument.length <= remaining) { "Launcher arguments exceed the length limit" }
            require(argument.none { it == '\u0000' || it == '\n' || it == '\r' }) { "Arguments must be single-line values" }
            remaining -= argument.length
        }
        return copy(arguments = snapshot)
    }
}
