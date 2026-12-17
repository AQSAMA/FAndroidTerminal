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
import androidx.compose.ui.text.font.FontFamily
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

/** A single warm paper surface across Runbook, dialogs, tools and settings.
 * The PTY grid always keeps its independent ANSI scheme. */
private fun paperColors(dark: Boolean, black: Boolean): ColorScheme {
    val page = if (dark && black) Color.Black else if (dark) Color(0xFF1B1B1A) else Color(0xFFF8F6EF)
    val ink = if (dark) Color(0xFFF5F1E7) else Color(0xFF20211F)
    val surface = if (dark) Color(0xFF292927) else Color(0xFFEDEBE2)
    val accent = if (dark) Color(0xFFFFAC7A) else Color(0xFFAB3708)
    val mark = if (dark) Color(0xFF4C301D) else Color(0xFFFFDBCB)
    val marked = if (dark) Color(0xFFFFCEAE) else Color(0xFF772405)
    val secondary = if (dark) Color(0xFFDEC2AB) else Color(0xFF765536)
    val secondaryFill = if (dark) Color(0xFF433B31) else Color(0xFFEAE0CA)
    val secondaryInk = if (dark) Color(0xFFF4E5CB) else Color(0xFF47371D)
    val positive = if (dark) Color(0xFF96E4BA) else Color(0xFF0E6945)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        background = page, onBackground = ink, surface = page, surfaceTint = accent, onSurface = ink,
        surfaceContainerLowest = if (dark) Color(0xFF111110) else Color.White,
        surfaceContainerLow = if (dark) Color(0xFF232321) else Color(0xFFF3F1EA), surfaceContainer = surface,
        surfaceContainerHigh = if (dark) Color(0xFF343430) else Color(0xFFE5E1D5),
        surfaceContainerHighest = if (dark) Color(0xFF3F3F38) else Color(0xFFDBD8C8),
        surfaceVariant = if (dark) Color(0xFF403F3D) else Color(0xFFE3DFD3),
        onSurfaceVariant = if (dark) Color(0xFFBDBCBA) else Color(0xFF575852),
        outline = if (dark) Color(0xFF96958F) else Color(0xFF79786B),
        outlineVariant = if (dark) Color(0xFF474640) else Color(0xFFCECCC3),
        primary = accent, onPrimary = if (dark) Color(0xFF311404) else Color.White,
        primaryContainer = mark, onPrimaryContainer = marked,
        secondary = secondary, onSecondary = if (dark) Color(0xFF241811) else Color.White,
        secondaryContainer = secondaryFill, onSecondaryContainer = secondaryInk,
        tertiary = positive, onTertiary = if (dark) Color(0xFF0F2E20) else Color.White,
        tertiaryContainer = if (dark) Color(0xFF1F4934) else Color(0xFFCBEDDD),
        onTertiaryContainer = if (dark) Color(0xFFC9F6DD) else Color(0xFF103625),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TerminalTheme(dark: Boolean = isSystemInDarkTheme(), hue: Int = 168, chroma: Int = 65, black: Boolean = false, dynamic: Boolean = false, paletteStyle: String = "TonalSpot", seed: Color? = null, paper: Boolean = false, content: @Composable () -> Unit) {
    val target = if (paper) remember(dark, black) { paperColors(dark, black) } else if (dynamic && Build.VERSION.SDK_INT >= 31) {
        val wallpaper = if (dark) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
        if (black && dark) wallpaper.copy(surface = Color.Black, background = Color.Black) else wallpaper
    } else workspaceColors(dark, hue, chroma, black, paletteStyle, seed)
    // Terminal pigments are independent of UI elevation. Keep customized accent and wallpaper
    // choices, but keep chrome neutral so ANSI warnings and errors retain their significance.
    val chrome = if (dynamic || paper) target else if (dark) target.copy(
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
    val type = remember(paper) {
        val defaults = Typography()
        val display = if (paper) FontFamily.Serif else FontFamily.Default
        defaults.copy(
            headlineLarge = defaults.headlineLarge.copy(fontFamily = display, fontWeight = FontWeight.Bold),
            headlineMedium = defaults.headlineMedium.copy(fontFamily = display, fontWeight = FontWeight.Bold),
            headlineSmall = defaults.headlineSmall.copy(fontFamily = display, fontWeight = FontWeight.Bold),
            titleLarge = defaults.titleLarge.copy(fontFamily = display, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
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
