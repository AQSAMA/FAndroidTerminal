// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

/** A fresh on-disk workspace per test. Cache and unrelated files stay outside the instance store. */
class RuntimeWorkspace : ExternalResource() {
    lateinit var base: File
        private set
    lateinit var files: EnvironmentFiles
        private set
    val cache get() = base.resolve("cache")
    val guestRoot get() = base.resolve("guest")

    override fun before() {
        base = Files.createTempDirectory("runtime-test").toFile()
        files = EnvironmentFiles(base.resolve("instances"))
        Files.createDirectory(cache.toPath())
        Files.createDirectory(guestRoot.toPath())
    }

    override fun after() = EnvironmentFiles.deleteStaging(base)

    fun reopen() = EnvironmentFiles(files.directory)
    fun record(name: String = "Work", state: String = "Not installed") =
        LinuxEnvironment(UUID.randomUUID().toString(), name, state)

    fun ready(env: LinuxEnvironment = record().copy(variables = "EDITOR=vi")): LinuxEnvironment {
        val installed = env.copy(state = "Ready")
        files.save(installed)
        val root = files.root(installed.id)
        Files.createDirectories(root.resolve("root").toPath())
        root.resolve(".fandroid-ready").writeText(LinuxImages.get(env.distribution).imageId + "\n")
        return installed
    }

    fun assertOnly(vararg expected: LinuxEnvironment) {
        assertEquals(expected.map { it.id }.sorted(), files.directory.list()!!.sorted())
        assertEquals(expected.sortedBy { it.id }, reopen().load().sortedBy { it.id })
    }
}

class EnvironmentFilesTest {
    @get:Rule val work = RuntimeWorkspace()
    private val store get() = work.files

    @Test fun reopeningSeparatesInstancesAndPreservesEveryEscapedProperty() {
        val first = work.ready(work.record().copy(
            name = "مختبر = ٢", dns = "9.9.9.9", compatibility = false, startDirectory = "/root/a b",
            shell = "/bin/sh", variables = "PROMPT=a=b\nLABEL=طرفية", distribution = "alpine", release = "3.22.8",
            provisioning = "Saved: OK", packagePlan = "curl\npython3", inheritShell = true, inheritDirectory = true,
        ).validated())
        val second = work.ready(work.record(first.name))
        store.root(first.id).resolve("project").writeText("one")
        assertFalse(store.root(second.id).resolve("project").exists())
        work.assertOnly(first, second)
    }

    @Test fun onlyCanonicalInstanceDirectoriesAreAddressable() {
        for (id in listOf("../escape", "", "0-0-0-0-0", "A".repeat(36), "AAAAAAAA-AAAA-AAAA-AAAA-AAAAAAAAAAAA")) {
            assertThrows(id, IllegalArgumentException::class.java) { store.instance(id) }
        }
        val env = work.record()
        Files.createSymbolicLink(store.instance(env.id).toPath(), work.cache.toPath())
        assertThrows(IllegalStateException::class.java) { store.save(env) }
        assertTrue(store.load().isEmpty())
        assertTrue(work.cache.list()!!.isEmpty())
    }

    @Test fun interruptedSetupIsRecoverableAndTreeRemovalNeverFollowsLinks() {
        val installing = work.record(state = "Installing")
        store.save(installing)
        assertTrue(work.reopen().load().single().state.startsWith("Interrupted"))
        val keep = work.cache.resolve("keep").apply { writeText("user data") }
        val instance = store.instance(installing.id)
        Files.createSymbolicLink(instance.resolve("link").toPath(), work.cache.toPath())
        EnvironmentFiles.deleteTree(instance)
        work.assertOnly()
        assertEquals("user data", keep.readText())
    }

    @Test fun interruptedDeletionLeavesATombstoneBeforeAndDuringPayloadRemoval() {
        val deleting = work.record(state = "Deleting")
        store.save(deleting)
        val project = store.root(deleting.id).resolve("home/project").apply { mkdirs() }
        repeat(50) { project.resolve("item$it").writeText("payload") }
        assertThrows(IllegalStateException::class.java) { store.deleteInstance(deleting.id) { error("interrupted") } }
        work.assertOnly(deleting)
        assertEquals("payload", project.resolve("item0").readText())
        assertThrows(CancellationException::class.java) {
            work.reopen().deleteInstance(deleting.id) { item ->
                EnvironmentFiles.deleteTree(item) {
                    if (project.list()!!.size < 50) throw CancellationException()
                }
            }
        }
        assertEquals(49, project.list()!!.size)
        work.assertOnly(deleting)
        work.reopen().deleteInstance(deleting.id)
        work.assertOnly()
    }

    private fun installer(cancel: () -> Unit = {}): LinuxInstaller {
        val archive = TarFixture.build(listOf(
            TarFixture.Entry.File("hello", "linux".toByteArray()),
            TarFixture.Entry.File("large", ByteArray(200_000)),
        ), ArchiveFormat.TAR_XZ)
        return DebianInstaller(store, cancel, {}, { it.writeBytes(archive) })
    }

    private fun assertUnpublished(env: LinuxEnvironment) {
        assertEquals(listOf("record.properties"), store.instance(env.id).list()!!.toList())
    }

    @Test fun failedProbeCanRetryAndPromotionIsVisibleBeforeTheRecordIsUpdated() {
        val env = work.record(state = "Installing")
        store.save(env)
        val installer = installer()
        val failure = assertThrows(IllegalStateException::class.java) {
            installer.install(env, {}, { error("broken loader") })
        }
        assertEquals("broken loader", failure.message)
        assertUnpublished(env)
        val root = store.root(env.id)
        installer.install(env, { it.resolve("configured").writeText("ok") }, { stage ->
            assertFalse(root.exists())
            assertEquals("linux", stage.resolve("hello").readText())
            assertEquals("ok", stage.resolve("configured").readText())
        })
        assertEquals("linux", root.resolve("hello").readText())
        work.assertOnly(env.copy(state = "Ready"))
        assertThrows(IllegalStateException::class.java) { installer.install(env, {}, {}) }
        assertEquals("linux", root.resolve("hello").readText())
    }

    @Test fun cancellationAfterTheFirstExtractedFileDiscardsOnlyTheNewInstancePayload() {
        val env = work.record()
        store.save(env)
        val other = work.ready()
        val keep = store.root(other.id).resolve("keep").apply { writeText("other") }
        val staging = store.instance(env.id).resolve("staging/hello")
        val installer = installer { if (staging.exists()) throw CancellationException() }
        assertThrows(CancellationException::class.java) { installer.install(env, {}, {}) }
        assertUnpublished(env)
        assertEquals("other", keep.readText())
        work.assertOnly(env, other)
    }

    @Test fun blockedPublicationCanRetryAndReplacesALinkRatherThanItsReferent() {
        val env = work.record()
        val project = store.root(env.id).apply { mkdirs() }.resolve("keep").apply { writeText("payload") }
        val instance = store.instance(env.id)
        val record = Files.createDirectory(instance.resolve("record.properties").toPath())
        assertThrows(IOException::class.java) { store.save(env) }
        assertTrue(Files.isDirectory(record))
        assertEquals(setOf("rootfs", "record.properties"), instance.list()!!.toSet())
        Files.delete(record)
        val outside = work.cache.resolve("user").apply { writeText("name=Do not modify") }
        Files.createSymbolicLink(record, outside.toPath())
        assertTrue(store.load().isEmpty())
        store.save(env)
        assertFalse(Files.isSymbolicLink(record))
        work.assertOnly(env)
        assertEquals("payload", project.readText())
        assertEquals("name=Do not modify", outside.readText())
    }
}
