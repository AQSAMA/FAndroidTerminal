// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions

import io.github.aqsama.fandroidterminal.runtime.ExecutionMode

/** No provider session can coexist with a borrowed live view, including archived owners. */
fun canBrowseLive(id: String, owners: List<Pair<String?, ExecutionMode>>): Boolean {
    var owned = false
    for ((target, mode) in owners) {
        if (mode != ExecutionMode.Android && mode != ExecutionMode.PRoot) return false
        if ((target != null) != (mode == ExecutionMode.PRoot)) return false
        if (target == id) owned = true
    }
    return owned
}

/** UI bindings don't count as continuing foreground work; pending PTYs and operations do. */
internal data class ServiceWork(val sessions: Int, val launching: Int, val operation: Boolean) {
    val canReleaseForeground get() = sessions == 0 && launching == 0 && !operation
    val canQueueSession get() = sessions + launching < SessionManager.LIMIT
}

/** Recheck the environment after its spec was prepared across an IO suspension. */
internal fun canStartGuest(id: String, active: Set<String>, batchTargets: Set<String>, ready: Boolean): Boolean =
    ready && id !in active && "workspace-backup" !in active && id !in batchTargets
