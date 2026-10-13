package dev.raka.nfile.priv;

// Runs inside Shizuku's process as the shell user (uid 2000).
interface IShellService {
    // Shizuku calls this transaction code to stop the service.
    void destroy() = 16777114;

    // "exit code\n" followed by stdout+stderr of `sh -c cmd`.
    String exec(String cmd) = 1;
}
