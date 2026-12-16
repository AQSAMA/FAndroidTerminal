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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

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
    val shape = if (isSelected) MaterialShapes.Cookie4Sided.toShape() else MaterialShapes.Cookie6Sided.toShape()
    val base = Color(color).compositeOver(scheme.surface)
    val fill = if (enabled) base else base.copy(alpha = .38f).compositeOver(scheme.surface)
    // Black and white reach equal WCAG contrast at relative luminance ~0.179.
    val ink = if (fill.luminance() > .179f) Color.Black else Color.White
    val description = stringResource(R.string.boundary_accent, ltr(label))
    Box(modifier.size(48.dp).clip(CircleShape)
        .semantics { contentDescription = description }
        .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(if (isSelected) 44.dp else 40.dp)
            .background(fill, shape).border(1.dp, ink.copy(alpha = .18f), shape),
            contentAlignment = Alignment.Center) {
            if (isSelected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = ink)
        }
    }
}
