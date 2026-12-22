// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class PanelIntentTest {
    @Test fun dragStartsRespectDirectionAndRejectDiagonalOrVerticalMovement() {
        assertEquals(PanelIntent.Wait, panelIntent(false, 5f, 5f, 6f))
        assertEquals(PanelIntent.Reject, panelIntent(false, -30f, 0f, 6f))
        assertEquals(PanelIntent.Claim, panelIntent(true, -30f, 0f, 6f))
        assertEquals(PanelIntent.Reject, panelIntent(true, 7f, 2f, 6f))
        assertEquals(PanelIntent.Reject, panelIntent(false, 11f, 6f, 6f))
        assertEquals(PanelIntent.Reject, panelIntent(false, 33f, 7f, 6f))
        assertEquals(PanelIntent.Claim, panelIntent(false, 13f, 6f, 6f))
    }

    @Test fun aLateGestureCannotUndoBackOrNavigation() {
        val state = SessionNavigatorState()
        state.beginDrag(false)
        state.target = .5f
        state.settle(false)
        state.finishDrag(true)
        assertEquals(0f, state.target)
        state.beginDrag(true)
        state.target = .05f
        state.finishDrag(false)
        assertEquals(1f, state.target)
    }
}
