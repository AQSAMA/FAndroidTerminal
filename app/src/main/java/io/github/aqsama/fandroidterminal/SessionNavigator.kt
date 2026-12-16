// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

internal class SessionNavigatorState {
    var openingBounds by mutableStateOf<Rect?>(null)
    var target by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
        private set
    var visible by mutableStateOf(false)
    var inputBlocked by mutableStateOf(false)
    private var fromOpen = false

    suspend fun open() = settle(true)
    suspend fun close() = settle(false)

    fun settle(open: Boolean) {
        dragging = false
        target = if (open) 1f else 0f
    }

    fun beginDrag(open: Boolean) {
        fromOpen = open
        dragging = true
    }

    fun finishDrag(released: Boolean) {
        // An explicit Back, Escape or navigation request may already have ended this gesture.
        if (!dragging) return
        val threshold = if (fromOpen) .40f else .25f
        settle(if (released) target >= threshold else fromOpen)
    }
}

/** Claim horizontal drags before the terminal, only in the measured leading half of the text grid.
 * Controls, selection, diagonal scrolling and two-finger resizing keep their own gesture streams.
 */
@Composable
internal fun SessionNavigator(
    state: SessionNavigatorState,
    sidebar: @Composable () -> Unit,
    gesturesEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val pane = stringResource(R.string.sessions_label)
    val dismissLabel = stringResource(R.string.dismiss_panel)
    var rootOffset by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()
        .onGloballyPositioned { rootOffset = it.positionInRoot() }
        .onPreviewKeyEvent { event ->
            if (state.visible && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                state.settle(false)
                true
            } else false
        }) {
        val width = minOf(344.dp, maxWidth * .86f)
        val widthPx = with(LocalDensity.current) { width.toPx().coerceAtLeast(1f) }
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
        val animated by animateFloatAsState(state.target,
            if (state.dragging) snap() else spring(dampingRatio = .92f, stiffness = 480f),
            label = "Session navigator")
        val progress = (if (state.dragging) state.target else animated).coerceIn(0f, 1f)
        val fraction by rememberUpdatedState(progress)
        val visible = state.dragging || progress > .001f || state.target > 0f
        // Opening is tentative until release. Never tear down the terminal IME during a pinch.
        val blocked = visible && (state.inputBlocked || (!state.dragging && state.target == 1f))
        SideEffect { state.visible = visible; state.inputBlocked = blocked }
        LaunchedEffect(blocked) {
            if (blocked) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
        }
        val gesture = Modifier.pointerInput(state, gesturesEnabled, widthPx, direction) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val open = state.target == 1f
                val point = down.position + rootOffset
                if (!open) {
                    val area = state.openingBounds ?: return@awaitEachGesture
                    if (!gesturesEnabled || !area.contains(point) || (point.x - area.center.x) * direction >= 0f) {
                        return@awaitEachGesture
                    }
                }
                val slop = viewConfiguration.touchSlop
                var claimed = false
                var released = false
                var initial = fraction
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.size != 1) break
                        val change = event.changes.single()
                        if (change.id != down.id || change.isConsumed) break
                        val distance = change.position - down.position
                        val dx = distance.x * direction
                        if (!claimed) {
                            if ((state.target == 1f) != open || abs(distance.y) > slop) break
                            if (abs(dx) <= slop) {
                                if (!change.pressed) break
                                continue
                            }
                            // Reject a wrong-way or diagonal start permanently, even if it later reverses.
                            if (abs(dx) <= abs(distance.y) * 2f || (dx > 0f) == open) break
                            initial = fraction
                            state.beginDrag(open)
                            claimed = true
                        } else if (!state.dragging) break
                        state.target = (initial + dx / widthPx).coerceIn(0f, 1f)
                        change.consume()
                        if (!change.pressed) {
                            released = true
                            break
                        }
                    }
                } finally {
                    if (claimed) state.finishDrag(released)
                }
            }
        }
        Box(Modifier.fillMaxSize().then(gesture)) {
            if (visible) Box(Modifier.width(width).fillMaxHeight()
                .semantics {
                    paneTitle = pane
                    dismiss { state.settle(false); true }
                }
                .graphicsLayer {
                    translationX = direction * (progress - 1f) * widthPx
                    shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
                    clip = true
                }) { sidebar() }
            // Native glyph scale and viewport dimensions stay constant throughout the animation.
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = direction * widthPx * progress
                shape = RoundedCornerShape((20f * progress).dp)
                clip = progress > 0f
            }) {
                Box(if (visible) Modifier.clearAndSetSemantics {}.onPreviewKeyEvent { true } else Modifier) { content() }
                if (visible) Box(Modifier.fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = .3f * progress))
                    .clickable(onClickLabel = dismissLabel, role = Role.Button) { state.settle(false) })
            }
        }
        BackHandler(visible) { state.settle(false) }
    }
}
