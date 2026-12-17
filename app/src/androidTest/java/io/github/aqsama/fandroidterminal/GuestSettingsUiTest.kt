// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GuestSettingsUiTest {
    @get:Rule val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val initial = LinuxEnvironment("preview", "Projects", "Ready")

    private fun field(label: Int) =
        rule.onNode(hasText(context.getString(label)) and hasSetTextAction()).performScrollTo()

    @Test fun saveAcknowledgementWaitsForCommittedEnvironment() {
        var current by mutableStateOf(initial)
        var requested: LinuxEnvironment? = null
        var complete: ((Exception?) -> Unit)? = null
        rule.setContent { MaterialTheme { GuestSettingsContent(current, 0, emptyMap(), {}) { value, callback -> requested = value; complete = callback } } }
        field(R.string.guest_dns).performTextReplacement("8.8.8.8")
        rule.onNodeWithText(context.getString(R.string.guest_save)).assertIsDisplayed().performClick()
        rule.onNodeWithText(context.getString(R.string.changes_saved)).assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(initial.copy(dns = "8.8.8.8"), requested)
            current = requireNotNull(requested)
            requireNotNull(complete)(null)
        }
        rule.onNodeWithText(context.getString(R.string.changes_saved)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.guest_save)).assertDoesNotExist()
    }

    @Test fun blockedDraftOffersRecoveryWithoutSavingOrLosingValues() {
        var saved = false
        var reviewed = false
        rule.setContent { MaterialTheme { GuestSettingsContent(initial, 2, emptyMap(), { reviewed = true }) { _, _ -> saved = true } } }
        field(R.string.guest_dns).performTextReplacement("8.8.8.8")
        rule.onNodeWithText(context.getString(R.string.guest_save)).assertIsNotEnabled()
        rule.onNodeWithText(context.resources.getQuantityString(R.plurals.routes_review_sessions, 2, 2)).performClick()
        rule.onNodeWithText("8.8.8.8").assertExists()
        rule.runOnIdle { assertTrue(reviewed); assertFalse(saved) }
    }
    @Test fun asynchronousFolderFailureAppearsAtTheFieldAndClearsOnEdit() {
        rule.setContent { MaterialTheme { GuestSettingsContent(initial, 0, emptyMap(), {}) { _, complete ->
            complete(io.github.aqsama.fandroidterminal.sessions.GuestSettingsFailure(
                io.github.aqsama.fandroidterminal.sessions.GuestSettingsFailure.Field.StartingFolder, "Starting directory does not exist"))
        } } }
        field(R.string.guest_folder).performTextReplacement("/missing")
        rule.onNodeWithText(context.getString(R.string.guest_save)).performClick()
        rule.onNodeWithText("Starting directory does not exist").performScrollTo().assertIsDisplayed()
        field(R.string.guest_folder).performTextReplacement("/root")
        rule.onNodeWithText("Starting directory does not exist").assertDoesNotExist()
    }


    @Test fun relativeFolderNeverReachesTheSaveCallback() {
        var saves = 0
        rule.setContent {
            MaterialTheme { GuestSettingsContent(initial, 0, emptyMap(), {}) { _, _ -> saves++ } }
        }
        field(R.string.guest_folder).performTextReplacement("projects")
        rule.onNodeWithText(context.getString(R.string.guest_save)).performClick()
        rule.onNodeWithText(context.getString(R.string.absolute_guest_path_required)).performScrollTo().assertIsDisplayed()
        field(R.string.guest_folder).performTextReplacement("/projects")
        rule.onNodeWithText(context.getString(R.string.absolute_guest_path_required)).assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun inheritedShellCanBeReplacedByADiscoveredChoice() {
        var request: LinuxEnvironment? = null
        rule.setContent {
            MaterialTheme {
                GuestSettingsContent(initial.copy(inheritShell = true, inheritDirectory = true), 0, emptyMap(), {},
                    shells = listOf("/bin/zsh")) { value, _ -> request = value }
            }
        }
        rule.onNodeWithText(context.getString(R.string.guest_folder)).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText(context.getString(R.string.guest_shell)).performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("/bin/zsh").performScrollTo().performClick()
        field(R.string.guest_shell).assertIsEnabled()
        rule.onNodeWithText(context.getString(R.string.guest_save)).performClick()
        rule.runOnIdle { assertEquals(initial.copy(inheritDirectory = true, shell = "/bin/zsh"), request) }
    }
}
