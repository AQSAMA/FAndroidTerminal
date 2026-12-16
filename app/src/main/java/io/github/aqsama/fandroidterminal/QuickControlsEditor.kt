// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.terminal.TerminalScheme
import io.github.aqsama.fandroidterminal.terminal.TerminalSchemes
import kotlin.math.roundToInt

private data class Drop(val row: Int, val anchor: String?, val before: String?)

/** The editor and dock use the same physical left-to-right order, including in RTL locales. */
private fun dropAt(
    point: Offset, moving: String, layout: QuickKeyLayout, rows: Map<Int, Rect>, keys: Map<String, Rect>,
): Drop? {
    val row = rows.entries.firstOrNull { it.value.contains(point) }?.key ?: return null
    val candidates = layout.row(row).filterNot { it == moving }
    if (keys[moving]?.contains(point) == true) return null
    val nearest = candidates.filter { keys[it]?.isEmpty == false }
        .minByOrNull { (requireNotNull(keys[it]).center - point).getDistance() }
    val before = nearest?.let {
        val rect = requireNotNull(keys[it])
        if (point.y > rect.bottom || (point.y >= rect.top && point.x >= rect.center.x)) {
            candidates.getOrNull(candidates.indexOf(it) + 1)
        } else it
    }
    return Drop(row, nearest, before)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickControlsEditor(
    keys: List<String>,
    scheme: TerminalScheme = TerminalSchemes.default,
    fontId: String = "JetBrainsMono",
    change: (List<String>) -> Unit,
) {
    val layout = remember(keys) { QuickKeyLayout.parse(keys.joinToString(" ")) }
    val latest by rememberUpdatedState(layout)
    val publish by rememberUpdatedState(change)
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var destination by rememberSaveable { mutableIntStateOf(0) }
    var history by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var expected by rememberSaveable { mutableStateOf(layout.encode()) }
    val keyBounds = remember { mutableMapOf<String, Rect>() }
    val rowBounds = remember { mutableMapOf<Int, Rect>() }
    val haptic = LocalHapticFeedback.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    var dragging by remember { mutableStateOf<String?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grip by remember { mutableStateOf(Offset.Zero) }
    val drop = dragging?.let { dropAt(pointer, it, layout, rowBounds, keyBounds) }
    val titles = listOf(stringResource(R.string.keys_always), stringResource(R.string.keys_expanded))

    LaunchedEffect(layout) {
        if (layout.encode() != expected) {
            // A restored workspace is not an undo target for edits made before the restore.
            history = arrayListOf()
            expected = layout.encode()
            picked = null
        }
    }

    fun applyEdit(next: QuickKeyLayout, selection: String?, undo: Boolean = false) {
        if (next == latest) return
        history = ArrayList(if (undo) history.dropLast(1) else history.takeLast(11) + latest.encode())
        expected = next.encode()
        picked = selection
        selection?.let { next.rowOf(it) }?.let { destination = it }
        publish(next.tokens)
    }

    fun dragGesture(name: String) = Modifier.pointerInput(name, layout) {
        detectDragGesturesAfterLongPress(
            onDragStart = { position ->
                grip = position
                pointer = (keyBounds[name]?.topLeft ?: Offset.Zero) + position
                dragging = name
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            },
            onDrag = { event, delta -> event.consume(); pointer += delta },
            onDragCancel = { dragging = null },
            onDragEnd = {
                val target = dropAt(pointer, name, latest, rowBounds, keyBounds)
                dragging = null
                if (target != null && latest.rowOf(name) != null) {
                    applyEdit(latest.move(name, target.row, target.before), name)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            },
        )
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.quick_live_preview), Modifier.padding(horizontal = 16.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        var keyboardSample by rememberSaveable { mutableStateOf(false) }
        val sampleActions = DockActions({}, {}, {}, {}, {}, toggleKeyboard = { keyboardSample = !keyboardSample },
            imeVisible = keyboardSample)
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
                TerminalPreview(scheme, fontId, 12, Modifier.fillMaxWidth(), edgeToEdge = true)
                val modifiers = remember(layout) { TerminalModifiers() }
                TerminalKeyControls(layout, true, modifiers, actions = sampleActions, haptics = false,
                    send = { modifiers.clearTransients() })
            }
        }
        Text(stringResource(R.string.boundary_dock_preview), Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).onGloballyPositioned { origin = it.positionInRoot() }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.quick_drag_help), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.quick_keys_summary, layout.always.size, layout.expanded.size),
                        Modifier.padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelLarge)
                    TextButton(enabled = history.isNotEmpty() && expected == layout.encode(), onClick = {
                        history.lastOrNull()?.let { applyEdit(QuickKeyLayout.parse(it), null, undo = true) }
                    }) { Text(stringResource(R.string.boundary_key_restore)) }
                }
                Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (index in 0..1) {
                        val row = layout.row(index)
                        val active = destination == index
                        val color by animateColorAsState(
                            if (drop?.row == index) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow, label = "Key drop row")
                        Surface(modifier = Modifier.fillMaxWidth().onGloballyPositioned { rowBounds[index] = it.boundsInRoot() },
                            shape = MaterialTheme.shapes.large, color = color,
                            border = if (active) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null) {
                            Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(active, role = Role.RadioButton) {
                                    destination = index
                                    picked = null
                                }, verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(active, onClick = null)
                                    Text(titles[index], Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleSmall)
                                }
                                if (row.isEmpty()) Text(stringResource(R.string.settings_no_keys), Modifier.padding(8.dp))
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        row.forEachIndexed { position, name -> key(name) {
                                            val selected = picked == name
                                            val earlier = stringResource(R.string.move_key_up, name)
                                            val later = stringResource(R.string.move_key_down, name)
                                            val move = stringResource(R.string.keys_move_other_row)
                                            val remove = stringResource(R.string.remove_key)
                                            val description = stringResource(R.string.boundary_key_position, name, position + 1, row.size)
                                            FilterChip(selected = selected, onClick = {
                                                destination = index
                                                picked = if (selected) null else name
                                            }, modifier = Modifier.heightIn(min = 48.dp)
                                                .onGloballyPositioned { keyBounds[name] = it.boundsInRoot() }
                                                .graphicsLayer { alpha = if (dragging == name) .35f else 1f }
                                                .then(dragGesture(name))
                                                .semantics {
                                                    contentDescription = description
                                                    customActions = buildList {
                                                        if (position > 0) add(CustomAccessibilityAction(earlier) {
                                                            applyEdit(layout.shift(name, -1), name); true
                                                        })
                                                        if (position < row.lastIndex) add(CustomAccessibilityAction(later) {
                                                            applyEdit(layout.shift(name, 1), name); true
                                                        })
                                                        add(CustomAccessibilityAction(move) {
                                                            applyEdit(layout.move(name, 1 - index), name); true
                                                        })
                                                        add(CustomAccessibilityAction(remove) { applyEdit(layout.remove(name), null); true })
                                                    }
                                                },
                                                border = if (drop?.anchor == name) BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                                    else FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
                                                leadingIcon = { Icon(painterResource(R.drawable.ic_drag_handle), null, Modifier.size(16.dp)) },
                                                label = { Text(name) })
                                        } }
                                    }
                                }
                                picked?.takeIf { it in row }?.let { name ->
                                    val at = row.indexOf(name)
                                    Text(stringResource(R.string.boundary_key_position, ltr(name), at + 1, row.size),
                                        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(enabled = at > 0, onClick = { applyEdit(layout.shift(name, -1), name) }) {
                                            Text(stringResource(R.string.key_previous))
                                        }
                                        OutlinedButton(enabled = at < row.lastIndex, onClick = { applyEdit(layout.shift(name, 1), name) }) {
                                            Text(stringResource(R.string.key_next))
                                        }
                                        TextButton({ applyEdit(layout.move(name, 1 - index), name) }) { Text(stringResource(R.string.keys_move_other_row)) }
                                        TextButton({ applyEdit(layout.remove(name), null) }) {
                                            Text(stringResource(R.string.remove_key), color = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Text(stringResource(R.string.keys_available_for, titles[destination]), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall)
                if (layout.size == QuickKeyLayout.LIMIT) Text(stringResource(R.string.boundary_key_limit),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    layout.available.forEach { name ->
                        val add = stringResource(R.string.boundary_key_add, ltr(name), titles[destination])
                        SuggestionChip(modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = add },
                            enabled = layout.size < QuickKeyLayout.LIMIT,
                            onClick = { applyEdit(layout.move(name, destination), name) }, label = { Text(name) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { applyEdit(QuickKeyLayout.parse(QuickKeyLayout.TERMUX), null) }) {
                        Text(stringResource(R.string.keys_termux_preset))
                    }
                    TextButton(onClick = { applyEdit(QuickKeyLayout.parse(QuickKeyLayout.DEFAULT), null) }) {
                        Text(stringResource(R.string.settings_reset_keys))
                    }
                }
            }
            dragging?.let { name ->
                val at = pointer - grip - origin
                Surface(modifier = Modifier.align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }.clearAndSetSemantics {},
                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer,
                    shadowElevation = 8.dp) {
                    Text(name, Modifier.padding(14.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}
