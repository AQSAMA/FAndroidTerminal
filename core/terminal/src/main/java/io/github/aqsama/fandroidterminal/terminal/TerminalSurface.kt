// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.*
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import org.connectbot.terminal.ModifierManager
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.TerminalEmulator

/**
 * A moving Android IME changes measured pixels on every animation frame. Keep a single
 * terminal grid until the endpoint instead of rewrapping history and sending intermediate
 * PTY resizes. Ordinary window changes always settle immediately. The timeout only releases
 * a missing endpoint on interrupted OEM animations; it never delays a reported endpoint.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun keyboardTransition(emulator: TerminalEmulator): Boolean {
    val density = LocalDensity.current
    val insets = WindowInsets.ime
    val start = WindowInsets.imeAnimationSource
    val finish = WindowInsets.imeAnimationTarget
    val inFlight by remember(density, insets, start, finish) {
        derivedStateOf {
            val target = finish.getBottom(density)
            start.getBottom(density) != target && insets.getBottom(density) != target
        }
    }
    var expired by remember(emulator) { mutableStateOf(false) }
    LaunchedEffect(inFlight, emulator) {
        expired = false
        if (inFlight) {
            delay(450)
            expired = true
        }
    }
    return inFlight && !expired
}

/**
 * On a quick tap after Back, Android can already report hidden while the old
 * keyboard is still moving down. A new show() in that interval can be swallowed.
 * Re-arm repeated explicit requests after dismissal even on devices that
 * send a zero inset before the editor observes the hidden edge. No initial
 * delay, timers that reopen the keyboard, or global input-method calls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun mayShowKeyboard(want: Boolean, request: Int): Boolean {
    if (!want) return false
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val visible = WindowInsets.isImeVisible
    var pending by remember(request, ime, density) {
        // The editor starts its show effect on a false -> true transition.
        // A new tap can arrive before the old true value has left composition.
        mutableStateOf(!visible && (ime.getBottom(density) > 0 || request > 1))
    }
    if (pending) {
        LaunchedEffect(request, ime, density) {
            withTimeoutOrNull(450) { snapshotFlow { ime.getBottom(density) }.first { it == 0 } }
            withFrameNanos { }
            pending = false
        }
    }
    return !pending
}

/** App RTL does not mirror the terminal's cell grid or reinterpret escape sequences. */
@Composable
fun TerminalSurface(
    emulator: TerminalEmulator,
    modifiers: ModifierManager,
    modifier: Modifier = Modifier,
    onPaste: () -> Unit,
    fontSize: Int = 14,
    scheme: TerminalScheme = TerminalSchemes.default,
    fontId: String? = null,
    onInterceptKey: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = { false },
    onSelection: (org.connectbot.terminal.SelectionController) -> Unit = {},
    focusRequester: FocusRequester = androidx.compose.runtime.remember { FocusRequester() },
    showKeyboard: Boolean = true,
    onImeVisibility: (Boolean) -> Unit = {},
    onTap: () -> Unit = {},
    onFontSizeChanged: (Int) -> Unit = {},
    inputEnabled: Boolean = true,
    keyboardRequest: Int = 0,
    paints: TerminalPaints = remember { TerminalPaints() },
    onHyperlinkClick: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val typeface = remember(context, fontId) { TerminalFonts.typeface(context, fontId) }
    LaunchedEffect(emulator, scheme, paints) {
        paints.apply(emulator, scheme) {
            emulator.applyColorScheme(scheme.enginePalette(), scheme.foreground, scheme.background)
        }
    }

    // termlib owns the Android input View, including loss of focus and deferred IME
    // requests. Never show or hide the keyboard on an arbitrary window's current editor.
    // The workspace owns IME intent across tab switches and clears it on Android Back.
    val wantIme = mayShowKeyboard(inputEnabled && showKeyboard, keyboardRequest)
    // Replacing a keyed session replaces its editor. Transfer physical focus even
    // without a soft keyboard request; termlib still owns whether the IME may show.
    LaunchedEffect(emulator, focusRequester, inputEnabled, keyboardRequest) {
        if (inputEnabled && (!wantIme || keyboardRequest > 0)) focusRequester.requestFocus()
    }

    // Fractional zoom belongs to this pointer sequence. Recompose the grid only
    // when the rounded font size (and therefore the rendered cell size) changes.
    var liveFont by remember(emulator, fontSize) { mutableIntStateOf(fontSize.coerceIn(8, 28)) }
    val saveFont by rememberUpdatedState(onFontSizeChanged)
    var controller by remember(emulator) { mutableStateOf<org.connectbot.terminal.SelectionController?>(null) }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // Insets are outside the measured terminal: grid dimensions, hit tests and IME
        // coordinates use the same reduced viewport; never shift drawn cells alone.
        Box(modifier.pointerInput(emulator, fontSize) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var resizing = false
                val original = liveFont
                var zoom = original.toFloat()
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            if (!resizing) controller?.clearSelection()
                            resizing = true
                            val scale = event.calculateZoom()
                            if (scale.isFinite() && scale > 0f) {
                                zoom = (zoom * scale).coerceIn(8f, 28f)
                                liveFont = zoom.roundToInt()
                            }
                        }
                        if (resizing) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally {
                    if (resizing && liveFont != original) saveFont(liveFont)
                }
            }
        }.background(Color(scheme.background)).padding(horizontal = 8.dp, vertical = 4.dp)) {
            Terminal(
                terminalEmulator = emulator,
                modifier = Modifier.fillMaxSize(),
                typeface = typeface,
                focusRequester = focusRequester,
                showSoftKeyboard = wantIme,
                onImeVisibilityChanged = onImeVisibility,
                onTerminalTap = { if (inputEnabled) onTap() },
                initialFontSize = liveFont.sp,
                onInterceptKey = onInterceptKey,
                onSelectionControllerAvailable = { controller = it; onSelection(it) },
                minFontSize = 8.sp,
                maxFontSize = 28.sp,
                backgroundColor = Color(scheme.background),
                foregroundColor = Color(scheme.foreground),
                selectionBackgroundColor = Color(scheme.selection),
                selectionForegroundColor = Color(scheme.foreground),
                keyboardEnabled = inputEnabled,
                // Apply the measured endpoint immediately, including after dismissal.
                resizeSuspended = keyboardTransition(emulator),
                modifierManager = modifiers,
                onPasteRequest = onPaste,
                onHyperlinkClick = onHyperlinkClick,
            )
        }
    }
}
