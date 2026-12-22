// Adapted from Horus 02d6fdd (MIT), Copyright (c) 2026 0x1379.
// Changes: separate framing and confined writes, bounded metadata, cancellation, checksums and EOF validation.
package io.github.aqsama.fandroidterminal.runtime.linux

import io.github.aqsama.fandroidterminal.runtime.linux.SafeTarExtractor.UnsafeArchiveException
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream

enum class ArchiveFormat { TAR_GZ, TAR_XZ }

/** Streaming installation into an exclusive staging tree. The catalog, not the file, selects compression. */
class SafeTarExtractor(
  private val checkCancelled: () -> Unit = {},
  private val maxEntries: Int = 100_000,
  private val maxFileBytes: Long = 256L * 1024 * 1024,
  private val maxTotalBytes: Long = 512L * 1024 * 1024,
  /** xz decoder memory cap in KiB; a default-preset (-6) stream needs about 9 MiB. */
  private val xzMemoryLimitKiB: Int = 64 * 1024,
) {
  data class Summary(
    val entryCount: Int,
    val fileCount: Int,
    val directoryCount: Int,
    val symlinkCount: Int,
    val hardlinkCount: Int,
    val skippedEntries: List<String>,
    val totalBytes: Long,
  )

  class UnsafeArchiveException(message: String) : IOException(message)

  fun extract(archive: File, destinationRoot: File, format: ArchiveFormat): Summary {
    require(maxEntries >= 0 && maxFileBytes >= 0 && maxTotalBytes >= 0 && xzMemoryLimitKiB >= 0)
    val destination = destinationRoot.toPath()
    if (Files.isSymbolicLink(destination)) throw UnsafeArchiveException("destination root is a link")
    if (!Files.isDirectory(destination, NOFOLLOW_LINKS)) throw IOException("destination root is not a directory")
    checkCancelled()
    val tree = TarTree(destination.toRealPath())
    return archive.inputStream().use { source ->
      val decoded = when (format) {
        ArchiveFormat.TAR_GZ -> GZIPInputStream(source, 65536)
        ArchiveFormat.TAR_XZ -> XZInputStream(source.buffered(65536), xzMemoryLimitKiB)
      }
      decoded.use { Extraction(it, tree).run() }
    }
  }

  /** One reader and one transfer buffer per extraction, not per file. */
  private inner class Extraction(private val input: InputStream, private val tree: TarTree) {
    private val buffer = ByteArray(65536)
    private val header = TarHeader()
    private val global = Overrides()
    private val local = Overrides()
    private var awaitingEntry = false
    private var remainingStream = if (maxTotalBytes > Long.MAX_VALUE / 2) Long.MAX_VALUE else maxTotalBytes * 2
    private var remainingOutput = maxTotalBytes
    private var entries = 0
    private var files = 0
    private var directories = 0
    private var symlinks = 0
    private var hardlinks = 0
    private val skipped = mutableListOf<String>()

    fun run(): Summary {
      while (true) {
        checkCancelled()
        readFully(header.bytes)
        if (header.empty()) break
        if (entries >= maxEntries) throw UnsafeArchiveException("archive exceeds $maxEntries entries")
        entries++
        header.verify()
        val type = header.type
        val metadata = type == 'L' || type == 'K' || type == 'x' || type == 'g'
        val size = if (metadata) header.size else local.size ?: global.size ?: header.size
        if (size > maxFileBytes) throw UnsafeArchiveException("unreasonable entry size $size")
        val padding = (512 - size % 512) % 512
        // Debit each quantity independently; even malicious PAX sizes cannot overflow a sum.
        chargeStream(512)
        chargeStream(size)
        chargeStream(padding)
        if (metadata) {
          metadata(type, size)
        } else {
          materialize(type, size)
          local.clear()
          awaitingEntry = false
        }
        transfer(input, null, padding)
      }
      finish()
      return Summary(entries, files, directories, symlinks, hardlinks, skipped, maxTotalBytes - remainingOutput)
    }

    private fun metadata(type: Char, size: Long) {
      if (size !in 1..1048576L) throw UnsafeArchiveException("unreasonable inline record size")
      if (header.bytes[0] == 0.toByte()) throw UnsafeArchiveException("missing entry name")
      val bytes = ByteArray(size.toInt())
      readFully(bytes)
      if (type != 'g') awaitingEntry = true
      when (type) {
        'x' -> local.parsePax(bytes)
        'g' -> global.parsePax(bytes)
        'L', 'K' -> {
          val value = bytes.decodeToString(throwOnInvalidSequence = true).trimEnd('\u0000', '\n')
          if (value.isEmpty() || '\u0000' in value) throw UnsafeArchiveException("invalid GNU long name")
          if (type == 'L') local.path = value else local.link = value
        }
      }
    }

    private fun materialize(type: Char, size: Long) {
      val raw = local.path ?: global.path ?: header.name()
      // Alpine starts with a marker for guest /; never chmod the staging directory itself.
      if (type == '5' && (raw == "." || raw == "./")) {
        transfer(input, null, size)
        return
      }
      val name = sanitizeRelativeName(raw) ?: throw UnsafeArchiveException("unsafe entry name \"$raw\"")
      when (type) {
        '0', '\u0000', '7' -> {
          reserveOutput(size)
          val executable = header.executable
          tree.write(name, executable) { output -> transfer(input, output, size) }
          files++
          return
        }
        '5' -> {
          tree.directory(name)
          directories++
        }
        '2' -> {
          val link = local.link ?: global.link ?: header.link()
          if (link.isEmpty() || '\u0000' in link) throw UnsafeArchiveException("symlink without target")
          tree.link(name, link)
          symlinks++
        }
        '1' -> {
          val link = sanitizeRelativeName(local.link ?: global.link ?: header.link())
            ?: throw UnsafeArchiveException("unsafe hardlink target")
          val source = tree.source(link)
          val length = Files.size(source)
          reserveOutput(length)
          Files.newInputStream(source, NOFOLLOW_LINKS).use { sourceInput ->
            tree.write(name, Files.isExecutable(source)) { output -> transfer(sourceInput, output, length) }
          }
          hardlinks++
        }
        '3', '4', '6' -> if (skipped.size < 32) skipped.add("$name (type $type)")
        else -> throw UnsafeArchiveException("unsupported tar entry type $type")
      }
      transfer(input, null, size)
    }

    private fun chargeStream(count: Long) {
      if (count > remainingStream) throw UnsafeArchiveException("tar stream exceeds byte budget")
      remainingStream -= count
    }

    private fun reserveOutput(size: Long) {
      if (size > maxFileBytes || size > remainingOutput) throw UnsafeArchiveException("archive exceeds total byte budget")
      remainingOutput -= size
    }

    private fun finish() {
      if (awaitingEntry) throw UnsafeArchiveException("metadata without a following entry")
      readFully(header.bytes)
      if (!header.empty()) throw UnsafeArchiveException("single zero block in tar stream")
      // Read through the compression footer (including CRC), accepting only complete zero blocks.
      var extra = 0
      while (true) {
        checkCancelled()
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) throw EOFException("stalled tar decoder")
        chargeStream(count.toLong())
        for (i in 0 until count) if (buffer[i] != 0.toByte()) throw UnsafeArchiveException("unexpected data after tar end")
        extra = (extra + count) % 512
      }
      if (extra != 0) throw UnsafeArchiveException("truncated tar padding")
    }

    private fun readFully(bytes: ByteArray) {
      var offset = 0
      while (offset < bytes.size) {
        checkCancelled()
        val count = input.read(bytes, offset, minOf(bytes.size - offset, buffer.size))
        if (count <= 0) throw EOFException("truncated tar header or metadata")
        offset += count
      }
    }

    private fun transfer(source: InputStream, output: OutputStream?, size: Long) {
      var remaining = size
      while (remaining > 0) {
        checkCancelled()
        val count = source.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
        if (count <= 0) throw EOFException("archive ended inside entry data")
        output?.write(buffer, 0, count)
        remaining -= count
      }
    }
  }

  /** Strip only the conventional leading "./" and directory suffix, never interior dot segments. */
  fun sanitizeRelativeName(rawName: String): String? {
    if (rawName.isEmpty() || rawName.length > 4099 || '\u0000' in rawName || '\\' in rawName) return null
    val start = if (rawName.startsWith("./")) 2 else 0
    var end = rawName.length
    while (end > start && rawName[end - 1] == '/') end--
    if (end - start !in 1..4096) return null
    var component = start
    for (cursor in start..end) {
      if (cursor != end && rawName[cursor] != '/') continue
      val length = cursor - component
      if (length == 0 || rawName[component] == '.' &&
          (length == 1 || length == 2 && rawName[component + 1] == '.')) return null
      component = cursor + 1
    }
    return rawName.substring(start, end)
  }
}

