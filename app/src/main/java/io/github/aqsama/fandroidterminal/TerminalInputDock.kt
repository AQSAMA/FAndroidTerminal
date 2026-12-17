// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import org.connectbot.terminal.SelectionController

private val previewMenu: () -> Unit = {}

internal class DockActions(
    val paste: () -> Unit,
    val commands: () -> Unit,
    val compose: () -> Unit,
    val customize: () -> Unit,
    val textSize: () -> Unit,
    val toggleKeyboard: (() -> Unit)? = null,
    val imeVisible: Boolean = false,
    val menu: () -> Unit = previewMenu,
) {
    val attached get() = menu !== previewMenu
}

internal class KeyInput(
    val enabled: Boolean,
    val modifiers: TerminalModifiers,
    val feedback: () -> Unit,
    val send: (String) -> Unit,
) {
    fun press(name: String) {
        if (!enabled) return
        feedback()
        if (modifiers.state(name) == null) send(name) else modifiers.tap(name)
    }
}

private val stripHeight = dockTarget + 4.dp

/** Both the editor preview and live session use this physical LTR key layout. */
@Composable
internal fun TerminalKeyControls(
    layout: QuickKeyLayout, enabled: Boolean, modifiers: TerminalModifiers,
    selection: SelectionController? = null, actions: DockActions? = null, haptics: Boolean = true,
    initiallyExpanded: Boolean = false, send: (String) -> Unit = {},
) {
    var open by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val haptic = LocalHapticFeedback.current
    val input = KeyInput(enabled, modifiers, feedback = {
        if (haptics) haptic.performHapticFeedback(HapticFeedbackType.KeyboardTap)
    }, send = send)
    val active = selection?.takeIf { it.isSelectionActive }
    val localeDirection = LocalLayoutDirection.current
    val windowHeight = LocalConfiguration.current.screenHeightDp.dp
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            val widths = rememberDockWidths(layout)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val plan = planDockRows(layout, maxWidth, minOf(maxHeight, windowHeight), widths,
                    hasKeyboard = actions?.toggleKeyboard != null)
                val primary = plan.visiblePrimary(widths, wide = maxWidth >= 570.dp, open = open)
                val utilityCount = if (plan.keyboardInExpanded) 4 else 3
                val withShortcuts = plan.expanded.dockWidth(widths) + dockTarget * utilityCount + dockRule * 2 <= maxWidth
                Column(Modifier.fillMaxWidth()) {
                    AnimatedVisibility(open, enter = expandVertically(expandFrom = Alignment.Bottom),
                        exit = shrinkVertically(shrinkTowards = Alignment.Bottom)) {
                        ExtraKeys(plan, widths, actions, input, withShortcuts)
                    }
                    Row(Modifier.fillMaxWidth().height(stripHeight), verticalAlignment = Alignment.CenterVertically) {
                        // Never leave a fading, still clickable input row beneath selection actions.
                        if (active == null) {
                            DockStrip(primary, plan.primaryWidths(widths), stringResource(R.string.keys_always),
                                input, Modifier.weight(1f), compact = plan.compactStockKeys)
                        } else {
                            Box(Modifier.weight(1f)) {
                                CompositionLocalProvider(LocalLayoutDirection provides localeDirection) {
                                    SelectionTools(active, actions, enabled)
                                }
                            }
                        }
                        Separator()
                        if (!plan.keyboardInExpanded) KeyboardButton(actions, enabled)
                        Disclosure(open, if (plan.keyboardInExpanded && enabled) actions else null) { open = !open }
                    }
                    if (active == null && plan.arrows.isNotEmpty()) {
                        DockStrip(plan.arrows, widths, stringResource(R.string.boundary_dock_arrows),
                            input, Modifier.fillMaxWidth().height(stripHeight))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtraKeys(
    plan: DockRows, widths: Map<String, Dp>, actions: DockActions?,
    input: KeyInput, withShortcuts: Boolean,
) {
    val title = stringResource(R.string.boundary_dock_actions)
    Row(Modifier.fillMaxWidth().height(stripHeight).semantics {
        if (actions != null) contentDescription = title
    }, verticalAlignment = Alignment.CenterVertically) {
        if (actions != null && withShortcuts) {
            DockButton(R.drawable.ic_paste, R.string.paste_label, actions.attached && input.enabled, actions.paste)
            DockButton(R.drawable.ic_commands, R.string.commands_title, actions.attached, actions.commands)
            Separator()
        }
        DockStrip(plan.expanded, widths, stringResource(R.string.keys_expanded), input, Modifier.weight(1f))
        if (actions != null) {
            Separator()
            if (plan.keyboardInExpanded) KeyboardButton(actions, input.enabled)
            DockButton(R.drawable.ic_more, R.string.terminal_input_menu, actions.attached, actions.menu)
        }
    }
}

@Composable
private fun Separator() {
    VerticalDivider(Modifier.height(22.dp), thickness = dockRule)
}

@Composable
private fun DockButton(icon: Int, title: Int, enabled: Boolean, click: () -> Unit) {
    IconButton(onClick = click, modifier = Modifier.size(dockTarget), enabled = enabled) {
        Icon(painterResource(icon), stringResource(title), Modifier.size(21.dp))
    }
}

private val DockActions.keyboardTitle get() = if (imeVisible) R.string.hide_keyboard else R.string.show_keyboard

@Composable
private fun KeyboardButton(actions: DockActions?, enabled: Boolean) {
    if (actions?.toggleKeyboard == null) return
    DockButton(if (actions.imeVisible) R.drawable.ic_keyboard_hide else R.drawable.ic_keyboard,
        actions.keyboardTitle, enabled, actions.toggleKeyboard)
}

@Composable
private fun Disclosure(open: Boolean, hiddenKeyboard: DockActions?, toggle: () -> Unit) {
    val description = stringResource(if (open) R.string.keys_row_expanded_state else R.string.keys_row_collapsed_state)
    val keyboard = hiddenKeyboard?.toggleKeyboard
    val shortcut = if (!open && hiddenKeyboard != null && keyboard != null) {
        CustomAccessibilityAction(stringResource(hiddenKeyboard.keyboardTitle)) { keyboard(); true }
    } else null
    IconButton(onClick = toggle, modifier = Modifier.size(dockTarget).semantics {
        stateDescription = description
        if (shortcut != null) customActions = listOf(shortcut)
    }) {
        Icon(painterResource(if (open) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up),
            stringResource(if (open) R.string.hide_extra_keys else R.string.show_extra_keys))
    }
}

@Composable
private fun SelectionTools(selection: SelectionController, actions: DockActions?, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { selection.copySelection(); selection.clearSelection() },
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) {
                Icon(painterResource(R.drawable.ic_copy), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.copy_label), maxLines = 1)
            }
            TextButton(onClick = { selection.selectAllVisible() }) {
                Text(stringResource(R.string.select_visible_short), maxLines = 1)
            }
            if (actions != null) TextButton(
                enabled = enabled,
                onClick = { selection.clearSelection(); actions.paste() },
            ) { Text(stringResource(R.string.paste_label), maxLines = 1) }
        }
        DockButton(R.drawable.ic_close, R.string.close_selection, true) { selection.clearSelection() }
    }
}
