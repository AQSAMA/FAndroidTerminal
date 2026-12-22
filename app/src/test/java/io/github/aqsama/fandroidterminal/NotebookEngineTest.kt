// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookEngineTest {
    @get:Rule val files = TemporaryFolder()
    private val guest = UUID.randomUUID().toString()
    private val script = "printf '%s\\n' \"\$1\""
    private val value = "-n 'a' \"b\"; \$(printf not-code) * عربي 🐚"

    @Test fun androidUsesPrivateHomeAndAnUnmodifiedScriptWithOneLiteralArgument() {
        val home = files.newFolder("home")
        val cache = files.newFolder("cache")
        val task = NotebookCellCommand(script, value)
        val spec = task.android(home, cache)
        assertEquals("/system/bin/sh", spec.executable)
        assertEquals(listOf("/system/bin/sh", "-c", script, "runbook", value), spec.arguments)
        assertEquals(home.absolutePath, spec.cwd)
        assertEquals(home.absolutePath, spec.environment["HOME"])
        assertEquals(cache.absolutePath, spec.environment["TMPDIR"])
        assertFalse(spec.environment.keys.any { it.startsWith("LD_") })
        assertFalse(task.toString().contains(value))
    }

    @Test fun guestDirectoryAndInputAreNotInterpolatedIntoShellCode() {
        val path = "/work/it's \$(echo literal); هنا"
        val launcher = NotebookCellCommand(script, value).linux(guest, path)
        assertEquals(guest, launcher.environmentId)
        assertEquals(path, launcher.directory)
        assertEquals(listOf("/bin/sh", "-c", script, "runbook", value), launcher.arguments)
        assertFalse(launcher.name.contains(script))
        val empty = NotebookCellCommand("pwd", "").linux(guest, null)
        assertEquals("/root", empty.directory)
        assertEquals(listOf("/bin/sh", "-c", "pwd", "runbook", ""), empty.arguments)
    }

    @Test fun invalidGuestIdentityOrWorkingDirectoryCannotBecomeALauncher() {
        val task = NotebookCellCommand(script, "")
        assertThrows(IllegalArgumentException::class.java) { task.linux("../guest", "/") }
        listOf("", "tmp", "/a/../b", "/./x", "/x\u202e", "/x\n", "/" + "é".repeat(2048)).forEach {
            assertThrows(IllegalArgumentException::class.java) { task.linux(guest, it) }
        }
        assertEquals("/", task.linux(guest, "/").directory)
    }

    @Test fun reviewRejectsHiddenTextInvalidEncodingAndLineBreaksInEitherField() {
        assertFalse(validCell(""))
        assertTrue(validCellArgument(""))
        assertTrue(validCellArgument("-x"))
        assertFalse(validCell("-x"))
        assertFalse(validCell("+x"))
        for (invalid in listOf(" ", "\u00a0", "\u0301", "a\nb", "a\rb", "a\tb", "x\u0000",
            "x\u001b", "x\u0085", "x\u061c", "x\u200f", "x\u200b", "x\u2028", "x\u2029",
            "x\u202e", "x\u2066", "x\ufeff", "x\ud800", "x\udc00")) {
            assertFalse(validCell(invalid))
            assertFalse(validCellArgument(invalid))
            assertThrows(IllegalArgumentException::class.java) { NotebookCellCommand(invalid, "") }
            assertThrows(IllegalArgumentException::class.java) { NotebookCellCommand(script, invalid) }
        }
    }

    @Test fun limitIsUtf8BytesNotUtf16Length() {
        for (full in listOf("a".repeat(4096), "أ".repeat(2048), "🐚".repeat(1024))) {
            assertTrue(validCell(full))
            assertTrue(validCellArgument(full))
            assertFalse(validCell(full + "a"))
            assertFalse(validCellArgument(full + "a"))
        }
    }
}
