// Adapted from Horus 02d6fdd (MIT), Copyright (c) 2026 0x1379.
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/**
 * Minimal ustar fixture builder for extractor tests. It deliberately emits
 * attack entries (absolute names, traversal, symlink redirection) alongside
 * benign ones so every rejection path is exercised against real tar bytes.
 */
object TarFixture {
  sealed interface Entry {
    data class Dir(val name: String) : Entry
    data class File(
      val name: String,
      val content: ByteArray,
      val mode: Int = 0b110_100_100,
      val prefix: String = "",
    ) : Entry
    data class Symlink(val name: String, val target: String) : Entry
    data class Hardlink(val name: String, val target: String) : Entry
    data class Raw(val header: ByteArray, val body: ByteArray = byteArrayOf()) : Entry
    data class Pax(val fields: Map<String, String>, val global: Boolean = false) : Entry
    data class GnuLongLink(val target: String) : Entry
    data class PaxPath(val overridePath: String, val wrapped: Entry) : Entry
    data class GnuLongName(val longName: String, val wrapped: Entry) : Entry
  }

  fun header(
    name: String,
    mode: Int = 0b110_100_100,
    size: Long = 0,
    typeFlag: Char = '0',
    linkname: String = "",
    prefix: String = "",
  ): ByteArray {
    val block = ByteArray(512)
    fun putOctal(offset: Int, length: Int, value: Long) {
      val text = value.toString(8).padStart(length - 1, '0') + "\u0000"
      for (i in 0 until length) block[offset + i] = if (i < text.length) text[i].code.toByte() else 0
    }
    fun putString(offset: Int, length: Int, value: String) {
      val bytes = value.toByteArray(Charsets.UTF_8)
      for (i in 0 until length) block[offset + i] = if (i < bytes.size) bytes[i] else 0
    }
    putString(0, 100, name)
    putOctal(100, 8, mode.toLong())
    putOctal(108, 8, 0)
    putOctal(116, 8, 0)
    putOctal(124, 12, size)
    putOctal(136, 12, 0)
    putString(148, 8, "        ")
    block[156] = typeFlag.code.toByte()
    putString(157, 100, linkname)
    putString(257, 6, "ustar\u0000")
    putString(263, 2, "00")
    putString(265, 32, "fixture")
    putString(297, 32, "fixture")
    putString(345, 155, prefix)
    // Compute the checksum the way tar does: treat the field as spaces.
    var checksum = 0L
    for (i in 0 until 512) checksum += if (i in 148 until 156) ' '.code.toLong() else block[i].toLong() and 0xff
    val checksumText = checksum.toString(8).padStart(6, '0') + "\u0000 "
    for (i in 0 until 8) block[148 + i] = checksumText[i].code.toByte()
    return block
  }

  private fun contentBlocks(content: ByteArray): ByteArray {
    val padded = ((content.size + 511) / 512) * 512
    val block = ByteArray(padded)
    content.copyInto(block)
    return block
  }

  fun build(entries: List<Entry>, extraEndBlocks: Int = 0): ByteArray {
    require(extraEndBlocks in 0..32)
    val output = ByteArrayOutputStream()
    fun metadata(type: Char, value: ByteArray) {
      val name = if (type == 'K' || type == 'L') "././@LongLink" else "PaxHeader"
      output.write(header(name, size = value.size.toLong(), typeFlag = type))
      output.write(contentBlocks(value))
    }
    fun emit(entry: Entry) {
      when (entry) {
        is Entry.Dir -> output.write(header(entry.name, 0b111_101_101, 0, '5'))
        is Entry.File -> {
          output.write(header(entry.name, entry.mode, entry.content.size.toLong(), '0', prefix = entry.prefix))
          output.write(contentBlocks(entry.content))
        }
        is Entry.Symlink -> output.write(header(entry.name, 0b111_101_101, 0, '2', entry.target))
        is Entry.Hardlink -> output.write(header(entry.name, 0b110_100_100, 0, '1', entry.target))
        is Entry.Raw -> {
          output.write(entry.header)
          output.write(contentBlocks(entry.body))
        }
        is Entry.Pax -> {
          val records = ByteArrayOutputStream()
          for ((key, value) in entry.fields) records.write(paxRecord(key, value))
          metadata(if (entry.global) 'g' else 'x', records.toByteArray())
        }
        is Entry.PaxPath -> {
          metadata('x', paxRecord("path", entry.overridePath))
          emit(entry.wrapped)
        }
        is Entry.GnuLongLink -> metadata('K', (entry.target + "\u0000").toByteArray())
        is Entry.GnuLongName -> {
          metadata('L', entry.longName.toByteArray())
          emit(entry.wrapped)
        }
      }
    }
    for (entry in entries) emit(entry)
    output.write(ByteArray(512 * (2 + extraEndBlocks)))
    return output.toByteArray()
  }

  fun buildGzip(entries: List<Entry>, extraEndBlocks: Int = 0): ByteArray {
    val compressed = ByteArrayOutputStream()
    GZIPOutputStream(compressed).use { it.write(build(entries, extraEndBlocks)) }
    return compressed.toByteArray()
  }

  fun buildXz(entries: List<Entry>, extraEndBlocks: Int = 0): ByteArray {
    val compressed = ByteArrayOutputStream()
    XZOutputStream(compressed, LZMA2Options()).use { it.write(build(entries, extraEndBlocks)) }
    return compressed.toByteArray()
  }

  fun build(entries: List<Entry>, format: ArchiveFormat, extraEndBlocks: Int = 0): ByteArray = when (format) {
    ArchiveFormat.TAR_GZ -> buildGzip(entries, extraEndBlocks)
    ArchiveFormat.TAR_XZ -> buildXz(entries, extraEndBlocks)
  }

  private fun paxRecord(key: String, value: String): ByteArray {
    val body = " $key=$value\n".toByteArray()
    var length = body.size + 1
    while (true) {
      val digits = length.toString().toByteArray()
      if (digits.size + body.size == length) return digits + body
      length = digits.size + body.size
    }
  }
}
