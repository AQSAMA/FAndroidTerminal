// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class PortableSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val backup = PortableSettings(context)
    private lateinit var live: Preferences

    private val personal = setOf("appearance", "input")
    private val startup = setOf("startup")
    private val guest = UUID(1, 1).toString()
    private val tool = CliLauncher(
        UUID(2, 1).toString(), "Tool", guest, "/root", listOf("/usr/bin/tool", "literal space"),
    )

    @Before fun emptyWorkspace() {
        check(store.edit().clear().commit())
        live = Preferences(context)
    }

    // Build wire fixtures independently of the exporter. Launchers are a nested JSON string.
    private fun document(vararg fields: Pair<String, Any>): ByteArray {
        val json = JSONObject()
        for ((key, value) in fields) json.put(key, value)
        return json.toString().encodeToByteArray()
    }

    private fun row(item: CliLauncher = tool) = JSONObject()
        .put("id", item.id).put("environmentId", item.environmentId)
        .put("name", item.name).put("directory", item.directory)
        .put("arguments", JSONArray(item.arguments))

    private fun restore(bytes: ByteArray, groups: Set<String>) {
        backup.restore(bytes, groups, emptyMap())
        live.reload()
    }

    private fun reject(label: String, bytes: ByteArray) {
        val snapshot = store.all.toMap()
        assertThrows(label, IllegalArgumentException::class.java) { backup.validate(bytes) }
        assertThrows(label, IllegalArgumentException::class.java) {
            backup.restore(bytes, PortableSettings.groups.keys, emptyMap())
        }
        assertEquals(label, snapshot, store.all)
    }

    @Test fun importedScalarsRequireTheirDeclaredTypeAndKnownNames() {
        val badValues = listOf(
            "font" to "14", "font" to 14.5, "keepAwake" to "true", "keepAwake" to JSONObject.NULL,
            "snippets" to 14, "profile.global" to 123, "trueBlack" to "yes", "accentChroma" to 10,
            "bell" to "Loud", "accentSource" to "Rainbow", "bad" to true, "startup" to "missing",
            "paletteStyle" to "RetiredStyle", "appTheme" to "dark", "confirmPaste" to 1,
        )
        for ((key, value) in badValues) reject("$key=$value", document(key to value))
    }

    @Test fun integerLimitsAreInclusiveButImportsNeverClamp() {
        for ((key, range) in mapOf("font" to 8..28, "accentHue" to 0..359, "accentChroma" to 20..90)) {
            for (endpoint in listOf(range.first, range.last)) {
                restore(document(key to endpoint), setOf("appearance"))
                assertEquals(key, endpoint, store.all[key])
            }
            for (outside in listOf(range.first - 1, range.last + 1)) {
                reject("$key=$outside", document(key to outside))
            }
        }
    }

    @Test fun parserRequiresOneCompleteUtf8ObjectWithinTheByteBudget() {
        val multibyte = document("snippets" to "مرحبا")
        val padded = multibyte + ByteArray(1_048_576 - multibyte.size) { 32 }
        assertEquals("مرحبا", backup.validate(padded).getString("snippets"))
        reject("one excess byte", padded + 32.toByte())
        reject("broken UTF-8", "{\"snippets\":\"".encodeToByteArray() + 0xc3.toByte() + "\"}".encodeToByteArray())
        for (bad in listOf("", "[]", "{", "{\"font\":12} trailing", "{}{}", "{}\u0000{}")) {
            reject("invalid document: $bad", bad.encodeToByteArray())
        }
    }

    @Test fun validationPrecedesAnyWriteEvenForAnUnselectedBadField() {
        live.setTerminalFont(17)
        live.setSnippets("keep")
        val corrupt = listOf(
            "keys" to "Esc :: :: |", "snippets" to "x".repeat(16_385),
            "shared-workspace" to true, "directory.debian" to "../not-absolute",
            "shell.global" to "/bin/sh\nhidden", "profile.alpine" to "git && curl",
        )
        val before = store.all.toMap()
        for (field in corrupt) {
            val mixed = document("font" to 20, field)
            reject(field.first, mixed)
            assertThrows(field.first, IllegalArgumentException::class.java) {
                restore(mixed, setOf("appearance"))
            }
            assertEquals(field.first, before, store.all)
        }
        live.reload()
        assertEquals(17, live.font)
        assertEquals("keep", live.snippets)
    }

    @Test fun appearanceAndInputSurviveAResetAndReload() {
        with(live) {
            setTerminalScheme("Nord")
            setTerminalTypeface("FiraCode")
            setTerminalFont(17)
            setAppTheme(AppTheme.Dark)
            setAccentSource(AccentSource.Custom)
            setAccent(275, 80)
            setTrueBlack(true)
            setBell(BellMode.Flash)
            setHapticKeys(false)
            setConfirmMultilinePaste(false)
        }
        val bytes = backup.export(personal)
        live.resetAppearance()
        live.setBell(BellMode.Off)
        live.setHapticKeys(true)
        live.setConfirmMultilinePaste(true)
        restore(bytes, personal)
        with(live) {
            assertEquals("Nord", palette)
            assertEquals("FiraCode", terminalFont)
            assertEquals(17, font)
            assertEquals(AppTheme.Dark, appTheme)
            assertEquals(AccentSource.Custom, accentSource)
            assertEquals(275, accentHue)
            assertEquals(80, accentChroma)
            assertTrue(trueBlack)
            assertEquals(BellMode.Flash, bell)
            assertFalse(hapticKeys)
            assertFalse(confirmMultilinePaste)
        }
    }

    @Test fun preCatalogueBackupsKeepThemeAndInferAnAccentWithoutPersistingTheFallback() {
        val old = document("palette" to "Retired", "appTheme" to "Light", "dynamicColors" to true, "font" to 12)
        backup.restore(old, setOf("appearance"), emptyMap())
        val reopened = Preferences(context)
        assertEquals(AccentSource.Wallpaper, reopened.accentSource)
        assertEquals(AppTheme.Light, reopened.appTheme)
        assertEquals(TerminalSchemes.default.id, reopened.palette)
        assertEquals(12, reopened.font)
        assertEquals("Retired", store.getString("palette", null))
        assertFalse(store.contains("accentSource"))
        restore(document("dynamicColors" to false, "accentHue" to 0), setOf("appearance"))
        assertEquals(AccentSource.Custom, live.accentSource)
    }

    @Test fun selectionDoesNotIncludeHistoryHintsOrTerminalOutput() {
        live.setSnippets("printf hello")
        live.setTerminalFont(19)
        live.visit("/root/private-project")
        live.dismissLinuxHint()
        check(store.edit().putString("transcript", "not part of a backup").commit())
        assertEquals(personal, backup.availableGroups())
        val input = backup.export(setOf("input"))
        assertEquals(setOf("snippets"), JSONObject(input.decodeToString()).keys().asSequence().toSet())
        val everything = backup.export(PortableSettings.groups.keys)
        assertEquals(setOf("font", "snippets"), JSONObject(everything.decodeToString()).keys().asSequence().toSet())

        live.setTerminalFont(22)
        live.setSnippets("other")
        restore(input, setOf("input"))
        assertEquals("printf hello", live.snippets)
        assertEquals(22, live.font)
        assertEquals("/root/private-project", live.recent.lines().first())
        assertTrue(live.linuxHintDismissed)
        assertEquals("not part of a backup", store.getString("transcript", null))
    }

    @Test fun everyGroupCombinationWritesOnlyTheRequestedSubset() {
        val fields = mapOf(
            "appearance" to ("font" to 19), "input" to ("snippets" to "printf hello"),
            "startup" to ("startup" to "Sessions"), "defaults" to ("directory.ubuntu" to "/srv/projects"),
        )
        val all = document(*fields.values.toTypedArray())
        for (mask in 0 until (1 shl fields.size)) {
            val selected = fields.keys.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            check(store.edit().clear().commit())
            restore(all, selected)
            assertEquals(selected.toString(), selected.associate { fields.getValue(it) }, store.all)
            assertEquals(selected, backup.availableGroups())
        }
        val unknown = setOf("input", "private")
        val before = store.all.toMap()
        assertThrows(IllegalArgumentException::class.java) { backup.export(unknown) }
        assertThrows(IllegalArgumentException::class.java) { restore(document("snippets" to "new"), unknown) }
        assertEquals(before, store.all)
    }

    @Test fun legacyKeysAndExplicitEmptyRowsNormalizeOnceWithoutLosingPipe() {
        val migrations = mapOf(
            "Esc Ctrl Alt Tab |" to "Esc Ctrl Alt :: Tab |",
            ":: Tab |" to ":: Tab |",
            "Esc | ::" to "Esc | ::",
            "::" to "::",
            "Esc | :: Tab | Esc" to "Esc | :: Tab",
        )
        for ((original, canonical) in migrations) {
            restore(document("keys" to original), setOf("input"))
            assertEquals(original, canonical, live.keys)
            live.setKeys(QuickKeyLayout.parse(live.keys))
            val exported = backup.validate(backup.export(setOf("input")))
            assertEquals(original, canonical, exported.getString("keys"))
        }
    }

    @Test fun commandImportPreservesTextButReviewRejectsHiddenControls() {
        val commands = listOf("printf 'مرحبا'", "echo\u001b[31m", "echo\u202e text", "pwd\tmore", "a\u2066b")
        restore(document("snippets" to commands.joinToString("\n")), setOf("input"))
        assertEquals(commands, live.snippetList)
        assertNull(savedCommandError(live.snippetList.first()))
        for (unsafe in live.snippetList.drop(1) + "one\ntwo") {
            assertEquals(R.string.boundary_command_invalid, savedCommandError(unsafe))
        }
        val limit = "س".repeat(16_384)
        live.setSnippets(limit)
        assertNull(savedCommandError(limit))
        assertEquals(limit, backup.validate(backup.export(setOf("input"))).getString("snippets"))
        assertEquals(R.string.boundary_command_length, savedCommandError(limit + "a"))
    }

    @Test fun exportRepairsOnlyThePortableCopyAndReportsOmittedFields() {
        check(store.edit().putInt("font", 45).putInt("accentHue", -12).putInt("accentChroma", 200)
            .putString("palette", "Retired scheme").putString("terminalFont", "Retired font")
            .putString("paletteStyle", "RetiredStyle").putString("keepAwake", "true")
            .putString("snippets", "literal").commit())
        val original = store.all.toMap()
        val warnings = mutableListOf<Set<String>>()
        val bytes = backup.export(personal) { warnings.add(it) }
        assertEquals(original, store.all)
        assertEquals(listOf(setOf("paletteStyle", "keepAwake")), warnings)
        val expected = mapOf(
            "font" to 28, "accentHue" to 0, "accentChroma" to 90, "palette" to "Retired scheme",
            "terminalFont" to "Retired font", "snippets" to "literal",
        )
        val exported = backup.validate(bytes)
        assertEquals(expected, exported.keys().asSequence().associateWith { exported.get(it) })
        check(store.edit().clear().putBoolean("keepAwake", false).commit())
        restore(bytes, personal)
        assertEquals(expected + ("keepAwake" to false), store.all)
        assertEquals(28, live.font)
        assertEquals("literal", live.snippets)
    }

    @Test fun oversizedCommandsBlockSelectedExportOnlyAndAreNeverTruncated() {
        val commands = "echo 42\n".repeat(2500)
        check(store.edit().putString("snippets", commands).putInt("font", 18).commit())
        val failure = assertThrows(IllegalArgumentException::class.java) { backup.export(personal) }
        assertEquals(context.getString(R.string.backup_validation_commands_too_large), failure.message)
        val appearance = backup.validate(backup.export(setOf("appearance")))
        assertEquals(18, appearance.getInt("font"))
        assertEquals(commands, store.getString("snippets", null))
    }

    @Test fun upgradesWithoutAStoredTargetUseRunbookAndExplicitChoicesSurviveReloadAndBackup() {
        assertEquals("Runbook", live.startup)
        check(store.edit().putInt("font", 17).putString("startup", "obsolete").commit())
        live.reload()
        assertEquals("Runbook", live.startup)
        assertEquals("obsolete", store.getString("startup", null))
        for (target in listOf("Android", "Sessions", "Environments", "Runbook")) {
            live.setStartup(target)
            assertEquals(target, Preferences(context).startup)
            val bytes = backup.export(startup)
            assertEquals(target, backup.validate(bytes).getString("startup"))
            live.setStartup(if (target == "Android") "Runbook" else "Android")
            restore(bytes, startup)
            assertEquals(target, live.startup)
            assertEquals(17, live.font)
        }
    }

    @Test fun restoreRefreshesShortcutIdsAndBindsStartupToTheRightGuest() = runBlocking {
        val copy = UUID(1, 2).toString()
        val unaffected = tool.copy(id = UUID(2, 2).toString(), environmentId = UUID(1, 3).toString())
        live.saveLaunchers(listOf(tool, unaffected))
        live.setStartup(guest)
        val original = backup.export(startup)
        val seen = mutableSetOf(tool.id, unaffected.id)

        fun checkRestore(available: Set<String>, remap: Map<String, String>, expected: String) {
            backup.restore(original, startup, remap, available + unaffected.environmentId)
            live.reload()
            assertEquals(expected, live.startup)
            assertEquals(2, live.launchers.size)
            val (first, second) = live.launchers
            assertTrue(seen.add(first.id))
            assertTrue(seen.add(second.id))
            assertEquals(tool.copy(id = first.id, environmentId = remap[guest] ?: guest), first)
            assertEquals(unaffected.copy(id = second.id), second)
        }
        checkRestore(setOf(guest), emptyMap(), guest)
        checkRestore(emptySet(), emptyMap(), "Environments")
        checkRestore(setOf(copy), mapOf(guest to copy), copy)
        checkRestore(setOf(guest, copy), mapOf(guest to copy), copy)
    }

    @Test fun localLauncherRepairPreservesOrderAndFirstOccurrenceWithoutRewritingStorage() {
        val other = tool.copy(id = UUID(2, 2).toString(), arguments = listOf("/usr/bin/bar", "value"))
        val malformed = row(tool.copy(id = UUID(2, 3).toString()))
            .put("arguments", JSONArray().put("/usr/bin/bar").put(42))
        val raw = JSONArray()
            .put(JSONObject()).put(row()).put(row()).put(malformed)
            .put(row(other).put("legacyIcon", "tool")).put(row(tool.copy(name = "Duplicate")))
            .toString()
        check(store.edit().putString("launchers", raw).commit())
        live.reload()
        assertEquals(listOf(tool, other), live.launchers)
        val warnings = mutableListOf<Set<String>>()
        val bytes = backup.export(startup) { warnings.add(it) }
        assertEquals(listOf(setOf("launchers")), warnings)
        assertEquals(raw, store.getString("launchers", null))
        val repaired = JSONArray(backup.validate(bytes).getString("launchers"))
        assertEquals(2, repaired.length())
        for ((index, expected) in listOf(tool, other).withIndex()) {
            val actual = repaired.getJSONObject(index)
            assertEquals(expected.id, actual.getString("id"))
            assertEquals(JSONArray(expected.arguments).toString(), actual.getJSONArray("arguments").toString())
            assertFalse(actual.has("legacyIcon"))
        }
    }

    @Test fun importedLaunchersRejectDuplicateIdsBadArgumentsAndUnknownFieldsInsteadOfRepairing() {
        val invalid = mapOf(
            "duplicate" to JSONArray().put(row()).put(row()).toString(),
            "non-string argument" to JSONArray().put(row().put("arguments", JSONArray().put("/bin/tool").put(42))).toString(),
            "extra field" to JSONArray().put(row().put("extra", "unknown")).toString(),
            "missing field" to JSONArray().put(row().apply { remove("name") }).toString(),
            "relative executable" to JSONArray().put(row(tool.copy(arguments = listOf("tool")))).toString(),
            "trailing data" to "[] trailing",
            "wrong shape" to "{}",
        )
        for ((name, value) in invalid) reject(name, document("launchers" to value))
    }

    @Test fun launcherCapacityNeverSilentlyDropsAValidRow() {
        val rows = JSONArray()
        for (i in 1L..50L) rows.put(row(tool.copy(id = UUID(2, i).toString())))
        check(store.edit().putString("launchers", rows.toString()).commit())
        val exported = backup.validate(backup.export(startup))
        assertEquals(50, JSONArray(exported.getString("launchers")).length())

        rows.put(row(tool.copy(id = UUID(2, 51).toString())))
        check(store.edit().putString("launchers", rows.toString()).commit())
        val failure = assertThrows(IllegalArgumentException::class.java) { backup.export(startup) }
        assertEquals(context.getString(R.string.backup_validation_launchers_too_large), failure.message)
        assertEquals(rows.toString(), store.getString("launchers", null))
        reject("51 launchers", document("launchers" to rows.toString()))
    }
}
