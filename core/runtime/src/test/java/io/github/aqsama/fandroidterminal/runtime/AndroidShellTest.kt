// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidShellTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun eachShellGetsOnlyItsOwnHomeAndScratchSpace() {
        val first = temp.newFolder("بيت 📚")
        val second = temp.newFolder("cache=a")
        val shells = listOf(first to second, second to first).map { (home, cache) ->
            AndroidShell.specification(home, cache)
        }
        for ((i, shell) in shells.withIndex()) {
            val home = listOf(first, second)[i].absolutePath
            assertEquals("/system/bin/sh", shell.executable)
            assertEquals(listOf("/system/bin/sh", "-i"), shell.arguments)
            assertEquals(home, shell.cwd)
            assertEquals(home, shell.environment["HOME"])
            assertTrue("HOME=$home" in shell.environmentVector())
            assertEquals(shells[1 - i].cwd, shell.environment["TMPDIR"])
            assertEquals("C.UTF-8", shell.environment["LANG"])
            assertEquals("xterm-256color", shell.environment["TERM"])
            assertFalse(shell.environment.keys.any { it.startsWith("LD_") })
            assertFalse(shell.environment.values.any { "/data/data/com.termux" in it })
        }
    }

    @Test fun neitherDirectoryCanBeMissingOrARegularFile() {
        for (bad in listOf(temp.newFile(), temp.root.resolve("missing"))) {
            assertThrows(IllegalArgumentException::class.java) { AndroidShell.specification(bad, temp.root) }
            assertThrows(IllegalArgumentException::class.java) { AndroidShell.specification(temp.root, bad) }
        }
    }

    @Test fun vectorsAllowLiteralValuesButRejectAmbiguousNativeBoundaries() {
        val valid = ShellSpec("/bin/sh", listOf("sh", ""), "/tmp", mapOf("VALUE" to "=ok", "EMPTY" to ""))
        assertArrayEquals(arrayOf("VALUE==ok", "EMPTY="), valid.environmentVector())
        for (bad in listOf("", "\u0000", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) { valid.copy(executable = bad) }
            assertThrows(IllegalArgumentException::class.java) { valid.copy(cwd = bad) }
            assertThrows(IllegalArgumentException::class.java) { valid.copy(environment = mapOf(bad to "")) }
        }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(environment = mapOf("BAD=KEY" to "ok")) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(environment = mapOf("OK" to "a\u0000b")) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(arguments = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { valid.copy(arguments = listOf("sh", "a\u0000b")) }
    }
}
