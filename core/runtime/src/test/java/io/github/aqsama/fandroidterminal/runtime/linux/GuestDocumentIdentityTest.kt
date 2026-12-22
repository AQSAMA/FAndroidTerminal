// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class GuestDocumentIdentityTest {
    @Test fun directConstructionAndCopiesCannotBypassPickerValidation() {
        val grant = GuestDocumentId("work", "/project")
        for (path in listOf("/project/../etc", "/project/.", "/project//x", "/project/", "project",
            "/project/\u0000", "/project/\n", "/" + "x".repeat(4096))) {
            assertThrows(IllegalArgumentException::class.java) { grant.copy(path = path) }
        }
        assertThrows(IllegalArgumentException::class.java) { GuestDocumentId("other:/project", "/") }
        for (env in listOf("", "bad.id", "x".repeat(37))) {
            assertThrows(IllegalArgumentException::class.java) { GuestDocumentId(env, "/") }
            assertThrows(IllegalArgumentException::class.java) { GuestDocumentId.parse("$env:/") }
        }
    }

    @Test fun canonicalAncestryIncludesSingleCharacterNamesAndLiteralColonOrDots() {
        val id = UUID.randomUUID().toString()
        val leaf = GuestDocumentId.parse("$id://a//b/.hidden/.../x:y/")
        val expected = listOf("/", "/a", "/a/b", "/a/b/.hidden", "/a/b/.hidden/...", leaf.path)
            .map { "$id:$it" }
        assertEquals("$id:/a/b/.hidden/.../x:y", leaf.id)
        for ((offset, parent) in expected.withIndex()) {
            assertEquals(expected.drop(offset), leaf.ancestry(GuestDocumentId.parse(parent)))
        }
    }
}
