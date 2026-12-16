// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import io.github.aqsama.fandroidterminal.sessions.SessionStatus
import kotlinx.coroutines.launch
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.VTermKey

/** Ctrl/Alt from the dock: one tap arms the next key, a second quick tap locks it until tapped again. */
internal class TerminalModifiers : ModifierManager {
    var ctrl by mutableStateOf(KeyState.Off); var alt by mutableStateOf(KeyState.Off)
    enum class KeyState { Off, Armed, Locked }
    private var lastTap = 0L to ""
    fun tap(name: String) {
        val now = System.currentTimeMillis()
        val quick = lastTap.second == name && now - lastTap.first < 400
        lastTap = now to name
        fun next(current: KeyState) = when (current) { KeyState.Off -> KeyState.Armed; KeyState.Armed -> if (quick) KeyState.Locked else KeyState.Off; KeyState.Locked -> KeyState.Off }
        if (name == "Ctrl") ctrl = next(ctrl) else alt = next(alt)
    }
    override fun isCtrlActive() = ctrl != KeyState.Off
    override fun isAltActive() = alt != KeyState.Off
    override fun isShiftActive() = false
    override fun clearTransients() { if (ctrl == KeyState.Armed) ctrl = KeyState.Off; if (alt == KeyState.Armed) alt = KeyState.Off }
    fun disarm() {
        ctrl = KeyState.Off
        alt = KeyState.Off
        lastTap = 0L to ""
    }
    fun mask() = (if (isCtrlActive()) 4 else 0) or (if (isAltActive()) 2 else 0)
}

/** Actions the live dock offers next to the keys. The settings preview uses the same action slots but has no terminal attached. */
internal class DockActions(
    val paste: () -> Unit,
    val commands: () -> Unit,
    val compose: () -> Unit,
    val customize: () -> Unit,
    val textSize: () -> Unit,
    val toggleKeyboard: (() -> Unit)? = null,
    val imeVisible: Boolean = false,
    val menu: () -> Unit = {},
)

internal fun quickKeyCode(label: String): Int? = when (label) {
    "Esc" -> VTermKey.ESCAPE; "Tab" -> VTermKey.TAB
    "Up" -> VTermKey.UP; "Down" -> VTermKey.DOWN; "Left" -> VTermKey.LEFT; "Right" -> VTermKey.RIGHT
    "Home" -> VTermKey.HOME; "End" -> VTermKey.END; "PgUp" -> VTermKey.PAGEUP; "PgDn" -> VTermKey.PAGEDOWN
    "Insert" -> VTermKey.INS; "Delete" -> VTermKey.DEL
    else -> null
}


private val arrows = mapOf(
    "Up" to R.drawable.ic_key_up, "Down" to R.drawable.ic_key_down,
    "Left" to R.drawable.ic_key_left, "Right" to R.drawable.ic_key_right,
)
private val defaultRow = QuickKeyLayout.parse(QuickKeyLayout.DEFAULT).always

private val keySlot = 44.dp
private val compactStockSlot = 38.dp
private val control = 48.dp
private val line = 52.dp
private val divider = 1.dp

private fun List<String>.keyWidth(widths: Map<String, Dp>): Dp =
    fold(0.dp) { width, key -> width + widths.getValue(key) }

internal data class DockRows(
    val primary: List<String>,
    val arrows: List<String>,
    val expanded: List<String>,
    val primaryWidth: Dp,
    val keyboardInExpanded: Boolean,
    val compactStockKeys: Boolean,
) {
    fun primaryWidths(measured: Map<String, Dp>): Map<String, Dp> =
        if (compactStockKeys) measured + primary.associateWith { compactStockSlot } else measured
}

