// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.aqsama.fandroidterminal.designsystem.TerminalTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h700dp-xhdpi")
class ProjectWorkUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun jobTaskAndReviewRemainDistinctActions() {
        val blank = BookCell("Scratchpad", guest = "d1", directory = "/root/app")
        val saved = blank.copy(title = "Unit tests", command = "python3 -m unittest")
        val active = BookResult("run", blank.copy(title = "Development server", command = "serve"),
            "Running", "ignored", true, false, false)
        val foreign = active.copy(session = "elsewhere", cell = active.cell.copy(title = "Wrong folder", directory = "/root/else"))
        val visited = mutableListOf<String>()
        val choices = mutableListOf<BookCell>()
        val events = mutableListOf<BookEvent>()
        rule.setContent {
            TerminalTheme(dark = false, paper = true) {
                var current by remember { mutableStateOf(blank) }
                RunbookPage(BookPage(current, "Debian Work", saved = listOf(saved),
                    previous = listOf(active, foreign), canRun = current.command.isNotEmpty()),
                    pick = { choices.add(it); current = it }, event = { events.add(it) },
                    revisit = { visited.add(it.session) })
            }
        }
        rule.onNodeWithText("Wrong folder").assertDoesNotExist()
        rule.onNodeWithText("Development server").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(listOf("run"), visited)
            assertTrue(events.isEmpty() && choices.isEmpty())
        }
        rule.onNodeWithText("Unit tests").performScrollTo().performClick()
        rule.onNodeWithTag("runbook-script").assertTextContains(saved.command)
        rule.runOnIdle {
            assertEquals(listOf(saved), choices)
            assertTrue(events.isEmpty())
        }
        rule.onNodeWithTag("runbook-run").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(listOf(BookEvent.Run), events) }
    }
}
