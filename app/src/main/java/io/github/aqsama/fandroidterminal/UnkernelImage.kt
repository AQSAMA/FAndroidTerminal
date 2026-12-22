// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Pins travel with the signed app and matching browser SDK. Never trust a remote latest manifest. */
internal object UnkernelImage {
    const val version = "0.3.0-261211-8c60aa6"
    private const val release = "https://github.com/pithings/unkernel/releases/download/v$version/"
    private val hosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
    private val lock = Mutex()
    private val images = listOf(
        Image("unkernel.wasm", 13_346_400, "462be42ae29e3b0797dbb49fd55bf1a092d8b7f31c4dcd781c42038edd52d61b"),
        Image("alpine.erofs", 4_046_848, "562fe5903b78ff621cb06ba89c16a07a62eb951fbbad3a2873975a09541c28bc"),
    )

    enum class State { Missing, Update, Repair, Ready }

    /** UI recovery is based on the failed operation, never on an exception string or signed URL. */
    internal class TransferFailure(cause: IOException) : IOException("Runtime download failed", cause)
    internal class IntegrityFailure : IOException("Runtime verification failed")

    private inline fun <T> transfer(block: () -> T): T = try {
        block()
    } catch (e: IntegrityFailure) {
        throw e
    } catch (e: IOException) {
        throw TransferFailure(e)
    }
    fun directory(root: File) = File(root, "unkernel/$version")

    suspend fun state(root: File) = withContext(Dispatchers.IO) {
        val dir = directory(root)
        when {
            dir.isDirectory -> if (images.all { it.valid(dir) }) State.Ready else State.Repair
            dir.parentFile?.listFiles()?.any { it.isDirectory } == true -> State.Update
            else -> State.Missing
        }
    }

    // Neither the previous runtime nor the mutable guest disk is overwritten on upgrade.
    suspend fun install(root: File, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        lock.withLock {
            val dir = directory(root)
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Storage unavailable")
            val total = images.sumOf { it.size }.toFloat()
            var done = 0
            for (image in images) {
                if (!image.valid(dir)) {
                    val conn = transfer { download(URL(release + image.name)) }
                    try {
                        transfer { conn.inputStream }.use { input ->
                            image.stage(dir, input) { bytes -> progress((done + bytes) / total) }
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
                done += image.size
                progress(done / total)
            }
            dir
        }
    }

    private suspend fun download(start: URL): HttpsURLConnection {
        var url = start
        repeat(4) {
            currentCoroutineContext().ensureActive()
            if (url.protocol != "https" || url.host !in hosts || url.userInfo != null ||
                (url.port != -1 && url.port != 443)
            ) throw IntegrityFailure()
            val conn = connect(url)
            var stream = false
            try {
                when (conn.responseCode) {
                    200 -> {
                        stream = true
                        return conn
                    }
                    301, 302, 303, 307, 308 -> url = URL(url, conn.getHeaderField("Location") ?: throw IOException("No location"))
                    else -> throw IOException("Image not available")
                }
            } finally {
                if (!stream) conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    fun connect(url: URL) = (url.openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 15_000
        readTimeout = 30_000
        useCaches = false
        setRequestProperty("Accept-Encoding", "identity")
    }

    internal class Image(val name: String, val size: Int, private val sha256: String) {
        suspend fun valid(dir: File): Boolean {
            val target = File(dir, name)
            if (!target.isFile || target.length() != size.toLong()) return false
            return target.inputStream().use { read(it) { _, _, _ -> } }
        }

        suspend fun stage(dir: File, input: InputStream, progress: (Int) -> Unit) {
            val tmp = File(dir, "$name.part")
            try {
                tmp.outputStream().use { out ->
                    val valid = read(input, remote = true) { bytes, count, done ->
                        out.write(bytes, 0, count)
                        progress(done)
                    }
                    if (!valid) throw IntegrityFailure()
                    out.fd.sync()
                }
                currentCoroutineContext().ensureActive()
                Files.move(tmp.toPath(), File(dir, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        }

        private suspend fun read(input: InputStream, remote: Boolean = false, accept: (ByteArray, Int, Int) -> Unit): Boolean {
            val hash = MessageDigest.getInstance("SHA-256")
            val bytes = ByteArray(64 * 1024)
            var done = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = if (remote) transfer { input.read(bytes) } else input.read(bytes)
                if (count == -1) break
                done += count
                if (done > size) return false
                hash.update(bytes, 0, count)
                accept(bytes, count, done)
            }
            return done == size && hash.digest().joinToString("") { "%02x".format(it) } == sha256
        }
    }
}

internal object UnkernelMirror {
    private val allowed = Regex(
        """/mirror/alpine/v3\.24/(main|community)/aarch64/(APKINDEX\.tar\.gz|[a-zA-Z0-9][a-zA-Z0-9._+-]{0,180}\.apk)""",
    )

    fun url(path: String): URL? = if (allowed.matches(path)) {
        URL("https://dl-cdn.alpinelinux.org" + path.removePrefix("/mirror"))
    } else null
}
