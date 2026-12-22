// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceWindowControlsTest {
    @Test fun brightnessIsForegroundOnlyAndReturnsToTheSystem() {
        val written = mutableListOf<Float>()
        val controls = DeviceWindowControls(true, { written.add(it) }, { 0L })
        assertFalse(controls.setBrightness(0.3f))
        assertTrue(written.isEmpty())
        controls.resume()
        assertTrue(written.isEmpty())
        assertFalse(controls.setBrightness(Float.NaN))
        assertTrue(controls.setBrightness(0.01f))
        assertEquals(DeviceWindowControls.MIN_BRIGHTNESS, controls.brightness)
        controls.pause()
        controls.resume()
        assertTrue(controls.resetBrightness())
        assertNull(controls.brightness)
        assertEquals(listOf(DeviceWindowControls.MIN_BRIGHTNESS, -1f, DeviceWindowControls.MIN_BRIGHTNESS, -1f), written)
    }

    @Test fun failedResetCanBeRetriedAndDoesNotReportSuccess() {
        var accepts = true
        val written = mutableListOf<Float>()
        val controls = DeviceWindowControls(true, { value -> if (accepts) written.add(value) else false }, { 0L })
        controls.resume()
        assertTrue(controls.setBrightness(0.6f))
        accepts = false
        assertFalse(controls.resetBrightness())
        assertEquals(0.6f, controls.brightness)
        controls.pause()
        accepts = true
        controls.resume()
        assertTrue(controls.resetBrightness())
        assertNull(controls.brightness)
        assertEquals(listOf(0.6f, 0.6f, -1f), written)
    }

    @Test fun brightnessDenialOnResumeDoesNotLeaveAStaleRequest() {
        var accepts = true
        val controls = DeviceWindowControls(true, { accepts }, { 0L })
        controls.resume()
        assertTrue(controls.setBrightness(0.8f))
        controls.pause()
        accepts = false
        controls.resume()
        assertNull(controls.brightness)
        assertFalse(controls.setBrightness(0.2f))
    }

    @Test fun timerCannotStartInBackgroundAndEndsOnPause() {
        var now = 30L
        val controls = DeviceWindowControls(false, { false }, { now })
        assertFalse(controls.startKeepAwake())
        controls.resume()
        assertTrue(controls.startKeepAwake())
        assertTrue(controls.keepAwakeActive)
        val deadline = controls.wakeUntilMillis
        now = deadline - 1
        controls.expireKeepAwake(deadline)
        assertTrue(controls.keepAwakeActive)
        now = deadline
        controls.expireKeepAwake(deadline)
        assertFalse(controls.keepAwakeActive)
        assertTrue(controls.startKeepAwake())
        controls.pause()
        controls.resume()
        assertFalse(controls.keepAwakeActive)
    }

    @Test fun staleExpiryCannotStopANewerTimerAndStopIsImmediate() {
        var now = 10L
        val controls = DeviceWindowControls(false, { false }, { now })
        controls.resume()
        controls.startKeepAwake()
        val first = controls.wakeUntilMillis
        now += 40L
        controls.startKeepAwake()
        assertEquals(DeviceWindowControls.KEEP_AWAKE_MS, controls.remainingMillis(controls.wakeUntilMillis))
        now = first
        controls.expireKeepAwake(first)
        assertTrue(controls.keepAwakeActive)
        controls.stopKeepAwake()
        assertFalse(controls.keepAwakeActive)
    }
}
