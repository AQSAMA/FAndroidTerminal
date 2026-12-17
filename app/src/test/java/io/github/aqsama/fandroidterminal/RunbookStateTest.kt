// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import org.junit.Assert.*
import org.junit.Test

class RunbookStateTest {
    @Test fun editingInputDoesNotRewriteTheExecutedSnapshot() {
        val model = RunbookState()
        val value = BookCell("Count", COUNT_CELL, "original", showsArgument = true)
        model.record("job", value)
        model.edit(value.copy(argument = "different"))
        assertEquals("original", model.cells["job"]?.argument)
        assertTrue(model.changed)
        model.retain(setOf("other-job"))
        assertNull(model.current)
        assertTrue(model.cells.isEmpty())
        assertEquals("different", model.cell?.argument)
    }

    @Test fun revisitingAProjectDoesNotRetargetPreviousOutput() {
        val model = RunbookState()
        val one = BookCell("Status", "git status", guest = "first", directory = "/root/app")
        val two = one.copy(guest = "second")
        model.record("session", one)
        model.load(two)
        assertEquals(two, model.cell)
        assertNull(model.current)
        assertEquals(one, model.cells["session"])
        model.load(one, "session")
        assertEquals("session", model.current)
        assertFalse(model.changed)
    }

    @Test fun sameNameAndCommonPrefixStillHaveDistinctConsentLabels() {
        val one = LinuxEnvironment("abcdef01-a", "Code\u202e", state = "Ready")
        val two = LinuxEnvironment("abcdef01-b", "Code\u202e", state = "Ready")
        val peers = listOf(one, two)
        val first = bookGuestLabel(one, peers)
        assertFalse(first.contains('\u202e'))
        assertTrue(first.contains(one.id))
        assertNotEquals(first, bookGuestLabel(two, peers))
    }
}
