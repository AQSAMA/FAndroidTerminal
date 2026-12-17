// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aqsama.fandroidterminal.terminal.TerminalSurface
import org.connectbot.terminal.TerminalEmulatorFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TerminalResizeUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun pinchCommitsFontAndResizesSameEmulatorWithoutSendingInput() {
        val input = java.util.Collections.synchronizedList(mutableListOf<Byte>())
        val emulator = TerminalEmulatorFactory.create(onKeyboardInput = { input.addAll(it.toList()) })
        var saved = 14
        var commits = 0
        rule.setContent {
            var font by remember { mutableIntStateOf(14) }
            MaterialTheme {
                TerminalSurface(emulator, remember { TerminalModifiers() }, Modifier.size(320.dp, 400.dp).testTag("terminal"),
                    onPaste = {}, fontSize = font, showKeyboard = false,
                    onFontSizeChanged = { commits++; saved = it; font = it })
            }
        }
        try {
            rule.waitUntil(10000) { emulator.dimensions.widthPixels > 0 && emulator.dimensions.heightPixels > 0 }
            val before = emulator.dimensions.columns
            rule.onNodeWithTag("terminal").performTouchInput {
                val x = center.x; val y = center.y
                down(0, Offset(x - 30, y)); down(1, Offset(x + 30, y))
                repeat(10) { i ->
                    moveTo(0, Offset(x - 30 - i * 6, y), delayMillis = 20)
                    moveTo(1, Offset(x + 30 + i * 6, y), delayMillis = 20)
                }
                up(0); up(1)
            }
            rule.waitUntil(10000) { emulator.dimensions.columns < before }
            rule.runOnIdle { assertTrue(saved in 15..28); assertTrue(input.isEmpty()); assertEquals(1, commits) }
        } finally { rule.runOnIdle { emulator.close() } }
    }

    /** Redirect the workspace name: tests should never rewrite a device user's live settings. */
    private fun isolatedStore(check: (Context, SharedPreferences) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${java.util.UUID.randomUUID()}"
        val store = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = store
        }
        try { check(context, store) } finally { app.deleteSharedPreferences(name) }
    }

    @Test fun quickFontChangePersistsAndKeepsOtherPreferences() = isolatedStore { context, _ ->
        val preferences = Preferences(context)
        preferences.setSnippets("pwd")
        val palette = preferences.palette
        val keys = preferences.keys
        preferences.setTerminalFont(100)
        assertEquals(28, Preferences(context).font)
        preferences.setTerminalFont(-5)
        val restored = Preferences(context)
        assertEquals(8, restored.font)
        assertEquals(palette, restored.palette)
        assertEquals(keys, restored.keys)
        assertEquals(listOf("pwd"), restored.snippetList)
    }

    @Test fun initialReadAndReloadApplyIdenticalBoundsAndSafeDefaults() = isolatedStore { context, store ->
        store.edit().putInt("font", 80).putString("hapticKeys", "invalid")
            .putInt("accentHue", -30).putInt("accentChroma", 200)
            .putString("paletteStyle", "retired").putString("startup", "not-a-guest")
            .putString("confirmPaste", "no").putString("keys", "invalid").apply()
        val preferences = Preferences(context)
        repeat(2) {
            assertEquals(28, preferences.font)
            assertEquals(0, preferences.accentHue)
            assertEquals(90, preferences.accentChroma)
            assertEquals("TonalSpot", preferences.paletteStyle)
            assertEquals("Runbook", preferences.startup)
            assertTrue(preferences.hapticKeys)
            assertTrue(preferences.confirmMultilinePaste)
            assertEquals(io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout.DEFAULT, preferences.keys)
            preferences.reload()
        }
        assertEquals("retired", store.getString("paletteStyle", null))
    }

    @Test fun appearanceResetDoesNotEraseCommandsOrWorkspaceHistory() = isolatedStore { context, _ ->
        val preferences = Preferences(context)
        preferences.setSnippets("echo test")
        preferences.setTerminalFont(24)
        preferences.setAppTheme(AppTheme.Dark)
        preferences.setAccentSource(AccentSource.Custom)
        preferences.visit("/project")
        preferences.visit("/tmp\n/forged")
        preferences.resetAppearance()
        val restored = Preferences(context)
        assertEquals(14, restored.font)
        assertEquals(AccentSource.Terminal, restored.accentSource)
        assertEquals(AppTheme.System, restored.appTheme)
        assertEquals("echo test", restored.snippets)
        assertEquals(listOf("/project", "/root", "/"), restored.recent.lines())
    }
}
