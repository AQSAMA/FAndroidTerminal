// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** Only an unpublished staging tree is ever modified. Promotion follows a real guest probe. */
class LinuxInstaller(
    private val files: EnvironmentFiles,
    private val cancelled: () -> Unit,
    private val progress: (String) -> Unit,
    private val acquire: ((File) -> Unit)? = null,
) {
    fun install(environment: LinuxEnvironment, configure: (File) -> Unit, probe: (File) -> Unit) {
        val image = LinuxImages.forInstall(environment)
        val instance = files.instance(environment.id)
        val staging = File(instance, "staging")
        val archive = File(instance, "download.part")
        val root = files.root(environment.id).toPath()
        check(Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) { "An installed rootfs already exists. It has been preserved." }
        try {
            cancelled()
            EnvironmentFiles.deleteStaging(staging)
            Files.deleteIfExists(archive.toPath())
            check(instance.usableSpace > image.minimumFreeMiB.toLong() * 1024 * 1024) {
                "Free at least ${image.minimumFreeMiB} MiB of internal storage and retry"
            }
            Files.createDirectory(staging.toPath())
            if (acquire == null) download(archive, image) else acquire.invoke(archive)
            cancelled()
            progress("Extracting ${image.name}…")
            SafeTarExtractor(checkCancelled = cancelled).extract(archive, staging, image.format)
            Files.delete(archive.toPath())
            cancelled()
            progress("Configuring DNS, certificates and storage…")
            configure(staging)
            cancelled()
            progress("Checking the guest runtime…")
            probe(staging)
            cancelled()
            // This marker and the tree move as one, even if the separate record update fails.
            Files.write(staging.toPath().resolve(".fandroid-ready"), (image.imageId + "\n").toByteArray(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
            cancelled()
            check(Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) { "An installed rootfs already exists. It has been preserved." }
            Files.move(staging.toPath(), root, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            archive.delete()
            EnvironmentFiles.deleteStaging(staging)
        }
    }

    private fun download(target: File, image: LinuxImage) {
        progress("Downloading ${image.name} (${(image.bytes + 1048575) / 1048576} MiB)…")
        var url = URL(image.url)
        // Validate each hop before connecting. Release downloads may redirect to a CDN.
        repeat(6) {
            cancelled()
            check(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null) { "Invalid image download URL" }
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 20_000
                connection.readTimeout = 5_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: error("Missing image redirect URL")
                        url = URL(url, location)
                    }
                    200 -> {
                        val length = connection.contentLengthLong
                        check(length < 0 || length == image.bytes) { "Image length does not match the catalog" }
                        connection.inputStream.use { input ->
                            Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW).use { output ->
                                copyVerified(input, output, image)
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

    internal fun copyVerified(input: InputStream, output: OutputStream, image: LinuxImage) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var total = 0L
        var reported = -1
        while (true) {
            cancelled()
            val count = input.read(buffer)
            if (count < 0) break
            check(count != 0 && count <= image.bytes - total) { "Image exceeds its verified size or download stalled" }
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            total += count
            val percent = (total * 100 / image.bytes).toInt()
            if (percent != reported) {
                reported = percent
                progress("Downloading ${image.name}: $percent%")
            }
        }
        check(total == image.bytes && MessageDigest.isEqual(digest.digest(), image.expectedDigest())) {
            "Image verification failed. Nothing was installed. Retry the download."
        }
    }
}

/** Source compatibility for existing callers/tests. New installations use the distribution catalog. */
typealias DebianInstaller = LinuxInstaller
