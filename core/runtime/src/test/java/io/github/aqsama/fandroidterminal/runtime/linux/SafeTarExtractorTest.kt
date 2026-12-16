// Adapted from Horus 02d6fdd (MIT), Copyright (c) 2026 0x1379.
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.linux.SafeTarExtractor.UnsafeArchiveException
import io.github.aqsama.fandroidterminal.runtime.linux.TarFixture.Entry
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.tukaani.xz.MemoryLimitException

/** Exercise the same real byte streams and filesystem postconditions under both catalog codecs. */
@RunWith(Parameterized::class)
class SafeTarExtractorTest(private val format: ArchiveFormat) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun formats() = ArchiveFormat.entries.toList()
    }

    @get:Rule val work = RuntimeWorkspace()

    /** An archive may be decoded repeatedly with different budgets, never into a reused tree. */
    private inner class Archive(bytes: ByteArray) {
        private val input = File.createTempFile("archive", ".tar", work.base).apply { writeBytes(bytes) }
        fun extract(root: File, extractor: SafeTarExtractor = SafeTarExtractor()) = extractor.extract(input, root, format)
    }

    private fun archive(vararg entries: Entry) = Archive(TarFixture.build(entries.toList(), format))
    private fun fresh() = Files.createTempDirectory(work.base.toPath(), "stage").toFile()

    private fun reject(reason: String, vararg entries: Entry): File {
        val root = fresh()
        val fixture = archive(*entries)
        val failure = assertThrows(UnsafeArchiveException::class.java) { fixture.extract(root) }
        assertTrue("Expected $reason, got $failure", reason in failure.message.orEmpty())
        return root
    }

    @Test fun countsMatchMaterializedEntriesModesAndExpandedBytes() {
        val release = "3.24.0\n".toByteArray()
        val tool = byteArrayOf(9, 8, 7)
        val root = fresh()
        val result = archive(
            Entry.Dir("etc"), Entry.File("etc/alpine-release", release),
            Entry.File("bin/busybox", byteArrayOf(1, 2, 3), mode = 0b111_101_101),
            Entry.Dir("usr"), Entry.Dir("usr/bin"), Entry.File("usr/bin/tool", tool, mode = 0b111_101_101),
            Entry.Hardlink("usr/bin/tool-link", "usr/bin/tool"), Entry.Symlink("bin/sh", "/usr/bin/busybox"),
        ).extract(root)
        assertEquals(SafeTarExtractor.Summary(8, 3, 3, 1, 1, emptyList(), release.size + 9L), result)
        val record = root.resolve("etc/alpine-release")
        assertArrayEquals(release, record.readBytes())
        assertFalse(record.canExecute())
        assertTrue(root.resolve("bin/busybox").canExecute())
        assertEquals(Paths.get("/usr/bin/busybox"), Files.readSymbolicLink(root.resolve("bin/sh").toPath()))
        val alias = root.resolve("usr/bin/tool-link")
        assertTrue(alias.canExecute())
        assertArrayEquals(tool, alias.readBytes())
    }

    @Test fun normalizationOnlyStripsConventionalPrefixAndDirectorySuffix() {
        val extractor = SafeTarExtractor()
        val longest = "a".repeat(4096)
        for (path in listOf("safe/path", "بيت/ملف", ".profile", longest)) {
            for (raw in listOf(path, "$path/", "./$path/")) assertEquals(path, extractor.sanitizeRelativeName(raw))
        }
        for (path in listOf("", "/leading", "double//slash", "dot/./slash", "up/../down", "back\\slash",
            "nul\u0000byte", ".", "..", "././nested", longest + "z")) {
            assertNull(path, extractor.sanitizeRelativeName(path))
        }
    }

    @Test fun unsafeNamesAreRejectedEvenWhenSuppliedByExtendedHeaders() {
        val dummy = Entry.File("ignored", byteArrayOf(1))
        for (entry in listOf(
            dummy.copy(name = "/etc/evil"), dummy.copy(name = "../evil"), dummy.copy(name = "safe/../../evil"),
            Entry.PaxPath("../evil", dummy), Entry.GnuLongName("/absolute", dummy),
        )) {
            assertTrue(reject("unsafe entry name", entry).list()!!.isEmpty())
        }
        assertFalse(work.base.resolve("evil").exists())
        val root = reject("unsafe hardlink target", dummy.copy(name = "keep"), Entry.Hardlink("alias", "../keep"))
        assertFalse(root.resolve("alias").exists())
    }

    @Test fun parentLinksCanRedirectWithinTheRootButCannotCreateFilesOrDirectoriesOutside() {
        val root = fresh()
        archive(Entry.Dir("usr/bin"), Entry.Symlink("bin", "usr/bin"), Entry.File("bin/tool", byteArrayOf(7))).extract(root)
        assertArrayEquals(byteArrayOf(7), root.resolve("usr/bin/tool").readBytes())
        val outside = work.base.resolve("outside")
        reject("escapes the extraction root", Entry.Dir("etc"), Entry.Symlink("etc/pwned", "../../outside"),
            Entry.File("etc/pwned/secret", byteArrayOf(1)))
        assertFalse(outside.exists())
        assertTrue(outside.mkdir())
        reject("escapes the extraction root", Entry.Symlink("hop", "other"),
            Entry.Symlink("other", "../outside"), Entry.Dir("hop/newdir"))
        assertTrue(outside.list()!!.isEmpty())
    }

    @Test fun extendedNamesAndUtf8LengthsApplyToExactlyOneEntry() {
        val long = "usr/lib/very-long-directory-name/".repeat(8) + "payload"
        val expected = mapOf("prefixed/file" to 7, "pax/renamed-entry" to 8, long to 9,
            "pax/renamed-é.txt" to 8, "ordinary.txt" to 513)
        fun payload(size: Int) = ByteArray(size) { (it % 251).toByte() }
        val root = fresh()
        val result = archive(
            Entry.File("file", payload(7), prefix = "prefixed"),
            Entry.PaxPath("pax/renamed-entry", Entry.File("ignored", payload(8))),
            Entry.GnuLongName(long, Entry.File("ignored", payload(9))),
            Entry.PaxPath("pax/renamed-é.txt", Entry.File("ignored", payload(8))),
            Entry.File("ordinary.txt", payload(513)),
        ).extract(root)
        assertEquals(expected.size, result.fileCount)
        for ((path, size) in expected) assertArrayEquals(path, payload(size), root.resolve(path).readBytes())
        assertFalse(root.resolve("pax/ordinary.txt").exists())
        assertFalse(root.resolve("ignored").exists())
    }

    @Test fun extendedLinksIdentifyTheirOwnTargetsWithoutChangingTheNextLink() {
        val long = "usr/lib/" + "اسم-".repeat(24)
        val root = fresh()
        val bytes = byteArrayOf(1, 2)
        val result = archive(
            Entry.GnuLongName(long, Entry.File("placeholder", bytes)),
            Entry.Pax(mapOf("linkpath" to long, "path" to "alias", "mtime" to "42")),
            Entry.Hardlink("ignored", "missing"),
            Entry.GnuLongLink("/$long"), Entry.Symlink("link", "missing"), Entry.Symlink("other", "alias"),
        ).extract(root)
        assertEquals(4L, result.totalBytes)
        assertArrayEquals(bytes, root.resolve("alias").readBytes())
        for ((name, target) in mapOf("link" to "/$long", "other" to "alias")) {
            assertEquals(Paths.get(target), Files.readSymbolicLink(root.resolve(name).toPath()))
        }
    }

    @Test fun paxSizeDeterminesPaddingAtEachSideOfTheBlockBoundary() {
        val sizes = listOf(0, 1, 511, 512, 513)
        val entries = sizes.flatMap { size ->
            listOf(Entry.Pax(mapOf("size" to size.toString())),
                Entry.Raw(TarFixture.header("data-$size", size = 0), ByteArray(size) { 42 }),
                Entry.File("next-$size", byteArrayOf(9)))
        }
        val root = fresh()
        archive(*entries.toTypedArray()).extract(root)
        for (size in sizes) {
            assertArrayEquals(ByteArray(size) { 42 }, root.resolve("data-$size").readBytes())
            assertArrayEquals(byteArrayOf(9), root.resolve("next-$size").readBytes())
        }
        for ((size, error) in mapOf(Long.MAX_VALUE.toString() to "entry size", "-1" to "invalid pax size")) {
            val failed = reject(error, Entry.Pax(mapOf("size" to size)), Entry.File("oversize", byteArrayOf()))
            assertFalse(failed.resolve("oversize").exists())
        }
    }

    @Test fun corruptHeadersOrUnconsumedOverridesNeverMaterialize() {
        val malformed = "999999999999 path=x\n".toByteArray()
        val cases = mapOf(
            "checksum" to Entry.Raw(TarFixture.header("file").apply { this[1] = 97 }),
            "pax record" to Entry.Raw(TarFixture.header("pax", size = malformed.size.toLong(), typeFlag = 'x'), malformed),
            "without a following entry" to Entry.Pax(mapOf("path" to "no-following-entry")),
            "unsupported tar entry type" to Entry.Raw(TarFixture.header("weird", typeFlag = 'Z')),
        )
        for ((reason, entry) in cases) assertTrue(reject(reason, entry).list()!!.isEmpty())
    }

    @Test fun deviceAndFifoEntriesAreReportedButNeverCreated() {
        val root = fresh()
        val entries = mapOf("dev/null" to '3', "dev/block" to '4', "dev/pipe" to '6')
        val special = entries.map { (name, type) -> Entry.Raw(TarFixture.header(name, typeFlag = type)) }
        val result = archive(Entry.Dir("dev"), *special.toTypedArray()).extract(root)
        assertEquals(entries.keys.toList(), result.skippedEntries.map { it.substringBefore(' ') })
        assertTrue(root.resolve("dev").list()!!.isEmpty())
    }

    @Test fun decoderNeverGuessesCompression() {
        val other = ArchiveFormat.entries.single { it != format }
        val mismatch = TarFixture.build(listOf(Entry.File("a", byteArrayOf(1))), other)
        for (bytes in listOf("definitely not compressed".toByteArray(), mismatch)) {
            val root = fresh()
            val fixture = Archive(bytes)
            assertThrows(IOException::class.java) { fixture.extract(root) }
            assertTrue(root.list()!!.isEmpty())
        }
    }

    @Test fun xzMemoryLimitPrecedesMaterialization() {
        assumeTrue(format == ArchiveFormat.TAR_XZ)
        val fixture = archive(Entry.File("a", byteArrayOf(1)))
        val root = fresh()
        assertThrows(MemoryLimitException::class.java) { fixture.extract(root, SafeTarExtractor(xzMemoryLimitKiB = 1024)) }
        assertTrue(root.list()!!.isEmpty())
    }

    @Test fun streamPaddingEntryCountAndIndividualPayloadHaveIndependentLimits() {
        val entries = listOf(Entry.File("data", ByteArray(256)))
        val fixture = Archive(TarFixture.build(entries, format, extraEndBlocks = 4))
        val exact = SafeTarExtractor(maxFileBytes = 256, maxEntries = 1, maxTotalBytes = 1536)
        assertEquals(256L, fixture.extract(fresh(), exact).totalBytes)
        for (limit in listOf(SafeTarExtractor(maxEntries = 0), SafeTarExtractor(maxFileBytes = 255),
            SafeTarExtractor(maxTotalBytes = 512), SafeTarExtractor(maxTotalBytes = 1535))) {
            assertThrows(UnsafeArchiveException::class.java) { fixture.extract(fresh(), limit) }
        }
    }

    @Test fun expandedHardlinksConsumeOutputBudgetAndCannotOverwriteTheSource() {
        val source = Entry.File("source", ByteArray(4096) { 1 })
        val fixture = archive(source, Entry.Hardlink("copy", "source"))
        val root = fresh()
        assertThrows(UnsafeArchiveException::class.java) { fixture.extract(root, SafeTarExtractor(maxTotalBytes = 5000)) }
        assertFalse(root.resolve("copy").exists())
        assertArrayEquals(source.content, root.resolve("source").readBytes())
        assertEquals(8192L, fixture.extract(fresh(), SafeTarExtractor(maxTotalBytes = 8192)).totalBytes)
        val duplicate = archive(source, Entry.Hardlink("source", "source"))
        val target = fresh()
        assertThrows(IOException::class.java) { duplicate.extract(target) }
        assertArrayEquals(source.content, target.resolve("source").readBytes())
    }
}
