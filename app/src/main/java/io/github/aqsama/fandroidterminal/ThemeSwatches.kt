// SPDX-License-Identifier: GPL-3.0-only
// Adapted from DenserMeerkat/June aac069dcc86c903f8984beed2f885d46d1836607.
// ColorSwatch.kt / PaletteCard.kt. Local resources, 48dp targets and selection semantics.
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Ink for an opaque, composited background. Prefer the supplied context color when it meets
 * 4.5:1; otherwise use the higher-contrast extreme. The crossover is sqrt(.05 * 1.05) - .05. */
internal fun Color.readableInk(onDark: Color = Color.White, onLight: Color = Color.Black): Color {
    val base = luminance() + .05f
    return if (base * base < .05f * 1.05f) {
        if (onDark.luminance() + .05f >= 4.5f * base) onDark else Color.White
    } else {
        if (base >= 4.5f * (onLight.luminance() + .05f)) onLight else Color.Black
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ColorSwatch(
    color: Int,
    label: String,
    isSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = (if (isSelected) MaterialShapes.Cookie4Sided else MaterialShapes.Cookie6Sided).toShape()
    val background = scheme.surfaceContainerLow
    val fill = remember(color, enabled, background) {
        val base = Color(color).compositeOver(background)
        if (enabled) base else base.copy(alpha = .38f).compositeOver(background)
    }
    val ink = remember(fill) { fill.readableInk() }
    val description = stringResource(R.string.boundary_accent, ltr(label))
    // Selection belongs to the saved hue. Keyboard focus may have moved elsewhere in the palette.
    var focused by remember { mutableStateOf(false) }
    Box(modifier.size(48.dp).clip(CircleShape)
        .then(if (focused) Modifier.border(2.dp, scheme.onSurface, CircleShape) else Modifier)
        .semantics { contentDescription = description }
        .onFocusChanged { focused = it.isFocused }
        .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(if (isSelected) 44.dp else 40.dp)
            .background(fill, shape).border(1.dp, ink.copy(alpha = .18f), shape),
            contentAlignment = Alignment.Center) {
            if (isSelected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = ink)
        }
    }
}
