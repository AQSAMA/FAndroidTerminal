// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.runtime

/** Immutable execution context. Names form a saved-settings contract; no provider fallback. */
enum class ExecutionMode(
    val identity: String,
    val authority: String,
    val linux: Boolean,
    val needsProvider: Boolean,
) {
    Android("Android · App UID", "App UID", linux = false, needsProvider = false),
    Shizuku("Android · Shizuku", "Shizuku", linux = false, needsProvider = true),
    Root("Android · Device root", "Device root", linux = false, needsProvider = true),
    PRoot("Linux · PRoot · simulated root", "PRoot", linux = true, needsProvider = false),
    Chroot("Linux · Root-chroot · Device root", "chroot · device root", linux = true, needsProvider = true);

    fun requireAndroidShell() {
        require(this == Android || this == Root) { "Mode requires a dedicated transport" }
    }
}
