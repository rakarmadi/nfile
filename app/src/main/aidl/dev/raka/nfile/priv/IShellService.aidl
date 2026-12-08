package dev.raka.nfile.priv;

import android.os.ParcelFileDescriptor;

// Runs inside Shizuku's process as the shell user (uid 2000).
interface IShellService {
    // Shizuku calls this transaction code to stop the service.
    void destroy() = 16777114;

    // "exit code\n" followed by stdout+stderr of `sh -c cmd`.
    String exec(String cmd) = 1;

    // Opens a readable file descriptor inside the shell process so previews stay in app-private cache.
    ParcelFileDescriptor openRead(String path) = 2;
}
