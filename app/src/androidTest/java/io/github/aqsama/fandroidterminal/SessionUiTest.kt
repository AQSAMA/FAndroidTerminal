// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.sessions.TerminalService
import io.github.aqsama.fandroidterminal.sessions.SessionManager
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.sessions.TerminalSession
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.After
import org.junit.Rule
import org.junit.Test

class SessionUiTest {
    @get:Rule(order = 0) val notifications: GrantPermissionRule = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    @get:Rule(order = 1) val rule = createAndroidComposeRule<MainActivity>()

    private var previousHardwareIme: String? = null
    private fun shellSetting(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText().trim() }

    @Before fun waitForFocusedRunningTerminal() {
        previousHardwareIme = shellSetting("settings get secure show_ime_with_hard_keyboard")
        shellSetting("settings put secure show_ime_with_hard_keyboard 1")
        val entry = hasTestTag("runbook-terminal")
        // Keep the same window and entry criteria; make a failed disposable
        // AVD distinguishable from missing UI without dumping view contents.
        try {
            rule.waitUntil(10_000) {
                rule.activity.window.decorView.hasWindowFocus() &&
                    rule.onAllNodes((entry and isEnabled()) or hasTestTag("terminal-viewport")).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val activity = rule.activity
            val awake = activity.getSystemService(android.os.PowerManager::class.java)?.isInteractive
            val focused = activity.window.decorView.hasWindowFocus()
            val shown = rule.onAllNodes(entry or hasTestTag("terminal-viewport")).fetchSemanticsNodes().isNotEmpty()
            throw AssertionError("Launch timeout: interactive=$awake, focus=$focused, launchUi=$shown", timeout)
        }
        if (rule.onAllNodes(entry).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNode(entry).assertIsDisplayed().performClick()
        }
        rule.waitUntil(10000) {
            rule.activity.window.decorView.hasWindowFocus() && rule.onAllNodes(hasTestTag("terminal-viewport")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @After fun stopSessions() {
        when (previousHardwareIme) {
            "0", "1" -> shellSetting("settings put secure show_ime_with_hard_keyboard $previousHardwareIme")
            "null" -> shellSetting("settings delete secure show_ime_with_hard_keyboard")
        }
        rule.activity.startService(Intent(rule.activity, TerminalService::class.java).setAction("terminal.STOP"))
    }

    private fun hideKeyboard() {
        val hide = rule.activity.getString(R.string.hide_keyboard)
        val expand = rule.activity.getString(R.string.show_extra_keys)
        rule.waitUntil(10_000) {
            rule.onAllNodes(hasContentDescription(hide) or hasContentDescription(expand))
                .fetchSemanticsNodes().isNotEmpty()
        }
        if (rule.onAllNodes(hasContentDescription(hide)).fetchSemanticsNodes().isEmpty()) {
            rule.onNodeWithContentDescription(expand).performClick()
        }
        rule.onNodeWithContentDescription(hide).performClick()
    }

    private fun openInputMenu() {
        if (!imeVisible()) {
            rule.onNodeWithContentDescription(rule.activity.getString(R.string.show_keyboard)).performClick()
            rule.waitUntil(10_000) { imeVisible() }
        }
        val expand = rule.activity.getString(R.string.show_extra_keys)
        if (rule.onAllNodes(hasContentDescription(expand)).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithContentDescription(expand).performClick()
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.terminal_input_menu)).performClick()
    }

    private fun sessionLabel(name: String, archived: Boolean = false): String = rule.activity.getString(
        if (archived) R.string.session_restore_a11y else R.string.session_open_a11y,
        name, rule.activity.getString(R.string.android_shell),
    )

    /** Keep the binding on the application context; Activity recreation must not lose the owner. */
    private fun withRunningSession(block: (TerminalService, TerminalSession) -> Unit) {
        val app = rule.activity.applicationContext
        val owner = java.util.concurrent.atomic.AtomicReference<TerminalService>()
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName, binder: android.os.IBinder) {
                owner.set((binder as TerminalService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: android.content.ComponentName) { owner.set(null) }
        }
        check(app.bindService(Intent(app, TerminalService::class.java), connection, android.content.Context.BIND_AUTO_CREATE))
        try {
            rule.waitUntil(10_000) { owner.get()?.sessions?.sessions?.value?.firstOrNull()?.status?.value == SessionStatus.Running }
            val service = requireNotNull(owner.get())
            block(service, service.sessions.sessions.value.first())
        } finally {
            app.unbindService(connection)
        }
    }

    private fun imeVisible() = androidx.core.view.ViewCompat.getRootWindowInsets(rule.activity.window.decorView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true

    @Test fun terminalGridExpandsToTheWholeViewportAfterClosingIme() {
        withRunningSession { _, session ->
            val emulator = session.emulator
            rule.waitUntil(10000) { !imeVisible() && emulator.dimensions.heightPixels >= rule.onNodeWithTag("terminal-viewport").fetchSemanticsNode().boundsInRoot.height * .9f }
            val fullRows = emulator.dimensions.rows
            repeat(2) {
                rule.onNodeWithContentDescription(rule.activity.getString(R.string.show_keyboard)).performClick()
                rule.waitUntil(10000) { imeVisible() && emulator.dimensions.rows < fullRows }
                hideKeyboard()
                rule.waitUntil(10000) { !imeVisible() && emulator.dimensions.rows >= fullRows && emulator.dimensions.heightPixels >= rule.onNodeWithTag("terminal-viewport").fetchSemanticsNode().boundsInRoot.height * .9f }
            }
            rule.runOnIdle { org.junit.Assert.assertSame(emulator, session.emulator) }
        }
    }

    @Test fun keyboardReopensAfterBackAndStaysVisibleWhenAddingSession() {
        val show = rule.activity.getString(R.string.show_keyboard)
        rule.waitUntil(10000) { rule.onAllNodes(hasContentDescription(show)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription(show).performClick()
        rule.waitUntil(10000) { imeVisible() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.waitUntil(10000) { !imeVisible() }
        rule.onNodeWithContentDescription(show).performClick()
        rule.waitUntil(10000) { imeVisible() }
        withRunningSession { service, first ->
            val state = rule.runOnIdle { androidx.lifecycle.ViewModelProvider(rule.activity)[WorkspaceState::class.java] }
            rule.onNodeWithTag("new-session").performClick()
            rule.waitUntil(10_000) {
                val next = service.sessions.sessions.value.singleOrNull { it !== first }
                next != null && state.selectedSessionId == next.id && next.status.value == SessionStatus.Running &&
                    rule.onAllNodes(hasTestTag("session-" + first.id)).fetchSemanticsNodes().isNotEmpty()
            }
            rule.waitForIdle()
            rule.waitUntil(10_000) { imeVisible() && rule.activity.window.decorView.findFocus()?.onCheckIsTextEditor() == true }
            val next = service.sessions.sessions.value.single { it !== first }
            rule.runOnIdle {
                val target = requireNotNull(rule.activity.window.decorView.findFocus())
                val connection = requireNotNull(target.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
                check(connection.commitText("printf '\\nhttps://next.invalid/%s\\n' shell", 1))
            }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ENTER)
            rule.waitUntil(10_000) { next.emulator.getUrls().any { it.url == "https://next.invalid/shell" } }
            org.junit.Assert.assertFalse(first.emulator.getUrls().any { it.url == "https://next.invalid/shell" })
        }
        hideKeyboard()
        rule.waitUntil(10000) { !imeVisible() }
        rule.onNodeWithContentDescription(show).performClick()
        rule.waitUntil(10000) { imeVisible() }
    }

    private fun screenshot(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // UTP uninstalls the target after testing and removes its app-owned files.
        // A shell-created Download file survives teardown long enough for CI to pull it.
        val descriptor = instrumentation.uiAutomation.executeShellCommand(
            "screencap -p /sdcard/Download/FAndroidTerminal-$name.png"
        )
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
    }

    @Test fun finalOutputSurvivesProcessExit() {
        lateinit var manager: SessionManager
        lateinit var session: TerminalSession
        rule.runOnIdle {
            manager = SessionManager(rule.activity.applicationContext)
            session = manager.create()
        }
        try {
            rule.waitUntil(10_000) { session.status.value == SessionStatus.Running }
            rule.runOnIdle {
                session.emulator.pasteText(
                    "i=0; while [ \$i -lt 2000 ]; do printf 'drain-output-line\\n'; i=\$((i+1)); done; " +
                    "printf '\\nhttps://final-output.invalid/complete\\n'; exit 23\r"
                )
            }
            rule.waitUntil(15_000) { session.status.value is SessionStatus.Exited }
            assertEquals(23, (session.status.value as SessionStatus.Exited).code)
            rule.waitUntil(5_000) {
                session.emulator.getUrls().any { it.url == "https://final-output.invalid/complete" }
            }
        } finally { rule.runOnIdle { manager.close() } }
    }

    @Test fun confirmedCommandDraftRunsInTheBoundServiceSession() {
        withRunningSession { _, session ->
            val emulator = session.emulator
            openInputMenu()
            val write = rule.activity.getString(R.string.write_command)
            rule.waitUntil(10_000) { rule.onAllNodes(hasText(write)).fetchSemanticsNodes().size == 1 }
            rule.onNodeWithText(write).assertIsDisplayed().performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.command_label)).performTextInput("printf '\\nhttps://draft-proof.invalid/%s\\n' completed")
            rule.onNodeWithText(rule.activity.getString(R.string.review_and_send)).performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.run_label)).performClick()
            rule.waitUntil(10000) { emulator.getUrls().any { it.url == "https://draft-proof.invalid/completed" } }
            rule.runOnIdle {
                org.junit.Assert.assertSame(emulator, session.emulator)
                assertEquals(SessionStatus.Running, session.status.value)
            }
        }
    }

    @Test fun archivingKeepsTheSameProcessAndTerminalUntilRestored() {
        lateinit var manager: SessionManager
        lateinit var session: TerminalSession
        rule.runOnIdle { manager = SessionManager(rule.activity.applicationContext); session = manager.create() }
        try {
            rule.waitUntil(10000) { session.status.value == SessionStatus.Running }
            val emulator = session.emulator
            rule.runOnIdle {
                session.emulator.pasteText("sleep 1; printf '\\nhttps://archive-proof.invalid/survived\\n'\r")
                manager.archive(session.id, true)
            }
            rule.waitUntil(10000) { session.emulator.getUrls().any { it.url == "https://archive-proof.invalid/survived" } }
            rule.activityRule.scenario.recreate()
            rule.runOnIdle {
                org.junit.Assert.assertTrue(session.archived)
                org.junit.Assert.assertSame(emulator, manager.sessions.value.single().emulator)
                assertEquals(SessionStatus.Running, session.status.value)
                manager.archive(session.id, false)
                org.junit.Assert.assertFalse(session.archived)
                org.junit.Assert.assertSame(emulator, session.emulator)
            }
        } finally { rule.runOnIdle { manager.close() } }
    }

    @Test fun liveGuestPreventsFileAccessBeforeAParentCanBeSwapped() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        val root = java.nio.file.Files.createTempDirectory(rule.activity.cacheDir.toPath(), "guest-access-")
        val parent = java.nio.file.Files.createDirectory(root.resolve("parent"))
        java.nio.file.Files.write(parent.resolve("note"), "preserve".toByteArray())
        val outside = java.nio.file.Files.createDirectory(root.resolve("outside"))
        java.nio.file.Files.write(outside.resolve("note"), "outside".toByteArray())
        val id = java.util.UUID.randomUUID().toString()
        lateinit var manager: SessionManager
        var invoked = false
        try {
            rule.runOnIdle {
                manager = SessionManager(rule.activity.applicationContext)
                val archived = manager.create(environmentId = id)
                manager.archive(archived.id, true)
                val environments = io.github.aqsama.fandroidterminal.sessions.EnvironmentManager(rule.activity.applicationContext, scope)
                val result = runCatching {
                    environments.fileOperation(id, manager, "Read") {
                        invoked = true
                        java.nio.file.Files.move(parent, root.resolve("old-parent"))
                        java.nio.file.Files.createSymbolicLink(parent, outside)
                        it.read("/parent/note")
                    }
                }
                org.junit.Assert.assertTrue(result.exceptionOrNull()?.message?.contains("Close") == true)
                org.junit.Assert.assertFalse(invoked)
                assertEquals("preserve", parent.resolve("note").toFile().readText())
                manager.close()
            }
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles.deleteTree(root.toFile())
        }
    }

    @Test fun backReturnsToRunbookWithoutClosingTheAndroidShell() {
        withRunningSession { service, first ->
            assertEquals(ExecutionMode.Android, first.mode)
            org.junit.Assert.assertNull(first.environmentId)
            // The IME consumes its own first Back. Test app navigation once the
            // keyboard is dismissed and the Activity has regained key focus.
            if (imeVisible()) hideKeyboard()
            rule.waitUntil(10_000) { !imeVisible() && rule.activity.window.decorView.hasWindowFocus() }
            rule.waitForIdle()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            rule.waitUntil(10_000) {
                rule.onAllNodes(hasTestTag("runbook-terminal")).fetchSemanticsNodes().size == 1
            }
            rule.onNodeWithTag("runbook-terminal").assertIsDisplayed()
            rule.onNodeWithTag("terminal-viewport").assertDoesNotExist()
            rule.onNodeWithContentDescription(rule.activity.getString(R.string.tools_label)).performClick()
            rule.onNodeWithContentDescription(rule.activity.getString(R.string.find_tools_only)).assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            rule.waitUntil(10_000) {
                rule.onAllNodes(hasContentDescription(rule.activity.getString(R.string.find_tools_only)))
                    .fetchSemanticsNodes().isEmpty()
            }
            rule.onNodeWithTag("runbook-terminal").assertIsDisplayed().performClick()
            rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("terminal-viewport")).fetchSemanticsNodes().size == 1 }
            rule.onNodeWithTag("terminal-viewport").assertIsDisplayed()
            rule.runOnIdle {
                org.junit.Assert.assertSame(first, service.sessions.sessions.value.single())
                assertEquals(SessionStatus.Running, first.status.value)
            }
        }
    }

