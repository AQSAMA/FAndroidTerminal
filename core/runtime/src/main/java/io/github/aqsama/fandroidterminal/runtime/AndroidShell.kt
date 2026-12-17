// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import java.io.File

/** App UID only. Do not inherit the parent process's loader or package-manager environment. */
object AndroidShell {
    private const val SHELL = "/system/bin/sh"
    private val interactive = buildList {
        add(SHELL)
        add("-i")
    }

    fun specification(home: File, cache: File): ShellSpec {
        val cwd = home.directoryPath("home")
        val scratch = cache.directoryPath("temporary")
        // Freeze the whitelist before the spec can cross a dispatcher or be copied for a job.
        val environment = buildMap {
            put("HOME", cwd)
            put("TMPDIR", scratch)
            put("PATH", "/system/bin:/system/xbin:/vendor/bin")
            put("TERM", "xterm-256color")
            put("COLORTERM", "truecolor")
            put("LANG", "C.UTF-8")
            put("SHELL", SHELL)
            put("PS1", "android\$ ")
            put("ANDROID_ROOT", "/system")
            put("ANDROID_DATA", "/data")
            put("ANDROID_RUNTIME_ROOT", "/apex/com.android.runtime")
            put("ANDROID_TZDATA_ROOT", "/apex/com.android.tzdata")
            put("ANDROID_I18N_ROOT", "/apex/com.android.i18n")
        }
        return ShellSpec(SHELL, interactive, cwd, environment)
    }

    private fun File.directoryPath(role: String): String {
        val directory = absoluteFile
        require(directory.isDirectory) { "Shell $role directory is unavailable" }
        return directory.path
    }
}
