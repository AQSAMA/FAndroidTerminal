// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import java.io.File

/** App UID only. Do not inherit the parent process's loader or package-manager environment. */
object AndroidShell {
    private const val SHELL = "/system/bin/sh"
    private val systemEnvironment = mapOf(
        "SHELL" to SHELL,
        "PATH" to "/system/bin:/system/xbin:/vendor/bin",
        "TERM" to "xterm-256color",
        "COLORTERM" to "truecolor",
        "LANG" to "C.UTF-8",
        "PS1" to "android\$ ",
        "ANDROID_ROOT" to "/system",
        "ANDROID_DATA" to "/data",
        "ANDROID_RUNTIME_ROOT" to "/apex/com.android.runtime",
        "ANDROID_TZDATA_ROOT" to "/apex/com.android.tzdata",
        "ANDROID_I18N_ROOT" to "/apex/com.android.i18n",
    )

    fun specification(home: File, cache: File): ShellSpec {
        require(home.isDirectory) { "Shell home directory is unavailable" }
        require(cache.isDirectory) { "Shell temporary directory is unavailable" }
        return ShellSpec(
            executable = SHELL,
            arguments = listOf(SHELL, "-i"),
            cwd = home.absolutePath,
            environment = systemEnvironment + mapOf("HOME" to home.absolutePath, "TMPDIR" to cache.absolutePath),
        )
    }
}
