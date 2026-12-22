// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedWorkspaceTest {
    @get:Rule val temp = TemporaryFolder()
    private val linux = "11de93d6-e28c-4bd0-8c21-aa89550545da"
    private val other = "22de93d6-e28c-4bd0-8c21-aa89550545da"

    @Test fun persistedGrantsNeverBleedBetweenDifferentRecipients() {
        val oldValues = mapOf(
            "android.enabled" to true, "android.start" to true,
            "$linux.enabled" to true, "$linux.start" to false,
            "$other.start" to true,
        )
        assertEquals(WorkspaceGrant(true, true), readWorkspaceGrant(oldValues, null))
        assertEquals(WorkspaceGrant(true, false), readWorkspaceGrant(oldValues, linux))
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(oldValues, other))
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(oldValues, "android"))
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(oldValues, "../android"))
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(oldValues, linux.uppercase()))
    }

    @Test fun malformedAndRevokedGrantsFailClosedWithoutHidingOtherRows() {
        val values = mutableMapOf<String, Any>(
            "android.enabled" to "true", "android.start" to true,
            "$linux.enabled" to true, "$linux.start" to 1,
            "$other.enabled" to true, "$other.start" to true,
        )
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(values, null))
        assertEquals(WorkspaceGrant(true, false), readWorkspaceGrant(values, linux))
        assertEquals(WorkspaceGrant(true, true), readWorkspaceGrant(values, other))
        values["$other.enabled"] = false
        assertEquals(WorkspaceGrant(), readWorkspaceGrant(values, other))
        assertEquals(WorkspaceGrant(true, false), readWorkspaceGrant(values, linux))
    }

    @Test fun currentPrimaryVolumeOwnsTheFolderAndOnlyExplicitCreateWrites() {
        val owner = temp.newFolder("owner-volume")
        val profile = temp.newFolder("profile-volume")
        val directory = WorkspaceDirectory(profile)
        assertThrows(IllegalStateException::class.java) { directory.open(create = false) }
        assertTrue(profile.list()?.isEmpty() == true)
        val shared = directory.open(create = true)
        val note = shared.resolve("keep.txt").apply { writeText("user file") }
        assertEquals(profile.resolve("FAndroidTerminal/shared"), shared)
        assertEquals(shared, directory.open(create = true))
        assertEquals(shared, directory.open(create = false))
        assertEquals("user file", note.readText())
        assertTrue(owner.list()?.isEmpty() == true)
    }

    @Test fun redirectsAreRejectedWithoutWritingOutsideTheChosenVolume() {
        val outside = temp.newFolder("outside").toPath()
        val profile = temp.newFolder("profile").toPath()
        val parent = profile.resolve("FAndroidTerminal")
        Files.createSymbolicLink(parent, outside)
        val directory = WorkspaceDirectory(profile.toFile())
        assertThrows(IllegalStateException::class.java) { directory.open(create = false) }
        assertThrows(IllegalStateException::class.java) { directory.open(create = true) }
        assertFalse(Files.exists(outside.resolve("shared")))
        Files.delete(parent)
        Files.createDirectory(parent)
        Files.createSymbolicLink(parent.resolve("shared"), outside)
        assertThrows(IllegalStateException::class.java) { directory.open(create = false) }
        assertThrows(IllegalStateException::class.java) { directory.open(create = true) }
    }
}