/** A reusable 512-byte USTAR header. GNU's alternative layout uses the prefix field for timestamps. */
private class TarHeader {
  val bytes = ByteArray(512)
  val type: Char get() = bytes[156].toInt().toChar()
  val executable: Boolean get() = octal(100, 8).toInt() and 0b001_001_001 != 0
  val size: Long get() = octal(124, 12)

  fun empty() = bytes.all { it == 0.toByte() }

  fun verify() {
    val actual = bytes.indices.sumOf { if (it in 148..155) 32 else bytes[it].toInt() and 255 }
    if (octal(148, 8) != actual.toLong()) throw UnsafeArchiveException("tar checksum mismatch")
  }

  fun name(): String {
    val name = field(0, 100)
    if (name.isEmpty()) throw UnsafeArchiveException("missing entry name")
    if (bytes[345] != 0.toByte() && field(257, 6) == "ustar") return "${field(345, 155)}/$name"
    return name
  }

  fun link(): String = field(157, 100)

  private fun field(start: Int, length: Int): String {
    var end = start
    while (end < start + length && bytes[end] != 0.toByte()) end++
    return bytes.decodeToString(start, end, throwOnInvalidSequence = true)
  }

  private fun octal(start: Int, length: Int): Long {
    var value = 0L
    var digits = false
    var ended = false
    for (i in start until start + length) {
      val digit = bytes[i].toInt()
      when {
        digit == 0 || digit == 32 -> ended = digits
        digit < 0 -> throw UnsafeArchiveException("base-256 tar sizes are not supported")
        ended || digit !in 48..55 -> throw UnsafeArchiveException("non-octal byte in tar numeric field")
        else -> {
          digits = true
          value = value * 8 + (digit - 48)
        }
      }
    }
    return value
  }
}

