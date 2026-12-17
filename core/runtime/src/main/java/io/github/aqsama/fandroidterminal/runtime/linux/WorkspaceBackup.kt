// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.*
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class BackupPasswordRequired : IllegalArgumentException("This backup requires its password")

/** Selected portable settings plus complete environments. Restore always duplicates, never replaces. */
class WorkspaceBackup(private val files: EnvironmentFiles, private val cache: File, private val cancelled: () -> Unit = {}, private val progress: (String) -> Unit = {}) {
    data class Restored(val settings: ByteArray, val identities: Map<String, String>)
    data class Entry(val originalId: String, val name: String, val distribution: String, val release: String)

    private fun temp() = File.createTempFile("backup-bundle-", ".partial", cache)
    private enum class ReviewState { Ready, InUse, Consumed }

    private fun key(password: CharArray, salt: ByteArray): SecretKeySpec {
        require(password.size in 8..1024) { "Use a backup password of 8–1024 characters" }
        val spec = PBEKeySpec(password, salt, 210_000, 256)
        val bytes = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        return try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
    }

    /** v1 records each use a unique nonce and authenticate the sequence number and plaintext length. */
    private class RecordCipher(private val mode: Int, private val key: SecretKeySpec, private val base: ByteArray) {
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private var sequence = 0L
        fun crypt(size: Int, bytes: ByteArray): ByteArray {
            val nonce = base.copyOf()
            for (i in 0..7) {
                nonce[4 + i] = (nonce[4 + i].toInt() xor (sequence ushr ((7 - i) * 8)).toInt()).toByte()
            }
            cipher.init(mode, key, GCMParameterSpec(128, nonce))
            cipher.updateAAD(ByteBuffer.allocate(12).putLong(sequence++).putInt(size).array())
            return cipher.doFinal(bytes, 0, if (mode == Cipher.ENCRYPT_MODE) size else size + TAG_BYTES)
        }
    }

    /** Emit the final empty record only on successful export, not from cleanup after cancellation. */
    private inner class EncryptedOutput(private val out: DataOutputStream, key: SecretKeySpec, nonce: ByteArray) : OutputStream() {
        private val cipher = RecordCipher(Cipher.ENCRYPT_MODE, key, nonce)
        private val buffer = ByteArray(RECORD_BYTES)
        private var used = 0
        private fun writeRecord() {
            cancelled()
            val encrypted = cipher.crypt(used, buffer)
            out.writeInt(used)
            out.write(encrypted)
            used = 0
        }
        override fun write(value: Int) {
            buffer[used++] = value.toByte()
            if (used == buffer.size) writeRecord()
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var position = offset
            var remaining = length
            while (remaining > 0) {
                val count = minOf(remaining, buffer.size - used)
                bytes.copyInto(buffer, used, position, position + count)
                used += count
                position += count
                remaining -= count
                if (used == buffer.size) writeRecord()
            }
        }
        override fun flush() {
            if (used > 0) writeRecord()
            out.flush()
        }
        fun finish() {
            if (used > 0) writeRecord()
            writeRecord()
            out.flush()
        }
        fun clear() = buffer.fill(0)
    }

