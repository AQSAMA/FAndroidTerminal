// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.aqsama.fandroidterminal.TerminalModifiers.KeyState
import io.github.aqsama.fandroidterminal.runtime.QuickKeyLayout
import kotlinx.coroutines.launch

@Composable
private fun keyType() = MaterialTheme.typography.labelLarge.copy(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.SemiBold,
    textDirection = TextDirection.Ltr,
)

@Composable
internal fun rememberDockWidths(layout: QuickKeyLayout): Map<String, Dp> {
    val style = keyType()
    val measure = rememberTextMeasurer(cacheSize = QuickKeyLayout.supported.size)
    val density = LocalDensity.current
    return remember(layout, density, measure, style) {
        (layout.always + layout.expanded).associateWith { key ->
            if (key in dockArrows) dockTarget else with(density) {
                val label = measure.measure(key, style = style, softWrap = false, maxLines = 1)
                maxOf(dockTarget, label.size.width.toDp() + 10.dp)
            }
        }
    }
}

@Composable
internal fun DockStrip(
    row: List<String>, widths: Map<String, Dp>, title: String, input: KeyInput,
    modifier: Modifier, compact: Boolean = false,
) {
    BoxWithConstraints(modifier.semantics { contentDescription = title }, contentAlignment = Alignment.CenterStart) {
        val pages = remember(row, widths, maxWidth) { dockKeyPages(row, maxWidth, widths) }
        if (pages.size == 1) {
            KeyCaps(row, widths, maxWidth, compact, input)
        } else {
            val pager = rememberPagerState { pages.size }
            val room = (maxWidth - dockTarget).coerceAtLeast(0.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                HorizontalPager(pager, Modifier.weight(1f).height(dockTarget)) { index ->
                    KeyCaps(pages[index], widths, room, compact, input)
                }
                TurnPage(pager)
            }
        }
    }
}

@Composable
private fun TurnPage(pager: PagerState) {
    val scope = rememberCoroutineScope()
    val next = stringResource(R.string.boundary_dock_more)
    val previous = stringResource(R.string.boundary_dock_previous)
    val count = pager.pageCount
    val page = pager.currentPage.coerceIn(0, count - 1)
    val position = stringResource(R.string.boundary_dock_page, page + 1, count)
    fun turn(by: Int) {
        scope.launch { pager.animateScrollToPage((page + by + count) % count) }
    }
    // Distinct from the adjacent three-dot session menu, including when the row wraps.
    Column(Modifier.size(dockTarget).clip(MaterialTheme.shapes.small)
        .combinedClickable(role = Role.Button, onClickLabel = next, onLongClickLabel = previous,
            onClick = { turn(1) }, onLongClick = { turn(-1) })
        .semantics {
            contentDescription = next
            stateDescription = position
            customActions = listOf(CustomAccessibilityAction(previous) { turn(-1); true })
        }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Row(Modifier.width(32.dp).padding(top = 3.dp)) {
            repeat(count) { index ->
                val tint = if (index == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                Box(Modifier.weight(1f).padding(horizontal = .5.dp).height(3.dp).background(tint, CircleShape))
            }
        }
    }
}

@Composable
private fun KeyCaps(keys: List<String>, widths: Map<String, Dp>, width: Dp, compact: Boolean, input: KeyInput) {
    if (keys.isEmpty()) return
    val bonus = (width - keys.dockWidth(widths)).coerceAtLeast(0.dp) / keys.size
    Row(Modifier.fillMaxWidth().height(dockTarget), verticalAlignment = Alignment.CenterVertically) {
        for (name in keys) key(name) {
            val room = minOf(widths.getValue(name) + bonus, width)
            // Let Row distribute fractional pixels instead of cumulatively clipping the last arrow.
            KeyCap(name, input, compact, room, Modifier.weight(room.value.coerceAtLeast(1f)))
        }
    }
}

@Composable
private fun KeyCap(name: String, input: KeyInput, compact: Boolean, width: Dp, modifier: Modifier) {
    val state = input.modifiers.state(name)
    val colors = MaterialTheme.colorScheme
    val surface by animateColorAsState(when (state) {
        KeyState.Armed -> colors.secondaryContainer
        KeyState.Locked -> colors.primary
        else -> colors.surfaceContainerHigh
    }, label = "key surface")
    val ink by animateColorAsState(when (state) {
        KeyState.Armed -> colors.onSecondaryContainer
        KeyState.Locked -> colors.onPrimary
        else -> colors.onSurface
    }, label = "key legend")
    val arrow = dockArrows[name]
    val description = arrow?.let { stringResource(it.title) } ?: name
    val stateText = when (state) {
        KeyState.Armed -> stringResource(R.string.modifier_armed)
        KeyState.Locked -> stringResource(R.string.modifier_locked)
        KeyState.Off -> stringResource(R.string.modifier_idle)
        null -> null
    }
    val modifierActions = if (state != null && input.enabled) {
        val lock = state != KeyState.Locked
        val action = stringResource(if (lock) R.string.key_stack_lock else R.string.key_stack_unlock, name)
        listOf(CustomAccessibilityAction(action) {
            input.feedback()
            input.modifiers.set(name, if (lock) KeyState.Locked else KeyState.Off)
            true
        })
    } else emptyList()
    val padding = if (compact) 1.dp else 2.dp
    val tint = if (input.enabled) ink else ink.copy(alpha = .38f)
    // The interactive cell includes the visual gutter. Draw the ripple over the cap.
    Box(modifier.fillMaxHeight().clip(MaterialTheme.shapes.small)
        .clickable(enabled = input.enabled, role = Role.Button) { input.press(name) }
        .semantics {
            contentDescription = description
            if (stateText != null) stateDescription = stateText
            if (modifierActions.isNotEmpty()) customActions = modifierActions
        }.padding(horizontal = padding, vertical = 3.dp)) {
        Box(Modifier.fillMaxSize().background(surface, MaterialTheme.shapes.small),
            contentAlignment = Alignment.Center) {
            if (arrow != null) {
                Icon(painterResource(arrow.icon), null, Modifier.size(21.dp), tint = tint)
            } else {
                // Only cap text when the measured legend would not fit its physical key.
                val style = keyType()
                val density = LocalDensity.current
                val maxGlyph = ((width - padding * 2 - 1.dp) / (name.length * .65f)).coerceIn(8.dp, 24.dp)
                val size = with(density) { minOf(style.fontSize.toDp(), maxGlyph).toSp() }
                Text(name, style = style, color = tint, fontSize = size, maxLines = 1, softWrap = false)
            }
            if (state == KeyState.Armed || state == KeyState.Locked) {
                // One mark for a single chord; a pair for a persistent lock, independent of hue.
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    repeat(if (state == KeyState.Locked) 2 else 1) {
                        Box(Modifier.size(6.dp, 2.dp).background(tint, CircleShape))
                    }
                }
            }
        }
    }
}
