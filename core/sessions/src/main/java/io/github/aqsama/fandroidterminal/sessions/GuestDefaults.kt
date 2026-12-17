// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import android.content.Context
import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata

/** Null means inherit. An explicitly empty package plan disables provisioning. */
data class GuestDefaultValues(val profile: String?, val shell: String?, val directory: String?)

class GuestDefaults(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("workspace", Context.MODE_PRIVATE)

    fun raw(distribution: String): GuestDefaultValues = GuestDefaultsPolicy.read(store.all, distribution)

    /** One preference snapshot, so a save cannot mix the old shell with the new directory. */
    fun resolve(distribution: String): GuestDefaultValues = GuestDefaultsPolicy.resolve(store.all, distribution)
    fun profile(distribution: String): String = resolve(distribution).profile.orEmpty()
    fun rawProfile(distribution: String): String? = raw(distribution).profile
    fun rawShell(distribution: String): String? = raw(distribution).shell
    fun rawDirectory(distribution: String): String? = raw(distribution).directory
    fun shell(distribution: String): String? = resolve(distribution).shell
    fun directory(distribution: String): String = resolve(distribution).directory ?: "/root"

    fun save(distribution: String, profile: String?, shell: String?, directory: String?) {
        val values = GuestDefaultsPolicy.validated(distribution, GuestDefaultValues(profile, shell, directory))
        val editor = store.edit()
        listOf("profile" to values.profile, "shell" to values.shell, "directory" to values.directory)
            .forEach { (field, value) ->
                val key = "$field.$distribution"
                if (value == null) editor.remove(key) else editor.putString(key, value)
            }
        check(editor.commit()) { "Could not save guest defaults. Check storage and retry." }
    }
}

internal object GuestDefaultsPolicy {
    private val distributions = setOf("global", "debian", "ubuntu", "alpine")

    fun read(snapshot: Map<String, *>, distribution: String): GuestDefaultValues {
        fun value(field: String) = snapshot["$field.$distribution"] as? String
        return GuestDefaultValues(value("profile"), value("shell"), value("directory"))
    }

    fun resolve(snapshot: Map<String, *>, distribution: String): GuestDefaultValues {
        val global = read(snapshot, "global")
        val local = if (distribution in distributions) read(snapshot, distribution) else global
        return GuestDefaultValues(
            local.profile?.takeIf(::validProfile) ?: global.profile?.takeIf(::validProfile) ?: "",
            local.shell?.takeIf(::validPath) ?: global.shell?.takeIf(::validPath),
            local.directory?.takeIf(::validPath) ?: global.directory?.takeIf(::validPath) ?: "/root",
        )
    }

    fun validated(distribution: String, values: GuestDefaultValues): GuestDefaultValues {
        require(distribution in distributions) { "Unknown guest defaults target" }
        require(values.profile == null || validProfile(values.profile)) { "Enter a valid package plan (up to 16 KiB)" }
        require(values.shell == null || validPath(values.shell)) { "Shell must be an absolute guest path" }
        require(values.directory == null || validPath(values.directory)) { "Starting directory must be an absolute guest path" }
        return values
    }

    private fun validProfile(value: String): Boolean =
        value.length <= 16_384 && runCatching { PackageMetadata.names(value) }.isSuccess

    private fun validPath(value: String): Boolean =
        value.startsWith('/') && value.length <= 4096 && value.none(Char::isISOControl)
}
