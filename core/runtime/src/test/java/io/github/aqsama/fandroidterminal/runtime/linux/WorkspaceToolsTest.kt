// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkspaceToolsTest {
    @get:Rule val work = RuntimeWorkspace()
    private val files get() = work.files
    private val source by lazy { work.ready() }
    private val root by lazy { files.root(source.id).toPath() }
    private val home get() = root.resolve("root")
    private val guest by lazy { GuestFiles(root.toFile()) }
    private val backup get() = EnvironmentBackup(files)

    private fun snapshot(env: LinuxEnvironment = source): ByteArray =
        ByteArrayOutputStream().also { backup.export(env, it) }.toByteArray()

    @Test fun guestLinksResolveBeforeParentsAndDeletionActsOnlyOnTheLink() {
        guest.mkdir("/root/project")
        Files.createSymbolicLink(root.resolve("alias"), Paths.get("/root/project"))
        Files.createSymbolicLink(home.resolve("relative"), Paths.get("project"))
        guest.write("/alias/data", "saved".byteInputStream())
        assertEquals("saved", guest.read("/alias/data"))
        assertEquals("saved", guest.read("/root/relative/data"))
        assertEquals("/root", guest.canonicalPath("/alias/.."))
        for (target in listOf("/alias/.", "/alias/../", "/alias/data/..", "/root/..")) {
            assertThrows(target, IllegalArgumentException::class.java) { guest.delete(target) }
        }
        assertThrows(IllegalArgumentException::class.java) { guest.transfer("/root", "/alias/nested", false) }
        guest.delete("/alias")
        assertFalse(Files.isSymbolicLink(root.resolve("alias")))
        assertEquals("saved", guest.read("/root/project/data"))
    }

    @Test fun linkDepthIsBoundedAndTraversalCannotClimbPastGuestRoot() {
        Files.writeString(home.resolve("note"), "guest")
        var target = "/root/note"
        for (depth in 1..41) {
            Files.createSymbolicLink(root.resolve("link$depth"), Paths.get(target))
            target = "/link$depth"
        }
        assertEquals("guest", guest.read("/link40"))
        Files.createSymbolicLink(root.resolve("loop"), Paths.get("/loop"))
        for (path in listOf("/loop", "/link41")) assertThrows(IllegalStateException::class.java) { guest.resolve(path) }
        assertThrows(IllegalArgumentException::class.java) { guest.resolve("/../../data") }
    }

    @Test fun copyingThenMovingASymlinkPreservesTheLiteralTarget() {
        val target = Paths.get("/root/source")
        Files.writeString(home.resolve("source"), "old")
        Files.createSymbolicLink(home.resolve("link"), target)
        guest.transfer("/root/link", "/root/copy", false)
        assertEquals(target, Files.readSymbolicLink(home.resolve("copy")))
        guest.transfer("/root/copy", "/root/moved", true)
        assertEquals(target, Files.readSymbolicLink(home.resolve("moved")))
        assertTrue(Files.isSymbolicLink(home.resolve("link")))
        assertEquals("old", guest.read("/root/moved"))
    }

    @Test fun recursiveCopyPreservesDanglingLinksAndExecutableModesWithoutOverwriting() {
        val nested = Files.createDirectories(home.resolve("source/nested"))
        val executable = Files.write(nested.resolve("exec"), ByteArray(70_000) { 7 })
        assertTrue(executable.toFile().setExecutable(true))
        val dangling = Paths.get("../missing")
        Files.createSymbolicLink(nested.resolve("alias"), dangling)
        guest.transfer("/root/source", "/root/duplicate", false)
        val copy = home.resolve("duplicate/nested")
        assertEquals(dangling, Files.readSymbolicLink(copy.resolve("alias")))
        assertArrayEquals(Files.readAllBytes(executable), Files.readAllBytes(copy.resolve("exec")))
        assertEquals(Files.getPosixFilePermissions(executable), Files.getPosixFilePermissions(copy.resolve("exec")))
        for (move in listOf(false, true)) {
            assertThrows(IllegalArgumentException::class.java) { guest.transfer("/root/source", "/root/duplicate", move) }
            assertTrue(Files.exists(executable))
        }
    }

    @Test fun cancellationAfterStagingStartsDiscardsOnlyUnpublishedData() {
        val project = Files.createDirectory(home.resolve("project"))
        val payload = ByteArray(100_000) { (it % 251).toByte() }
        listOf("one", "two").forEach { Files.write(project.resolve(it), payload) }
        val cancellingCopy = GuestFiles(root.toFile()) {
            val staging = home.toFile().listFiles()!!.firstOrNull { it.name.startsWith(".fandroid-copy-") }
            if (staging != null && staging.resolve("item").list().orEmpty().isNotEmpty()) throw CancellationException()
        }
        assertThrows(CancellationException::class.java) { cancellingCopy.transfer("/root/project", "/root/copy", false) }
        assertEquals(listOf("project"), home.toFile().list()!!.toList())
        val input = ByteArray(200_000).inputStream()
        val cancellingWrite = GuestFiles(root.toFile()) { if (input.available() < 200_000) throw CancellationException() }
        assertThrows(CancellationException::class.java) { cancellingWrite.write("/root/project/one", input, true) }
        assertEquals(setOf("one", "two"), project.toFile().list()!!.toSet())
        for (name in listOf("one", "two")) assertArrayEquals(payload, Files.readAllBytes(project.resolve(name)))
    }

    @Test fun streamingWritesReadAtMostOneBytePastTheLimitAndPreserveTheOriginal() {
        guest.write("/root/value", "old".byteInputStream(), limit = 3)
        for (limit in listOf(0L, 7L, 65_535L, 65_536L, 65_537L)) {
            val input = ByteArray(100_000).inputStream()
            assertThrows(IllegalArgumentException::class.java) { guest.write("/root/value", input, true, limit) }
            assertEquals(100_000 - limit.toInt() - 1, input.available())
            assertEquals("old", guest.read("/root/value"))
        }
        val stalled = object : InputStream() {
            override fun read() = error("Unexpected single-byte read")
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        val failure = assertThrows(IllegalStateException::class.java) { guest.write("/root/value", stalled, true) }
        assertTrue("no data" in failure.message.orEmpty())
        assertEquals("old", guest.read("/root/value"))
        assertEquals(listOf("value"), guest.list("/root").map { it.name })
    }

    @Test fun binaryExportIsIndependentOfEditorTextAndSizeLimits() {
        val boundary = 1024 * 1024
        guest.write("/root/text", ByteArray(boundary) { 65 }.inputStream())
        assertEquals(boundary, guest.read("/root/text").length)
        val cases = listOf(
            byteArrayOf(0xc2.toByte()) to CharacterCodingException::class.java,
            byteArrayOf(0) to IllegalArgumentException::class.java,
            ByteArray(boundary + 1) { 65 } to IllegalArgumentException::class.java,
        )
        for ((raw, error) in cases) {
            guest.write("/root/nontext", raw.inputStream(), overwrite = true)
            assertThrows(error) { guest.read("/root/nontext") }
            val output = ByteArrayOutputStream()
            guest.export("/root/nontext", output)
            assertArrayEquals(raw, output.toByteArray())
        }
        var checks = 0
        val cancelled = GuestFiles(root.toFile()) { if (++checks == 6) throw CancellationException() }
        assertThrows(CancellationException::class.java) { cancelled.read("/root/nontext") }
    }

    @Test fun independentRestorePreservesVariablesLinksAndExecutableModes() {
        val script = Files.writeString(home.resolve("run"), "#!/bin/sh\n")
        assertTrue(script.toFile().setExecutable(true, false))
        Files.createSymbolicLink(home.resolve("link"), Paths.get("/root/run"))
        val restored = backup.restore(snapshot().inputStream())
        assertNotEquals(source.id, restored.id)
        assertEquals(source.variables, restored.variables)
        work.assertOnly(source, restored)
        val copy = files.root(restored.id).toPath().resolve("root")
        assertEquals(Files.getPosixFilePermissions(script), Files.getPosixFilePermissions(copy.resolve("run")))
        assertEquals(Paths.get("/root/run"), Files.readSymbolicLink(copy.resolve("link")))
        Files.writeString(copy.resolve("run"), "changed")
        assertEquals("#!/bin/sh\n", Files.readString(script))
    }

    @Test fun relocatedHardlinkChainsSurviveDeletingTheOriginalRoot() {
        val data = Files.writeString(home.resolve(".l2s.program0001.0002"), "independent")
        val intermediate = Files.createSymbolicLink(home.resolve(".l2s.program0001"), data)
        listOf("first", "second").forEach { Files.createSymbolicLink(home.resolve(it), intermediate) }
        assertEquals("independent", guest.read("/root/first"))
        val restored = backup.restore(snapshot().inputStream())
        EnvironmentFiles.deleteTree(root.toFile())
        val copy = files.root(restored.id)
        val duplicate = GuestFiles(copy)
        assertEquals("independent", duplicate.read("/root/first"))
        duplicate.write("/root/first", "updated".byteInputStream(), true)
        assertEquals("updated", duplicate.read("/root/second"))
        val relocated = Files.readSymbolicLink(copy.resolve("root/first").toPath())
        assertEquals(copy.toPath().resolve(root.relativize(intermediate)), relocated)
    }

    @Test fun failedAndCancelledImportsNeverPublishOrRemoveTheOriginal() {
        val bytes = snapshot()
        assertThrows(EOFException::class.java) { backup.restore(bytes.copyOf(bytes.size - 10).inputStream()) }
        work.assertOnly(source)
        val cancelled = EnvironmentBackup(files, { throw CancellationException() })
        assertThrows(CancellationException::class.java) { cancelled.restore(bytes.inputStream()) }
        work.assertOnly(source)
        assertTrue(Files.exists(root.resolve(".fandroid-ready")))
    }

    private fun legacyEntry(path: String, size: Long): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF("FANDROID-BACKUP-1")
            out.writeUTF("Bad")
            out.writeUTF("1.1.1.1")
            out.writeBoolean(true)
            listOf("/root", "/bin/bash", "").forEach(out::writeUTF)
            out.writeByte(1)
            out.writeUTF(path)
            out.writeInt(0)
            out.writeLong(size)
        }
        return bytes.toByteArray()
    }

    @Test fun invalidLegacyEntriesAreRejectedBeforeReadingTheirPayloads() {
        val original = source
        val paths = listOf("../escape", "/absolute", "root/../../escape", "..", "a\u0000b")
        val sizes = listOf(-1L, 16L * 1024 * 1024 * 1024 + 1, Long.MAX_VALUE)
        for (bytes in paths.map { legacyEntry(it, 0) } + sizes.map { legacyEntry("huge", it) }) {
            assertThrows(IllegalArgumentException::class.java) { backup.restore(bytes.inputStream()) }
            work.assertOnly(original)
        }
    }

    @Test fun recoveryUsesTheCommitRecordAndIgnoresUnmarkedDirectories() {
        val committed = files.instance(source.id)
        val abandoned = files.instance(work.record().id).apply { mkdir() }
        val unrelated = files.instance(work.record().id).apply { mkdir() }
        for (dir in listOf(committed, abandoned)) dir.resolve("restore.pending").writeText("pending")
        abandoned.resolve("restore-staging").apply { mkdir() }.resolve("partial").writeText("partial")
        unrelated.resolve("user-data").writeText("preserve")
        repeat(2) {
            work.reopen().recoverRestores()
            assertFalse(abandoned.exists())
            assertFalse(committed.resolve("restore.pending").exists())
            assertEquals("preserve", unrelated.resolve("user-data").readText())
            assertEquals(listOf(source), files.load())
            assertTrue(Files.isDirectory(root))
        }
    }

    @Test fun restoredNamesRespectTheLimitWithoutSplittingASurrogatePair() {
        for ((name, prefix) in listOf("n".repeat(60) to "n".repeat(51), "a".repeat(50) + "📚" to "a".repeat(50))) {
            val named = source.copy(name = name)
            files.save(named)
            assertEquals("$prefix restored", backup.restore(snapshot(named).inputStream()).name)
        }
    }

    @Test fun guestSettingsPersistWithoutAllowingInvalidPathsLoaderVariablesOrDns() {
        val settings = source.copy(dns = "9.9.9.9", compatibility = false, shell = "/bin/sh").validated()
        files.save(settings)
        work.assertOnly(settings)
        val invalid = listOf(source.copy(variables = "LD_PRELOAD=bad"), source.copy(startDirectory = "relative"),
            source.copy(dns = "1.2.3.256"), source.copy(shell = "/bin/sh\n"), source.copy(name = "n".repeat(61)))
        for (env in invalid) assertThrows(IllegalArgumentException::class.java) { env.validated() }
    }
}
