// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnvironmentStartupTest {
    @get:Rule val temp = TemporaryFolder()
    @Test fun displayedAndLaunchedDirectoryUseTheSameValidatedFallback() {
        val root = temp.newFolder()
        File(root, "root").mkdir(); File(root, "projects").mkdir()
        val guest = GuestFiles(root)
        val env = LinuxEnvironment("test", "Test", "Ready", startDirectory = "/root", inheritDirectory = true)
        assertEquals("/projects", EnvironmentStartup.resolve(env, guest, null, "/projects").startDirectory)
        assertEquals("/root", EnvironmentStartup.resolve(env, guest, null, "/missing").startDirectory)
        assertEquals("/root", EnvironmentStartup.resolve(env, guest, null, "/projects", "/root").startDirectory)
    }

    @Test fun resolvesAnExecutableThroughGuestLinksWithoutSelectingExecutableDirectories() {
        val root = temp.newFolder()
        File(root, "bin").mkdir()
        val executable = File(root, "bin/bash").apply { writeText("#!/bin/sh\n"); assertTrue(setExecutable(true)) }
        val alias = File(root, "shell")
        java.nio.file.Files.createSymbolicLink(alias.toPath(), java.nio.file.Paths.get("/bin/bash"))
        val guest = GuestFiles(root)
        val env = LinuxEnvironment("test", "Test", shell = "/bin/sh")
        assertEquals("/shell", EnvironmentStartup.resolve(env, guest, "/shell", null).shell)
        assertEquals(env.shell, EnvironmentStartup.resolve(env, guest, "/bin", null).shell)
        assertTrue(executable.setExecutable(false))
        assertEquals(env.shell, EnvironmentStartup.resolve(env, guest, "/shell", null).shell)
    }
}
