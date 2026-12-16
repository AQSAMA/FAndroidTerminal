// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.UUID

/** Backups are user data: they must round-trip, reject malformed values and survive older formats. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class PortableSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val store get() = context.getSharedPreferences("workspace", android.content.Context.MODE_PRIVATE)

    @org.junit.Before fun resetFixture() {
        check(store.edit().clear().commit())
    }

    @Test fun malformedValuesAreRejected() {
        val portable = PortableSettings(context)
        listOf("{\"font\":\"14\"}", "{\"font\":14.5}", "{\"keepAwake\":\"true\"}", "{\"snippets\":14}", "{\"profile.global\":123}",
            "{\"accentHue\":360}", "{\"accentChroma\":10}", "{\"trueBlack\":\"yes\"}", "{\"bell\":\"Loud\"}", "{\"accentSource\":\"Rainbow\"}").forEach { json ->
            assertThrows(json, IllegalArgumentException::class.java) { portable.validate(json.toByteArray()) }
        }
    }

    @Test fun appearanceAndInputRoundTrip() {
        val prefs = Preferences(context).apply {
            setTerminalScheme("Nord"); setTerminalTypeface("FiraCode"); setTerminalFont(17); setAppTheme(AppTheme.Dark)
            setAccentSource(AccentSource.Custom); setAccent(275, 80); setTrueBlack(true); setBell(BellMode.Flash); setHapticKeys(false)
        }
        val portable = PortableSettings(context)
        val bytes = portable.export(setOf("appearance", "input"))
        prefs.resetAppearance(); prefs.setBell(BellMode.Off); prefs.setHapticKeys(true)
        portable.restore(bytes, setOf("appearance", "input"), emptyMap())
        prefs.reload()
        assertEquals("Nord", prefs.palette); assertEquals("FiraCode", prefs.terminalFont); assertEquals(17, prefs.font)
        assertEquals(AppTheme.Dark, prefs.appTheme); assertEquals(AccentSource.Custom, prefs.accentSource); assertEquals(275, prefs.accentHue)
        assertTrue(prefs.trueBlack); assertEquals(BellMode.Flash, prefs.bell); assertFalse(prefs.hapticKeys)
    }

    @Test fun olderBackupsStillRestore() {
        // Written before accent sources and the scheme catalogue existed.
        val legacy = "{\"palette\":\"Retired\",\"appTheme\":\"Light\",\"dynamicColors\":true,\"font\":12}".toByteArray()
        store.edit().clear().commit()
        PortableSettings(context).restore(legacy, setOf("appearance"), emptyMap())
        val prefs = Preferences(context)
        assertEquals(AccentSource.Wallpaper, prefs.accentSource); assertEquals(AppTheme.Light, prefs.appTheme)
        assertEquals(io.github.aqsama.fandroidterminal.terminal.TerminalSchemes.default.id, prefs.palette); assertEquals(12, prefs.font)
    }

    @Test fun launcherAndStartupReferencesFollowRestoredEnvironments() = runBlocking {
        val environment = UUID.randomUUID().toString()
        val launcher = CliLauncher(UUID.randomUUID().toString(), "Tool", environment, "/root", listOf("/usr/bin/tool", "literal space"))
        val preferences = Preferences(context)
        preferences.saveLaunchers(listOf(launcher)); preferences.setStartup(environment)
        val portable = PortableSettings(context); val bytes = portable.export(setOf("startup"))
        portable.restore(bytes, setOf("startup"), emptyMap(), setOf(environment))
        preferences.reload()
        assertEquals(environment, preferences.startup); assertEquals(environment, preferences.launchers.single().environmentId)
        portable.restore(bytes, setOf("startup"), emptyMap(), emptySet())
        preferences.reload()
        assertEquals("Environments", preferences.startup)
        val copy = UUID.randomUUID().toString()
        portable.restore(bytes, setOf("startup"), mapOf(environment to copy), setOf(copy))
        preferences.reload()
        assertEquals(copy, preferences.startup)
        val restored = preferences.launchers.single()
        assertEquals(copy, restored.environmentId)
        assertNotEquals(launcher.id, restored.id)
        assertEquals(launcher.arguments, restored.arguments)
        assertEquals(launcher.directory, restored.directory)
    }

    @Test fun selectedGroupsExcludeRuntimeAndPrivateWorkspaceState() {
        val prefs = Preferences(context)
        prefs.setSnippets("printf hello")
        prefs.setTerminalFont(19)
        prefs.visit("/root/private-project")
        prefs.dismissLinuxHint()
        store.edit().putString("transcript", "not part of a backup").apply()
        val portable = PortableSettings(context)
        assertEquals(setOf("input", "appearance"), portable.availableGroups())
        val input = portable.export(setOf("input"))
        val json = JSONObject(input.toString(Charsets.UTF_8))
        assertEquals(setOf("snippets"), json.keys().asSequence().toSet())
        prefs.setTerminalFont(22)
        prefs.setSnippets("other")
        portable.restore(input, setOf("input"), emptyMap())
        prefs.reload()
        assertEquals("printf hello", prefs.snippets)
        assertEquals(22, prefs.font)
        assertEquals("/root/private-project", prefs.recent.lines().first())
        assertTrue(prefs.linuxHintDismissed)
    }

    @Test fun invalidRestoreNeverPartiallyReplacesLiveSettings() {
        val prefs = Preferences(context).apply { setTerminalFont(17); setSnippets("keep") }
        val portable = PortableSettings(context)
        val before = store.all
        listOf(
            JSONObject().put("font", 20).put("keys", "Esc :: :: |"),
            JSONObject().put("font", 20).put("snippets", "x".repeat(16385)),
            JSONObject().put("font", 20).put("shared-workspace", true),
            JSONObject().put("font", 20).put("directory.debian", "../not-absolute"),
        ).forEach { json ->
            assertThrows(IllegalArgumentException::class.java) {
                portable.restore(json.toString().toByteArray(), PortableSettings.groups.keys, emptyMap())
            }
            assertEquals(before, store.all)
        }
        prefs.reload()
        assertEquals(17, prefs.font)
        assertEquals("keep", prefs.snippets)
    }

    @Test fun legacyAndExplicitEmptyRowsPreservePhysicalPipeKey() {
        val portable = PortableSettings(context)
        for (stored in listOf("Esc Ctrl Alt Tab |", ":: Tab |", "Esc | ::", "::")) {
            val bytes = JSONObject().put("keys", stored).toString().toByteArray()
            portable.restore(bytes, setOf("input"), emptyMap())
            val prefs = Preferences(context)
            assertEquals(QuickKeyLayout.parse(stored).encode(), prefs.keys)
            prefs.setKeys(QuickKeyLayout.parse(prefs.keys))
            val exported = portable.export(setOf("input"))
            assertEquals(prefs.keys, JSONObject(exported.toString(Charsets.UTF_8)).getString("keys"))
        }
    }

    @Test fun malformedLocalShortcutDoesNotHideValidRowsOrPermitDuplicateIds() = runBlocking {
        val launcher = CliLauncher(UUID.randomUUID().toString(), "Tool", UUID.randomUUID().toString(),
            "/root", listOf("/usr/bin/tool", "literal space"))
        val prefs = Preferences(context)
        prefs.saveLaunchers(listOf(launcher))
        val valid = JSONArray(store.getString("launchers", "[]")).getJSONObject(0)
        val data = JSONArray().put(JSONObject()).put(valid).put(valid)
        store.edit().putString("launchers", data.toString()).apply()
        prefs.reload()
        assertEquals(listOf(launcher), prefs.launchers)
        assertEquals(data.toString(), store.getString("launchers", null))
        val duplicates = JSONArray().put(valid).put(valid)
        val bytes = JSONObject().put("launchers", duplicates.toString()).toString().toByteArray()
        assertThrows(IllegalArgumentException::class.java) { PortableSettings(context).validate(bytes) }
        Unit
    }

    @Test fun restoredCommandsRemainInertAndUnsafeControlsCannotBeReviewedAsOneLine() {
        val commands = listOf("printf 'مرحبا'", "echo\u001b[31m", "echo\u202e text", "pwd\tmore")
        val bytes = JSONObject().put("snippets", commands.joinToString("\n")).toString().toByteArray()
        PortableSettings(context).restore(bytes, setOf("input"), emptyMap())
        val restored = Preferences(context).snippetList
        assertEquals(commands, restored)
        assertNull(savedCommandError(restored.first()))
        restored.drop(1).forEach { assertEquals(R.string.boundary_command_invalid, savedCommandError(it)) }
        assertEquals(R.string.boundary_command_invalid, savedCommandError("one\ntwo"))
        assertEquals(R.string.boundary_command_length, savedCommandError("a".repeat(16385)))
    }
}
