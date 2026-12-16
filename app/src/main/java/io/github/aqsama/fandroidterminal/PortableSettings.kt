// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import io.github.aqsama.fandroidterminal.designsystem.WorkspacePaletteStyles
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.PackageMetadata
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/** Explicit portable allowlist. No Android Keystore entries, live sessions or terminal output. */
internal class PortableSettings(private val context: Context) {
    private val store = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)

    companion object {
        val groups = linkedMapOf(
            "appearance" to listOf("font", "palette", "terminalFont", "appTheme", "keepAwake", "accentSource", "accentHue", "accentChroma", "trueBlack", "dynamicColors", "paletteStyle"),
            "input" to listOf("keys", "snippets", "hapticKeys", "confirmPaste", "bell"),
            "startup" to listOf("startup", "launchers"),
            "defaults" to listOf("global", "debian", "ubuntu", "alpine").flatMap { listOf("profile.$it", "shell.$it", "directory.$it") },
        )
        private val keys = groups.values.flatten().toSet()
        private val flags = setOf("keepAwake", "trueBlack", "dynamicColors", "hapticKeys", "confirmPaste")
        private val ranges = mapOf("font" to 8..28, "accentHue" to 0..359, "accentChroma" to 20..90)
        private val startupTargets = setOf("Android", "Sessions", "Environments")
        private val launcherFields = setOf("id", "name", "environmentId", "directory", "arguments")
        private const val MAX_PORTABLE_BYTES = 1024 * 1024
        private const val MAX_SNIPPET_CHARS = 16384
        private const val MAX_LAUNCHERS = 50
    }

    fun availableGroups(): Set<String> {
        val stored = store.all.keys
        return groups.filterValues { group -> group.any { it in stored } }.keys
    }

    /** Preview changes are written only to the backup. The live preference store is untouched. */
    fun export(selected: Set<String>, onOmitted: (Set<String>) -> Unit = {}): ByteArray {
        val snapshot = store.all
        val omitted = linkedSetOf<String>()
        val json = JSONObject()
        for (key in selectedKeys(selected)) {
            val raw = snapshot[key] ?: continue
            val range = ranges[key]
            val value = when {
                range != null && raw is Int -> raw.coerceIn(range)
                key == "snippets" && raw is String && raw.length > MAX_SNIPPET_CHARS ->
                    exportFailure(R.string.backup_validation_commands_too_large)
                key == "launchers" && raw is String -> localLaunchers(raw) { omitted.add(key) }
                else -> raw
            }
            if (value != null && runCatching { validateSetting(key, value) }.isSuccess) json.put(key, value)
            else omitted.add(key)
        }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_PORTABLE_BYTES) exportFailure(R.string.backup_validation_settings_too_large)
        validate(bytes)
        if (omitted.isNotEmpty()) onOmitted(omitted.toSet())
        return bytes
    }

    fun validate(bytes: ByteArray): JSONObject {
        require(bytes.size <= MAX_PORTABLE_BYTES)
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (error: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException("Invalid backup settings encoding", error)
        }
        require('\u0000' !in text)
        val json = try {
            val reader = JSONTokener(text)
            val root = reader.nextValue()
            require(root is JSONObject && reader.nextClean() == '\u0000') { "Invalid backup settings document" }
            root
        } catch (error: org.json.JSONException) {
            throw IllegalArgumentException("Invalid backup settings document", error)
        }
        for (key in json.keys()) {
            require(key in keys) { "Unknown backup setting" }
            validateSetting(key, json.get(key))
        }
        return json
    }

    private fun validateSetting(key: String, value: Any) {
        ranges[key]?.let { range ->
            require(value is Int && value in range) { "Invalid setting value: $key" }
            return
        }
        if (key in flags) {
            require(value is Boolean) { "Invalid setting type: $key" }
            return
        }
        require(value is String) { "Invalid setting type: $key" }
        when (key) {
            // A previously offered face or scheme can be absent from this version's catalogue.
            "palette", "terminalFont" -> require(value.length <= 64)
            "accentSource" -> require(AccentSource.entries.any { it.name == value })
            "bell" -> require(BellMode.entries.any { it.name == value })
            "paletteStyle" -> require(value in WorkspacePaletteStyles)
            "appTheme" -> require(AppTheme.entries.any { it.name == value })
            "keys" -> QuickKeyLayout.parse(value)
            "snippets" -> require(value.length <= MAX_SNIPPET_CHARS)
            "startup" -> require(value in startupTargets || runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false))
            "launchers" -> {
                val rows = parseLaunchers(value)
                require(rows.length() <= MAX_LAUNCHERS)
                val ids = hashSetOf<String>()
                repeat(rows.length()) { index ->
                    require(ids.add(readLauncher(rows, index).id)) { "Duplicate saved launcher" }
                }
            }
            else -> if (key.startsWith("profile.")) {
                // Legacy files allowed any representation of the bounded package selection.
                PackageMetadata.names(value)
            } else {
                require(value.startsWith('/') && value.length <= 4096 && value.none(Char::isISOControl))
            }
        }
    }

    private fun parseLaunchers(value: String): JSONArray = try {
        require('\u0000' !in value)
        val reader = JSONTokener(value)
        val rows = reader.nextValue()
        require(rows is JSONArray && reader.nextClean() == '\u0000') { "Invalid saved launcher list" }
        rows
    } catch (error: org.json.JSONException) {
        throw IllegalArgumentException("Invalid saved launcher list", error)
    }

    private fun readLauncher(rows: JSONArray, index: Int, strict: Boolean = true): CliLauncher = try {
        val row = rows.getJSONObject(index)
        if (strict) require(row.keys().asSequence().toSet() == launcherFields) { "Unknown or missing saved launcher fields" }
        val argv = row.getJSONArray("arguments")
        require(argv.length() in 1..64)
        fun text(name: String) = row.get(name) as? String ?: error("Invalid saved launcher field")
        CliLauncher(text("id"), text("name"), text("environmentId"), text("directory"),
            List(argv.length()) { slot -> argv.get(slot) as? String ?: error("Invalid saved launcher argument") }).validated()
    } catch (error: org.json.JSONException) {
        throw IllegalArgumentException("Invalid saved launcher", error)
    } catch (error: IllegalStateException) {
        throw IllegalArgumentException("Invalid saved launcher", error)
    }

    /** Keep valid rows even when the stored list also contains malformed or duplicate entries. */
    private fun localLaunchers(value: String, omitted: () -> Unit): String? {
        if (value.toByteArray(Charsets.UTF_8).size > MAX_PORTABLE_BYTES) {
            exportFailure(R.string.backup_validation_launchers_too_large)
        }
        val input = runCatching { parseLaunchers(value) }.getOrNull() ?: return null
        val rows = JSONArray()
        val ids = hashSetOf<String>()
        repeat(input.length()) { index ->
            val item = runCatching { readLauncher(input, index, strict = false) }.getOrNull()
            if (item == null || !ids.add(item.id)) omitted()
            else {
                if (rows.length() == MAX_LAUNCHERS) exportFailure(R.string.backup_validation_launchers_too_large)
                if (input.getJSONObject(index).keys().asSequence().toSet() != launcherFields) omitted()
                rows.put(JSONObject().put("id", item.id).put("name", item.name)
                    .put("environmentId", item.environmentId).put("directory", item.directory)
                    .put("arguments", JSONArray(item.arguments)))
            }
        }
        return if (rows.length() == 0 && input.length() > 0) null else rows.toString()
    }

    private fun selectedKeys(selected: Set<String>): List<String> {
        require(groups.keys.containsAll(selected)) { "Unknown backup settings group" }
        return groups.filterKeys { it in selected }.values.flatten()
    }

    private fun exportFailure(message: Int): Nothing = throw IllegalArgumentException(context.getString(message))

    fun restore(bytes: ByteArray, selected: Set<String>, identities: Map<String, String>, available: Set<String> = emptySet()) {
        val fields = selectedKeys(selected)
        val json = validate(bytes)
        if ("startup" in fields && json.has("startup")) {
            val startup = json.getString("startup")
            if (startup !in startupTargets) json.put("startup", identities[startup] ?: startup.takeIf { it in available } ?: "Environments")
        }
        if ("launchers" in fields && json.has("launchers")) {
            val old = parseLaunchers(json.getString("launchers"))
            repeat(old.length()) { index ->
                val row = old.getJSONObject(index)
                row.put("environmentId", identities[row.getString("environmentId")] ?: row.getString("environmentId"))
                row.put("id", UUID.randomUUID().toString())
            }
            json.put("launchers", old.toString())
        }
        val editor = store.edit()
        for (key in fields) {
            if (json.has(key)) when (val value = json.get(key)) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is String -> editor.putString(key, value)
                else -> error("Unsupported preference type")
            }
        }
        check(editor.commit()) { "Cannot save restored settings; environment copies are preserved" }
    }
}
