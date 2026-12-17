// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal.sessions;

import android.os.ParcelFileDescriptor;

/** Single-owner, one-shot transport. Explicit transaction IDs preserve the original provider ABI. */
interface IRemoteTerminal {
    int uid() = 0;
    ParcelFileDescriptor open(in IBinder lifetime, String packagedLibrary, String directory) = 1;
    void resize(int rows, int columns, int widthPixels, int heightPixels) = 2;
    int waitForExit() = 3;
    void close() = 4;
    // Reserved Shizuku user-service teardown; the process exits before a reply could arrive.
    oneway void destroy() = 16777114;
}
