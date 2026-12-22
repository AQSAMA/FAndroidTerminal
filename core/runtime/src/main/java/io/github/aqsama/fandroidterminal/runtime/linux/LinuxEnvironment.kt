// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

/** Instances own their entire mutable rootfs, including /root. Sessions only borrow it. */
data class LinuxEnvironment(
    val id: String,
    val name: String,
    val state: String = "Not installed",
    val dns: String = "1.1.1.1",
    val compatibility: Boolean = true,
    val startDirectory: String = "/root",
    val shell: String = "/bin/bash",
    val variables: String = "",
    val distribution: String = "debian",
    val release: String = "13.7",
    val provisioning: String = "",
    val packagePlan: String = "",
    val inheritShell: Boolean = false,
    val inheritDirectory: Boolean = false,
) {
    val ready: Boolean get() = state == "Ready"

    fun validated(): LinuxEnvironment = apply { checkedVariables() }

    /** Launch validates once, then passes the exact checked arguments to env(1). */
    internal fun checkedVariables(): List<String> {
        LinuxImages.get(distribution)
        require(releasePattern.matches(release)) { "Invalid distribution release" }
        EnvironmentFiles.validateName(name)
        EnvironmentFiles.validateDns(dns)
        require(guestPath(startDirectory) && guestPath(shell)) {
            "Shell and starting directory must be absolute guest paths"
        }
        return guestVariables()
    }

    fun guestVariables(): List<String> {
        require(variables.length <= 16384) { "Environment variables exceed 16 KiB" }
        if (variables.isBlank()) return emptyList()
        return buildList {
            for (line in variables.lineSequence()) {
                if (line.isBlank()) continue
                val equals = line.indexOf('=')
                require(equals > 0 && allowedKey(line.substring(0, equals)) && line.none(Char::isISOControl)) {
                    "Use KEY=value per line; loader, PRoot and core shell variables are reserved"
                }
                add(line)
            }
        }
    }

    private companion object {
        val releasePattern = Regex("[A-Za-z0-9._-]{1,40}")
        val keyPattern = Regex("[A-Za-z_][A-Za-z0-9_]*")
        val reserved = setOf("PATH", "HOME", "SHELL", "TMPDIR")

        fun guestPath(value: String) = value.startsWith('/') && value.length <= 4096 && value.none(Char::isISOControl)
        fun allowedKey(key: String) = keyPattern.matches(key) && !key.startsWith("LD_") &&
            !key.startsWith("PROOT_") && key !in reserved
    }
}
