// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.terminal

/** Each scheme is a stable identity for TerminalPaints; an emulator owns its writable copy. */
class TerminalScheme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val foreground: Int,
    val background: Int,
    val selection: Int,
    ansi: IntArray,
) {
    init {
        require(name.isNotBlank() && id.isNotBlank())
        require(ansi.size == 16) { "Expected VT color indices 0 through 15" }
    }

    private val colors = ansi.copyOf()
    val ansi: List<Int> = colors.asList()
    internal fun enginePalette(): IntArray = colors.copyOf()
}

private fun argb(value: Int): Int {
    require(value in 0..0xffffff)
    return value or (255 shl 24)
}

private fun palette(
    id: String, name: String, dark: Boolean, foreground: Int, background: Int, selection: Int,
    normal: IntArray, bright: IntArray,
): TerminalScheme {
    // Validate each bank: deleting a color must never move bright black into normal white.
    require(normal.size == 8 && bright.size == 8) { "Invalid ANSI banks in $id" }
    val indexed = normal + bright
    for (index in indexed.indices) indexed[index] = argb(indexed[index])
    return TerminalScheme(id, name, dark, argb(foreground), argb(background), argb(selection), indexed)
}

/**
 * Published palette values only, no scheme implementation code.
 * Graphite and Paper retain the Terax-derived ANSI data credited in THIRD_PARTY_NOTICES.md.
 */
