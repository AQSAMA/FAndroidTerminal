// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import kotlin.math.roundToInt

/** A local reading, not an identifier. No hardware serials, accounts, or terminal text. */
internal data class DeviceBattery(
    val percent: Int?,
    val status: Status,
    val voltageMv: Int?,
    val temperatureTenthsC: Int?,
) {
    enum class Status { CHARGING, DISCHARGING, NOT_CHARGING, FULL, UNKNOWN }

    // Safe to insert as data: fixed enum and numeric values only, independent of app locale.
    fun toJson(): String =
        """{"percent":$percent,"status":"${status.name.lowercase()}","voltage_mv":$voltageMv,"temperature_tenths_c":$temperatureTenthsC}"""

    companion object {
        fun reading(level: Int, scale: Int, status: Status, voltageMv: Int?, temperatureTenthsC: Int?) =
            DeviceBattery(
                percent = if (scale > 0 && level in 0..scale) (100.0 * level / scale).roundToInt() else null,
                status = status,
                voltageMv = voltageMv?.takeIf { it > 0 },
                temperatureTenthsC = temperatureTenthsC,
            )
    }
}
