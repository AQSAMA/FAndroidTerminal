// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import io.github.aqsama.fandroidterminal.DeviceBattery.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceBatteryTest {
    @Test fun invalidOrMissingReadingsAreNotZeroPercent() {
        for ((level, scale) in listOf(-1 to 100, 0 to 0, 105 to 100, 10 to -1)) {
            val snapshot = DeviceBattery.reading(level, scale, Status.UNKNOWN, -1, null)
            assertNull(snapshot.percent)
            assertEquals(
                """{"percent":null,"status":"unknown","voltage_mv":null,"temperature_tenths_c":null}""",
                snapshot.toJson(),
            )
        }
        assertEquals(0, DeviceBattery.reading(0, 100, Status.DISCHARGING, null, null).percent)
    }

    @Test fun normalizesScaleAndKeepsNegativeTemperatures() {
        assertEquals(
            """{"percent":67,"status":"not_charging","voltage_mv":3900,"temperature_tenths_c":-5}""",
            DeviceBattery.reading(2, 3, Status.NOT_CHARGING, 3900, -5).toJson(),
        )
        assertEquals(100, DeviceBattery.reading(Int.MAX_VALUE, Int.MAX_VALUE, Status.FULL, null, 0).percent)
    }
}
