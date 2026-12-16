// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException

class WorkspaceToolsTest {
    private fun fixture(block: (EnvironmentFiles, LinuxEnvironment) -> Unit) {
        val temp = Files.createTempDirectory("workspace-test").toFile()
        try {
            val files = EnvironmentFiles(temp)
            val env = LinuxEnvironment(UUID.randomUUID().toString(), "Work", "Ready", startDirectory = "/root", variables = "EDITOR=vi")
            files.root(env.id).mkdirs(); File(files.root(env.id), "root").mkdir(); File(files.root(env.id), ".fandroid-ready").writeText("ready")
            files.save(env); block(files, env)
        } finally { EnvironmentFiles.deleteTree(temp) }
    }
    @Test fun guestAbsoluteAndRelativeLinksNeverUseHostRoot() = fixture { files, env ->
        val root = files.root(env.id); File(root, "root/project").mkdir(); File(root, "root/project/note").writeText("guest")
        Files.createSymbolicLink(File(root, "absolute").toPath(), java.nio.file.Paths.get("/root/project"))
        Files.createSymbolicLink(File(root, "root/relative").toPath(), java.nio.file.Paths.get("project"))
        val guest = GuestFiles(root)
        assertEquals("guest", guest.read("/absolute/note")); assertEquals("guest", guest.read("/root/relative/note"))
        assertTrue(runCatching { guest.resolve("/../../data") }.isFailure)
        Files.createSymbolicLink(File(root, "loop").toPath(), java.nio.file.Paths.get("/loop"))
        assertTrue(runCatching { guest.resolve("/loop") }.isFailure)
        guest.delete("/absolute"); assertTrue(File(root, "root/project/note").exists())
    }
    @Test fun copyPreservesLinksAndCancelledWritePreservesOriginal() = fixture { files, env ->
        val root = files.root(env.id); File(root, "root/source").writeText("old")
        Files.createSymbolicLink(File(root, "root/link").toPath(), java.nio.file.Paths.get("/root/source"))
        GuestFiles(root).transfer("/root/link", "/root/copy", false)
        assertEquals("/root/source", Files.readSymbolicLink(File(root, "root/copy").toPath()).toString())
        var checks = 0
        val guest = GuestFiles(root) { if (++checks > 3) throw CancellationException() }
        assertTrue(runCatching { guest.write("/root/source", ByteArray(200000).inputStream(), true) }.isFailure)
        assertEquals("old", File(root, "root/source").readText())
        assertFalse(File(root, "root").list()!!.any { it.endsWith(".partial") })
    }
    @Test fun independentRestorePreservesSettingsModesAndLinks() = fixture { files, env ->
        val root = files.root(env.id); val script = File(root, "root/run").apply { writeText("#!/bin/sh\n"); setExecutable(true, false) }
        Files.createSymbolicLink(File(root, "root/link").toPath(), java.nio.file.Paths.get("/root/run"))
        val bytes = ByteArrayOutputStream(); EnvironmentBackup(files).export(env, bytes)
        val restored = EnvironmentBackup(files).restore(bytes.toByteArray().inputStream())
        assertNotEquals(env.id, restored.id); assertEquals(env.variables, files.load().first { it.id == restored.id }.variables)
        assertEquals(Files.getPosixFilePermissions(script.toPath()), Files.getPosixFilePermissions(File(files.root(restored.id), "root/run").toPath()))
        assertEquals("/root/run", Files.readSymbolicLink(File(files.root(restored.id), "root/link").toPath()).toString())
        File(files.root(restored.id), "root/run").writeText("changed"); assertEquals("#!/bin/sh\n", script.readText())
    }
    @Test fun failedAndCancelledRestoresLeaveExistingEnvironmentUntouched() = fixture { files, env ->
        val bytes = ByteArrayOutputStream(); EnvironmentBackup(files).export(env, bytes)
        assertTrue(runCatching { EnvironmentBackup(files).restore(bytes.toByteArray().dropLast(10).toByteArray().inputStream()) }.isFailure)
        assertTrue(runCatching { EnvironmentBackup(files, { throw CancellationException() }).restore(bytes.toByteArray().inputStream()) }.isFailure)
        assertEquals(listOf(env), files.load()); assertEquals(1, files.directory.listFiles()!!.size)
        assertTrue(File(files.root(env.id), ".fandroid-ready").exists())
    }
    @Test fun malformedPathsAndOversizedArchiveEntriesAreRejected() = fixture { files, env ->
        fun archive(path: String, size: Long): ByteArray {
            val bytes = ByteArrayOutputStream(); val out = DataOutputStream(bytes)
            out.writeUTF("FANDROID-BACKUP-1"); out.writeUTF("Bad"); out.writeUTF("1.1.1.1"); out.writeBoolean(true); out.writeUTF("/root"); out.writeUTF("/bin/bash"); out.writeUTF("")
            out.writeByte(1); out.writeUTF(path); out.writeInt(0); out.writeLong(size); out.flush(); return bytes.toByteArray()
        }
        for (path in listOf("../escape", "/absolute", "root/../../escape")) assertTrue(runCatching { EnvironmentBackup(files).restore(archive(path, 0).inputStream()) }.isFailure)
        assertTrue(runCatching { EnvironmentBackup(files).restore(archive("huge", Long.MAX_VALUE).inputStream()) }.isFailure)
        assertEquals(listOf(env), files.load())
    }
    @Test fun guestSettingsPersistWithoutHostLoaderVariables() = fixture { files, env ->
        val updated = env.copy(dns = "9.9.9.9", compatibility = false, shell = "/bin/sh").validated()
        files.save(updated); assertEquals(updated, files.load().single())
        assertTrue(runCatching { env.copy(variables = "LD_PRELOAD=bad").validated() }.isFailure)
        assertTrue(runCatching { env.copy(startDirectory = "relative").validated() }.isFailure)
    }
    @Test fun prootHardlinkChainsAreRelocatedAndSurviveSourceDeletion() = fixture { files, env ->
        val root = files.root(env.id).toPath()
        val backing = root.resolve("root/.l2s.program0001.0002")
        Files.write(backing, "independent".toByteArray())
        val intermediate = root.resolve("root/.l2s.program0001")
        Files.createSymbolicLink(intermediate, backing)
        Files.createSymbolicLink(root.resolve("root/first"), intermediate)
        Files.createSymbolicLink(root.resolve("root/second"), intermediate)
        assertEquals("independent", GuestFiles(root.toFile()).read("/root/first"))
        val bytes = ByteArrayOutputStream(); EnvironmentBackup(files).export(env, bytes)
        val restored = EnvironmentBackup(files).restore(bytes.toByteArray().inputStream())
        EnvironmentFiles.deleteTree(root.toFile())
        val guest = GuestFiles(files.root(restored.id))
        assertEquals("independent", guest.read("/root/first"))
        guest.write("/root/first", "updated".byteInputStream(), true)
        assertEquals("updated", guest.read("/root/second"))
        assertTrue(Files.readSymbolicLink(File(files.root(restored.id), "root/first").toPath()).startsWith(files.root(restored.id).toPath()))
    }
    @Test fun restartRecoversOnlyMarkedIncompleteRestores() = fixture { files, env ->
        val abandoned = files.instance(UUID.randomUUID().toString()).apply { mkdir() }
        File(abandoned, "restore.pending").writeText("pending")
        File(abandoned, "restore-staging").mkdir()
        File(abandoned, "restore-staging/partial").writeText("partial")
        val unrelated = files.instance(UUID.randomUUID().toString()).apply { mkdir() }
        File(unrelated, "user-data").writeText("preserve")
        File(files.instance(env.id), "restore.pending").writeText("pending")
        files.recoverRestores()
        assertFalse(abandoned.exists()); assertTrue(File(unrelated, "user-data").exists())
        assertEquals(listOf(env), files.load()); assertTrue(files.root(env.id).isDirectory)
    }
    @Test fun sixtyCharacterEnvironmentNameRestores() = fixture { files, env ->
        val named = env.copy(name = "n".repeat(60)); files.save(named)
        val bytes = ByteArrayOutputStream(); EnvironmentBackup(files).export(named, bytes)
        val restored = EnvironmentBackup(files).restore(bytes.toByteArray().inputStream())
        assertEquals(60, restored.name.length)
    }

