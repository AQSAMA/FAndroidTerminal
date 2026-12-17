// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import org.junit.Assert.*
import org.junit.Test

class InputReviewTest {
    @Test fun onlyExplicitChoicesCanRequestProviders() {
        assertEquals(ExecutionMode.Android, SessionLaunch(null).mode)
        assertEquals(ExecutionMode.PRoot, SessionLaunch("guest").mode)
        assertThrows(IllegalArgumentException::class.java) { SessionLaunch(null, ExecutionMode.PRoot) }
        assertThrows(IllegalArgumentException::class.java) { SessionLaunch("guest", ExecutionMode.Android) }
    }

    @Test fun onlyTheOriginalWorkspaceCanConsumeALateFocusChange() {
        val ticket = LaunchResult("a", Screen.Launchers, "previous", id = "new")
        assertTrue(ticket.mayFocus(Screen.Launchers, "previous"))
        assertFalse(ticket.mayFocus(Screen.Files("g"), "previous"))
        assertFalse(ticket.mayFocus(Screen.Launchers, "another"))
    }

    @Test fun obsoleteProviderCannotFinishANewerRequest() {
        val slot = LaunchSlot()
        val old = requireNotNull(slot.claim())
        assertNull(slot.claim())
        slot.invalidate()
        val fresh = requireNotNull(slot.claim())
        val result = LaunchResult("b", Screen.Terminal, null, id = "new")
        slot.finish(old, result)
        assertTrue(slot.busy)
        assertNull(slot.result)
        slot.finish(fresh, result)
        assertFalse(slot.consume(result.copy()))
        assertTrue(slot.consume(result))
        assertFalse(slot.consume(result))
        assertNotNull(slot.claim())
    }

    @Test fun closeAllInvalidatesPendingProviderBeforeCompletion() {
        val slot = LaunchSlot()
        slot.checkEpoch(0)
        val request = requireNotNull(slot.claim())
        slot.checkEpoch(0)
        assertTrue(slot.owns(request))
        slot.checkEpoch(1)
        assertFalse(slot.owns(request))
        assertNotNull(slot.claim())
    }

    @Test fun hiddenControlsAreNotTerminalInput() {
        assertEquals(InputReview.Decision.Unsafe, InputReview.paste("x\u001b", false))
        assertEquals(InputReview.Decision.Unsafe, InputReview.paste("x\u202e", false))
        assertEquals(InputReview.Decision.Direct, InputReview.paste("مرحبا\thello", true))
        assertEquals(InputReview.Decision.Confirm, InputReview.paste("one\rtwo", true))
        assertEquals(InputReview.Decision.Direct, InputReview.paste("one\ntwo", false))
        assertEquals(InputReview.Decision.TooLarge, InputReview.paste("أ".repeat(524289), true))
    }

    @Test fun linksHaveAnUnambiguousDestination() {
        assertEquals("example.org", InputReview.link("https://example.org:443/مرحبا")?.host)
        listOf("content://example.org/a", "mailto:a@example.org", "https://a@example.org",
            "http:/missing", "https://example.org:90000", "https://example.org/\u202e").forEach {
            assertNull(it, InputReview.link(it))
        }
    }
}
