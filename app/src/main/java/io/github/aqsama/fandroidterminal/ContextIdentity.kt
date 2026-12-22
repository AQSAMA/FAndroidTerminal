// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Original geometric context marks; no downloaded artwork or external icon dependency. */
private enum class ContextMark(val glyph: Int, val onDark: Color, val onLight: Color) {
    Android(R.drawable.ic_android, Color(0xFFB0C5AC), Color(0xFF216447)),
    Debian(R.drawable.ic_debian, Color(0xFFD7A8BB), Color(0xFF9D2453)),
    Ubuntu(R.drawable.ic_ubuntu, Color(0xFFD9A17F), Color(0xFF9E3C0D)),
    Alpine(R.drawable.ic_alpine, Color(0xFF99C9FF), Color(0xFF245E99)),
    Guest(R.drawable.ic_environments, Color(0xFFBBD4D8), Color(0xFF265057)),
}

private fun mark(distribution: String?): ContextMark = when (distribution) {
    null -> ContextMark.Android
    "debian" -> ContextMark.Debian
    "ubuntu" -> ContextMark.Ubuntu
    "alpine" -> ContextMark.Alpine
    else -> ContextMark.Guest
}

internal fun contextIcon(distribution: String?) = mark(distribution).glyph

@Composable
private fun ContextMark.tint(): Color {
    // Small distribution labels and the glyph share one ink, including on wallpaper-derived colors.
    val surface = MaterialTheme.colorScheme.surface
    return remember(this, surface) { surface.readableInk(onDark, onLight) }
}

@Composable
internal fun contextColor(distribution: String?): Color = mark(distribution).tint()

@Composable
internal fun ContextBadge(distribution: String?, modifier: Modifier = Modifier, small: Boolean = false) {
    val identity = mark(distribution)
    val color = identity.tint()
    val shape = if (small) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    Box(modifier.size(if (small) 30.dp else 42.dp).background(color.copy(alpha = .12f), shape),
        contentAlignment = Alignment.Center) {
        // The adjacent name already describes the host; don't add a second TalkBack stop.
        Icon(painterResource(identity.glyph), null, Modifier.size(if (small) 18.dp else 25.dp), tint = color)
    }
}
