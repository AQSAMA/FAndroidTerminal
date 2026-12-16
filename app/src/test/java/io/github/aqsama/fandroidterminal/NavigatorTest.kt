// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class NavigatorTest {
    @Test fun backStackSurvivesSavedStateAndNeverPopsTheTerminal() {
        val nav = Navigator(listOf(Screen.Terminal))
        nav.push(Screen.Settings); nav.push(Screen.Appearance); nav.push(Screen.Packages("d1", "fish shell"))
        val restored = Navigator(nav.stack.map { Screen.decode(it.encode()) })
        assertEquals(nav.stack, restored.stack)
        assertTrue(restored.pop()); assertTrue(restored.pop()); assertTrue(restored.pop())
        assertFalse(restored.pop()); assertEquals(Screen.Terminal, restored.current)
    }

    @Test fun deepStacksKeepTheTerminalAsRoot() {
        val nav = Navigator(listOf(Screen.Terminal))
        repeat(30) { nav.push(Screen.Files("e$it")) }
        assertEquals(Screen.Terminal, nav.stack.first()); assertTrue(nav.stack.size <= 16)
    }

    @Test fun reopeningAScreenReturnsToItInsteadOfLooping() {
        val nav = Navigator(listOf(Screen.Terminal))
        nav.push(Screen.Settings); nav.push(Screen.Keyboard); nav.push(Screen.Settings)
        assertEquals(listOf(Screen.Terminal, Screen.Settings), nav.stack)
    }

    @Test fun persistedMalformedRoutesDoNotEraseIntactBackHistory() {
        val restored = Navigator.restoreRoutes(listOf("Settings", "Environment", "Files\u0000", "FutureScreen",
            "Environment\u0000id\u0000garbage", "Packages\u0000e1", "About"))
        assertEquals(listOf(Screen.Terminal, Screen.Settings, Screen.Packages("e1"), Screen.About), restored.stack)
        assertEquals(Screen.Terminal, Screen.decode("Environment"))
        assertTrue(restored.pop())
        assertEquals(Screen.Packages("e1"), restored.current)
    }

    @Test fun replaceAndConstructKeepOneTerminalAndNoDuplicateDetail() {
        val nav = Navigator(listOf(Screen.Settings, Screen.Keyboard))
        nav.replace(Screen.Settings)
        assertEquals(listOf(Screen.Terminal, Screen.Settings), nav.stack)
        nav.replace(Screen.Terminal)
        assertFalse(nav.canGoBack)
        nav.replace(Screen.Terminal)
        assertEquals(listOf(Screen.Terminal), nav.stack)
        nav.replace(Screen.Keyboard)
        assertTrue(nav.pop())
        assertEquals(Screen.Terminal, nav.current)
    }

    @Test fun savedRoutesAreBoundedAndDoNotPersistControlCharacters() {
        val nav = Navigator(listOf(Screen.Terminal, Screen.Packages("guest", "x".repeat(2000)),
            Screen.Packages("guest", "has\u0000separator"), Screen.Files("valid")))
        assertEquals(listOf("Terminal", "Files\u0000valid"), nav.savedRoutes())
    }

    @Test fun switcherBindsGuestFilesAndPackagesAndNeverPointsAtAnAndroidDirectory() {
        assertTrue(Screen.Files("work") in studioTools("work"))
        assertTrue(Screen.Packages("work") in studioTools("work"))
        assertTrue(studioTools(null).none { it is Screen.Files })
        assertTrue(Screen.Packages() in studioTools(null))
        assertTrue(matchesTool("alpine LINUX", "Linux VM · Alpine"))
        assertFalse(matchesTool("deleted guest", "Linux VM · Alpine"))
    }

    @Test fun vmAndDeviceBackStacksRoundTripThroughRecreation() {
        val nav = Navigator(listOf(Screen.Terminal))
        nav.push(Screen.Device); nav.push(Screen.Environments); nav.push(Screen.Unkernel)
        val restored = Navigator(nav.stack.map { Screen.decode(it.encode()) })
        assertEquals(Screen.Unkernel, restored.current)
        assertTrue(restored.pop()); assertEquals(Screen.Environments, restored.current)
        assertTrue(restored.pop()); assertEquals(Screen.Device, restored.current)
        restored.home(); assertFalse(restored.canGoBack)
    }
}
