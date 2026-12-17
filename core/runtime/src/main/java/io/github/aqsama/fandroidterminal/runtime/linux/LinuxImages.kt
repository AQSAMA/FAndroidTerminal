// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.net.URI

object DebianImage {
    const val id = "debian-13.7-20261005-arm64"
    const val url = "https://github.com/scarif-labs/horus/releases/download/rootfs-debian-13.7-20261005/debian-trixie-slim-13.7-arm64.tar.xz"
    const val sha256 = "c4a40504d8eddd7d47125d129296352d3758b1d0ce958bd517b44631aee74eb5"
    const val bytes = 17_386_584L
}

/** The catalog is trusted only after all pins have been checked, before the first download. */
data class LinuxImage(
    val distribution: String,
    val name: String,
    val version: String,
    val imageId: String,
    val url: String,
    val sha256: String,
    val bytes: Long,
    val format: ArchiveFormat,
    val shell: String,
    val packageManager: String,
    val minimumFreeMiB: Int,
) {
    internal fun expectedDigest(): ByteArray {
        require(sha256.length == 64 && sha256.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            "Invalid image digest"
        }
        return ByteArray(32) { i ->
            ((sha256[i * 2].digitToInt(16) shl 4) or sha256[i * 2 + 1].digitToInt(16)).toByte()
        }
    }

    internal fun verifyPin() {
        val source = URI.create(url)
        require(source.scheme == "https" && !source.host.isNullOrBlank() && source.userInfo == null &&
            source.query == null && source.fragment == null) { "Invalid image source" }
        val suffix = when (format) {
            ArchiveFormat.TAR_XZ -> ".tar.xz"
            ArchiveFormat.TAR_GZ -> ".tar.gz"
        }
        require(source.path.endsWith(suffix) && bytes > 0 && minimumFreeMiB * 1048576L >= bytes) {
            "Inconsistent archive settings for $imageId"
        }
        // The image ID is written as one marker line; releases must round-trip via environment records.
        require(identifier.matches(distribution) && identifier.matches(imageId) &&
            version.length <= 40 && identifier.matches(version)) { "Invalid Linux image identity" }
        require(shell.startsWith('/') && shell.length <= 4096 && shell.none(Char::isISOControl)) {
            "Invalid default guest shell"
        }
        expectedDigest()
    }

    private companion object {
        val identifier = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
    }
}

object LinuxImages {
    private val catalog = buildMap<String, LinuxImage> {
        val identities = mutableSetOf<String>()
        fun register(image: LinuxImage) {
            image.verifyPin()
            check(identities.add(image.imageId) && put(image.distribution, image) == null) {
                "Duplicate Linux distribution or image id"
            }
        }

        register(LinuxImage("debian", "Debian", "13.7", DebianImage.id, DebianImage.url, DebianImage.sha256,
            DebianImage.bytes, ArchiveFormat.TAR_XZ, "/bin/bash", "apt", 800))
        register(LinuxImage("ubuntu", "Ubuntu", "24.04.5", "ubuntu-base-24.04.5-arm64",
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2", 29936675L,
            ArchiveFormat.TAR_GZ, "/bin/bash", "apt", 800))
        register(LinuxImage("alpine", "Alpine", "3.22.8", "alpine-minirootfs-3.22.8-aarch64",
            "https://dl-cdn.alpinelinux.org/alpine/v3.22/releases/aarch64/alpine-minirootfs-3.22.8-aarch64.tar.gz",
            "36091efacd083c1cf5a8c837272530bff4fc72db1fbfdef559f52de0d890bca4", 3971704L,
            ArchiveFormat.TAR_GZ, "/bin/sh", "apk", 128))
    }

    val all: List<LinuxImage> = buildList { addAll(catalog.values) }

    fun get(id: String): LinuxImage = catalog[id]
        ?: throw IllegalArgumentException("Unsupported Linux distribution: $id")

    /** Existing environments can still be opened after a release leaves the installation catalog. */
    internal fun forInstall(environment: LinuxEnvironment): LinuxImage {
        val image = get(environment.distribution)
        require(environment.release == image.version) { "This installer requires ${image.name} ${image.version}" }
        return image
    }
}
