// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class RootAccessTest {
    @get:Rule val work = RuntimeWorkspace()

    @Test fun admissionDependsOnEverySelectedInstanceAndMarkerPresenceNotContents() {
        val busy = work.ready().id
        val idle = work.ready().id
        val marker = work.files.instance(busy).resolve("root-access.pending").toPath()
        val selections = listOf(listOf(busy), listOf(busy, idle), listOf(idle, busy))
        for (kind in listOf("empty", "dangling", "directory")) {
            when (kind) {
                "empty" -> Files.createFile(marker)
                "dangling" -> Files.createSymbolicLink(marker, Paths.get("absent"))
                else -> Files.createDirectory(marker)
            }
            work.files.requireAppAccess(emptySet())
            work.files.requireAppAccess(listOf(idle))
            for (ids in selections) {
                assertThrows(kind, IllegalStateException::class.java) { work.reopen().requireAppAccess(ids) }
            }
            Files.delete(marker)
            selections.forEach(work.files::requireAppAccess)
        }
    }

    @Test fun rootOwnershipDefersDeletionAndRecoveryUntilTheMarkerIsRemoved() {
        val id = work.record().id
        val dir = work.files.instance(id).apply { mkdir() }
        val marker = dir.resolve("root-access.pending").apply { writeText("pending") }
        dir.resolve("restore.pending").writeText("restore")
        val payload = dir.resolve("user-data").apply { writeText("keep") }
        work.reopen().recoverRestores()
        assertThrows(IllegalStateException::class.java) { work.files.deleteInstance(id) }
        assertEquals("keep", payload.readText())
        assertTrue(marker.delete())
        work.reopen().recoverRestores()
        work.assertOnly()
    }
}
