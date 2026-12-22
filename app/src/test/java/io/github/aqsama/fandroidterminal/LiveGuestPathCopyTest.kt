// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LiveGuestPathCopyTest {
    @Test fun alwaysOneLiteralPosixArgument() {
        assertEquals("'/'", quoteLiveGuestPath("/"))
        assertEquals("'/root/my notes.txt'", quoteLiveGuestPath("/root/my notes.txt"))
        assertEquals("'/root/O'\\''Brien'", quoteLiveGuestPath("/root/O'Brien"))
        assertEquals(
            "'/root/" + '$' + "(printf nope); \\نجمة* [a]'",
            quoteLiveGuestPath("/root/" + '$' + "(printf nope); \\نجمة* [a]"),
        )
    }

    @Test fun rejectsRelativePathsAndControlCharacters() {
        listOf("", "notes.txt", "-f", "/root/line\nbreak", "/root/\u0000", "/root/\u001B[31m").forEach {
            assertThrows(IllegalArgumentException::class.java) { quoteLiveGuestPath(it) }
        }
    }
}
