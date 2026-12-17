// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

internal data class Recipe(
    val id: String, val title: String, val guest: String?, val directory: String?, val command: String,
) {
    override fun toString() = "Recipe(redacted)"
}

private const val MAGIC = 0x46524231 // FRB1
private const val LIMIT = 32
private const val FIELD_BYTES = 4096
private const val MAX_BYTES = 12L + LIMIT * (2 * FIELD_BYTES + 2 * 36 + 3 * 60 + 5 * 2)
private val recipeId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val recipeLock = Any()

/** Blocking, process-local transactions. Explicitly saved plaintext only, never for secrets. */
internal class RecipeLibrary(private val noBackup: () -> Path) {
    constructor(context: Context) : this(
        noBackup = { context.applicationContext.noBackupFilesDir.toPath() },
    )

    fun read(): List<Recipe> = synchronized(recipeLock) { load(file()) }

    fun save(item: Recipe): List<Recipe> = update {
        require(size < LIMIT && none { it.id == item.id })
        require(validCellArgument(item.title))
        add(0, item.copy(title = item.title.trim()).validated())
    }

    fun remove(item: Recipe): List<Recipe> = update {
        require(this.remove(item)) // Stale confirmation must not remove a different version.
    }

    private fun file(): Path {
        val base = noBackup()
        check(Files.isDirectory(base, NOFOLLOW_LINKS))
        return base.resolve("runbook")
    }

    private fun Recipe.validated() = apply {
        require(recipeId.matches(id) && (guest == null || recipeId.matches(guest)))
        require(title.length in 1..60 && title == title.trim() && validCellArgument(title))
        if (directory != null) {
            require(guest != null && directory.startsWith('/') && validCellArgument(directory))
            require(directory.split('/').none { it == "." || it == ".." })
        }
        require(validCell(command))
    }

    private fun update(edit: MutableList<Recipe>.() -> Unit): List<Recipe> = synchronized(recipeLock) {
        val file = file()
        val rows = buildList<Recipe> { addAll(load(file)); edit() }
        val temp = file.resolveSibling("runbook.partial")
        if (!Files.notExists(temp, NOFOLLOW_LINKS)) {
            check(Files.isRegularFile(temp, NOFOLLOW_LINKS))
            Files.delete(temp)
        }
        val mode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
        val channel = FileChannel.open(temp, setOf(CREATE_NEW, WRITE, NOFOLLOW_LINKS), mode)
        try {
            channel.use {
                val crc = CRC32()
                val out = DataOutputStream(CheckedOutputStream(Channels.newOutputStream(it).buffered(), crc))
                out.writeInt(MAGIC)
                out.writeInt(rows.size)
                for (row in rows) {
                    out.field(row.id)
                    out.field(row.title)
                    out.field(row.guest)
                    out.field(row.directory)
                    out.field(row.command)
                }
                out.writeInt(crc.value.toInt())
                out.flush()
                it.force(true)
            }
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
        rows
    }

    // Strict UTF-8 with unsigned byte lengths. Empty strings cannot be valid optional fields.
    private fun DataOutputStream.field(text: String?) {
        val bytes = text.orEmpty().encodeToByteArray(throwOnInvalidSequence = true)
        require(bytes.size <= FIELD_BYTES)
        writeShort(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.field(): String {
        val length = readUnsignedShort()
        require(length <= FIELD_BYTES)
        return ByteArray(length).also { readFully(it) }.decodeToString(throwOnInvalidSequence = true)
    }

    private fun load(file: Path): List<Recipe> {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return emptyList()
        val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isRegularFile && attrs.size() in 12L..MAX_BYTES)
        val crc = CRC32() // Detect accidental damage, not a trust boundary against the app UID.
        val stream = Files.newInputStream(file, NOFOLLOW_LINKS).buffered()
        return DataInputStream(CheckedInputStream(stream, crc)).use { input ->
            check(input.readInt() == MAGIC)
            val count = input.readInt()
            check(count in 0..LIMIT)
            val ids = hashSetOf<String>()
            val rows = buildList {
                repeat(count) {
                    val id = input.field()
                    check(ids.add(id))
                    add(Recipe(id, input.field(), input.field().ifEmpty { null },
                        input.field().ifEmpty { null }, input.field()).validated())
                }
            }
            check(crc.value.toInt() == input.readInt() && input.read() == -1)
            rows
        }
    }
}
