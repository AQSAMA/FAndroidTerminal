// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** The live terminal and tool tabs join their content with the same reversible silhouette. */
internal fun Modifier.folioShoulder(color: Color): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val radius = minOf(18.dp.toPx(), w * .15f, h * .5f)
    val path = Path().apply {
        moveTo(0f, h)
        lineTo(0f, radius)
        quadraticTo(0f, 0f, radius, 0f)
        lineTo(w - radius * 2.5f, 0f)
        cubicTo(w - radius * 1.3f, 0f, w - radius * 1.4f, h, w, h)
        close()
    }
    onDrawBehind {
        scale(if (layoutDirection == LayoutDirection.Rtl) -1f else 1f, 1f) {
            drawPath(path, color)
        }
    }
}
