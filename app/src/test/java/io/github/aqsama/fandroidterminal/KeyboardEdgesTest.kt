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

    @org.junit.Test fun onlyOneMatchingBackPairCanDispatchOnTheActiveSurface() {
        val gate = HardwareNavigation()
        var calls = 0
        fun key(action: Int, device: Int = 1, enabled: Boolean = true, cancelled: Boolean = false,
            repeat: Int = 0) = gate.back(action, repeat, device, cancelled, enabled) { calls++ }
        org.junit.Assert.assertFalse(key(0, enabled = false))
        org.junit.Assert.assertFalse(key(1))
        org.junit.Assert.assertTrue(key(0))
        org.junit.Assert.assertTrue(key(0, repeat = 1))
        org.junit.Assert.assertFalse(key(1, device = 2))
        org.junit.Assert.assertTrue(key(1, cancelled = true))
        org.junit.Assert.assertEquals(0, calls)
        key(0)
        org.junit.Assert.assertTrue(key(1, enabled = false))
        org.junit.Assert.assertEquals(0, calls)
        key(0)
        org.junit.Assert.assertTrue(key(1))
        org.junit.Assert.assertFalse(key(1))
        org.junit.Assert.assertEquals(1, calls)
    }
}
