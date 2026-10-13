package dev.raka.nfile.priv

import kotlin.system.exitProcess

/** Instantiated by Shizuku (by class name, see proguard-rules.pro) in a process running as shell. */
class ShellService : IShellService.Stub() {
    override fun destroy() = exitProcess(0)

    override fun exec(cmd: String): String {
        val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        return "${p.waitFor()}\n$out"
    }
}
