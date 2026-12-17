// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.VTermKey

/** A per-session chord. Only consecutive taps of the same armed modifier can lock it. */
internal class TerminalModifiers(private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L }) : ModifierManager {
    enum class KeyState { Off, Armed, Locked }

    var ctrl by mutableStateOf(KeyState.Off)
        private set
    var alt by mutableStateOf(KeyState.Off)
        private set
    private var pending: String? = null
    private var armedAt = 0L

    fun state(name: String): KeyState? = when (name) {
        "Ctrl" -> ctrl
        "Alt" -> alt
        else -> null
    }

    fun tap(name: String) {
        val current = state(name) ?: return
        val now = nowMillis()
        val next = when (current) {
            KeyState.Off -> KeyState.Armed
            KeyState.Armed -> if (pending == name && now - armedAt in 0L until 400L) KeyState.Locked else KeyState.Off
            KeyState.Locked -> KeyState.Off
        }
        set(name, next)
        if (next == KeyState.Armed) {
            pending = name
            armedAt = now
        }
    }

    // Accessibility services must not need a second activation within 400 ms.
    fun set(name: String, value: KeyState) {
        when (name) {
            "Ctrl" -> ctrl = value
            "Alt" -> alt = value
            else -> return
        }
        pending = null
    }

    override fun isCtrlActive() = ctrl != KeyState.Off
    override fun isAltActive() = alt != KeyState.Off
    override fun isShiftActive() = false
    fun mask(): Int = (if (isAltActive()) 2 else 0) or (if (isCtrlActive()) 4 else 0)

    override fun clearTransients() {
        pending = null
        if (ctrl == KeyState.Armed) ctrl = KeyState.Off
        if (alt == KeyState.Armed) alt = KeyState.Off
    }

    fun disarm() {
        pending = null
        ctrl = KeyState.Off
        alt = KeyState.Off
    }
}

internal data class DockArrow(val code: Int, val icon: Int, val title: Int)
internal val dockArrows = mapOf(
    "Left" to DockArrow(VTermKey.LEFT, R.drawable.ic_key_left, R.string.key_arrow_left),
    "Up" to DockArrow(VTermKey.UP, R.drawable.ic_key_up, R.string.key_arrow_up),
    "Down" to DockArrow(VTermKey.DOWN, R.drawable.ic_key_down, R.string.key_arrow_down),
    "Right" to DockArrow(VTermKey.RIGHT, R.drawable.ic_key_right, R.string.key_arrow_right),
)

internal fun quickKeyCode(label: String): Int? = when (label) {
    "Esc" -> VTermKey.ESCAPE
    "Tab" -> VTermKey.TAB
    "Home" -> VTermKey.HOME
    "End" -> VTermKey.END
    "PgUp" -> VTermKey.PAGEUP
    "PgDn" -> VTermKey.PAGEDOWN
    "Insert" -> VTermKey.INS
    "Delete" -> VTermKey.DEL
    else -> dockArrows[label]?.code
}

internal val dockTarget = 48.dp
internal val dockRule = 1.dp
private val stockKeys = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT).always
private val denseMinimum = 38.dp

internal fun List<String>.dockWidth(widths: Map<String, Dp>) =
    fold(0.dp) { total, key -> total + widths.getValue(key) }

internal data class DockRows(
    val primary: List<String>,
    val arrows: List<String>,
    val expanded: List<String>,
    val primaryWidth: Dp,
    val keyboardInExpanded: Boolean,
    val compactStockKeys: Boolean,
) {
    fun primaryWidths(measured: Map<String, Dp>): Map<String, Dp> =
        if (compactStockKeys) primary.associateWith { denseMinimum } else measured

    /** Borrow the leading secondary keys only in a spacious, collapsed dock. */
    fun visiblePrimary(widths: Map<String, Dp>, wide: Boolean, open: Boolean): List<String> {
        if (open || !wide || compactStockKeys || arrows.isNotEmpty() || primary.isEmpty()) return primary
        var remaining = primaryWidth - primary.dockWidth(widths)
        return primary + expanded.takeWhile { key ->
            remaining -= widths.getValue(key)
            remaining >= 0.dp
        }
    }
}

internal fun planDockRows(
    layout: QuickKeyLayout, width: Dp, height: Dp, widths: Map<String, Dp>, hasKeyboard: Boolean,
): DockRows {
    val keys = layout.always
    val withDisclosure = (width - dockTarget - dockRule).coerceAtLeast(0.dp)
    val stockFits = keys == stockKeys && withDisclosure >= denseMinimum * stockKeys.size
    // Use the whole primary strip on a compact phone. Leave the keyboard toggle in
    // place when it already fits at the historic seven-key (44 dp per key) budget.
    val moveToggle = hasKeyboard && stockFits && withDisclosure - dockTarget < 44.dp * stockKeys.size
    val keyboard = if (hasKeyboard && !moveToggle) dockTarget else 0.dp
    val available = (withDisclosure - keyboard).coerceAtLeast(0.dp)
    val overflow = keys.dockWidth(widths) > available
    val split = overflow && !stockFits && height >= 400.dp && keys.size > 4 &&
        keys.takeLast(4).toSet() == dockArrows.keys
    val cut = if (split) keys.size - 4 else keys.size
    return DockRows(
        primary = keys.take(cut), arrows = keys.drop(cut), expanded = layout.expanded,
        primaryWidth = available, keyboardInExpanded = moveToggle, compactStockKeys = overflow && stockFits,
    )
}

/** Reserve the pager once. A single oversize label still gets its own reachable page. */
internal fun dockKeyPages(row: List<String>, width: Dp, widths: Map<String, Dp>): List<List<String>> {
    if (row.size < 2 || row.dockWidth(widths) <= width) return listOf(row)
    val budget = (width - dockTarget).coerceAtLeast(0.dp)
    return buildList {
        var start = 0
        while (start < row.size) {
            var end = start
            var left = budget
            do {
                left -= widths.getValue(row[end++])
            } while (end < row.size && left >= widths.getValue(row[end]))
            add(row.subList(start, end).toList())
            start = end
        }
    }
}
