// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.designsystem

import android.os.Build
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.remember

val WorkspacePaletteStyles: List<String> = com.materialkolor.PaletteStyle.entries.map { it.name }

/** Same pinned palette engine used by June; terminal ANSI colors remain independent. */
@Composable
fun workspaceColors(dark: Boolean, hue: Int = 168, chroma: Int = 65, black: Boolean = false, style: String = "TonalSpot", seed: Color? = null): ColorScheme =
    com.materialkolor.rememberDynamicColorScheme(
        seedColor = seed ?: Color.hsl(hue.coerceIn(0, 359).toFloat(), chroma.coerceIn(20, 90) / 100f, .5f),
        isDark = dark, isAmoled = black,
        style = com.materialkolor.PaletteStyle.entries.firstOrNull { it.name == style } ?: com.materialkolor.PaletteStyle.TonalSpot,
    )

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TerminalTheme(dark: Boolean = isSystemInDarkTheme(), hue: Int = 168, chroma: Int = 65, black: Boolean = false, dynamic: Boolean = false, paletteStyle: String = "TonalSpot", seed: Color? = null, content: @Composable () -> Unit) {
    val target = if (dynamic && Build.VERSION.SDK_INT >= 31) {
        val wallpaper = if (dark) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
        if (black && dark) wallpaper.copy(surface = Color.Black, background = Color.Black) else wallpaper
    } else workspaceColors(dark, hue, chroma, black, paletteStyle, seed)
    // Terminal pigments are independent of UI elevation. Keep customized accent and wallpaper
    // choices, but keep chrome neutral so ANSI warnings and errors retain their significance.
    val chrome = if (dynamic) target else if (dark) target.copy(
        background = if (black) Color.Black else Color(0xff101518),
        surface = if (black) Color.Black else Color(0xff101518),
        surfaceContainerLowest = if (black) Color.Black else Color(0xff090e11),
        surfaceContainerLow = if (black) Color(0xff0c0f10) else Color(0xff181f23),
        surfaceContainer = Color(0xff20292d),
        surfaceContainerHigh = Color(0xff273338),
        surfaceContainerHighest = Color(0xff324045),
        onSurface = Color(0xffedf5f4), onBackground = Color(0xffedf5f4),
        onSurfaceVariant = Color(0xffafc1c4), outlineVariant = Color(0xff3c4b50),
    ) else target.copy(
        background = Color(0xfff3f6f7), surface = Color(0xfff3f6f7),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
        surfaceContainer = Color(0xffe9eff1), surfaceContainerHigh = Color(0xffe1e9eb),
        surfaceContainerHighest = Color(0xffd7e1e4), onSurface = Color(0xff152427),
        onBackground = Color(0xff152427), onSurfaceVariant = Color(0xff42565c),
        outlineVariant = Color(0xffcbd6d9),
    )
    val primary by animateColorAsState(chrome.primary, tween(180), label = "accent")
    val type = remember {
        val defaults = Typography()
        defaults.copy(
            titleLarge = defaults.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = defaults.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
            titleSmall = defaults.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            labelLarge = defaults.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            bodySmall = defaults.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
        )
    }
    MaterialExpressiveTheme(
        colorScheme = chrome.copy(primary = primary),
        shapes = Shapes(extraSmall = RoundedCornerShape(5.dp), small = RoundedCornerShape(8.dp),
            medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(22.dp)),
        typography = type, content = content,
    )
}
