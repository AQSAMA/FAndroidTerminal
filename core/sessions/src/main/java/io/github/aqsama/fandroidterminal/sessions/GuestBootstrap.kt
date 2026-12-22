// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.linux.EnvironmentFiles
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxEnvironment
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxInstaller
import io.github.aqsama.fandroidterminal.runtime.linux.LinuxLaunch
import java.io.File
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Operates on the installer's unpublished root only. The installer owns promotion and cleanup. */
internal class GuestBootstrap(
    private val files: EnvironmentFiles,
    private val nativeDir: File,
    private val tools: () -> String,
) {
    fun install(guest: LinuxEnvironment, cancel: () -> Unit, report: (String) -> Unit) {
        LinuxInstaller(files, cancel, report).install(guest,
            configure = { root -> configure(root, guest, cancel) },
            probe = { root -> probe(root, guest, cancel) },
        )
    }

    private fun configure(root: File, guest: LinuxEnvironment, cancel: () -> Unit) {
        val base = root.canonicalFile.toPath()
        fun target(path: String): File {
            cancel()
            val file = File(root, path)
            check(file.canonicalFile.toPath().startsWith(base)) { "Unsafe guest configuration path" }
            return file
        }
        fun output(path: String): File {
            val file = target(path)
            val parent = checkNotNull(file.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            return file
        }
        for (path in listOf("tmp", "var/tmp", "root", "dev", "proc", "sys")) {
            val directory = target(path)
            check(directory.isDirectory || directory.mkdirs())
        }
        output("etc/resolv.conf").writeText("nameserver ${EnvironmentFiles.validateDns(guest.dns)}\n")
        output("usr/local/bin/fandroid-tools").apply {
            writeText(tools())
            setExecutable(true, false)
        }
        output("etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")
        if (guest.distribution != "alpine") {
            // Rootless dpkg cannot chown to apt's sandbox user. Run downloads as guest root.
            output("etc/apt/apt.conf.d/99fandroid").writeText("APT::Sandbox::User \"root\";\n")
            output("usr/sbin/policy-rc.d").apply {
                writeText("#!/bin/sh\nexit 101\n")
                setExecutable(true, false)
            }
        }
        // Stream Android's accepted roots without assembling a second full certificate bundle.
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val encoder = Base64.getMimeEncoder(64, byteArrayOf(10))
        output("etc/ssl/certs/ca-certificates.crt").bufferedWriter().use { writer ->
            var count = 0
            for (manager in factory.trustManagers.filterIsInstance<X509TrustManager>()) {
                for (certificate in manager.acceptedIssuers) {
                    cancel()
                    writer.append("-----BEGIN CERTIFICATE-----\n")
                    writer.append(encoder.encodeToString(certificate.encoded))
                    writer.append("\n-----END CERTIFICATE-----\n")
                    count++
                }
            }
            check(count > 0) { "Android trust store has no certificates" }
        }
    }

    private fun probe(root: File, guest: LinuxEnvironment, cancel: () -> Unit) {
        val instance = files.instance(guest.id)
        val architecture = if (guest.distribution == "alpine") {
            "test \"\$(apk --print-arch)\" = aarch64; test -x /sbin/apk; "
        } else {
            "test \"\$(dpkg --print-architecture)\" = arm64; test -x /usr/bin/apt-get; "
        }
        val checks = architecture +
            "test -s /etc/ssl/certs/ca-certificates.crt; test -s /etc/resolv.conf; " +
            "touch /root/.fandroid-probe /tmp/.fandroid-probe; rm /root/.fandroid-probe /tmp/.fandroid-probe"
        val spec = LinuxLaunch.specification(nativeDir, root, File(instance, "runtime-tmp"), guest,
            listOf("/bin/sh", "-ec", checks))
        val output = File(instance, "probe.txt")
        val builder = ProcessBuilder(spec.arguments).directory(File(spec.cwd))
            .redirectErrorStream(true).redirectOutput(output)
        builder.environment().apply { clear(); putAll(spec.environment) }
        cancel()
        val process = builder.start()
        try {
            val start = System.nanoTime()
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                cancel()
                check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(45) && output.length() < 65536) {
                    "Guest probe timed out. This phone may restrict PRoot tracing"
                }
            }
            cancel()
            check(process.exitValue() == 0) {
                // A fast failing process may have exited before the first size check.
                val message = output.bufferedReader().use { reader ->
                    val buffer = CharArray(2000)
                    String(buffer, 0, reader.read(buffer).coerceAtLeast(0))
                }
                "Guest probe failed (${process.exitValue()}): $message"
            }
        } finally {
            process.destroy()
            if (!process.waitFor(500, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            output.delete()
        }
    }
}
