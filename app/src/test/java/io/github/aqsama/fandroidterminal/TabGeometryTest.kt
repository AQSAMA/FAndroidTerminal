// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import io.github.aqsama.fandroidterminal.runtime.ExecutionMode
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout

class TabGeometryTest {
    private fun model(active: SessionListEntry, vararg others: SessionListEntry): StudioModel {
        val tabs = (listOf(active) + others).map { WorkspaceTab(it, "Guest", null, it.mode.identity) }
        return StudioModel(tabs.first(), tabs, emptyList(), null, true, false, null, null,
            false, Color.Black, Color.White)
    }

    private val active = SessionListEntry("live", "Shell", "d1", false, SessionStatus.Running)
    private val peer = active.copy(id = "peer")

    @Test fun excludedPeersNeverBecomeQuickSwitchTargets() {
        val excluded = arrayOf(peer.copy(archived = true), peer.copy(status = SessionStatus.Exited(0)),
            peer.copy(environmentId = "d2"), peer.copy(mode = ExecutionMode.Chroot), active)
        assertNull(model(active, *excluded).previousPeer(listOf("peer")))
        assertNull(model(active.copy(mode = ExecutionMode.Chroot), peer.copy(mode = ExecutionMode.Chroot))
            .previousPeer(emptyList()))
        assertNull(model(active, peer).copy(current = null).previousPeer(emptyList()))
    }

    @Test fun mostRecentEligiblePeerWinsEvenAfterCrossingGuests() {
        val recent = peer.copy(id = "recent")
        val other = peer.copy(environmentId = "u1", id = "another")
        val studio = model(active, peer, other, recent)
        assertSame(recent, studio.previousPeer(listOf("another", "recent", "peer")))
        assertSame(peer, studio.previousPeer(listOf("closed")))
        assertSame(peer, studio.previousPeer(listOf("recent", "peer").reversed()))
    }

    private val stock = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT)
    private val keyWidths = QuickKeyLayout.supported.associateWith { 44.dp }
    private val arrows = listOf("Left", "Up", "Down", "Right")

    @Test fun compactDockKeepsAllSevenKeysStableAcrossTypingHeightChanges() {
        for (width in listOf(320, 338, 360)) {
            val full = planDockRows(stock, width.dp, 640.dp, keyWidths, hasKeyboard = true)
            val typing = planDockRows(stock, width.dp, 320.dp, keyWidths, hasKeyboard = true)
            assertEquals(full, typing)
            assertEquals((width - 49).dp, full.primaryWidth)
            assertEquals(listOf("Esc", "Tab", "Ctrl") + arrows, full.primary)
            assertEquals(stock.expanded, full.expanded)
            assertEquals(listOf(full.primary), dockKeyPages(full.primary, full.primaryWidth, full.primaryWidths(keyWidths)))
            assertTrue(full.keyboardInExpanded)
            assertTrue(full.arrows.isEmpty())
        }
    }

    @Test fun largeFontDoesNotPushATerminalKeyOntoAnotherPage() {
        val large = keyWidths + mapOf("Ctrl" to 78.dp, "Esc" to 70.dp, "Tab" to 70.dp)
        val rows = planDockRows(stock, 320.dp, 300.dp, large, hasKeyboard = true)
        assertTrue(rows.compactStockKeys)
        assertEquals(stock.always, rows.primary)
        assertEquals(listOf(stock.always), dockKeyPages(rows.primary, rows.primaryWidth, rows.primaryWidths(large)))
    }

    @Test fun landscapeUsesFullRowAndKeepsKeyboardButtonPinned() {
        val rows = planDockRows(stock, 740.dp, 320.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always, rows.primary)
        assertEquals(stock.expanded, rows.expanded)
        assertFalse(rows.compactStockKeys)
        assertFalse(rows.keyboardInExpanded)
    }

    @Test fun narrowerThanTheSevenKeyBudgetNeverDropsConfiguredKeys() {
        val tall = planDockRows(stock, 295.dp, 640.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always.dropLast(4), tall.primary)
        assertEquals(arrows, tall.arrows)
        val short = planDockRows(stock, 295.dp, 300.dp, keyWidths, hasKeyboard = true)
        assertEquals(stock.always, dockKeyPages(short.primary, short.primaryWidth, keyWidths).flatten())
        assertEquals(stock.expanded, short.expanded)
        assertFalse(tall.keyboardInExpanded)
    }

    @Test fun customRowsAndHiddenShortcutsRemainReachableInOrder() {
        val custom = QuickKeyLayout.parse("Ctrl Home Up Left PgUp PgDn Alt :: Down Right Tab")
        val rows = planDockRows(custom, 320.dp, 320.dp, keyWidths, hasKeyboard = true)
        assertEquals(custom.always, rows.primary)
        assertEquals(custom.expanded, rows.expanded)
        assertFalse(rows.keyboardInExpanded)
        assertFalse(rows.compactStockKeys)
        assertEquals(custom.always, dockKeyPages(rows.primary, rows.primaryWidth, keyWidths).flatten())
    }

    @Test fun automaticFallbackHasNoCrossGuestOrProviderPath() {
        val linux = SessionScope("debian", ExecutionMode.PRoot)
        assertTrue(linux.admits("debian", ExecutionMode.PRoot))
        assertFalse(linux.admits("debian", ExecutionMode.Chroot))
        assertFalse(linux.admits("ubuntu", ExecutionMode.PRoot))
        val phone = SessionScope(null, ExecutionMode.Android)
        assertTrue(phone.admits(null, ExecutionMode.Android))
        assertFalse(phone.admits(null, ExecutionMode.Root))
        assertFalse(phone.admits(null, ExecutionMode.Shizuku))
        assertFalse(SessionScope(null, ExecutionMode.Root).admits(null, ExecutionMode.Root))
    }
}
