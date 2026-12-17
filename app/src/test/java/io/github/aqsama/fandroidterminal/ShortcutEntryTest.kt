// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.runtime.linux.CliLauncher
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShortcutEntryTest {
    private val guest = LinuxEnvironment(UUID.randomUUID().toString(), "Test", state = "Ready")
    private val tool = CliLauncher(UUID.randomUUID().toString(), "Editor", guest.id, "/root",
        listOf("/bin/editor", "a b", "'literal'", ""))
    private val other = tool.copy(id = UUID.randomUUID().toString(), name = "Another")

    @Test fun onlyTheOriginalOrdinaryGuestCanReceiveTheTool() {
        assertEquals(ExecutionMode.PRoot, SessionLaunch(guest.id, launcher = tool).mode)
        assertThrows(IllegalArgumentException::class.java) {
            SessionLaunch(guest.id, ExecutionMode.Chroot, launcher = tool)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionLaunch("other", ExecutionMode.PRoot, launcher = tool)
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionLaunch(null, ExecutionMode.Shizuku, launcher = tool)
        }
    }

    @Test fun checkingAnAbsentOrBrokenTargetDoesNotReachTheProvider() = runBlocking {
        val installedLater = guest.copy(state = "Installing")
        val targets = listOf(
            ShortcutTarget(tool, null),
            ShortcutTarget(tool, installedLater),
            ShortcutTarget(tool, guest.copy(id = "another")),
            ShortcutTarget(tool.copy(arguments = listOf("relative")), guest),
        )
        for (target in targets) {
            assertFalse(target.available { throw AssertionError("Unexpected probe") })
        }
        val target = ShortcutTarget(tool, guest)
        assertFalse(target.available { error("busy") })
        assertTrue(target.available { it.arguments == listOf("/bin/editor", "a b", "'literal'", "") })
    }

    @Test fun cancelledProbesAreNotRecordedAsMissingTools() {
        assertThrows(CancellationException::class.java) {
            runBlocking { ShortcutTarget(tool, guest).available { throw CancellationException() } }
        }
    }

    @Test fun sameIdIsNotProofThatTheCheckedInvocationIsStillCurrent() {
        val target = ShortcutTarget(tool, guest)
        assertTrue(target.matches(listOf(other, tool), listOf(guest)))
        assertFalse(target.matches(listOf(other), listOf(guest)))
        assertFalse(target.matches(listOf(tool.copy(directory = "/tmp")), listOf(guest)))
        assertFalse(target.matches(listOf(tool.copy(arguments = listOf("/bin/sh"))), listOf(guest)))
        assertFalse(target.matches(listOf(tool), listOf(guest.copy(state = "Interrupted"))))
        assertFalse(target.matches(listOf(tool), listOf(guest.copy(variables = "LANG=C"))))
    }

    @Test fun installerAdditionsSurviveButAnObsoleteRemovalOrEditFailsClosed() {
        val latest = listOf(tool, other)
        val edited = tool.copy(name = "New")
        assertEquals(listOf(edited, other), latest.updateShortcut(tool, edited))
        assertEquals(listOf(other), latest.updateShortcut(tool, null))
        assertEquals(listOf(other, tool), latest.updateShortcut(tool, tool, 1))
        val changed = listOf(edited, other)
        assertThrows(IllegalStateException::class.java) { changed.updateShortcut(tool, null) }
        assertThrows(IllegalStateException::class.java) { changed.updateShortcut(tool, tool) }
        assertThrows(IllegalStateException::class.java) { changed.updateShortcut(null, tool) }
    }
}
