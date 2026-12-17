// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ImageSourceTest {
    @Test fun everyHopRequiresThePinnedDistributionAndOrigin() {
        val policy = ImageOrigins(DebianImage.url)
        val start = policy.source()
        val signed = policy.next(start, "https://release-assets.githubusercontent.com/file?proof=example")
        assertEquals("release-assets.githubusercontent.com", signed.host)
        assertEquals("/other", policy.next(signed, "/other").path)
        for (destination in listOf(null, "", "http://github.com/archive", "https://unrelated.example/",
            "//github.com.example/", "//github.com:9443/", "https://fake@github.com/",
            "https://cdimage.ubuntu.com/file", "#fragment")) {
            assertThrows(IllegalStateException::class.java) { policy.next(signed, destination) }
        }
        for (image in LinuxImages.all) assertEquals(image.url, ImageOrigins(image.url).source().toString())
    }

    @Test fun noMoreThanOneOverflowByteIsReadAndNothingBeyondBudgetIsWritten() {
        val data = "abc".toByteArray()
        val image = LinuxImages.all.first().copy(bytes = 3L,
            sha256 = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) })
        val sink = ByteArrayOutputStream()
        val source = "abc-more-data".byteInputStream()
        val transport = VerifiedImageSource({}, {})
        assertThrows(IllegalStateException::class.java) { transport.verify(source, sink, image) }
        assertArrayEquals(data, sink.toByteArray())
        assertEquals("more-data", source.readBytes().decodeToString())
        val stalled = object : InputStream() {
            override fun read() = -1
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(IllegalStateException::class.java) { transport.verify(stalled, sink, image) }
    }
}
