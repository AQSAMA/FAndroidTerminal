// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxLaunchTest {
    @get:Rule val temp = TemporaryFolder()

    private val env = LinuxEnvironment(UUID.randomUUID().toString(), "Test")

    private fun runtime(): File = temp.newFolder().also { native ->
        for (name in listOf("libproot.so", "libproot_loader.so")) {
            val binary = native.resolve(name).apply { writeText("") }
            assertTrue(binary.setExecutable(true))
        }
    }

    @Test fun sharedLaunchBindsBeforeGuestCommandAndPreservesHome() {
        val native = runtime()
        val root = temp.newFolder()
        val shared = temp.newFolder()
        val tmp = temp.newFolder()
        val spec = LinuxLaunch.specification(native, root, tmp, env.copy(startDirectory = "/shared"), shared = shared)
        val bind = spec.arguments.indexOf("${shared.path}:/shared")
        assertTrue(bind > 0 && spec.arguments[bind - 1] == "-b")
        assertTrue(bind < spec.arguments.indexOf("/usr/bin/env"))
        assertTrue(spec.arguments.contains("HOME=/root"))
        assertEquals("/shared", spec.arguments[spec.arguments.indexOf("-w") + 1])
        val disabled = LinuxLaunch.specification(native, root, tmp, env)
        assertFalse(disabled.arguments.any { it.endsWith(":/shared") })
        assertEquals("/root", disabled.arguments[disabled.arguments.indexOf("-w") + 1])
    }

    @Test fun aMissingRuntimeDoesNotCreateGuestIntegrationDirectories() {
        val root = temp.newFolder()
        val native = temp.newFolder()
        val temporary = temp.root.resolve("runtime-tmp")
        assertThrows(IllegalStateException::class.java) {
            LinuxLaunch.specification(native, root, temporary, env)
        }
        assertTrue(root.listFiles()!!.isEmpty())
        assertFalse(temporary.exists())
    }

    @Test fun unsafeMountOrTemporaryDirectoriesFailBeforeCreatingOtherTargets() {
        val native = runtime()
        val root = temp.newFolder()
        val outside = temp.newFolder()
        val tmp = temp.root.resolve("runtime-tmp")
        for (link in listOf(root.resolve("android"), tmp)) {
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertThrows(IllegalStateException::class.java) {
                LinuxLaunch.specification(native, root, tmp, env)
            }
            Files.delete(link.toPath())
            assertTrue(outside.listFiles()!!.isEmpty())
            assertTrue(root.listFiles()!!.isEmpty())
        }
    }

    @Test fun guestVariablesKeepLiteralValuesAndCannotAlterTheHostOrCommand() {
        val native = runtime()
        val root = temp.newFolder()
        val tmp = temp.newFolder()
        val argv = mutableListOf("/usr/bin/printf", "%s", "a b=c")
        val configured = env.copy(compatibility = false, variables = "EMPTY=\nX=a b=c\n\nLABEL=نص")
        val spec = LinuxLaunch.specification(native, root, tmp, configured, argv)
        argv.clear()
        assertEquals(listOf("EMPTY=", "X=a b=c", "LABEL=نص", "/usr/bin/printf", "%s", "a b=c"), spec.arguments.takeLast(6))
        assertFalse(spec.environment.containsKey("PROOT_NO_SECCOMP"))
        assertFalse(spec.environment.containsKey("X"))
        for (key in listOf("LD_PRELOAD", "PROOT_LOADER", "SHELL", "TMPDIR", "HOME", "PATH", "not valid")) {
            assertThrows(IllegalArgumentException::class.java) {
                LinuxLaunch.specification(native, root, tmp, env.copy(variables = "$key=invalid"))
            }
        }
    }
}
