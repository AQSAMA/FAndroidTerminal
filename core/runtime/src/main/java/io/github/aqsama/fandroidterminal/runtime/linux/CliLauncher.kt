// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.util.UUID

/** Arguments are individual values, not shell syntax. No tokenization or interpolation occurs. */
data class CliLauncher(
    val id: String,
    val name: String,
    val environmentId: String,
    val directory: String,
    val arguments: List<String>,
) {
    fun validated(): CliLauncher {
        requireCanonicalId(id)
        requireCanonicalId(environmentId)
        EnvironmentFiles.validateName(name)
        require(directory.startsWith('/') && directory.length <= 4096 && directory.none(Char::isISOControl)) {
            "Use an absolute guest directory"
        }
        // Read each value once. Do not retain a caller-owned list or re-read it after validation.
        val argv = buildList<String> {
            var remaining = 16384
            for (value in arguments) {
                require(size < 64) { "Provide an executable and at most 63 arguments" }
                if (isEmpty()) require(value.startsWith('/')) { "Use an absolute guest executable" }
                require(value.length <= remaining) { "Launcher arguments exceed the length limit" }
                require(value.none { it == '\u0000' || it == '\n' || it == '\r' }) {
                    "Arguments must be single-line values"
                }
                add(value)
                remaining -= value.length
            }
            require(isNotEmpty()) { "Provide an executable" }
        }
        return copy(arguments = argv)
    }

    private fun requireCanonicalId(value: String) {
        require(value.length == 36 && UUID.fromString(value).toString() == value) {
            "Invalid launcher or environment identity"
        }
    }
}
