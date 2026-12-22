// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.nio.ByteBuffer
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
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class RecoveryText(val path: String, val original: String, val edited: String) {
    override fun toString() = "RecoveryText(redacted)"
}

private const val MAX_PATH_BYTES = 4096
private const val IV_BYTES = 12
private const val TAG_BYTES = 16
private const val LENGTHS = 3 * Int.SIZE_BYTES
private const val OVERHEAD = IV_BYTES + TAG_BYTES + LENGTHS
private const val KEY_ALIAS = "fandroidterminal.drafts.v1"
private val vaultLock = Any()

/** Blocking, process-local operations. Protects data at rest, not against code running as our UID. */
internal class DraftVault(private val noBackup: () -> Path, private val key: (create: Boolean) -> SecretKey) {
    constructor(context: Context) : this(
        context.applicationContext.let { app -> { app.noBackupFilesDir.toPath() } }, ::androidDraftKey,
    )

    /** Fail closed for deletion guards, including dangling links and unreadable records. */
    fun exists(guest: String): Boolean = synchronized(vaultLock) {
        val file = slot(guest, create = false) ?: return@synchronized false
        hasRecord(file)
    }

    fun read(guest: String): RecoveryText? = synchronized(vaultLock) {
        val file = slot(guest, create = false) ?: return@synchronized null
        if (hasRecord(file)) decrypt(file, guest, key(false)) else null
    }

    /** A clue for an unreadable copy, never evidence of its contents or permission to delete.
     * No sidecar, decryption or traversal of a link (including a link to a real record). */
    fun modifiedAt(guest: String): Long? = synchronized(vaultLock) {
        val file = slot(guest, create = false) ?: return@synchronized null
        if (Files.notExists(file, NOFOLLOW_LINKS)) return@synchronized null
        val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile) attrs.lastModifiedTime().toMillis().takeIf { it > 0 } else null
    }

    fun put(guest: String, item: RecoveryText) {
        synchronized(vaultLock) {
            val payload = encode(item)
            val file = checkNotNull(slot(guest, create = true))
            val absent = Files.notExists(file, NOFOLLOW_LINKS)
            val secret = key(absent)
            // A missing key, failed authentication or invalid payload requires explicit discard.
            if (!absent) decrypt(file, guest, secret)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secret) // Keystore generates a fresh IV.
            cipher.updateAAD(aad(guest))
            val iv = cipher.iv
            val encrypted = cipher.doFinal(payload)
            check(iv.size == IV_BYTES && encrypted.size == payload.size + TAG_BYTES)

            val temp = partial(file)
            discard(temp) // A previous process may have died before the atomic rename.
            val channel = FileChannel.open(temp, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
            try {
                channel.use {
                    val stream = Channels.newOutputStream(it)
                    stream.write(iv)
                    stream.write(encrypted)
                    it.force(true)
                }
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }

    fun clear(guest: String) {
        synchronized(vaultLock) {
            val file = slot(guest, create = false) ?: return
            discard(partial(file))
            discard(file)
        }
    }

    private fun slot(guest: String, create: Boolean): Path? {
        val id = bytes(guest, 255)
        require(validGuestName(guest))
        val base = noBackup()
        check(Files.isDirectory(base, NOFOLLOW_LINKS))
        val dir = base.resolve("drafts")
        if (Files.notExists(dir, NOFOLLOW_LINKS)) {
            if (!create) return null
            Files.createDirectory(dir)
        }
        check(Files.isDirectory(dir, NOFOLLOW_LINKS))
        val digest = MessageDigest.getInstance("SHA-256").digest(id)
        return dir.resolve(digest.joinToString("") { "%02x".format(it) })
    }

    private fun partial(file: Path) = file.resolveSibling(file.fileName.toString() + ".partial")

    private fun hasRecord(file: Path): Boolean {
        if (!Files.notExists(file, NOFOLLOW_LINKS)) return true
        // Interrupted first writes were not committed. Do not leave staging data behind
        // when the app treats the guest as having no recovery copy (including on deletion).
        discard(partial(file))
        return false
    }

    private fun discard(file: Path) {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return
        check(Files.isRegularFile(file, NOFOLLOW_LINKS))
        Files.delete(file)
    }

    private fun aad(guest: String) = "FAndroidTerminal:draft:1\u0000$guest".toByteArray()

    private fun decrypt(file: Path, guest: String, secret: SecretKey): RecoveryText {
        val attrs = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(attrs.isRegularFile && attrs.size() in OVERHEAD.toLong()..(OVERHEAD + MAX_PATH_BYTES + 2L * MAX_DRAFT_BYTES))
        val record = ByteArray(attrs.size().toInt())
        DataInputStream(Files.newInputStream(file, NOFOLLOW_LINKS)).use {
            it.readFully(record)
            check(it.read() == -1)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BYTES * 8, record, 0, IV_BYTES))
        cipher.updateAAD(aad(guest))
        val plain = cipher.doFinal(record, IV_BYTES, record.size - IV_BYTES)
        val buffer = ByteBuffer.wrap(plain)
        fun field(limit: Int): String {
            val length = buffer.int
            require(length in 0..limit && length <= buffer.remaining())
            val start = buffer.position()
            buffer.position(start + length)
            return plain.decodeToString(start, start + length, throwOnInvalidSequence = true)
                .also { require('\u0000' !in it) }
        }
        val item = RecoveryText(field(MAX_PATH_BYTES), field(MAX_DRAFT_BYTES), field(MAX_DRAFT_BYTES))
        require(!buffer.hasRemaining())
        requirePath(item.path)
        return item
    }

    private fun encode(item: RecoveryText): ByteArray {
        val path = bytes(item.path, MAX_PATH_BYTES)
        requirePath(item.path)
        val original = bytes(item.original, MAX_DRAFT_BYTES)
        val edited = bytes(item.edited, MAX_DRAFT_BYTES)
        return ByteBuffer.allocate(LENGTHS + path.size + original.size + edited.size)
            .putInt(path.size).put(path).putInt(original.size).put(original).putInt(edited.size).put(edited).array()
    }

    private fun requirePath(path: String) {
        require(path.startsWith('/') && path.drop(1).split('/').all(::validGuestName))
    }

    private fun bytes(value: String, limit: Int): ByteArray {
        require(value.length <= limit && '\u0000' !in value)
        return value.encodeToByteArray(throwOnInvalidSequence = true).also { require(it.size <= limit) }
    }
}

private fun androidDraftKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = store.getKey(KEY_ALIAS, null)
    if (existing != null) return existing as SecretKey
    check(create && !store.containsAlias(KEY_ALIAS))
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setRandomizedEncryptionRequired(true)
        .setKeySize(256)
        .build())
    return generator.generateKey()
}