/** Physical key placement depends on width, not on whether the keyboard is shown. */
internal fun planDockRows(
    layout: QuickKeyLayout, width: Dp, height: Dp, widths: Map<String, Dp>,
    hasKeyboard: Boolean,
): DockRows {
    val stock = layout.always == defaultRow
    val reserveExpand = (width - divider - control).coerceAtLeast(0.dp)
    val reserveBoth = if (hasKeyboard) (reserveExpand - control).coerceAtLeast(0.dp) else reserveExpand
    val minCompact = compactStockSlot * defaultRow.size
    val regular = keySlot * defaultRow.size
    val keyboardInExpanded = stock && hasKeyboard && reserveBoth < regular && reserveExpand >= minCompact
    val available = if (keyboardInExpanded) reserveExpand else reserveBoth
    val total = layout.always.keyWidth(widths)
    val compact = stock && available >= minCompact && total > available
    val suffix = layout.always.takeLast(4)
    val split = !compact && height >= 400.dp && layout.always.size > 4 &&
        total > available && suffix.toSet() == arrows.keys
    return DockRows(
        if (split) layout.always.dropLast(4) else layout.always,
        if (split) suffix else emptyList(), layout.expanded, available, keyboardInExpanded, compact,
    )
}

/** If overflow needs a pager, account for its pinned button before placing the first key. */
internal fun dockKeyPages(row: List<String>, width: Dp, widths: Map<String, Dp>): List<List<String>> {
    if (row.isEmpty() || row.keyWidth(widths) <= width) return listOf(row)
    val usable = (width - control).coerceAtLeast(0.dp)
    return buildList {
        var page = mutableListOf<String>()
        var occupied = 0.dp
        for (name in row) {
            val keyWidth = widths.getValue(name)
            if (page.isNotEmpty() && occupied + keyWidth > usable) {
                add(page)
                page = mutableListOf()
                occupied = 0.dp
            }
            page.add(name)
            occupied += keyWidth
        }
        if (page.isNotEmpty()) add(page)
    }
}

@Composable
private fun DockDivider() = VerticalDivider(Modifier.height(20.dp), thickness = divider)

/** A physical key strip. Navigation and input actions stay pinned outside scrolling keys. */
@Composable
internal fun TerminalKeyControls(
    layout: QuickKeyLayout, enabled: Boolean, modifiers: TerminalModifiers,
    selection: SelectionController? = null, actions: DockActions? = null, haptics: Boolean = true,
    initiallyExpanded: Boolean = false, send: (String) -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val haptic = LocalHapticFeedback.current
    val press: (String) -> Unit = { label ->
        if (haptics) haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
        if (label == "Ctrl" || label == "Alt") modifiers.tap(label) else send(label)
    }
    val selecting = selection?.isSelectionActive == true
    val density = LocalDensity.current
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val measurer = rememberTextMeasurer(cacheSize = QuickKeyLayout.supported.size)
    val style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold, textDirection = TextDirection.Ltr)
    val widths = remember(measurer, density, style) {
        QuickKeyLayout.supported.associateWith { name ->
            if (name in arrows) keySlot else with(density) {
                (measurer.measure(name, style = style, maxLines = 1, softWrap = false).size.width.toDp() + 10.dp)
                    .coerceAtLeast(keySlot)
            }
        }
    }
    val primaryTitle = stringResource(R.string.keys_always)
    val expandedTitle = stringResource(R.string.keys_expanded)
    val actionsTitle = stringResource(R.string.boundary_dock_actions)
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val rows = planDockRows(layout, maxWidth, minOf(maxHeight, screenHeight), widths,
                    hasKeyboard = actions?.toggleKeyboard != null)
                val primaryWidths = rows.primaryWidths(widths)
                var spare = rows.primaryWidth - rows.primary.keyWidth(primaryWidths)
                val additional = if (!expanded && rows.arrows.isEmpty() && !rows.compactStockKeys && maxWidth >= 570.dp) {
                    layout.expanded.takeWhile {
                        spare -= widths.getValue(it)
                        spare >= 0.dp
                    }
                } else emptyList()
                val extraControls = if (rows.keyboardInExpanded) 4 else 3
                val compactActions = actions != null &&
                    rows.expanded.keyWidth(widths) > maxWidth - (control * extraControls + divider * 2)
                val keyboardLabel = stringResource(if (actions?.imeVisible == true) R.string.hide_keyboard else R.string.show_keyboard)
                Column(Modifier.fillMaxWidth()) {
                    // Expand away from the IME; learned positions on the primary row stay fixed.
                    AnimatedVisibility(expanded, enter = expandVertically(), exit = shrinkVertically()) {
                        Row(Modifier.fillMaxWidth().height(line).semantics {
                            if (actions != null) contentDescription = actionsTitle
                        }, verticalAlignment = Alignment.CenterVertically) {
                            if (actions != null && !compactActions) {
                                DockIcon(R.drawable.ic_paste, stringResource(R.string.paste_label), enabled, actions.paste)
                                DockIcon(R.drawable.ic_commands, stringResource(R.string.commands_title), true, actions.commands)
                                DockDivider()
                            }
                            KeyRow(rows.expanded, widths, expandedTitle, enabled, modifiers, press, Modifier.weight(1f))
                            if (actions != null) {
                                DockDivider()
                                if (rows.keyboardInExpanded) DockKeyboard(actions, enabled)
                                DockIcon(R.drawable.ic_more, stringResource(R.string.terminal_input_menu), true, actions.menu)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().height(line), verticalAlignment = Alignment.CenterVertically) {
                        AnimatedContent(selecting, Modifier.weight(1f), label = "dock row",
                            transitionSpec = { fadeIn() togetherWith fadeOut() }) { selectionBar ->
                            if (selectionBar && selection != null) SelectionBar(selection, actions, enabled)
                            else KeyRow(rows.primary + additional, primaryWidths, primaryTitle, enabled, modifiers, press,
                                denseStockKeys = rows.compactStockKeys)
                        }
                        DockDivider()
                        if (actions != null && !rows.keyboardInExpanded) DockKeyboard(actions, enabled)
                        val state = stringResource(if (expanded) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
                        IconButton({ expanded = !expanded }, Modifier.size(control).semantics {
                            stateDescription = state
                            val toggle = actions?.toggleKeyboard
                            if (rows.keyboardInExpanded && toggle != null && enabled && !expanded) {
                                customActions = listOf(CustomAccessibilityAction(keyboardLabel) { toggle(); true })
                            }
                        }) {
                            Icon(painterResource(if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up),
                                stringResource(if (expanded) R.string.hide_extra_keys else R.string.show_extra_keys))
                        }
                    }
                    if (rows.arrows.isNotEmpty() && !selecting) Box(Modifier.fillMaxWidth().height(line)) {
                        KeyRow(rows.arrows, widths, stringResource(R.string.boundary_dock_arrows), enabled, modifiers, press)
                    }
                }
            }
        }
    }
}