    @Test fun backPopsSettingsOneLevelAtATime() {
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.session_actions)).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.settings_label)).performScrollTo().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.settings_appearance)).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.terminal_color_scheme)).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.onNodeWithText(rule.activity.getString(R.string.settings_extra_keys)).assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        rule.onNodeWithTag("terminal-viewport").assertExists()
    }

    @Test fun sessionsSurviveActivityRecreationAndCanBeClosed() {
        withRunningSession { owner, first ->
            val actions = rule.activity.getString(R.string.session_actions)
            rule.onNodeWithTag("new-session").performClick()
            rule.waitUntil(10_000) {
                val current = owner.sessions.sessions.value
                current.size == 2 && current.last().status.value == SessionStatus.Running
            }
            val second = owner.sessions.sessions.value.last()
            val emulator = second.emulator
            rule.activityRule.scenario.recreate()
            rule.waitUntil(10_000) { rule.onAllNodes(hasContentDescription(actions)).fetchSemanticsNodes().isNotEmpty() }
            rule.runOnIdle {
                org.junit.Assert.assertSame(first, owner.sessions.sessions.value.first())
                org.junit.Assert.assertSame(emulator, owner.sessions.sessions.value.last().emulator)
            }
            rule.onNodeWithContentDescription(actions).performClick()
            rule.onNodeWithTag("manage-session-list").performScrollTo().performClick()
            rule.onNodeWithContentDescription(sessionLabel(first.title)).assertIsDisplayed()
            rule.onNodeWithContentDescription(sessionLabel(second.title)).assertIsDisplayed().assertIsSelected().performClick()
            rule.onNodeWithContentDescription(actions).performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.close_session_menu)).performScrollTo().performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.close_session)).performClick()
            rule.waitUntil(10_000) { owner.sessions.sessions.value.singleOrNull() === first }
            rule.onNodeWithTag("terminal-viewport").assertIsDisplayed()
            screenshot("terminal-tabs")
            rule.onNodeWithContentDescription(actions).performClick()
            rule.onNodeWithText(rule.activity.getString(R.string.archive_session)).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText(rule.activity.getString(R.string.close_session_menu)).performScrollTo().assertIsDisplayed()
            screenshot("session-information")
        }
    }
}
