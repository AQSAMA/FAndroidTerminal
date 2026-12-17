// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.AndroidShell
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LaunchBoundaryTest {
    @get:Rule val work = RuntimeWorkspace()

    private fun launcher(vararg values: String) = CliLauncher(
        UUID.randomUUID().toString(), "Tool", UUID.randomUUID().toString(), "/root", values.toList(),
    )

    @Test fun interactiveSpecCannotBeEditedThroughTheCollectionsOfACopy() {
        val shell = AndroidShell.specification(work.base, work.guestRoot)
        val job = shell.copy(cwd = work.guestRoot.absolutePath)
        val original = shell.environmentVector()
        assertThrows(UnsupportedOperationException::class.java) {
            (job.environment as MutableMap<String, String>)["LD_PRELOAD"] = "unexpected"
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (job.arguments as MutableList<String>)[1] = "-c"
        }
        assertArrayEquals(original, shell.environmentVector())
        assertEquals(listOf("/system/bin/sh", "-i"), shell.arguments)
    }

    @Test fun reviewedVectorRetainsEmptyValuesWhitespaceAndMetacharactersLiterally() {
        val values = listOf("/bin/printf", "", "  spaced  ", "a\tb", "a=b", "'quoted'", "$() ; *", "📚")
        val original = values.toMutableList()
        val reviewed = launcher().copy(arguments = original).validated()
        original[0] = "/bin/other"
        assertThrows(UnsupportedOperationException::class.java) {
            (reviewed.arguments as MutableList<String>).clear()
        }
        assertEquals(values, reviewed.arguments)
    }

    @Test fun argumentCountAndTotalLengthAreIndependentInclusiveLimits() {
        val full = launcher("/x", "a".repeat(16382), *Array(62) { "" })
        assertEquals(full, full.validated())
        for (bad in listOf(
            full.copy(arguments = full.arguments + ""),
            full.copy(arguments = full.arguments.dropLast(1) + "b"),
            launcher(), launcher("relative"), launcher("/x", "a\nb"), launcher("/x", "a\rb"),
            launcher("/x", "bad\u0000tail"), full.copy(id = "1-2-3-4-5"), full.copy(environmentId = "invalid"),
        )) assertThrows(IllegalArgumentException::class.java) { bad.validated() }
    }

    @Test fun existingButUnpersistableDefaultsDoNotBreakGuestStartup() {
        val saved = work.record(state = "Ready")
        val root = work.guestRoot
        val shell = root.resolve("bad\tshell").apply { writeText("#!/bin/sh\n") }
        assertTrue(shell.setExecutable(true))
        assertTrue(root.resolve("bad\nfolder").mkdir())
        val resolved = EnvironmentStartup.resolve(saved, GuestFiles(root), "/bad\tshell", "/bad\nfolder")
        assertEquals(saved, resolved.validated())
    }
}
