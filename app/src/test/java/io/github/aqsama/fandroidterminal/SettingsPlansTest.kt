// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.sessions.GuestDefaultValues
import org.junit.Assert.*
import org.junit.Test

class SettingsPlansTest {
    private val blank = GuestDefaultValues(null, null, null)

    @Test fun localInheritanceAndAnEmptyOverrideAreDifferent() {
        val noPackages = DefaultsEdits(profile = "", inherit = false)
        assertEquals("", noPackages.applyTo(blank, false).profile)
        assertNull(noPackages.copy(inherit = true).applyTo(blank, false).profile)
        assertEquals("", DefaultsEdits().applyTo(blank, true).profile)
        val custom = DefaultsEdits(profile = "git", inherit = true)
        assertNull(custom.applyTo(blank, false).profile)
        assertEquals("git", custom.copy(inherit = false).applyTo(blank, false).profile)
    }

    @Test fun aFolderEditDoesNotOverwriteUpdatedPackagesOrShell() {
        val edits = DefaultsEdits(directory = "/projects")
        val saved = GuestDefaultValues("curl", "/bin/zsh", "/home")
        assertEquals(saved.copy(directory = "/projects"), edits.applyTo(saved, false))
        assertNull(edits.copy(directory = "").applyTo(saved, false).directory)
        assertTrue(validDefaultPath(null))
        assertTrue(validDefaultPath("/projects/test data"))
        assertFalse(validDefaultPath("relative"))
        assertFalse(validDefaultPath("/root\nhidden"))
        assertFalse(validDefaultPath("/" + "x".repeat(4096)))
    }

    @Test fun presetsRespectThePackageManagerAndKeepManualEntries() {
        val common = developmentPackages(null)
        val apk = developmentPackages("apk")
        val apt = developmentPackages("apt")
        assertEquals(packagePlan(common), packagePlan(apk)!!.intersect(packagePlan(apt)!!.toSet()).toList())
        assertTrue("build-essential" in apt && "build-base" !in apt)
        assertTrue("build-base" in apk && "build-essential" !in apk)
        val existing = "zsh,git\ncurl"
        assertEquals("$existing python3", extendPlan(existing, common))
        assertNull(extendPlan(common, common))
    }

    @Test fun noInvalidOrTruncatedPlanIsApplied() {
        val full = (1..100).joinToString(" ") { "p$it" }
        assertEquals(100, packagePlan(full)?.size)
        assertNull(extendPlan(full, "git"))
        assertNull(packagePlan("git && curl"))
        assertNull(packagePlan("git" + " ".repeat(16_382)))
        assertNull(extendPlan("git --option", "curl"))
    }

    @Test fun searchShowsTheMatchingControlWithoutInventingPartialResults() {
        val hints = listOf("True black", "Terminal colors", "Text size")
        assertEquals("True black", SettingsQuery("BLACK   appearance").match("Appearance", "Paper", hints))
        assertEquals("Paper", SettingsQuery("paper").match("Appearance", "Paper", hints))
        assertNull(SettingsQuery("bell text").match("Appearance", "Paper", hints))
        assertEquals("إعدادات الشّاشة", SettingsQuery("اعدادات الشـاشة").match("المظهر", "", listOf("إعدادات الشّاشة")))
    }
}
