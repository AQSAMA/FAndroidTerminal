// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest

/** Each image is pinned independently of its transport. An authenticated CDN
 * query may be used for one connection, never logged, saved or reused elsewhere. */
internal class ImageOrigins(start: String) {
    private val initial = URI(start)
    private val hosts = when (initial.host) {
        "github.com" -> setOf("github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com")
        "cdimage.ubuntu.com" -> setOf("cdimage.ubuntu.com")
        "dl-cdn.alpinelinux.org" -> setOf("dl-cdn.alpinelinux.org")
        else -> error("Unknown image origin")
    }

    fun source(): URI = checkAddress(initial)
    fun next(previous: URI, location: String?): URI {
        val target = runCatching {
            require(!location.isNullOrBlank())
            checkAddress(previous).resolve(location)
        }.getOrNull() ?: error("Invalid image redirect")
        return checkAddress(target)
    }

    private fun checkAddress(value: URI): URI {
        check(value.scheme == "https" && value.host in hosts && value.port in setOf(-1, 443) &&
            value.rawUserInfo == null && value.rawFragment == null) { "Untrusted image source" }
        return value
    }
}

internal class VerifiedImageSource(private val cancel: () -> Unit, private val progress: (String) -> Unit) {
    fun fetch(destination: Path, image: LinuxImage) {
        val policy = ImageOrigins(image.url)
        var address = policy.source()
        progress("Downloading ${image.name} (${(image.bytes + 1048575) / 1048576} MiB)…")
        repeat(6) {
            cancel()
            val connection = (address.toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 20_000
                readTimeout = 10_000
                setRequestProperty("Accept-Encoding", "identity")
            }
            try {
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> address = policy.next(address, connection.getHeaderField("Location"))
                    200 -> {
                        val length = connection.contentLengthLong
                        check(length < 0 || length == image.bytes) { "Image length does not match the catalog" }
                        cancel()
                        connection.inputStream.use { source ->
                            Files.newOutputStream(destination, CREATE_NEW, WRITE).use { sink ->
                                verify(source, sink, image)
                            }
                        }
                        return
                    }
                    else -> error("Image download failed; check your network and retry")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many image redirects")
    }

    /** Read precisely the remaining byte budget plus a single overflow probe. A
     * complete-looking digest cannot authorize trailing bytes or an incomplete body. */
    fun verify(source: InputStream, sink: OutputStream, image: LinuxImage) {
        require(image.bytes > 0)
        val expected = image.expectedDigest()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var remaining = image.bytes
        var previous = -1
        while (remaining > 0) {
            cancel()
            val limit = minOf(buffer.size.toLong(), remaining).toInt()
            val read = source.read(buffer, 0, limit)
            check(read in 1..limit) { "Image download stopped before the expected size" }
            digest.update(buffer, 0, read)
            sink.write(buffer, 0, read)
            remaining -= read
            val percent = (100.0 * (image.bytes - remaining) / image.bytes).toInt()
            if (percent != previous) {
                previous = percent
                progress("Downloading ${image.name}: $percent%")
            }
        }
        cancel()
        check(source.read() == -1 && MessageDigest.isEqual(expected, digest.digest())) {
            "Image verification failed. Nothing was installed. Retry the download."
        }
    }
}
