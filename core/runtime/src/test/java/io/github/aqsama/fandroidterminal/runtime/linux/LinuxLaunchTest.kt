// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LinuxLaunchTest {
    @get:Rule val work = RuntimeWorkspace()
    private val root get() = work.guestRoot
    private val native get() = work.cache
    private val tmp get() = work.base.resolve("runtime temp")
    private val env = work.record()
    private val binaries = listOf("libproot.so", "libproot_loader.so")

    @Test fun privateProjectsExcludeBindTargetsAndChangedOrMissingFolders() {
        val tree = GuestFiles(root)
        val folder = root.resolve("example-project")
        assertTrue(folder.mkdir())
        LinuxLaunch.checkProject(tree, "/example-project")
        LinuxLaunch.checkProject(tree, "/")
        assertTrue(LinuxLaunch.privateFolder("/shared-tools"))
        for (path in listOf("/proc", "/proc/self", "/sys/kernel", "/dev", "/system",
                "/android/system/bin", "/apex", "/vendor/lib", "/shared", "/shared/foo",
                "relative", "/root//folder", "/root/../shared")) {
            assertFalse(path, LinuxLaunch.privateFolder(path))
        }
        val linked = root.resolve("alias")
        Files.createSymbolicLink(linked.toPath(), folder.toPath().fileName)
        assertTrue(runCatching { LinuxLaunch.checkProject(tree, "/alias") }.isFailure)
        assertTrue(folder.delete())
        assertTrue(runCatching { LinuxLaunch.checkProject(tree, "/example-project") }.isFailure)
    }

    private fun runtime() {
        binaries.forEach { name ->
            val file = native.resolve(name).apply { writeText("fixture") }
            assertTrue(file.setExecutable(true))
        }
    }

    @Test fun onlyOptedInLaunchesBindSharedStorageBeforeTheCleanGuestBoundary() {
        runtime()
        val share = work.base.resolve("shared files").apply { mkdir() }
        for (enabled in listOf(false, true, false)) {
            val start = if (enabled) "/shared" else "/root"
            val spec = LinuxLaunch.specification(native, root, tmp, env.copy(startDirectory = start),
                shared = share.takeIf { enabled })
            val boundary = spec.arguments.indexOf("/usr/bin/env")
            assertTrue(boundary > 0)
            val options = spec.arguments.take(boundary)
            val guest = spec.arguments.drop(boundary)
            assertEquals(native.resolve("libproot.so").path, spec.executable)
            assertEquals(spec.executable, options.first())
            assertEquals(native.resolve("libproot_loader.so").path, spec.environment["PROOT_LOADER"])
            assertFalse(spec.environment.keys.any { it.startsWith("LD_") })
            assertTrue("--kill-on-exit" in options)
            assertEquals(listOf("-w", start), options.windowed(2).single { it.first() == "-w" })
            val shared = options.windowed(2).filter { it.last().endsWith(":/shared") }
            assertEquals(if (enabled) listOf(listOf("-b", "${share.path}:/shared")) else emptyList(), shared)
            assertFalse(guest.any { it.endsWith(":/shared") })
            assertEquals(listOf("/usr/bin/env", "-i"), guest.take(2))
            assertTrue(guest.containsAll(listOf("HOME=/root", "TMPDIR=/tmp")))
            assertEquals(listOf(env.shell, "-l"), guest.takeLast(2))
        }
    }

    private fun assertUntouched() {
        assertTrue(root.list()!!.isEmpty())
        assertFalse(tmp.exists())
    }

    @Test fun missingAndNonExecutableComponentsFailBeforeCreatingDirectories() {
        fun reject() {
            assertThrows(IllegalStateException::class.java) { LinuxLaunch.specification(native, root, tmp, env) }
            assertUntouched()
        }
        reject()
        runtime()
        for (name in binaries) {
            val binary = native.resolve(name)
            assertTrue(binary.setExecutable(false, false))
            reject()
            assertTrue(binary.setExecutable(true))
        }
    }

    @Test fun preflightRejectsLinksAndRegularFilesBeforeMakingOtherMounts() {
        runtime()
        val outside = work.base.resolve("outside").apply { mkdir() }
        for (target in listOf(root.resolve("android"), root.resolve("vendor"), tmp)) {
            for (link in listOf(true, false)) {
                if (link) Files.createSymbolicLink(target.toPath(), outside.toPath()) else target.writeText("keep")
                assertThrows(IllegalStateException::class.java) { LinuxLaunch.specification(native, root, tmp, env) }
                if (link) assertTrue(Files.isSymbolicLink(target.toPath())) else assertEquals("keep", target.readText())
                Files.delete(target.toPath())
                assertTrue(outside.list()!!.isEmpty())
                assertUntouched()
            }
        }
    }

    @Test fun commandAndEnvironmentAreSeparateLiteralTokensNotReferencesToCallerState() {
        runtime()
        val command = mutableListOf("/usr/bin/printf", "%s", "a b=c")
        val variables = listOf("EMPTY=", "X=a b=c", "LABEL=نص")
        val expected = variables + command
        val configured = env.copy(compatibility = false, variables = variables.joinToString("\n\n"))
        val spec = LinuxLaunch.specification(native, root, tmp, configured, command)
        command.clear()
        assertEquals(expected, spec.arguments.takeLast(expected.size))
        assertTrue(spec.environment.keys.intersect(setOf("X", "LABEL", "EMPTY", "PROOT_NO_SECCOMP")).isEmpty())
    }

    @Test fun badCommandsAndReservedGuestVariablesAreRejectedBeforeSetup() {
        runtime()
        for (command in listOf(emptyList(), listOf(""), listOf("cmd", "a\u0000b"))) {
            assertThrows(IllegalArgumentException::class.java) { LinuxLaunch.specification(native, root, tmp, env, command) }
        }
        for (key in listOf("LD_PRELOAD", "PROOT_LOADER", "SHELL", "TMPDIR", "HOME", "PATH", "not valid", "LD_OTHER", "PROOT_X")) {
            assertThrows(key, IllegalArgumentException::class.java) {
                LinuxLaunch.specification(native, root, tmp, env.copy(variables = "OK=1\n$key=invalid"))
            }
        }
        assertUntouched()
    }
}
