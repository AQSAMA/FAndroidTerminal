// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.rule.GrantPermissionRule
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import java.security.MessageDigest
import org.junit.After
import org.junit.Rule
import org.junit.Test

class RunbookDeviceTest {
    @get:Rule(order = 0) val notifications = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    @After fun close() {
        rule.activity.startService(Intent(rule.activity, TerminalService::class.java).setAction("terminal.STOP"))
    }

    // Only the disposable CI emulator opts in. Capture one app-owned Compose root;
    // never the display, status bar, IME, shared clipboard or terminal scrollback.
    private fun capture(step: String, tag: String) {
        if (Build.VERSION.SDK_INT < 31 ||
            InstrumentationRegistry.getArguments().getString("runbookCapture") != "disposable-ci") return
        require(step in setOf("home", "review", "output"))
        rule.waitForIdle()
        // The root *above* a dialog has no IsDialog ancestor. Capturing
        // it reads a rectangle of the Activity underneath. Start at the
        // dialog node so Compose uses its own Window, never the display.
        val owner = if (step == "review") isDialog() else isRoot()
        val image = rule.onNode(owner and hasAnyDescendant(hasTestTag(tag))).captureToImage().asAndroidBitmap()
        val encoded = java.io.ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, encoded)) { "Could not encode synthetic UI" }
        // UiAutomation passes arguments directly. Redirection syntax is not a
        // shell here; dd consumes the byte pipe and writes only the fixed file.
        val path = "/sdcard/Download/FAndroidTerminal-runbook-$step.png"
        val pipes = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw(
            "dd of=$path bs=4096"
        )
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { response ->
            ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use { output ->
                encoded.writeTo(output)
            }
            response.readBytes()
        }
        val checkFile = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cat $path")
        ParcelFileDescriptor.AutoCloseInputStream(checkFile).use { input ->
            check(input.readBytes().contentEquals(encoded.toByteArray())) { "Incomplete synthetic capture" }
        }
    }

    @Test fun typedCommandSurvivesLayoutSwitchAndCancelWithoutStartingAShell() {
        // A first keystroke switches from the launcher to the focused composer.
        // Text must stay attached to one input node when the keyboard changes size.
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasTestTag("runbook-script")).fetchSemanticsNodes().size == 1
        }
        val field = rule.onNodeWithTag("runbook-script")
        field.performClick()
        field.performTextInput("p")
        field.assertIsFocused().assertTextContains("p")
        field.performTextInput("rintf runbook")
        field.assertTextContains("printf runbook")
        rule.onNodeWithTag("runbook-run").performScrollTo().performClick()
        rule.onNodeWithTag("runbook-confirm").assertExists()
        rule.onNodeWithText(rule.activity.getString(R.string.cancel_label)).performClick()
        field.assertTextContains("printf runbook")
        rule.onNodeWithTag("terminal-viewport").assertDoesNotExist()
        rule.onNodeWithTag("runbook-output").assertDoesNotExist()
    }

    @Test fun defaultLaunchRequiresReviewAndRendersAnActualLocalDigest() {
        fun ready(tag: String) {
            rule.waitUntil(15_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size == 1 }
        }
        ready("runbook-script")
        rule.onNodeWithTag("terminal-viewport").assertDoesNotExist()
        capture("home", "runbook-script")
        rule.onNodeWithText(rule.activity.getString(R.string.book_hash)).performScrollTo().performClick()
        val sample = rule.activity.getString(R.string.book_sample)
        val digest = MessageDigest.getInstance("SHA-256").digest(sample.toByteArray()).joinToString("") { "%02x".format(it) }
        rule.onNodeWithTag("runbook-run").performScrollTo().performClick()
        ready("runbook-confirm")
        capture("review", "runbook-confirm")
        rule.onNodeWithTag("runbook-output").assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.cancel_label)).performClick()
        rule.onNodeWithTag("runbook-output").assertDoesNotExist()
        rule.onNodeWithTag("runbook-run").performScrollTo().performClick()
        rule.onNodeWithTag("runbook-confirm").performClick()
        rule.waitUntil(15_000) { rule.onAllNodes(hasText(digest, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("runbook-output").performScrollTo().assertTextContains(digest, substring = true)
        rule.waitUntil(15_000) {
            rule.onAllNodes(hasText(rule.activity.getString(R.string.book_success))).fetchSemanticsNodes().isNotEmpty()
        }
        val preview = rule.onNodeWithTag("runbook-output").fetchSemanticsNode()
            .config[SemanticsProperties.Text].single().text
        // No banners or environment-specific text may enter the evidence.
        check(Regex("$digest(?:\\s+(?:-|\\(stdin\\)))?").matches(preview))
        capture("output", "runbook-output")
        // Reading a completed task is not permission to expose its input
        // underneath the result or repeat the command in a second console.
        rule.onNodeWithTag("runbook-input").assertDoesNotExist()
        rule.onNodeWithTag("runbook-script").assertDoesNotExist()
        rule.onNodeWithTag("runbook-run").performScrollTo().performClick()
        ready("runbook-confirm")
        rule.onNodeWithText(rule.activity.getString(R.string.cancel_label)).performClick()
        rule.onNodeWithTag("runbook-edit").performScrollTo().performClick()
        ready("runbook-input")
        rule.onNodeWithTag("runbook-input").assertTextContains(sample)
        rule.onNodeWithTag("runbook-output").assertTextContains(digest, substring = true)
        rule.activityRule.scenario.recreate()
        ready("runbook-output")
        rule.onNodeWithTag("runbook-output").assertTextContains(digest, substring = true)
        rule.onNodeWithText(rule.activity.getString(R.string.book_console)).performScrollTo().performClick()
        ready("terminal-viewport")
        rule.onNodeWithTag("back-to-runbook").performClick()
        ready("runbook-output")
        val release = rule.activity.getString(R.string.book_release, 1)
        rule.onNodeWithText(release).performScrollTo().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.cancel_label)).performClick()
        rule.onNodeWithText(release).performScrollTo().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.book_release_action)).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.book_kept)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.book_console)).assertDoesNotExist()
        rule.activityRule.scenario.recreate()
        ready("runbook-output")
        rule.onNodeWithTag("runbook-output").assertTextContains(digest, substring = true)
    }
}
