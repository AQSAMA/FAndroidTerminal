// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class PathArgumentTest {
    @Test fun quotedLiteralNeverAddsAnEnter() {
        assertEquals("'/a b/it'\\''s here'", InputReview.guestArgument("/a b/it's here"))
        assertEquals("'/ملف/HTTP; & *'", InputReview.guestArgument("/ملف/HTTP; & *"))
    }

    @Test fun noControlSequencesTraversalOrAmbiguousRendering() {
        for (raw in listOf("../file", "/../file", "/x//y", "/a\nb", "/a\rb", "/\u001b", "/b\u202e", "/a\u2067b", "/" + "'".repeat(3000))) {
            assertNull(InputReview.guestArgument(raw))
        }
    }
}