/** PAX lengths count encoded bytes, including the length itself and the terminating newline. */
private class Overrides {
  var path: String? = null
  var link: String? = null
  var size: Long? = null

  fun clear() {
    path = null
    link = null
    size = null
  }

  fun parsePax(bytes: ByteArray) {
    var start = 0
    while (start < bytes.size) {
      var cursor = start
      var length = 0
      while (cursor < bytes.size && bytes[cursor].toInt() in 48..57) {
        length = length * 10 + (bytes[cursor++].toInt() - 48)
        if (length > bytes.size - start) throw UnsafeArchiveException("pax record exceeds its header size")
      }
      val end = start + length
      if (cursor == start || cursor + 3 >= end || bytes[cursor++].toInt() != 32 || bytes[end - 1].toInt() != 10) {
        throw UnsafeArchiveException("malformed pax record")
      }
      val key = cursor
      while (cursor < end - 1 && bytes[cursor].toInt() != '='.code) cursor++
      if (cursor == key || cursor == end - 1) throw UnsafeArchiveException("missing pax key or value")
      val name = String(bytes, key, cursor - key, Charsets.US_ASCII)
      fun value() = bytes.decodeToString(cursor + 1, end - 1, throwOnInvalidSequence = true)
      when (name) {
        "path" -> path = value().ifEmpty { null }
        "linkpath" -> link = value().ifEmpty { null }
        "size" -> {
          val numeric = value()
          size = if (numeric.isEmpty()) null else numeric.toLongOrNull()?.takeIf { it >= 0 }
            ?: throw UnsafeArchiveException("invalid pax size")
        }
        "GNU.sparse.map", "GNU.sparse.size", "GNU.sparse.realsize" ->
          throw UnsafeArchiveException("sparse tar entries are not supported")
      }
      start = end
    }
  }
}
