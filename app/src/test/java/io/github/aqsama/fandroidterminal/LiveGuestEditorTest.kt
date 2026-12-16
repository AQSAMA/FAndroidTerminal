// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.ReadOnlyGuestFiles
import org.junit.Assert.*
import org.junit.Test

class LiveGuestEditorTest {
    private val guest = "bbb2cdff-0f34-490c-ad1b-ee95f9f4eabc"

    @Test fun launchesKnownEditorWithOneLiteralPathAndNoShell() {
        val path = "/root/quote' " + '$' + "(printf nope) * [a]"
        for (editor in LiveGuestEditor.entries) {
            val request = editor.launcher(guest, "Edit in terminal", path)
            assertEquals(guest, request.environmentId)
            assertEquals("/", request.directory)
            assertEquals(editor.executable, request.arguments.first())
            assertEquals(path, request.arguments.last())
            assertTrue(request.arguments.dropLast(1).none { path in it })
            assertEquals(1, request.arguments.count { it == path })
        }
        val vim = LiveGuestEditor.Vim.launcher(guest, "Edit in terminal", path).arguments
        assertEquals(listOf("-u", "NONE", "-i", "NONE", "-n", "--noplugin", "--cmd", "set nomodeline", "--"),
            vim.drop(1).dropLast(1))
        val busyBox = LiveGuestEditor.BusyBox.launcher(guest, "Edit in terminal", path)
        assertEquals(listOf("/bin/busybox", "vi", path), busyBox.arguments)
    }

    @Test fun requiresAConcreteAbsoluteFileAndKnownEditor() {
        for (path in listOf("hello", "-", "/", "/root//file", "/root/../file", "/root/./file", "/root/f\nile")) {
            assertThrows(IllegalArgumentException::class.java) { LiveGuestEditor.Nano.launcher(guest, "Edit", path) }
        }
        val directory = ReadOnlyGuestFiles.Directory(listOf(
            ReadOnlyGuestFiles.Entry("nano", true, 0),
            ReadOnlyGuestFiles.Entry("vim.basic", false, 4096),
            ReadOnlyGuestFiles.Entry("unknown-tool", false, 8192),
        ))
        assertEquals(LiveGuestEditor.VimBasic, LiveGuestEditor.findIn("/usr/bin", directory))
        assertNull(LiveGuestEditor.findIn("/root", directory))
        assertNull(LiveGuestEditor.findIn("/usr/bin", ReadOnlyGuestFiles.Directory(listOf(ReadOnlyGuestFiles.Entry("vi", false, 8)))))
        assertNull(LiveGuestEditor.findIn("/usr/bin", null))
    }
}