    private inner class EncryptedInput(private val source: DataInputStream, key: SecretKeySpec, nonce: ByteArray) : InputStream() {
        private val cipher = RecordCipher(Cipher.DECRYPT_MODE, key, nonce)
        private var plaintext = ByteArray(0)
        private var position = 0
        private var finished = false
        private fun more(): Boolean {
            if (position < plaintext.size) return true
            if (finished) return false
            cancelled()
            plaintext.fill(0)
            val size = source.readInt()
            require(size in 0..RECORD_BYTES) { "Invalid encrypted record size" }
            val encrypted = ByteArray(size + TAG_BYTES)
            source.readFully(encrypted)
            plaintext = cipher.crypt(size, encrypted)
            position = 0
            if (size == 0) {
                require(source.read() == -1) { "Trailing encrypted backup data" }
                finished = true
                return false
            }
            return true
        }
        override fun read(): Int = if (more()) plaintext[position++].toInt() and 255 else -1
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (!more()) return -1
            val count = minOf(length, plaintext.size - position)
            plaintext.copyInto(bytes, offset, position, position + count)
            position += count
            return count
        }
        override fun close() {
            plaintext.fill(0)
            source.close()
        }
    }

    private fun copy(input: InputStream, output: OutputStream, length: Long, buffer: ByteArray): ByteArray {
        require(length in 0..MAX_ARCHIVE_BYTES)
        val digest = sha256()
        var remaining = length
        while (remaining > 0) {
            cancelled()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) throw EOFException("Truncated workspace backup")
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            remaining -= count
        }
        return digest.digest()
    }

    fun export(settings: ByteArray, environments: List<LinuxEnvironment>, output: OutputStream, password: CharArray? = null) {
        require(settings.size <= MAX_SETTINGS && environments.size <= MAX_ENVIRONMENTS)
        require(environments.map { it.id }.distinct().size == environments.size) { "Select each environment once" }
        val portable = settings.copyOf()
        DataOutputStream(output).use { header ->
            val encrypted = if (password == null) null else {
                val random = SecureRandom()
                val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
                val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
                val secret = key(password, salt)
                header.writeUTF(FORMAT)
                header.writeBoolean(true)
                header.write(salt)
                header.write(nonce)
                EncryptedOutput(header, secret, nonce)
            }
            if (encrypted == null) {
                header.writeUTF(FORMAT)
                header.writeBoolean(false)
            }
            try {
                val out = DataOutputStream(BufferedOutputStream(encrypted ?: header))
                out.writeInt(portable.size)
                out.write(portable)
                out.write(sha256().digest(portable))
                out.writeInt(environments.size)
                var total = 0L
                val buffer = ByteArray(RECORD_BYTES)
                for (environment in environments) {
                    cancelled()
                    progress("Backing up ${environment.name}")
                    val archive = temp()
                    try {
                        archive.outputStream().use { EnvironmentBackup(files, cancelled, progress).export(environment, it) }
                        val length = archive.length()
                        require(length <= MAX_ARCHIVE_BYTES - total) { "Workspace backup exceeds 32 GiB" }
                        total += length
                        out.writeUTF(environment.id)
                        out.writeLong(length)
                        out.write(archive.inputStream().use { copy(it, out, length, buffer) })
                    } finally {
                        archive.delete()
                    }
                }
                cancelled()
                out.flush()
                encrypted?.finish()
            } finally {
                encrypted?.clear()
                portable.fill(0)
            }
        }
    }

    internal data class Archive(val originalId: String, val file: File, val size: Long, val digest: ByteArray)

    inner class PreparedRestore internal constructor(settings: ByteArray, environments: List<Entry>, private val archives: List<Archive>) : Closeable {
        val reviewId: String = UUID.randomUUID().toString()
        private val portable = settings.copyOf()
        val settings: ByteArray get() = portable.copyOf()
        val environments: List<Entry> = Collections.unmodifiableList(environments.toList())
        private var state = ReviewState.Ready
        val isAvailable: Boolean get() = synchronized(this) { state == ReviewState.Ready }

        fun restore(selected: Set<String>, checkCancelled: () -> Unit = {}, report: (String) -> Unit = {}): Restored {
            val ids = selected.toSet()
            synchronized(this) {
                check(state == ReviewState.Ready) { "This review is no longer available; reopen the backup" }
                require(ids.all { id -> environments.any { it.originalId == id } })
                require(files.load().size + ids.size <= MAX_ENVIRONMENTS) { "Environment limit reached (20)" }
                checkCancelled()
                state = ReviewState.InUse
            }
            val result = linkedMapOf<String, String>()
            val staged = mutableListOf<Pair<String, EnvironmentBackup.StagedRestore>>()
            try {
                for (archive in archives) {
                    if (archive.originalId !in ids) continue
                    checkCancelled()
                    // Decode the exact bytes that were authenticated in review, before any publication.
                    require(Files.isRegularFile(archive.file.toPath(), LinkOption.NOFOLLOW_LINKS) && archive.file.length() == archive.size) {
                        "Staged backup is missing or incomplete; reopen the backup"
                    }
                    val digest = sha256()
                    java.security.DigestInputStream(
                        Files.newInputStream(archive.file.toPath(), LinkOption.NOFOLLOW_LINKS), digest
                    ).use { input ->
                        val item = EnvironmentBackup(files, checkCancelled, report).stage(input)
                        staged += archive.originalId to item
                        require(MessageDigest.isEqual(digest.digest(), archive.digest)) { "Staged backup changed; reopen the backup" }
                    }
                }
                // Once the commit starts, finish it or roll back this plan's own new instances.
                checkCancelled()
                for ((original, item) in staged) result[original] = item.publish().id
                return Restored(settings, result.toMap())
            } catch (failure: Throwable) {
                var incomplete = false
                for ((_, item) in staged.asReversed()) {
                    try {
                        item.rollback()
                    } catch (cleanup: Exception) {
                        incomplete = true
                        failure.addSuppressed(cleanup)
                    }
                }
                if (incomplete) throw IOException("Restore cleanup was incomplete. Reopen the app and check Environments before retrying.", failure)
                throw failure
            } finally {
                synchronized(this) { state = ReviewState.Consumed }
                cleanArchives()
            }
        }

        override fun close() {
            // A concurrent restore owns its archives until its finally block.
            val clean = synchronized(this) {
                if (state != ReviewState.Ready) false
                else { state = ReviewState.Consumed; true }
            }
            if (clean) cleanArchives()
        }

        private fun cleanArchives() { archives.forEach { it.file.delete() } }
    }

    fun restore(input: InputStream, password: CharArray? = null, restoreEnvironments: Boolean = true, validateSettings: (ByteArray) -> Unit = {}): Restored =
        prepare(input, password, validateSettings).use { plan ->
            plan.restore(if (restoreEnvironments) plan.environments.map { it.originalId }.toSet() else emptySet(), cancelled, progress)
        }

    fun prepare(input: InputStream, password: CharArray? = null, validateSettings: (ByteArray) -> Unit = {}): PreparedRestore {
        val archives = mutableListOf<Archive>()
        var prepared = false
        try {
            val portable = DataInputStream(BufferedInputStream(input)).use { header ->
                require(header.readUTF() == FORMAT) { "Select a workspace backup; legacy environment backups use Environments → Restore" }
                val encrypted = header.readBoolean()
                require(encrypted || password == null) { "This backup is unencrypted. Disable password encryption to import it explicitly." }
                if (!encrypted) readPlan(header, archives)
                else {
                    if (password == null) throw BackupPasswordRequired()
                    val salt = ByteArray(SALT_BYTES).also(header::readFully)
                    val nonce = ByteArray(NONCE_BYTES).also(header::readFully)
                    EncryptedInput(header, key(password, salt), nonce).use { source ->
                        readPlan(DataInputStream(BufferedInputStream(source)), archives)
                    }
                }
            }
            // Nothing, including caller-provided settings validation, runs on unauthenticated data.
            cancelled()
            validateSettings(portable.copyOf())
            val entries = archives.map { archive -> readEntry(archive) }
            return PreparedRestore(portable, entries, archives.toList()).also { prepared = true }
        } finally {
            if (!prepared) archives.forEach { it.file.delete() }
        }
    }

    private fun readPlan(data: DataInputStream, archives: MutableList<Archive>): ByteArray {
        cancelled()
        val size = data.readInt()
        require(size in 0..MAX_SETTINGS)
        val settings = ByteArray(size).also(data::readFully)
        val hash = ByteArray(HASH_BYTES).also(data::readFully)
        require(MessageDigest.isEqual(hash, sha256().digest(settings))) { "Settings integrity check failed" }
        val count = data.readInt()
        require(count in 0..MAX_ENVIRONMENTS)
        var total = 0L
        val buffer = ByteArray(RECORD_BYTES)
        repeat(count) {
            cancelled()
            val original = data.readUTF()
            require(UUID.fromString(original).toString() == original && archives.none { it.originalId == original })
            val length = data.readLong()
            require(length in 0..MAX_ARCHIVE_BYTES - total) { "Workspace backup exceeds 32 GiB" }
            total += length
            val archive = temp()
            try {
                val actual = archive.outputStream().use { copy(data, it, length, buffer) }
                val expected = ByteArray(HASH_BYTES).also(data::readFully)
                require(MessageDigest.isEqual(actual, expected)) { "Environment integrity check failed" }
                archives += Archive(original, archive, length, expected)
            } catch (failure: Throwable) {
                archive.delete()
                throw failure
            }
        }
        // The encrypted input authenticates its terminal record and verifies physical EOF here.
        require(data.read() == -1) { "Unexpected workspace backup data" }
        return settings
    }

    private fun readEntry(archive: Archive): Entry =
        DataInputStream(BufferedInputStream(archive.file.inputStream())).use { metadata ->
            val version = metadata.readUTF()
            require(version in listOf("FANDROID-BACKUP-1", "FANDROID-BACKUP-2", "FANDROID-BACKUP-3"))
            val distribution = if (version.endsWith("-1")) "debian" else metadata.readUTF()
            val release = if (version.endsWith("-1")) "13.7" else metadata.readUTF()
            Entry(archive.originalId, EnvironmentFiles.validateName(metadata.readUTF()), LinuxImages.get(distribution).distribution, release)
        }

    private companion object {
        const val FORMAT = "FANDROID-WORKSPACE-1"
        const val MAX_SETTINGS = 1024 * 1024
        const val MAX_ENVIRONMENTS = 20
        const val MAX_ARCHIVE_BYTES = 32L * 1024 * 1024 * 1024
        const val RECORD_BYTES = 64 * 1024
        const val SALT_BYTES = 16
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
        const val HASH_BYTES = 32
        fun sha256(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }
}
