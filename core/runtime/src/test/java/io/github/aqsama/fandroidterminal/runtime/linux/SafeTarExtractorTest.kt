// Adapted from Horus 02d6fdd (MIT), Copyright (c) 2026 0x1379.
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Path-safety and format coverage for the rootfs extractor. Every attack
 * entry is built as real tar bytes by [TarFixture]; nothing here trusts the
 * extractor to be its own fixture. Every case runs once per archive format,
 * so xz gets the same attack coverage as gzip.
 */
@RunWith(Parameterized::class)
class SafeTarExtractorTest(private val format: ArchiveFormat) {
  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun formats(): List<ArchiveFormat> = ArchiveFormat.entries
  }

  @get:Rule
  val temp = TemporaryFolder()

  private var fixtureNumber = 0
  private lateinit var extractionRoot: File

  private fun extractFrom(entries: List<TarFixture.Entry>): SafeTarExtractor.Summary {
    val suffix = fixtureNumber++
    val archive = temp.newFile("fixture-$suffix.tar")
    archive.writeBytes(TarFixture.build(entries, format))
    extractionRoot = temp.newFolder("root-$suffix")
    return SafeTarExtractor().extract(archive, extractionRoot, format)
  }

  @Test
  fun `extracts directories files symlinks and hardlinks with modes`() {
    val summary = extractFrom(
      listOf(
        TarFixture.Entry.Dir("etc"),
        TarFixture.Entry.File("etc/alpine-release", "3.24.0\n".toByteArray()),
        TarFixture.Entry.File("bin/busybox", byteArrayOf(1, 2, 3), mode = 0b111_101_101),
        TarFixture.Entry.Dir("usr"),
        TarFixture.Entry.Dir("usr/bin"),
        TarFixture.Entry.File("usr/bin/tool", byteArrayOf(9, 8, 7), mode = 0b111_101_101),
        TarFixture.Entry.Hardlink("usr/bin/tool-link", "usr/bin/tool"),
        TarFixture.Entry.Symlink("bin/sh", "/usr/bin/busybox"),
      ),
    )
    assertEquals(8, summary.entryCount)
    assertEquals(3, summary.fileCount)
    assertEquals(3, summary.directoryCount)
    assertEquals(1, summary.symlinkCount)
    assertEquals(1, summary.hardlinkCount)
    val root = extractionRoot
    assertEquals("3.24.0\n", root.resolve("etc/alpine-release").readText())
    assertTrue(root.resolve("bin/busybox").canExecute())
    assertFalse(root.resolve("etc/alpine-release").canExecute())
    assertTrue(Files.isSymbolicLink(root.resolve("bin/sh").toPath()))
    assertEquals(3, root.resolve("usr/bin/tool-link").length())
  }

  @Test
  fun `rejects absolute entry names`() {
    val error = assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(TarFixture.Entry.File("/etc/evil", byteArrayOf(1))))
    }
    assertTrue(error.message!!.contains("unsafe entry name"))
  }

  @Test
  fun `rejects traversal entry names`() {
    val error = assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(TarFixture.Entry.File("../evil", byteArrayOf(1))))
    }
    assertTrue(error.message!!.contains("unsafe entry name"))
    val dotted = assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(TarFixture.Entry.File("safe/../../evil", byteArrayOf(1))))
    }
    assertTrue(dotted.message!!.contains("unsafe entry name"))
  }

  @Test
  fun `rejects a symlink redirect outside the root`() {
    // First entry plants a symlink pointing outside; the second tries to
    // write through it. The canonical parent check must reject the write.
    val error = assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(
        listOf(
          TarFixture.Entry.Dir("etc"),
          TarFixture.Entry.Symlink("etc/pwned", "../../outside"),
          TarFixture.Entry.File("etc/pwned/secret", byteArrayOf(1)),
        ),
      )
    }
    assertTrue(error.message!!.contains("escapes the extraction root"))
    assertFalse(File(temp.root, "outside").exists())
  }

  @Test
  fun `rejects a hardlink target outside the root`() {
    val error = assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(
        listOf(
          TarFixture.Entry.File("keep", byteArrayOf(1)),
          TarFixture.Entry.Hardlink("alias", "../keep"),
        ),
      )
    }
    assertTrue(error.message!!.contains("unsafe hardlink target"))
  }

  @Test
  fun `supports ustar prefix long names pax path overrides and gnu longname`() {
    val longName = "usr/lib/very-long-directory-name/".repeat(8).trimEnd('/') + "/payload"
    val summary = extractFrom(
      listOf(
        TarFixture.Entry.File("file", ByteArray(7) { 7 }, prefix = "prefixed"),
        TarFixture.Entry.PaxPath("pax/renamed-entry", TarFixture.Entry.File("ignored-name", ByteArray(8) { 8 })),
        TarFixture.Entry.GnuLongName(longName, TarFixture.Entry.File("ignored", ByteArray(9) { 9 })),
      ),
    )
    assertEquals(3, summary.fileCount)
    val root = extractionRoot
    assertEquals(7, root.resolve("prefixed/file").length())
    assertEquals(8, root.resolve("pax/renamed-entry").length())
    assertEquals(9, root.resolve(longName).length())
  }

  @Test
  fun `handles utf8 pax byte lengths and clears one-entry path state`() {
    val summary = extractFrom(
      listOf(
        TarFixture.Entry.PaxPath(
          "pax/renamed-é.txt",
          TarFixture.Entry.File("ignored-name", ByteArray(8) { 8 }),
        ),
        TarFixture.Entry.File("ordinary.txt", ByteArray(513) { 4 }),
      ),
    )
    assertEquals(2, summary.fileCount)
    val root = extractionRoot
    assertEquals(8, root.resolve("pax/renamed-é.txt").length())
    assertEquals(513, root.resolve("ordinary.txt").length())
    assertFalse(root.resolve("pax/ordinary.txt").exists())
  }

  @Test
  fun `skips device nodes and records them`() {
    val summary = extractFrom(
      listOf(
        TarFixture.Entry.Dir("dev"),
        TarFixture.Entry.Raw(TarFixture.header("dev/null", 0b110_100_100, 0, '3')),
      ),
    )
    assertEquals(1, summary.skippedEntries.size)
    assertTrue(summary.skippedEntries.single().startsWith("dev/null"))
  }

  @Test
  fun `rejects unknown entry types and input in the wrong format`() {
    assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(TarFixture.Entry.Raw(TarFixture.header("weird", typeFlag = 'Z'))))
    }
    val garbage = temp.newFile("garbage.tar")
    garbage.writeBytes("definitely not compressed".toByteArray())
    assertThrows(Exception::class.java) {
      SafeTarExtractor().extract(garbage, temp.newFolder("root2"), format)
    }
    // A valid archive in the other format is still rejected: the catalog
    // entry decides the decompressor, the file contents never do.
    val other = ArchiveFormat.entries.single { it != format }
    val mismatched = temp.newFile("mismatched.tar")
    mismatched.writeBytes(TarFixture.build(listOf(TarFixture.Entry.File("a", byteArrayOf(1))), other))
    assertThrows(Exception::class.java) {
      SafeTarExtractor().extract(mismatched, temp.newFolder("root3"), format)
    }
  }

  @Test
  fun `an xz stream needing more decoder memory than the cap is rejected`() {
    assumeTrue(format == ArchiveFormat.TAR_XZ)
    // Preset 6 (what debuerreotype and `xz` default to) needs about 9 MiB.
    val archive = temp.newFile("big-dictionary.tar.xz")
    archive.writeBytes(TarFixture.buildXz(listOf(TarFixture.Entry.File("a", byteArrayOf(1)))))
    assertThrows(org.tukaani.xz.MemoryLimitException::class.java) {
      SafeTarExtractor(xzMemoryLimitKiB = 1024).extract(archive, temp.newFolder("capped"), format)
    }
  }

  @Test
  fun `sanitize rules are total`() {
    val extractor = SafeTarExtractor()
    assertEquals("safe/path", extractor.sanitizeRelativeName("safe/path"))
    assertEquals("safe/path", extractor.sanitizeRelativeName("safe/path/"))
    assertNullish(extractor.sanitizeRelativeName(""))
    assertNullish(extractor.sanitizeRelativeName("/leading"))
    assertNullish(extractor.sanitizeRelativeName("double//slash"))
    assertNullish(extractor.sanitizeRelativeName("dot/./slash"))
    assertNullish(extractor.sanitizeRelativeName("up/../down"))
    assertNullish(extractor.sanitizeRelativeName("back\\slash"))
  }

  private fun assertNullish(value: String?) {
    assertEquals(null, value)
  }

  @Test
  fun `reads ordinary zero padding and enforces total bytes at the decoder`() {
    val archive = temp.newFile()
    archive.writeBytes(TarFixture.build(listOf(TarFixture.Entry.File("data", ByteArray(256))), format, extraEndBlocks = 4))
    assertEquals(256, SafeTarExtractor().extract(archive, temp.newFolder(), format).totalBytes)
    assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      SafeTarExtractor(maxTotalBytes = 512).extract(archive, temp.newFolder(), format)
    }
  }

  @Test
  fun `pax and gnu long links apply to only their own entries`() {
    val longPath = "usr/lib/" + "اسم-".repeat(24)
    val result = extractFrom(listOf(
      TarFixture.Entry.GnuLongName(longPath, TarFixture.Entry.File("placeholder", byteArrayOf(1, 2))),
      TarFixture.Entry.Pax(mapOf("linkpath" to longPath, "path" to "alias", "mtime" to "42")),
      TarFixture.Entry.Hardlink("ignored", "missing"),
      TarFixture.Entry.GnuLongLink("/$longPath"),
      TarFixture.Entry.Symlink("link", "missing"),
      TarFixture.Entry.Symlink("other", "alias"),
    ))
    assertEquals(4L, result.totalBytes)
    assertEquals("/$longPath", Files.readSymbolicLink(extractionRoot.resolve("link").toPath()).toString())
    assertEquals("alias", Files.readSymbolicLink(extractionRoot.resolve("other").toPath()).toString())
    assertTrue(extractionRoot.resolve("alias").readBytes().contentEquals(byteArrayOf(1, 2)))
  }

  @Test
  fun `pax size controls the payload boundary and overflows are rejected before writing`() {
    val payload = ByteArray(513) { 42 }
    extractFrom(listOf(
      TarFixture.Entry.Pax(mapOf("size" to "513")),
      TarFixture.Entry.Raw(TarFixture.header("data", size = 0), payload),
      TarFixture.Entry.File("next", byteArrayOf(9)),
    ))
    assertTrue(payload.contentEquals(extractionRoot.resolve("data").readBytes()))
    assertEquals(1L, extractionRoot.resolve("next").length())
    assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(
        TarFixture.Entry.Pax(mapOf("size" to Long.MAX_VALUE.toString())),
        TarFixture.Entry.File("oversize", byteArrayOf()),
      ))
    }
    assertFalse(extractionRoot.resolve("oversize").exists())
  }

  @Test
  fun `rejects malformed or dangling metadata and invalid checksums`() {
    val badPax = "999999999999 path=x\n".toByteArray()
    val corrupt = TarFixture.header("file").apply { this[1] = 97 }
    for (entry in listOf(
      TarFixture.Entry.Raw(corrupt),
      TarFixture.Entry.Raw(TarFixture.header("pax", size = badPax.size.toLong(), typeFlag = 'x'), badPax),
      TarFixture.Entry.Pax(mapOf("path" to "no-following-entry")),
    )) {
      assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) { extractFrom(listOf(entry)) }
      assertTrue(extractionRoot.listFiles()!!.isEmpty())
    }
  }

  @Test
  fun `resolves internal directory links but refuses an indirect escape before mkdir`() {
    extractFrom(listOf(
      TarFixture.Entry.Dir("usr/bin"),
      TarFixture.Entry.Symlink("bin", "usr/bin"),
      TarFixture.Entry.File("bin/tool", byteArrayOf(7)),
    ))
    assertEquals(1L, extractionRoot.resolve("usr/bin/tool").length())
    val outside = temp.newFolder("outside")
    assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      extractFrom(listOf(
        TarFixture.Entry.Symlink("hop", "other"),
        TarFixture.Entry.Symlink("other", "../outside"),
        TarFixture.Entry.Dir("hop/newdir"),
      ))
    }
    assertTrue(outside.listFiles()!!.isEmpty())
  }

  @Test
  fun `hardlink expansion has a separate byte budget and cannot replace its own source`() {
    val source = TarFixture.Entry.File("source", ByteArray(4096) { 1 })
    val archive = temp.newFile().apply {
      writeBytes(TarFixture.build(listOf(source, TarFixture.Entry.Hardlink("copy", "source")), format))
    }
    val root = temp.newFolder()
    assertThrows(SafeTarExtractor.UnsafeArchiveException::class.java) {
      SafeTarExtractor(maxTotalBytes = 5000).extract(archive, root, format)
    }
    assertFalse(root.resolve("copy").exists())
    assertThrows(java.io.IOException::class.java) {
      extractFrom(listOf(source, TarFixture.Entry.Hardlink("source", "source")))
    }
    assertTrue(source.content.contentEquals(extractionRoot.resolve("source").readBytes()))
  }
}