object TerminalSchemes {
    private val presets = TerminalChoices(
        defaultId = "Graphite",
        choices = listOf(
            palette("Graphite", "Graphite", true, 0xF7F7F7, 0x141414, 0x3A3A3A,
                normal = intArrayOf(0x3F3F3F, 0xE35D5D, 0x6EC48F, 0xE0B34D, 0x6EA8E8, 0xB98CE0, 0x5FC6CC, 0xD8D8D8),
                bright = intArrayOf(0x6E6E6E, 0xF27F7F, 0x85D9A4, 0xEEC469, 0x8DBCF2, 0xCBA5EE, 0x7BDBE0, 0xF7F7F7),
            ),
            palette("Midnight", "Midnight", true, 0xE6EDF3, 0x0B0F14, 0x264F78,
                normal = intArrayOf(0x484F58, 0xFF7B72, 0x3FB950, 0xD29922, 0x58A6FF, 0xBC8CFF, 0x39C5CF, 0xB1BAC4),
                bright = intArrayOf(0x6E7681, 0xFFA198, 0x56D364, 0xE3B341, 0x79C0FF, 0xD2A8FF, 0x56D4DD, 0xF0F6FC),
            ),
            palette("Dracula", "Dracula", true, 0xF8F8F2, 0x282A36, 0x44475A,
                normal = intArrayOf(0x21222C, 0xFF5555, 0x50FA7B, 0xF1FA8C, 0xBD93F9, 0xFF79C6, 0x8BE9FD, 0xF8F8F2),
                bright = intArrayOf(0x6272A4, 0xFF6E6E, 0x69FF94, 0xFFFFA5, 0xD6ACFF, 0xFF92DF, 0xA4FFFF, 0xFFFFFF),
            ),
            palette("Nord", "Nord", true, 0xD8DEE9, 0x2E3440, 0x434C5E,
                normal = intArrayOf(0x3B4252, 0xBF616A, 0xA3BE8C, 0xEBCB8B, 0x81A1C1, 0xB48EAD, 0x88C0D0, 0xE5E9F0),
                bright = intArrayOf(0x4C566A, 0xBF616A, 0xA3BE8C, 0xEBCB8B, 0x81A1C1, 0xB48EAD, 0x8FBCBB, 0xECEFF4),
            ),
            palette("Gruvbox", "Gruvbox Dark", true, 0xEBDBB2, 0x282828, 0x504945,
                normal = intArrayOf(0x282828, 0xCC241D, 0x98971A, 0xD79921, 0x458588, 0xB16286, 0x689D6A, 0xA89984),
                bright = intArrayOf(0x928374, 0xFB4934, 0xB8BB26, 0xFABD2F, 0x83A598, 0xD3869B, 0x8EC07C, 0xEBDBB2),
            ),
            palette("TokyoNight", "Tokyo Night", true, 0xC0CAF5, 0x1A1B26, 0x33467C,
                normal = intArrayOf(0x15161E, 0xF7768E, 0x9ECE6A, 0xE0AF68, 0x7AA2F7, 0xBB9AF7, 0x7DCFFF, 0xA9B1D6),
                bright = intArrayOf(0x414868, 0xF7768E, 0x9ECE6A, 0xE0AF68, 0x7AA2F7, 0xBB9AF7, 0x7DCFFF, 0xC0CAF5),
            ),
            palette("Catppuccin", "Catppuccin Mocha", true, 0xCDD6F4, 0x1E1E2E, 0x45475A,
                normal = intArrayOf(0x45475A, 0xF38BA8, 0xA6E3A1, 0xF9E2AF, 0x89B4FA, 0xF5C2E7, 0x94E2D5, 0xBAC2DE),
                bright = intArrayOf(0x585B70, 0xF38BA8, 0xA6E3A1, 0xF9E2AF, 0x89B4FA, 0xF5C2E7, 0x94E2D5, 0xA6ADC8),
            ),
            palette("OneDark", "One Dark", true, 0xABB2BF, 0x282C34, 0x3E4451,
                normal = intArrayOf(0x282C34, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xABB2BF),
                bright = intArrayOf(0x5C6370, 0xE06C75, 0x98C379, 0xE5C07B, 0x61AFEF, 0xC678DD, 0x56B6C2, 0xFFFFFF),
            ),
            palette("Solarized", "Solarized Dark", true, 0x93A1A1, 0x002B36, 0x073642,
                normal = intArrayOf(0x073642, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xEEE8D5),
                bright = intArrayOf(0x586E75, 0xCB4B16, 0x859900, 0xB58900, 0x268BD2, 0x6C71C4, 0x2AA198, 0xFDF6E3),
            ),
            palette("SolarizedLight", "Solarized Light", false, 0x586E75, 0xFDF6E3, 0xEEE8D5,
                normal = intArrayOf(0x073642, 0xDC322F, 0x859900, 0xB58900, 0x268BD2, 0xD33682, 0x2AA198, 0xEEE8D5),
                bright = intArrayOf(0x002B36, 0xCB4B16, 0x586E75, 0x657B83, 0x839496, 0x6C71C4, 0x93A1A1, 0xFDF6E3),
            ),
            palette("Paper", "Paper", false, 0x111111, 0xFFFFFF, 0xD7E3F4,
                normal = intArrayOf(0x111111, 0xC0392F, 0x2F7D4F, 0xA37413, 0x2F6BB5, 0x8A4FB5, 0x227D85, 0xCFCFCF),
                bright = intArrayOf(0x656565, 0xD94F42, 0x3D9C64, 0xBF8A1F, 0x3F82D4, 0xA065CF, 0x2B98A2, 0x111111),
            ),
            palette("GitHubLight", "GitHub Light", false, 0x1F2328, 0xFFFFFF, 0xB6E3FF,
                normal = intArrayOf(0x24292F, 0xCF222E, 0x116329, 0x4D2D00, 0x0969DA, 0x8250DF, 0x1B7C83, 0x6E7781),
                bright = intArrayOf(0x57606A, 0xA40E26, 0x1A7F37, 0x633C01, 0x218BFF, 0xA475F9, 0x3192AA, 0x8C959F),
            ),
        ),
        id = TerminalScheme::id,
    )

    val all get() = presets.all
    val default get() = presets.default
    fun get(id: String?): TerminalScheme = presets.resolve(id)
}
