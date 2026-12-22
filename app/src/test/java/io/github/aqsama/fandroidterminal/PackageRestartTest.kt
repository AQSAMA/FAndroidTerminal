// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import org.junit.Assert.*
import org.junit.Test

class PackageRestartTest {
    private val restart = PackageRestart()

    @Test fun offlineAndOrdinaryExitsCannotOptIn() {
        assertFalse(restart.consume(1))
        for (review in UnkernelStopDialog.entries.filterNot { it == UnkernelStopDialog.Downloads }) {
            restart.confirm(1, review)
            assertFalse(restart.consume(1))
        }
    }

    @Test fun explicitConsentIsOneShotAndBoundToThisBoot() {
        restart.confirm(5, UnkernelStopDialog.Downloads)
        assertTrue(restart.consume(5))
        assertFalse(restart.consume(5))
        restart.confirm(5, UnkernelStopDialog.Downloads)
        assertFalse(restart.consume(6))
        assertFalse(restart.consume(5))
    }

    @Test fun saveFailureOrPlainRetryCannotSilentlyChangeAuthority() {
        restart.confirm(5, UnkernelStopDialog.Downloads)
        restart.clear()
        assertFalse(restart.consume(5))
        restart.confirm(6, UnkernelStopDialog.Downloads)
        restart.confirm(6, UnkernelStopDialog.Recover)
        assertFalse(restart.consume(6))
    }
}
