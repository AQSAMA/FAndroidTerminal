// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.SYNC
import java.nio.file.StandardOpenOption.WRITE

/** All public callers get a verified network source. The optional package-private
 * fixture supplies synthetic tar files for extraction and interrupted-install tests. */
class LinuxInstaller internal constructor(
    private val files: EnvironmentFiles,
    private val cancelled: () -> Unit,
    private val progress: (String) -> Unit,
    private val acquire: ((File) -> Unit)?,
) {
    constructor(files: EnvironmentFiles, cancelled: () -> Unit, progress: (String) -> Unit) :
        this(files, cancelled, progress, null)

    private val source = VerifiedImageSource(cancelled, progress)

    fun install(environment: LinuxEnvironment, configure: (File) -> Unit, probe: (File) -> Unit) {
        val image = LinuxImages.forInstall(environment)
        val target = files.root(environment.id).toPath()
        val base = files.instance(environment.id)
        val staging = base.resolve("staging")
        val archive = base.resolve("download.part").toPath()
        fun ensureFresh() = check(Files.notExists(target, NOFOLLOW_LINKS)) {
            "An installed rootfs already exists. It has been preserved."
        }
        fun stage(label: String, work: (File) -> Unit) {
            cancelled()
            check(Files.isDirectory(staging.toPath(), NOFOLLOW_LINKS)) { "Missing installation staging tree" }
            progress(label)
            work(staging)
        }

        ensureFresh()
        cancelled()
        try {
            EnvironmentFiles.deleteStaging(staging)
            Files.deleteIfExists(archive)
            check(base.usableSpace > image.minimumFreeMiB * 1_048_576L) {
                "Free at least ${image.minimumFreeMiB} MiB of internal storage and retry"
            }
            Files.createDirectory(staging.toPath())
            if (acquire != null) acquire.invoke(archive.toFile()) else source.fetch(archive, image)
            stage("Extracting ${image.name}…") { folder ->
                check(Files.isRegularFile(archive, NOFOLLOW_LINKS)) { "Missing image archive" }
                SafeTarExtractor(checkCancelled = cancelled).extract(archive.toFile(), folder, image.format)
                Files.delete(archive)
            }
            stage("Configuring DNS, certificates and storage…", configure)
            stage("Checking the guest runtime…", probe)
            cancelled()
            val folder = staging.toPath()
            check(Files.isDirectory(folder, NOFOLLOW_LINKS)) { "Missing installation staging tree" }
            // The marker travels with the verified tree across metadata-write interruptions.
            Files.write(folder.resolve(".fandroid-ready"), (image.imageId + "\n").toByteArray(), CREATE_NEW, WRITE, SYNC)
            cancelled()
            ensureFresh()
            Files.move(folder, target, ATOMIC_MOVE)
        } finally {
            try { Files.deleteIfExists(archive) } finally { EnvironmentFiles.deleteStaging(staging) }
        }
    }

    internal fun copyVerified(input: InputStream, output: OutputStream, image: LinuxImage) =
        source.verify(input, output, image)
}

/** Preserve legacy source clients while installing from a distribution catalog. */
typealias DebianInstaller = LinuxInstaller
