// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable

/** Typed destinations. Opening a terminal never replaces the Runbook root. */
sealed interface Screen {
    data object Runbook : Screen
    data object Terminal : Screen
    data object Device : Screen
    data object Unkernel : Screen
    data object Environments : Screen
    data class Environment(val id: String) : Screen
    data class Files(val id: String) : Screen
    data class Packages(val environmentId: String? = null, val query: String = "") : Screen
    data object Launchers : Screen
    data object Backup : Screen
    data object Settings : Screen
    data object Appearance : Screen
    data object Keyboard : Screen
    data object TerminalBehavior : Screen
    data object Access : Screen
    data object GuestDefaults : Screen
    data object About : Screen

    /** Compact string form for saved instance state. Explicit names survive R8 renaming. */
    fun encode(): String = when (this) {
        is Environment -> "Environment\u0000$id"
        is Files -> "Files\u0000$id"
        is Packages -> "Packages\u0000${environmentId.orEmpty()}\u0000$query"
        Device -> "Device"
        Unkernel -> "Unkernel"
        Runbook -> "Runbook"
        Terminal -> "Terminal"; Environments -> "Environments"; Launchers -> "Launchers"; Backup -> "Backup"
        Settings -> "Settings"; Appearance -> "Appearance"; Keyboard -> "Keyboard"; TerminalBehavior -> "TerminalBehavior"
        Access -> "Access"; GuestDefaults -> "GuestDefaults"; About -> "About"
    }

    companion object {
        fun decode(value: String): Screen = decodeOrNull(value) ?: Runbook

        /** Unknown/partial legacy records are dropped, never reinterpreted as another route. */
        internal fun decodeOrNull(value: String): Screen? {
            if (value.length > 1024) return null
            val parts = value.split('\u0000', limit = 3)
            val name = parts.first()
            val id = parts.getOrNull(1)
            fun validId(entry: String?) = entry != null && entry.length in 1..96 && entry.none(Char::isISOControl)
            return when (name) {
                "Runbook" -> Runbook.takeIf { parts.size == 1 }
                "Terminal" -> Terminal.takeIf { parts.size == 1 }
                "Device" -> Device.takeIf { parts.size == 1 }
                "Unkernel" -> Unkernel.takeIf { parts.size == 1 }
                "Environment" -> if (parts.size == 2 && validId(id)) Environment(requireNotNull(id)) else null
                "Files" -> if (parts.size == 2 && validId(id)) Files(requireNotNull(id)) else null
                "Packages" -> {
                    val query = parts.getOrNull(2).orEmpty()
                    if (id == null || (id.isNotEmpty() && !validId(id)) || query.any(Char::isISOControl)) null
                    else Packages(id.ifEmpty { null }, query)
                }
                "Environments" -> Environments.takeIf { parts.size == 1 }
                "Launchers" -> Launchers.takeIf { parts.size == 1 }
                "Backup" -> Backup.takeIf { parts.size == 1 }
                "Settings" -> Settings.takeIf { parts.size == 1 }
                "Appearance" -> Appearance.takeIf { parts.size == 1 }
                "Keyboard" -> Keyboard.takeIf { parts.size == 1 }
                "TerminalBehavior" -> TerminalBehavior.takeIf { parts.size == 1 }
                "Access" -> Access.takeIf { parts.size == 1 }
                "GuestDefaults" -> GuestDefaults.takeIf { parts.size == 1 }
                "About" -> About.takeIf { parts.size == 1 }
                else -> null
            }
        }
    }
}

private const val MAX_ROUTES = 16
private val root: List<Screen> = listOf(Screen.Runbook)
private val terminalPath = root + Screen.Terminal

private fun advance(previous: List<Screen>, screen: Screen): List<Screen> {
    if (screen == Screen.Runbook) return root
    if (screen == Screen.Terminal) return terminalPath
    val existing = previous.indexOf(screen)
    if (existing >= 0) return if (existing == previous.lastIndex) previous else previous.take(existing + 1)
    return root + (previous.drop(1) + screen).takeLast(MAX_ROUTES - 1)
}

/** Every transition, including restoration and replacement, preserves one Runbook root. */
@Stable
class Navigator(initial: List<Screen>) {
    var stack by mutableStateOf(initial.fold(root, ::advance)); private set
    val current: Screen get() = stack.last()
    val canGoBack get() = stack.size > 1

    fun push(screen: Screen) { stack = advance(stack, screen) }

    /** Switches a detail surface without leaving a duplicate destination behind. */
    fun replace(screen: Screen) {
        if (current == screen) return
        stack = advance(if (canGoBack) stack.dropLast(1) else stack, screen)
    }

    fun pop(): Boolean {
        if (!canGoBack) return false
        stack = stack.dropLast(1)
        return true
    }

    /** A session selection or launch focuses the terminal, one Back away from Runbook. */
    fun home() { stack = terminalPath }

    internal fun savedRoutes(): List<String> =
        stack.map(Screen::encode).filter { Screen.decodeOrNull(it) != null }

    companion object {
        internal fun restoreRoutes(saved: List<String>): Navigator {
            // Before Runbook, Terminal was an implicit root, not a user-selected destination.
            val path = saved.takeLast(MAX_ROUTES)
            val routes = if (path.firstOrNull() == "Terminal") path.drop(1) else path
            return Navigator(routes.mapNotNull(Screen::decodeOrNull))
        }

        val saver = Saver<Navigator, List<String>>(save = { it.savedRoutes() }, restore = ::restoreRoutes)
    }
}

@Composable
fun rememberNavigator(start: Screen = Screen.Runbook): Navigator =
    rememberSaveable(saver = Navigator.saver) { Navigator(listOf(start)) }

internal val Screen.isSettings get() = this in listOf(Screen.Settings, Screen.Appearance, Screen.Keyboard, Screen.TerminalBehavior, Screen.Access, Screen.GuestDefaults, Screen.About)
