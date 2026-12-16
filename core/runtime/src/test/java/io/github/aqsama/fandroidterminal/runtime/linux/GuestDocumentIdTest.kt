// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime.linux

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class GuestDocumentIdTest {
    @get:Rule val work = RuntimeWorkspace()

    @Test fun browserCanonicalizesDotSegmentsBeforeCreatingADocumentId() {
        val root = work.guestRoot
        listOf("root", "tmp").forEach { root.resolve(it).mkdir() }
        val guest = GuestFiles(root)
        for ((raw, expected) in mapOf("/root/./" to "/root", "/root/../tmp//" to "/tmp")) {
            val canonical = guest.canonicalPath(raw)
            assertEquals(expected, canonical)
            assertEquals(listOf("one:/", "one:$expected"), GuestDocumentId.parse("one:$canonical").ancestry())
        }
        assertThrows(IllegalArgumentException::class.java) { guest.canonicalPath("/root/../../outside") }
    }

    @Test fun ancestryAtEveryPossibleGrantIsExactlyTheSuffixStartingAtThatGrant() {
        val examples = mapOf(
            "one:/" to listOf("one:/"),
            "one:/root/project/read me.txt" to listOf("one:/", "one:/root", "one:/root/project", "one:/root/project/read me.txt"),
            "instance://root/projects//share/doc:2026.txt/" to listOf(
                "instance:/", "instance:/root", "instance:/root/projects",
                "instance:/root/projects/share", "instance:/root/projects/share/doc:2026.txt",
            ),
        )
        for ((raw, chain) in examples) {
            val leaf = GuestDocumentId.parse(raw)
            assertEquals(chain.last(), leaf.id)
            assertEquals(chain, leaf.ancestry())
            for ((i, anchor) in chain.withIndex()) {
                val parent = GuestDocumentId.parse(anchor)
                assertEquals(chain.drop(i), leaf.ancestry(parent))
                if (leaf != parent) assertThrows(IllegalArgumentException::class.java) { parent.ancestry(leaf) }
            }
        }
    }

    @Test fun treeGrantsCannotCrossInstancesOrPartialComponentBoundaries() {
        val leaf = GuestDocumentId.parse("one:/root/project/read me.txt")
        for (anchor in listOf("two:/root", "one:/etc", "one:/root/project-other", "one:/root/proj")) {
            assertThrows(anchor, IllegalArgumentException::class.java) { leaf.ancestry(GuestDocumentId.parse(anchor)) }
        }
    }

    @Test fun rawPathsMustAlreadyBeAbsoluteAndBoundedBeforeSlashNormalization() {
        val longest = "one:/" + "x".repeat(4095)
        assertEquals(longest, GuestDocumentId.parse(longest).id)
        for (raw in listOf("one:/root/../etc", "one:/./", "one:/root/\u0000bad", "one:/a\nb",
            "one:relative", ":/", "bad.id:/root", longest + "/")) {
            assertThrows(IllegalArgumentException::class.java) { GuestDocumentId.parse(raw) }
        }
    }
}