    @Test fun cancelledDirectoryCopyNeverPublishesATreeOrLeavesStaging() = fixture { files, env ->
        val root = files.root(env.id)
        File(root, "root/project").mkdir()
        File(root, "root/project/one").writeBytes(ByteArray(100_000) { 1 })
        File(root, "root/project/two").writeBytes(ByteArray(100_000) { 2 })
        var checks = 0
        val guest = GuestFiles(root) { if (++checks >= 8) throw CancellationException() }
        assertThrows(CancellationException::class.java) { guest.transfer("/root/project", "/root/copy", move = false) }
        assertFalse(File(root, "root/copy").exists())
        assertEquals(setOf("project"), File(root, "root").list()!!.toSet())
        assertEquals(100_000L, File(root, "root/project/one").length())
    }

    @Test fun dotSegmentsCannotTurnEntryDeletionIntoRecursiveReferentDeletion() = fixture { files, env ->
        val guest = GuestFiles(files.root(env.id))
        val root = files.root(env.id).toPath()
        Files.createDirectory(root.resolve("root/project"))
        Files.createSymbolicLink(root.resolve("alias"), java.nio.file.Paths.get("/root/project"))
        guest.write("/alias/data", "saved".byteInputStream())
        for (target in listOf("/alias/.", "/alias/../", "/alias/data/..", "/root/..")) {
            assertThrows(IllegalArgumentException::class.java) { guest.delete(target) }
        }
        assertEquals("/root", guest.canonicalPath("/alias/.."))
        assertThrows(IllegalArgumentException::class.java) { guest.transfer("/root", "/alias/nested", false) }
        guest.delete("/alias")
        assertEquals("saved", guest.read("/root/project/data"))
    }

