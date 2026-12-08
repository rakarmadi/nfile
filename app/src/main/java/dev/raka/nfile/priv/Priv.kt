package dev.raka.nfile.priv

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.Volume
import dev.raka.nfile.fs.Volumes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Runs shell commands with more rights than the app: root (su) or shell (Shizuku). */
interface Shell {
    val label: String
    /** Exit code and combined output. */
    suspend fun exec(cmd: String): Pair<Int, String>
    /** Copies a readable privileged file into [dst] (typically app-private cache). */
    suspend fun copyOut(path: String, dst: File)
}

object RootShell : Shell {
    override val label = "root"

    override suspend fun exec(cmd: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor() to out
    }

    override suspend fun copyOut(path: String, dst: File) = withContext(Dispatchers.IO) {
        val p = ProcessBuilder("su", "-c", "cat -- ${Priv.q(path)}").start()
        p.outputStream.close()
        try {
            dst.parentFile?.mkdirs()
            p.inputStream.use { input -> dst.outputStream().use { input.copyTo(it, 1 shl 16) } }
            val err = p.errorStream.bufferedReader().readText().trim()
            val code = p.waitFor()
            if (code != 0) {
                dst.delete()
                throw IOException(err.ifEmpty { "Failed to read file (code $code)" })
            }
        } catch (t: Throwable) {
            p.destroy()
            dst.delete()
            throw t
        }
    }

    /** Triggers the root manager's grant prompt on first use. */
    suspend fun available(): Boolean = runCatching { exec("id -u").second.trim() == "0" }.getOrDefault(false)
}

object ShizukuShell : Shell {
    override val label = "Shizuku"
    private lateinit var pkg: String
    @Volatile private var service: IShellService? = null
    private val bindLock = Mutex()

    private var listening = false

    fun init(ctx: Context) {
        pkg = ctx.packageName
        if (listening) return
        listening = true
        Shizuku.addBinderReceivedListenerSticky { Priv.changed() }
        Shizuku.addBinderDeadListener {
            service = null
            Priv.changed()
        }
        Shizuku.addRequestPermissionResultListener { _, _ -> Priv.changed() }
    }

    fun requestPermission() = Shizuku.requestPermission(1)

    val running: Boolean get() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    val granted: Boolean get() = running && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(pkg, ShellService::class.java.name))
            .daemon(false).processNameSuffix("shell").version(2)
    }

    private suspend fun service(): IShellService {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        if (!granted) throw IOException("Shizuku not running or not allowed")
        return bindLock.withLock {
            service?.takeIf { it.asBinder().isBinderAlive } ?: suspendCancellableCoroutine { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        val s = IShellService.Stub.asInterface(binder)
                        service = s
                        if (cont.isActive) cont.resume(s)
                    }

                    override fun onServiceDisconnected(name: ComponentName) {
                        service = null
                    }
                }
                try {
                    Shizuku.bindUserService(args, conn)
                } catch (e: Exception) {
                    cont.resumeWithException(IOException("Failed to contact Shizuku: ${e.message}"))
                }
            }
        }
    }

    override suspend fun exec(cmd: String): Pair<Int, String> {
        val s = service()
        val raw = withContext(Dispatchers.IO) { s.exec(cmd) }
        val nl = raw.indexOf('\n')
        return raw.substring(0, nl).toInt() to raw.substring(nl + 1)
    }

    override suspend fun copyOut(path: String, dst: File) {
        val s = service()
        withContext(Dispatchers.IO) {
            val pfd = s.openRead(path) ?: throw IOException("Failed to open file")
            dst.parentFile?.mkdirs()
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    dst.outputStream().use { input.copyTo(it, 1 shl 16) }
                }
            } catch (t: Throwable) {
                dst.delete()
                throw t
            }
        }
    }
}

/**
 * Folders the app itself cannot touch: Android/data, Android/obb, and anything outside the storage volumes.
 * Listing and file operations there go through [shell] with toybox commands.
 */
object Priv {
    /** Root when the user enabled it, else Shizuku when granted. */
    var rootEnabled = false

    private val _version = MutableStateFlow(0)
    /** Bumps when root/Shizuku availability may have changed. */
    val version: StateFlow<Int> = _version.asStateFlow()
    fun changed() {
        _version.value++
    }

    val shell: Shell? get() = if (rootEnabled) RootShell else ShizukuShell.takeIf { it.granted }

    fun restricted(path: String, volumes: List<Volume>): Boolean {
        val vol = Volumes.of(volumes, path) ?: return true
        val rel = path.removePrefix(vol.path)
        return listOf("/Android/data", "/Android/obb").any { rel == it || rel.startsWith("$it/") }
    }

    fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun need(): Shell = shell ?: throw IOException("This folder needs Shizuku or root. Enable it in Tools.")

    /** Runs [cmd]; non-zero exit becomes an IOException with the command's own message. */
    suspend fun run(cmd: String): String {
        val (code, out) = need().exec(cmd)
        if (code != 0) throw IOException(out.lineSequence().firstOrNull { it.isNotBlank() }?.substringAfterLast(": ")?.trim() ?: "Failed (code $code)")
        return out
    }

    /** Lists [dir] in ARG_MAX-safe batches; broken symlinks fall back to lstat instead of disappearing. */
    suspend fun list(dir: String): List<Entry> {
        val (code, out) = need().exec(
            "cd -- ${q(dir)} || exit 3; " +
                "find . -mindepth 1 -maxdepth 1 -exec sh -c " +
                "'for f; do stat -L -c \"%f/%s/%Y/%n\" -- \"\$f\" 2>/dev/null || stat -c \"%f/%s/%Y/%n\" -- \"\$f\" 2>/dev/null; done' _ {} +; exit 0",
        )
        if (code == 3) throw IOException(out.trim().substringAfterLast(": ").ifEmpty { "Folder cannot be opened" })
        return parseStat(dir, out)
    }

    fun parseStat(dir: String, out: String): List<Entry> = out.lineSequence().mapNotNull { line ->
        val p = line.split('/', limit = 4)
        if (p.size < 4) return@mapNotNull null
        val name = p[3].removePrefix("./")
        if (name.isEmpty()) return@mapNotNull null
        val mode = p[0].toIntOrNull(16) ?: return@mapNotNull null
        val isDir = (mode and 0xF000) == 0x4000
        Entry("${dir.trimEnd('/')}/$name", name, isDir, if (isDir) 0 else p[1].toLongOrNull() ?: 0, (p[2].toLongOrNull() ?: 0) * 1000)
    }.toList()

    suspend fun copyOut(path: String, dst: File) = need().copyOut(path, dst)

    suspend fun exists(path: String) = need().exec("[ -e ${q(path)} ] || [ -L ${q(path)} ]").first == 0

    suspend fun isDir(path: String) = need().exec("[ -d ${q(path)} ]").first == 0

    /** "name (1).ext" style, checked through the shell. */
    suspend fun freeName(path: String, isDir: Boolean): String {
        val parent = path.substringBeforeLast('/')
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val (base, ext) = if (isDir || dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
        var i = 1
        while (true) {
            val c = "$parent/$base ($i)$ext"
            if (!exists(c)) return c
            i++
        }
    }
}
