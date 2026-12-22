// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class EnvironmentStartupTest {
    @get:Rule val work = RuntimeWorkspace()
    private val env = work.record(state = "Ready").copy(shell = "/bin/sh", inheritDirectory = true)

    @Test fun explicitDirectoryWinsOtherwiseOnlyInheritedDirectoriesReplaceTheSavedPath() {
        val root = work.guestRoot
        listOf("root", "projects").forEach { root.resolve(it).mkdir() }
        root.resolve("note").writeText("not a folder")
        val guest = GuestFiles(root)
        val cases = mapOf("/projects" to "/projects", "/missing" to "/root", "/note" to "/root",
            "/../projects" to "/root", "projects" to "/root", null to "/root")
        for ((inherited, expected) in cases) {
            val actual = EnvironmentStartup.resolve(env, guest, null, inherited)
            assertEquals(env.copy(startDirectory = expected), actual)
            assertEquals(env, EnvironmentStartup.resolve(env, guest, null, inherited, "/root"))
        }
    }

    @Test fun shellSelectionFollowsGuestLinksAndRechecksPermissions() {
        val root = work.guestRoot
        val bin = root.resolve("bin").apply { mkdir() }
        val executable = bin.resolve("bash").apply { writeText("#!/bin/sh\n") }
        Files.createSymbolicLink(root.resolve("shell").toPath(), Paths.get("/bin/bash"))
        Files.createSymbolicLink(root.resolve("loop").toPath(), Paths.get("loop"))
        val guest = GuestFiles(root)
        assertTrue(executable.setExecutable(true))
        for (path in listOf("/shell", "/bin/bash", "/bin", "/missing", "/loop", "/../shell")) {
            val expected = if (path == "/shell" || path == "/bin/bash") path else env.shell
            assertEquals(path, expected, EnvironmentStartup.resolve(env, guest, path, null).shell)
        }
        assertTrue(executable.setExecutable(false, false))
        assertEquals(env, EnvironmentStartup.resolve(env, guest, "/shell", null))
    }

    @Test fun cancellationIsNeverTreatedAsAMissingPath() {
        val guest = GuestFiles(work.guestRoot) { throw CancellationException() }
        assertThrows(CancellationException::class.java) { EnvironmentStartup.resolve(env, guest, "/bin/sh", null) }
        assertThrows(CancellationException::class.java) { EnvironmentStartup.resolve(env, guest, null, "/root") }
    }
}
