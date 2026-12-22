// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.runtime.linux.GuestFiles
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GuestFilesActionsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun guestPathsCannotHideAConfirmationOrReverseAnExtension() {
        assertEquals("/ملف/😀.txt", draftDisplayPath("/ملف/😀.txt"))
        assertEquals("name⟨U+202E⟩xt.no⟨U+2069⟩", draftDisplayPath("name\u202Ext.no\u2069"))
        assertEquals("one⟨U+000A⟩two", draftDisplayPath("one\ntwo"))
    }

    @Test fun projectHandoffKeepsTheObservedFolderLiteralWithoutFollowingAliasesOrFallbacks() {
        val files = GuestFiles(temp.root)
        val path = "/مشروع 'a'; echo not-a-command"
        temp.newFolder(path.drop(1))
        Files.createSymbolicLink(temp.root.toPath().resolve("alias"), Paths.get(path.drop(1)))
        assertTrue(files.list("/alias").isEmpty())
        assertNull(observedProjectFolder("/alias", files.canonicalPath("/alias")))
        assertEquals(path, observedProjectFolder(path, files.canonicalPath(path)))
        assertEquals("/", observedProjectFolder("/", files.canonicalPath("/")))
        for (bad in listOf("relative", "", "/a//b", "/./b", "/a/..", "/a/", "/a\nb", "/a\u202Eb",
                "/a\u200Fb", "/b\uD800", "/" + "é".repeat(128), ("/" + "a".repeat(255)).repeat(16))) {
            assertNull(observedProjectFolder(bad, bad))
        }
    }

    @Test fun conflictAndMissingOriginalNeverEraseEditsOnDisk() {
        val files = GuestFiles(temp.root)
        val target = temp.newFile("draft")
        target.writeText("outside edit")
        assertThrows(GuestFileChanged::class.java) { files.saveDraft("/draft", "/draft", "previous", "new") }
        assertEquals("outside edit", target.readText())
        assertTrue(target.delete())
        assertThrows(GuestFileChanged::class.java) { files.saveDraft("/draft", "/draft", "previous", "new") }
        assertFalse(target.exists())
    }

    @Test fun retargetedLinkWithIdenticalTextIsNotAnAuthorizationToWrite() {
        val files = GuestFiles(temp.root)
        temp.newFile("old").writeText("same")
        temp.newFile("other").writeText("same")
        val link = Files.createSymbolicLink(temp.root.toPath().resolve("alias"), Paths.get("old"))
        val destination = files.canonicalPath("/alias")
        Files.delete(link)
        Files.createSymbolicLink(link, Paths.get("other"))
        assertThrows(GuestFileChanged::class.java) { files.saveDraft("/alias", destination, "same", "edit") }
        assertEquals("same", files.read("/other"))
        files.saveDraft("/alias", "/other", "same", "confirmed")
        assertEquals("confirmed", files.read("/other"))
        assertTrue(Files.isSymbolicLink(link))
    }

    @Test fun creationAndImportRefuseDanglingLinksAndAccidentalOverwrite() {
        val files = GuestFiles(temp.root)
        val dangling = Files.createSymbolicLink(temp.root.toPath().resolve("link"), Paths.get("absent"))
        assertThrows(GuestFileChanged::class.java) { files.putFile("/link", "draft".byteInputStream(), true) }
        assertFalse(Files.exists(dangling.parent.resolve("absent")))
        files.putFile("/copy", "first".byteInputStream())
        assertThrows(IllegalArgumentException::class.java) { files.putFile("/copy", "other".byteInputStream()) }
        assertEquals("first", files.read("/copy"))
        files.putFile("/copy", "confirmed".byteInputStream(), true)
        assertEquals("confirmed", files.read("/copy"))
    }

    @Test fun staleSelectionFailsBeforeDestructiveAction() {
        val files = GuestFiles(temp.root)
        val file = temp.newFile("selection")
        val selected = files.list("/").single()
        files.requireRow("/selection", selected)
        file.writeText("changed")
        assertThrows(GuestFileChanged::class.java) { files.requireRow("/selection", selected) }
    }

    @Test fun pagesRoundTripLineBreaksEmojiAndBoundaryEdits() {
        val text = "x".repeat(8191) + "😀" + "\r\n".repeat(2000) + "é".repeat(16384)
        val pages = draftPages(text)
        assertTrue(pages.size > 10)
        assertEquals(text, pages.joinToString("") { it.slice(text) })
        assertTrue(pages.none { it.slice(text).last().isHighSurrogate() || it.slice(text).endsWith("\r") })
        val page = pages[1]
        assertEquals(text.take(page.start) + "edit" + text.drop(page.end), page.replace(text, "edit"))
        assertEquals("new", draftPages("").single().replace("", "new"))
    }

    @Test fun filteringKeepsDirectoriesFirstAndHiddenFilesOptIn() {
        val entries = listOf(
            GuestFiles.Entry("App", true, false, 0, 1),
            GuestFiles.Entry(".app", false, false, 0, 4),
            GuestFiles.Entry("app.txt", false, false, 1, 2),
            GuestFiles.Entry("app.yml", false, false, 1, 3),
        )
        assertEquals(listOf("App", "app.yml", "app.txt"), guestRows(entries, "APP", false, true).map { it.name })
        assertEquals(entries, guestRows(entries, "", true, false))
        assertFalse(validGuestName("../app"))
        assertFalse(validGuestName(".."))
        assertFalse(validGuestName("⚙".repeat(100)))
        assertTrue(validGuestName("ملف.txt"))
    }

    @Test fun removingTheFirstCharacterOfAPageKeepsTheFocusedEditor() {
        val pages = listOf(DraftPage(0, 80), DraftPage(80, 160))
        org.junit.Assert.assertEquals(1, caretPage(pages, 1, 80))
        org.junit.Assert.assertEquals(0, caretPage(pages, 0, 80))
        org.junit.Assert.assertEquals(0, caretPage(pages, 1, 78))
        org.junit.Assert.assertEquals(1, caretPage(pages, 0, 81))
    }
}
