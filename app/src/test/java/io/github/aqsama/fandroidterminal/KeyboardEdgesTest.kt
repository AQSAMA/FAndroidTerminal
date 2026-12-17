// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardEdgesTest {
    @Test fun consumesOneBackButDoesNotRetireANewerTap() {
        val edges = KeyboardEdges()
        assertFalse(edges.dismissed(true, true, true, 1))
        assertTrue(edges.dismissed(true, false, true, 1))
        assertFalse(edges.dismissed(true, false, true, 1))
        assertFalse(edges.dismissed(true, true, true, 2))
        assertFalse(edges.dismissed(true, false, true, 3))
        assertFalse(edges.dismissed(true, true, true, 3))
        assertTrue(edges.dismissed(true, false, true, 3))
    }

    @Test fun focusLossIsNotBackAndAnotherOwnerGetsNoStaleDismissal() {
        val edges = KeyboardEdges()
        assertFalse(edges.dismissed(true, true, true, 2))
        assertFalse(edges.dismissed(true, false, false, 2))
        assertFalse(edges.dismissed(true, true, true, 2))
        assertTrue(edges.dismissed(false, true, false, 2))
        assertFalse(edges.dismissed(true, false, true, 2))
        assertFalse(KeyboardEdges().dismissed(true, false, true, 2))
    }
}
