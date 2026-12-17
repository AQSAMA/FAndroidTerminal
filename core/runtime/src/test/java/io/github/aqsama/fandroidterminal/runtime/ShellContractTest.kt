// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import org.junit.Assert.*
import org.junit.Test

class ShellContractTest {
    @Test fun argvAndEnvironmentFreezeBeforeCrossingThreads() {
        val argv = mutableListOf("sh", "-c", "true", "example", "")
        val env = linkedMapOf("HOME" to "/private", "VALUE" to "a=b")
        val task = ShellSpec("/system/bin/sh", argv, "/private", env)
        val copy = task.copy()
        argv[2] = "changed"
        env.clear()
        assertEquals(listOf("sh", "-c", "true", "example", ""), task.arguments)
        assertArrayEquals(arrayOf("HOME=/private", "VALUE=a=b"), task.environmentVector())
        assertEquals(copy, task)
        assertEquals(copy.hashCode(), task.hashCode())
        assertThrows(UnsupportedOperationException::class.java) { (task.arguments as MutableList<String>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (task.environment as MutableMap<String, String>).clear() }
        assertFalse(task.toString().contains("private"))
    }

    @Test fun malformedScalarCannotBeRepairedAfterApproval() {
        val task = ShellSpec("/bin/sh", listOf("sh", "🕊️"), "/tmp", mapOf("HERE" to "تم"))
        for (broken in listOf("\udc00", "\ud800", "a\ud800z", "a\u0000b")) {
            assertThrows(IllegalArgumentException::class.java) { task.copy(arguments = listOf("sh", broken)) }
            assertThrows(IllegalArgumentException::class.java) { task.copy(environment = mapOf("HERE" to broken)) }
        }
    }
}
