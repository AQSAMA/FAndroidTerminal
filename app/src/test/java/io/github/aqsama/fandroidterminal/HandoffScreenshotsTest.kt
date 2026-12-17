// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.aqsama.fandroidterminal.designsystem.TerminalTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real Compose confirmation window. The copy and launch effects are counters,
 * never device or OS actions in these synthetic review tests. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class HandoffScreenshotsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun exercise(approve: Boolean, rtl: Boolean) {
        val draft = EditorDraft().apply {
            startEditor("/root/app/main.kt", "/root/app/main.kt", "val title = 1\nval test = 0\nval port = 9090\n")
            text = "val title = 1\nval test = 0\nval port = 9443\n"
        }
        val transfer = requireNotNull(DraftHandoff.offer(draft))
        val activity = rule.activity
        var copies = 0
        var starts = 0
        var canceled = 0
        rule.setContent {
            var visible by remember { mutableStateOf(true) }
            CompositionLocalProvider(
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                LocalDensity provides Density(LocalDensity.current.density, if (rtl) 1.2f else 1f),
            ) {
                TerminalTheme(dark = !rtl, paper = true) {
                    if (visible) LiveEditorDialog("Debian Work · d1", transfer.path, LiveGuestEditor.Nano,
                        false, null, false, transfer, abandon = { canceled++; visible = false },
                        copySelection = { copies++; true }, approve = { starts++; visible = false })
                }
            }
        }
        val dialog = rule.onNode(isDialog())
        dialog.assertExists()
        rule.onNodeWithText("− val port = 9090").assertExists()
        rule.onNodeWithText("+ val port = 9443").assertExists()
        val name = if (rtl) "93-arabic-transfer" else "92-review-transfer"
        if (System.getProperty("roborazzi.test.record") == "true") {
            dialog.captureRoboImage("${System.getProperty("roborazzi.output.dir") ?: "build/screenshots"}/$name.png")
        }
        assertEquals(0, starts + copies + canceled)
        if (approve) {
            rule.onNodeWithText(activity.getString(R.string.courier_copy)).performScrollTo().performClick()
            rule.runOnIdle { assertEquals(1, copies); assertEquals(0, starts) }
        }
        val button = if (approve) activity.getString(R.string.courier_at_line, 3) else activity.getString(R.string.cancel_label)
        rule.onNodeWithText(button).performClick()
        rule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(if (approve) 1 else 0, starts)
        assertEquals(if (approve) 1 else 0, copies)
        assertEquals(if (approve) 0 else 1, canceled)
        assertTrue(transfer.matches(draft))
    }

    @Test fun transferReview() = exercise(approve = true, rtl = false)
    @Config(sdk = [35], qualifiers = "ar-ldrtl-w340dp-h620dp-xhdpi")
    @Test fun cancelArabicReview() = exercise(approve = false, rtl = true)
    private fun readBack(outcome: ReadBackOutcome, name: String) {
        var closed = false
        val activity = rule.activity
        rule.setContent {
            var visible by remember { mutableStateOf(true) }
            TerminalTheme(dark = true, paper = true) {
                if (visible) DraftReadBackDialog("Debian Work · d1", "/root/app/main.kt", outcome) {
                    visible = false
                    closed = true
                }
            }
        }
        val dialog = rule.onNode(isDialog())
        dialog.assertExists()
        rule.onNodeWithText(activity.getString(outcome.message)).assertIsDisplayed()
        if (System.getProperty("roborazzi.test.record") == "true") {
            dialog.captureRoboImage("${System.getProperty("roborazzi.output.dir") ?: "build/screenshots"}/$name.png")
        }
        assertFalse(closed)
        rule.onNodeWithText(activity.getString(R.string.close_label)).performClick()
        dialog.assertDoesNotExist()
        assertTrue(closed)
    }

    @Test fun exactMatch() = readBack(ReadBackOutcome.MatchesDraft, "94-draft-matches")
    @Test fun conflictingChanges() = readBack(ReadBackOutcome.Differs, "95-file-diverged")
}
