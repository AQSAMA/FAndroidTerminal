// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnkernelImageTest {
    @get:Rule val folder = TemporaryFolder()
    private val image = UnkernelImage.Image("sample", 3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")

    @Test fun invalidOrCancelledReplacementLeavesWorkingImageIntact() = runBlocking {
        val root = folder.root
        image.stage(root, "abc".byteInputStream()) {}
        assertTrue(image.valid(root))
        for (body in listOf("a", "abd", "abcd")) {
            val result = runCatching { image.stage(root, body.byteInputStream()) {} }
            assertTrue(result.exceptionOrNull() is UnkernelImage.IntegrityFailure)
            assertTrue(image.valid(root))
            assertFalse(root.resolve("sample.part").exists())
        }
        val cancelled = runCatching { image.stage(root, "abc".byteInputStream()) { throw CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertTrue(image.valid(root))
        assertFalse(root.resolve("sample.part").exists())
        root.resolve("sample").writeText("abd")
        assertFalse(image.valid(root))
    }

    @Test fun interruptionAndStorageHaveDistinctRemediesWithoutTouchingTheWorkingFile() = runBlocking {
        val dir = folder.root
        image.stage(dir, "abc".byteInputStream()) {}
        val brokenSource = object : java.io.InputStream() {
            override fun read(): Int = throw IOException("network reset")
        }
        val socketFailure = runCatching { image.stage(dir, brokenSource) {} }.exceptionOrNull() as Exception
        assertEquals(R.string.unkernel_transfer_failed, runtimeError(socketFailure))
        assertTrue(image.valid(dir))
        assertFalse(dir.resolve("sample.part").exists())

        val blockedDir = dir.resolve("regular-file").apply { writeText("not a folder") }
        val diskFailure = runCatching { image.stage(blockedDir, "abc".byteInputStream()) {} }.exceptionOrNull() as Exception
        assertEquals(R.string.unkernel_storage_failed, runtimeError(diskFailure))
        assertEquals(R.string.unkernel_integrity_failed, runtimeError(UnkernelImage.IntegrityFailure()))
        assertTrue(image.valid(dir))
    }

    @Test fun interruptedVersionIsNotAnInstalledRuntime() = runBlocking {
        val root = folder.root
        assertEquals(UnkernelImage.State.Missing, UnkernelImage.state(root))
        root.resolve("unkernel/previous").mkdirs()
        assertEquals(UnkernelImage.State.Update, UnkernelImage.state(root))
        UnkernelImage.directory(root).mkdirs()
        assertEquals(UnkernelImage.State.Repair, UnkernelImage.state(root))
    }

    @Test fun mirrorExposesOnlySignedIndexAndPackagePathsOnTheFixedHost() {
        val base = "/mirror/alpine/v3.24/main/aarch64/"
        assertEquals("https://dl-cdn.alpinelinux.org/alpine/v3.24/main/aarch64/APKINDEX.tar.gz",
            UnkernelMirror.url(base + "APKINDEX.tar.gz").toString())
        assertEquals("dl-cdn.alpinelinux.org",
            UnkernelMirror.url(base.replace("main", "community") + "g++-15.1-r0.apk")?.host)
        for (tail in listOf("..", "../x.apk", "%2e%2e%2fx.apk", ".apk", "x.apk?to=host", "x.apk#host", "x.apk/", "x.apk\n")) {
            assertNull(UnkernelMirror.url(base + tail))
        }
        assertNull(UnkernelMirror.url("https://invalid.example/x.apk"))
        assertNull(UnkernelMirror.url(base.replace("v3.24", "edge") + "x.apk"))
        assertNull(UnkernelMirror.url(base.replace("aarch64", "x86_64") + "x.apk"))
    }
}