    @Test fun copyVisitsDirectoriesOnceAndPreservesDanglingLinksAndModes() = fixture { files, env ->
        val root = files.root(env.id).toPath()
        val folder = Files.createDirectory(root.resolve("root/source"))
        val nested = Files.createDirectory(folder.resolve("nested"))
        val source = Files.write(nested.resolve("exec"), ByteArray(70000) { 7 })
        assertTrue(source.toFile().setExecutable(true))
        val dangling = java.nio.file.Paths.get("../missing")
        Files.createSymbolicLink(nested.resolve("alias"), dangling)
        val guest = GuestFiles(root.toFile())
        guest.transfer("/root/source", "/root/duplicate", false)
        val copy = root.resolve("root/duplicate/nested")
        assertEquals(dangling, Files.readSymbolicLink(copy.resolve("alias")))
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(copy.resolve("exec")))
        assertEquals(Files.getPosixFilePermissions(source), Files.getPosixFilePermissions(copy.resolve("exec")))
        assertThrows(IllegalArgumentException::class.java) { guest.transfer("/root/source", "/root/duplicate", true) }
        assertTrue(Files.exists(source))
    }

    @Test fun oversizeOrStalledInputNeverReplacesTheOriginalOrReadsPastLimitPlusOne() = fixture { files, env ->
        val guest = GuestFiles(files.root(env.id))
        guest.write("/root/value", "old".byteInputStream(), limit = 3)
        val input = ByteArray(65536).inputStream()
        assertThrows(IllegalArgumentException::class.java) { guest.write("/root/value", input, true, 7) }
        assertEquals(65536 - 8, input.available())
        val stalled = object : InputStream() {
            override fun read() = error("No single byte reads")
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        assertThrows(IllegalStateException::class.java) { guest.write("/root/value", stalled, true) }
        assertEquals("old", guest.read("/root/value"))
        assertEquals(listOf("value"), guest.list("/root").map { it.name })
    }

    @Test fun editorRejectsInvalidTextWithoutBlockingBinaryExport() = fixture { files, env ->
        val root = files.root(env.id)
        val guest = GuestFiles(root)
        val raw = byteArrayOf(0xc2.toByte())
        guest.write("/root/nontext", raw.inputStream())
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { guest.read("/root/nontext") }
        val output = ByteArrayOutputStream()
        guest.export("/root/nontext", output)
        assertArrayEquals(raw, output.toByteArray())
        guest.write("/root/huge", ByteArray(1024 * 1024 + 1) { 65 }.inputStream())
        assertThrows(IllegalArgumentException::class.java) { guest.read("/root/huge") }
        var calls = 0
        assertThrows(CancellationException::class.java) {
            GuestFiles(root) { if (++calls == 6) throw CancellationException() }.read("/root/huge")
        }
    }
}