@Composable
private fun DockKeyboard(actions: DockActions, enabled: Boolean) {
    val toggle = actions.toggleKeyboard ?: return
    IconButton(toggle, Modifier.size(control), enabled = enabled) {
        Icon(painterResource(if (actions.imeVisible) R.drawable.ic_keyboard_hide else R.drawable.ic_keyboard),
            stringResource(if (actions.imeVisible) R.string.hide_keyboard else R.string.show_keyboard),
            Modifier.size(20.dp),
            tint = if (actions.imeVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun KeyRow(
    row: List<String>, widths: Map<String, Dp>, title: String, enabled: Boolean,
    modifiers: TerminalModifiers, press: (String) -> Unit, modifier: Modifier = Modifier,
    denseStockKeys: Boolean = false,
) {
    BoxWithConstraints(modifier.fillMaxHeight().fillMaxWidth().semantics { contentDescription = title },
        contentAlignment = Alignment.CenterStart) {
        val width = maxWidth
        val pages = remember(row, width, widths) { dockKeyPages(row, width, widths) }
        if (pages.size == 1) {
            KeyPage(row, widths, width, enabled, modifiers, press, denseStockKeys)
        } else {
            val pager = rememberPagerState { pages.size }
            val scope = rememberCoroutineScope()
            val pageWidth = (width - control).coerceAtLeast(0.dp)
            val index = pager.currentPage.coerceIn(pages.indices)
            val more = stringResource(R.string.boundary_dock_more)
            val previous = stringResource(R.string.boundary_dock_previous)
            val position = stringResource(R.string.boundary_dock_page, index + 1, pages.size)
            fun advance(step: Int) {
                val next = (pager.currentPage + step + pages.size) % pages.size
                scope.launch { pager.animateScrollToPage(next) }
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                HorizontalPager(pager, Modifier.weight(1f).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) { page ->
                    KeyPage(pages[page], widths, pageWidth, enabled, modifiers, press, denseStockKeys)
                }
                Box(Modifier.size(control).clip(MaterialTheme.shapes.small)
                    .combinedClickable(role = Role.Button, onClickLabel = more, onLongClickLabel = previous,
                        onClick = { advance(1) }, onLongClick = { advance(-1) })
                    .semantics {
                        contentDescription = more
                        stateDescription = position
                        customActions = listOf(CustomAccessibilityAction(previous) { advance(-1); true })
                    }, contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_more), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
            val indicator = MaterialTheme.colorScheme.primary
            Box(Modifier.width(pageWidth).height(2.dp).align(Alignment.BottomStart).drawBehind {
                val length = size.width / pages.size
                drawRect(indicator, topLeft = Offset(length * index, 0f), size = Size(length, size.height))
            })
        }
    }
}

@Composable
private fun KeyPage(
    keys: List<String>, widths: Map<String, Dp>, width: Dp, enabled: Boolean,
    modifiers: TerminalModifiers, press: (String) -> Unit, denseStockKeys: Boolean,
) {
    if (keys.isEmpty()) return
    val spare = (width - keys.keyWidth(widths)).coerceAtLeast(0.dp) / keys.size
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        for (label in keys) {
            key(label) {
                QuickKey(label, enabled, modifiers, press,
                    Modifier.width((widths.getValue(label) + spare).coerceAtMost(width)), denseStockKeys)
            }
        }
    }
}

@Composable
private fun QuickKey(label: String, enabled: Boolean, modifiers: TerminalModifiers, press: (String) -> Unit,
    modifier: Modifier, denseStockKeys: Boolean) {
    val state = when (label) { "Ctrl" -> modifiers.ctrl; "Alt" -> modifiers.alt; else -> null }
    val container by animateColorAsState(when (state) {
        TerminalModifiers.KeyState.Armed -> MaterialTheme.colorScheme.secondaryContainer
        TerminalModifiers.KeyState.Locked -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }, label = "modifier")
    val content = if (state == TerminalModifiers.KeyState.Locked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    val stateText = state?.let { stringResource(when (it) { TerminalModifiers.KeyState.Off -> R.string.modifier_idle; TerminalModifiers.KeyState.Armed -> R.string.modifier_armed; TerminalModifiers.KeyState.Locked -> R.string.modifier_locked }) }
    val arrow = arrows[label]
    val description = when (label) { "Up" -> R.string.key_arrow_up; "Down" -> R.string.key_arrow_down; "Left" -> R.string.key_arrow_left; "Right" -> R.string.key_arrow_right; else -> null }?.let { stringResource(it) } ?: label
    Box(modifier.height(control).clip(MaterialTheme.shapes.small)
        .combinedClickable(enabled = enabled, role = Role.Button, onClick = { press(label) })
        .semantics { contentDescription = description; stateText?.let { stateDescription = it } }
        .padding(horizontal = if (denseStockKeys) 1.dp else 2.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(container, MaterialTheme.shapes.small)
            .padding(horizontal = if (denseStockKeys) 1.dp else 3.dp),
            contentAlignment = Alignment.Center) {
            if (arrow != null) Icon(painterResource(arrow), null, Modifier.size(20.dp), tint = content.copy(alpha = if (enabled) 1f else .38f))
            else {
                // Fixed physical keys retain readable Esc/Tab/Ctrl labels at large system
                // font scales; the surrounding shell and accessibility names stay unchanged.
                val density = LocalDensity.current
                val labelStyle = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr)
                val labelSize = if (denseStockKeys && density.fontScale > 1f)
                    with(density) { labelStyle.fontSize.value.dp.toSp() } else labelStyle.fontSize
                Text(label, color = content.copy(alpha = if (enabled) 1f else .38f), maxLines = 1, softWrap = false,
                    fontFamily = FontFamily.Monospace, fontWeight = if (state != null) FontWeight.SemiBold else FontWeight.Medium,
                    style = labelStyle, fontSize = labelSize)
            }
        }
    }
}

@Composable
private fun SelectionBar(selection: SelectionController, actions: DockActions?, enabled: Boolean) {
    Row(Modifier.fillMaxHeight().padding(start = 8.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        FilledTonalButton({ selection.copySelection(); selection.clearSelection() }, contentPadding = PaddingValues(horizontal = 14.dp)) {
            Icon(painterResource(R.drawable.ic_copy), null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.copy_label))
        }
        TextButton({ selection.selectAllVisible() }) { Text(stringResource(R.string.select_visible_short)) }
        if (actions != null) TextButton(enabled = enabled, onClick = {
            if (enabled) {
                selection.clearSelection()
                actions.paste()
            }
        }) { Text(stringResource(R.string.paste_label)) }
        IconButton({ selection.clearSelection() }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_selection)) }
    }
}

@Composable
private fun DockIcon(icon: Int, label: String, enabled: Boolean, click: () -> Unit) {
    IconButton(click, Modifier.size(control), enabled = enabled) { Icon(painterResource(icon), label, Modifier.size(20.dp)) }
}

/** The sheet lives with its session, not an IME-dependent row that can
 * disappear as soon as Android moves focus to the popup window. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionInputSheet(
    enabled: Boolean, selection: SelectionController?, actions: DockActions, dismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            SheetHeader(stringResource(R.string.terminal_input_menu), dismiss)
            ActionMenuItem(stringResource(R.string.write_command), R.drawable.ic_edit, enabled) { dismiss(); actions.compose() }
            ActionMenuItem(stringResource(R.string.commands_title), R.drawable.ic_commands) { dismiss(); actions.commands() }
            ActionMenuItem(stringResource(R.string.paste_label), R.drawable.ic_paste, enabled) { dismiss(); actions.paste() }
            ActionMenuItem(stringResource(R.string.select_visible_text), R.drawable.ic_copy, selection != null) { dismiss(); selection?.selectAllVisible() }
            HorizontalDivider()
            ActionMenuItem(stringResource(R.string.terminal_text_size), R.drawable.ic_text_size) { dismiss(); actions.textSize() }
            ActionMenuItem(stringResource(R.string.customize_quick_keys), R.drawable.ic_keyboard) { dismiss(); actions.customize() }
        }
    }
}

@Composable
internal fun TextSizeDialog(size: Int, change: (Int) -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, icon = { Icon(painterResource(R.drawable.ic_text_size), null) }, title = { Text(stringResource(R.string.terminal_text_size)) },
        text = {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                FilledTonalIconButton({ change(size - 1) }, enabled = size > 8) { Icon(painterResource(R.drawable.ic_minus), stringResource(R.string.smaller_terminal_text)) }
                Text("$size sp", style = MaterialTheme.typography.headlineSmall)
                FilledTonalIconButton({ change(size + 1) }, enabled = size < 28) { Icon(painterResource(R.drawable.ic_add), stringResource(R.string.larger_terminal_text)) }
            }
        }, confirmButton = { TextButton(dismiss) { Text(stringResource(R.string.close_label)) } })
}

/** Deliberate command composition: multi-line text, reviewed before it is sent. */
@Composable
internal fun CommandDraftSheet(draft: CommandDraft, identity: String, enabled: Boolean, dismiss: () -> Unit, authority: String, send: (String) -> Unit) {
    var limitError by remember(draft) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    CommandSurface(stringResource(R.string.write_command), identity, dismiss, authority) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(draft.text, {
                limitError = it.toByteArray(Charsets.UTF_8).size > 8192
                if (!limitError) draft.text = it
            }, isError = limitError, supportingText = if (limitError) ({ Text(stringResource(R.string.command_too_large)) }) else null,
                label = { Text(stringResource(R.string.command_label)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 320.dp).focusRequester(focus), minLines = 3,
                textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr))
            LaunchedEffect(Unit) { focus.requestFocus() }
            if (!enabled) Text(stringResource(R.string.snippets_running_required), color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = { send(draft.text) }, enabled = enabled && draft.text.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) { Text(stringResource(R.string.review_and_send)) }
    }
}
