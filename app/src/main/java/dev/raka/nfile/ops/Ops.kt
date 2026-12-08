package dev.raka.nfile.ops

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dev.raka.nfile.fs.TrashBin
import dev.raka.nfile.fs.Volume
import dev.raka.nfile.fs.Volumes
import dev.raka.nfile.fs.deleteTreeNoFollow
import dev.raka.nfile.fs.freeName
import dev.raka.nfile.fs.isSafeEntryName
import dev.raka.nfile.fs.isWithin
import dev.raka.nfile.fs.safeChild
import dev.raka.nfile.fs.stripSymlinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import dev.raka.nfile.fs.Archive
import dev.raka.nfile.fs.SevenZip
import dev.raka.nfile.priv.Priv
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.net.Conn
import dev.raka.nfile.net.LocalStore
import dev.raka.nfile.net.RemoteFs
import dev.raka.nfile.net.Remotes
import dev.raka.nfile.net.deleteTree
import dev.raka.nfile.net.rjoin
import dev.raka.nfile.net.rparent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed interface Op {
    data class Copy(val srcs: List<String>, val destDir: String, val move: Boolean) : Op
    data class Import(val uris: List<Uri>, val destDir: String) : Op
    data class Trash(val paths: List<String>) : Op
    /** [conn] set: paths are on that server. */
    data class Delete(val paths: List<String>, val conn: Conn? = null) : Op
    data class Restore(val items: List<TrashBin.Item>) : Op
    data class Purge(val items: List<TrashBin.Item>) : Op
    /** [inners]: paths inside the archive ("" = everything); each lands under [destDir] by its own name. */
    data class Extract(val archive: String, val inners: List<String>, val destDir: String) : Op
    /** Format from [out]'s extension: .7z or .zip. */
    data class Compress(val srcs: List<String>, val out: String, val password: String?) : Op
    /** Copy/move where either side is a server ([from]/[to] null = local disk). */
    data class Transfer(val from: Conn?, val srcs: List<String>, val to: Conn?, val destDir: String, val move: Boolean) : Op
}

data class OpStatus(
    val id: Long, val title: String, val detail: String,
    val done: Long, val total: Long, val bytes: Boolean,
    val current: String, val speed: Long, val paused: Boolean, val queued: Boolean,
    /** False while an external process (7zz) does the work: it cannot be paused, only cancelled. */
    val pausable: Boolean,
) {
    val fraction: Float get() = if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
}

class OpResult(val message: String, val undo: Op? = null)

enum class Resolution { Overwrite, Skip, Rename }

class Conflict(val name: String, val merge: Boolean, val srcSize: Long, val srcModified: Long, val dstSize: Long, val dstModified: Long) {
    internal val answer = CompletableDeferred<Pair<Resolution, Boolean>>()
    fun answer(r: Resolution, applyToAll: Boolean) = answer.complete(r to applyToAll)
}

internal class ConflictPolicies {
    var folder: Resolution? = null
    var file: Resolution? = null
    fun get(merge: Boolean): Resolution? = if (merge) folder else file
    fun set(merge: Boolean, r: Resolution) {
        if (merge) folder = r else file = r
    }
}

private class Task(val id: Long, val op: Op, val title: String, val detail: String, val bytes: Boolean) {
    @Volatile var done = 0L
    @Volatile var total = 0L
    @Volatile var current = ""
    @Volatile var queued = true
    @Volatile var pausable = true
    var lastDone = 0L
    var speed = 0L
    val paused = MutableStateFlow(false)
    val policies = ConflictPolicies()
    var job: Job? = null
    val errors = ArrayList<String>()

    suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        if (paused.value) paused.first { !it }
    }

    /** For copy loops inside non-suspending callbacks (stream bodies handed to a library). */
    fun checkpointBlocking(job: Job) {
        job.ensureActive()
        if (paused.value) runBlocking { paused.first { !it } }
    }

    fun snapshot() = OpStatus(id, title, detail, done, total, bytes, current, speed, paused.value, queued, pausable)
}

/**
 * App-wide operation queue. Ops run on IO; OpService only keeps the process alive and mirrors [status]
 * into a notification. Ops touching the same volume run one at a time; different volumes run in parallel.
 */
object Ops {
    private const val CHUNK = 8L shl 20

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tasks = MutableStateFlow<List<Task>>(emptyList())
    private val _status = MutableStateFlow<List<OpStatus>>(emptyList())
    val status: StateFlow<List<OpStatus>> = _status.asStateFlow()
    val conflict = MutableStateFlow<Conflict?>(null)
    private val conflictLock = Mutex()
    /** Fires after any op finishes; open folders reload. */
    val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val results = MutableSharedFlow<OpResult>(extraBufferCapacity = 8)
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val ids = AtomicLong()
    private var ticker: Job? = null
    private lateinit var app: Context

    fun enqueue(ctx: Context, op: Op) {
        app = ctx.applicationContext
        val vols = Volumes.list(app)
        val (title, detail) = describe(op)
        val task = Task(ids.incrementAndGet(), op, title, detail, op is Op.Copy || op is Op.Import || op is Op.Extract || op is Op.Compress || op is Op.Transfer)
        tasks.update { it + task }
        publish()
        app.startForegroundService(Intent(app, OpService::class.java))
        task.job = scope.launch {
            val result = try {
                withLocks(lockKeys(op, vols)) {
                    task.queued = false
                    execute(task, vols)
                }
            } catch (_: CancellationException) {
                OpResult("${task.title}: canceled")
            } catch (e: Exception) {
                OpResult("Failed: ${e.message}")
            }
            withContext(NonCancellable) {
                tasks.update { it - task }
                publish()
                changed.tryEmit(Unit)
                results.emit(result)
            }
        }
        startTicker()
    }

    fun togglePause(id: Long) {
        tasks.value.find { it.id == id }?.paused?.update { !it }
        publish()
    }

    fun cancel(id: Long) {
        tasks.value.find { it.id == id }?.job?.cancel()
    }

    fun cancelAll() = tasks.value.forEach { it.job?.cancel() }

    private fun publish() {
        _status.value = tasks.value.map { it.snapshot() }
    }

    private fun startTicker(): Unit = synchronized(this) {
        if (ticker != null) return
        ticker = scope.launch {
            while (true) {
                delay(500)
                synchronized(this@Ops) {
                    if (tasks.value.isEmpty()) {
                        ticker = null
                        return@launch
                    }
                }
                tasks.value.forEach { t ->
                    val d = t.done
                    t.speed = (d - t.lastDone) * 2
                    t.lastDone = d
                }
                publish()
            }
        }
    }

    private suspend fun <T> withLocks(keys: List<String>, block: suspend () -> T): T =
        if (keys.isEmpty()) block() else locks.getOrPut(keys[0]) { Mutex() }.withLock { withLocks(keys.drop(1), block) }

    private fun lockKeys(op: Op, vols: List<Volume>): List<String> {
        val paths = when (op) {
            is Op.Copy -> op.srcs + op.destDir
            is Op.Import -> listOf(op.destDir)
            is Op.Trash -> op.paths
            is Op.Delete -> if (op.conn != null) return listOf("net:${op.conn.id}") else op.paths
            is Op.Restore -> op.items.map { it.root }
            is Op.Purge -> op.items.map { it.root }
            is Op.Extract -> listOf(op.archive, op.destDir)
            is Op.Compress -> op.srcs + op.out
            is Op.Transfer -> return listOfNotNull(
                op.from?.let { "net:${it.id}" } ?: op.srcs.firstOrNull()?.let { Volumes.of(vols, it)?.path ?: "/" },
                op.to?.let { "net:${it.id}" } ?: (Volumes.of(vols, op.destDir)?.path ?: "/"),
            ).distinct().sorted()
        }
        return paths.map { Volumes.of(vols, it)?.path ?: "/" }.distinct().sorted()
    }

    private fun describe(op: Op): Pair<String, String> = when (op) {
        is Op.Copy -> "${if (op.move) "Moving" else "Copying"} ${op.srcs.size} items" to
            "${File(op.srcs.first()).parentFile?.name} → ${File(op.destDir).name}"
        is Op.Import -> "Importing ${op.uris.size} items" to "→ ${File(op.destDir).name}"
        is Op.Trash -> "Moving ${op.paths.size} items to Trash" to ""
        is Op.Delete -> "Permanently deleting ${op.paths.size} items" to ""
        is Op.Restore -> "Restoring ${op.items.size} items" to ""
        is Op.Purge -> "Permanently deleting ${op.items.size} items" to "Trash"
        is Op.Extract -> "Extracting ${File(op.archive).name}" to "→ ${File(op.destDir).name}"
        is Op.Compress -> "Compressing ${op.srcs.size} items" to "→ ${File(op.out).name}"
        is Op.Transfer -> "${if (op.move) "Moving" else "Copying"} ${op.srcs.size} items" to
            "${op.from?.name ?: "Phone"} → ${op.to?.name ?: "Phone"}/${op.destDir.trimEnd('/').substringAfterLast('/')}"
    }

    private fun Task.result(message: String, undo: Op? = null) = OpResult(
        if (errors.isEmpty()) message else "$message · ${errors.size} failed: ${errors.first()}",
        undo,
    )

    private suspend fun execute(t: Task, vols: List<Volume>): OpResult = when {
        t.op is Op.Transfer -> network(t, t.op)
        t.op is Op.Delete && t.op.conn != null -> {
            val fs = Remotes.open(t.op.conn)
            try {
                val n = eachItem(t, t.op.paths, { it.substringAfterLast('/') }) { p ->
                    fs.deleteTree(fs.stat(p) ?: throw IOException("not found"))
                }.size
                t.result("$n items permanently deleted")
            } finally {
                fs.close()
            }
        }
        privPaths(t.op).any { Priv.restricted(it, vols) } -> privileged(t, t.op)
        else -> local(t, vols)
    }

    private fun privPaths(op: Op): List<String> = when (op) {
        is Op.Copy -> op.srcs + op.destDir
        is Op.Delete -> op.paths
        is Op.Trash -> op.paths
        is Op.Import -> listOf(op.destDir)
        is Op.Extract -> listOf(op.destDir)
        is Op.Compress -> op.srcs + op.out
        is Op.Restore, is Op.Purge, is Op.Transfer -> emptyList()
    }

    // ponytail: shell ops have per-item progress only and auto-rename on conflicts ("x (1)"); add the conflict
    // dialog here if overwriting inside Android/data turns out to matter.
    private suspend fun privileged(t: Task, op: Op): OpResult = when (op) {
        is Op.Copy -> {
            val destNorm = op.destDir.trimEnd('/')
            val verb = if (op.move) "move" else "copy"
            for (s in op.srcs) {
                val srcNorm = s.trimEnd('/')
                if (destNorm == srcNorm || destNorm.startsWith("$srcNorm/")) throw IOException("cannot $verb a folder into itself")
            }
            val n = eachItem(t, op.srcs, { File(it).name }) { src ->
                var dst = "$destNorm/${File(src).name}"
                if (dst == src && op.move) return@eachItem
                if (Priv.exists(dst)) dst = Priv.freeName(dst, isDir = Priv.isDir(src))
                Priv.run((if (op.move) "mv -- " else "cp -r -- ") + "${Priv.q(src)} ${Priv.q(dst)}")
            }.size
            t.result("$n items ${if (op.move) "moved" else "copied"} to ${File(op.destDir).name}")
        }
        is Op.Delete -> {
            val n = eachItem(t, op.paths, { File(it).name }) { Priv.run("rm -rf -- ${Priv.q(it)}") }.size
            t.result("$n items permanently deleted")
        }
        else -> throw IOException("Not supported in this folder")
    }

    private suspend fun local(t: Task, vols: List<Volume>): OpResult = when (val op = t.op) {
        is Op.Copy -> copy(t, op, vols)
        is Op.Import -> import(t, op)
        is Op.Trash -> {
            val items = eachItem(t, op.paths, { File(it).name }) { p ->
                val vol = Volumes.of(vols, p) ?: throw IOException("unknown location")
                TrashBin.put(p, vol.path)
            }
            t.result("${items.size} items moved to Trash", Op.Restore(items).takeIf { items.isNotEmpty() })
        }
        is Op.Delete -> {
            val n = eachItem(t, op.paths, { File(it).name }) { p ->
                if (!deleteTreeNoFollow(File(p))) throw IOException("failed to delete")
            }.size
            t.result("$n items permanently deleted")
        }
        is Op.Restore -> {
            val restored = eachItem(t, op.items, { it.name }) { TrashBin.restore(it) }
            t.result("${restored.size} items restored")
        }
        is Op.Extract -> extract(t, op)
        is Op.Compress -> compress(t, op)
        is Op.Transfer -> network(t, op)
        is Op.Purge -> {
            val n = eachItem(t, op.items, { it.name }) { TrashBin.purge(it) }.size
            t.result("$n items permanently deleted")
        }
    }

    /** Runs [action] per item with count progress; per-item failures are collected, not fatal. */
    private suspend fun <I, R> eachItem(t: Task, items: List<I>, name: (I) -> String, action: suspend (I) -> R): List<R> {
        t.total = items.size.toLong()
        val out = ArrayList<R>()
        for (item in items) {
            t.checkpoint()
            t.current = name(item)
            try {
                out += action(item)
            } catch (e: IOException) {
                t.errors += "${name(item)}: ${e.message}"
            }
            t.done++
        }
        return out
    }

    private suspend fun copy(t: Task, op: Op.Copy, vols: List<Volume>): OpResult {
        val dest = File(op.destDir)
        val destVol = Volumes.of(vols, dest.path)?.path
        val verb = if (op.move) "move" else "copy"
        for (s in op.srcs) {
            if (dest.path == s || dest.path.startsWith("$s/")) throw IOException("cannot $verb a folder into itself")
        }
        t.current = "Calculating…"
        val srcs = op.srcs.map(::File)
        val rename = srcs.map { op.move && Volumes.of(vols, it.path)?.path == destVol }
        t.total = srcs.indices.sumOf { if (rename[it]) 0L else sizeOf(srcs[it]) }
        var ok = 0
        for (i in srcs.indices) {
            t.checkpoint()
            if (transfer(t, srcs[i], File(dest, srcs[i].name), op.move, rename[i])) ok++
        }
        return t.result("$ok items ${if (op.move) "moved" else "copied"} to ${dest.name}")
    }

    /** Returns true when [src] fully arrived at [target]. Folders merge into existing folders. */
    private suspend fun transfer(t: Task, src: File, target: File, move: Boolean, sameVolume: Boolean): Boolean {
        t.checkpoint()
        var dst = target
        try {
            if (src.path == dst.path) {
                if (move) return true
                dst = freeName(dst) // copy into its own folder: "name (1)"
            } else if (dst.exists()) {
                val merge = src.isDirectory && dst.isDirectory
                when (resolve(t, src.name, src.length(), src.lastModified(), dst, merge)) {
                    Resolution.Skip -> {
                        if (!(move && sameVolume)) t.done += sizeOf(src)
                        return false
                    }
                    Resolution.Rename -> dst = freeName(dst)
                    Resolution.Overwrite -> if (!merge && !deleteTreeNoFollow(dst)) throw IOException("failed to overwrite")
                }
            }
            if (move && sameVolume && !dst.exists()) {
                t.current = src.name
                if (src.renameTo(dst)) return true
            }
            if (src.isDirectory) {
                if (!dst.isDirectory && !dst.mkdirs()) throw IOException("failed to create folder")
                var all = true
                for (c in src.listFiles().orEmpty()) {
                    if (!transfer(t, c, File(dst, c.name), move, sameVolume)) all = false
                }
                dst.setLastModified(src.lastModified())
                if (move && all) src.delete()
                return all
            }
            copyFile(t, src, dst, sync = move)
            if (move && !src.delete()) t.errors += "${src.name}: source cannot be deleted"
            return true
        } catch (e: IOException) {
            t.errors += "${src.name}: ${e.message}"
            return false
        }
    }

    private suspend fun copyFile(t: Task, src: File, dst: File, sync: Boolean) {
        t.current = src.name
        try {
            FileInputStream(src).use { fis ->
                FileOutputStream(dst).use { fos ->
                    val i = fis.channel
                    val o = fos.channel
                    val size = i.size()
                    var pos = 0L
                    while (pos < size) {
                        t.checkpoint()
                        val n = i.transferTo(pos, minOf(CHUNK, size - pos), o)
                        if (n <= 0) throw IOException("stalled at ${pos}/${size} bytes")
                        pos += n
                        t.done += n
                    }
                    // Moving deletes the source next: make sure the bytes are on disk first.
                    if (sync) fos.fd.sync()
                }
            }
            dst.setLastModified(src.lastModified())
        } catch (e: Throwable) {
            dst.delete()
            throw e
        }
    }

    private suspend fun resolve(t: Task, name: String, srcSize: Long, srcModified: Long, dst: File, merge: Boolean): Resolution =
        resolve(t, name, srcSize, srcModified, dst.length(), dst.lastModified(), merge)

    private suspend fun resolve(t: Task, name: String, srcSize: Long, srcModified: Long, dstSize: Long, dstModified: Long, merge: Boolean): Resolution {
        t.policies.get(merge)?.let { return it }
        val c = Conflict(name, merge, srcSize, srcModified, dstSize, dstModified)
        val (r, all) = conflictLock.withLock {
            conflict.value = c
            try { c.answer.await() } finally { conflict.value = null }
        }
        if (all) t.policies.set(merge, r)
        return r
    }

    /**
     * Any direction between disk and servers through [RemoteFs]: each side gets its own session for the whole op.
     * Same conflict dialog as local copies; a move deletes each source only after it fully arrived.
     */
    private suspend fun network(t: Task, op: Op.Transfer): OpResult {
        val job = currentCoroutineContext().job
        val sameServer = op.from?.id == op.to?.id
        val localDestRoot = if (op.to == null) File(op.destDir) else null
        val src = op.from?.let { withContext(Dispatchers.IO) { Remotes.open(it) } } ?: LocalStore
        val dst = try {
            op.to?.let { withContext(Dispatchers.IO) { Remotes.open(it) } } ?: LocalStore
        } catch (e: Exception) {
            src.close()
            throw e
        }
        try {
            t.current = "Calculating…"
            val roots = op.srcs.mapNotNull { p -> src.stat(p).also { if (it == null) t.errors += "${p.substringAfterLast('/')}: not found" } }
            if (sameServer) {
                val destNorm = op.destDir.trimEnd('/')
                val verb = if (op.move) "move" else "copy"
                for (e in roots) {
                    val srcNorm = e.path.trimEnd('/')
                    if (e.isDir && (destNorm == srcNorm || destNorm.startsWith("$srcNorm/"))) {
                        throw IOException("cannot $verb a folder into itself")
                    }
                }
            }
            t.total = roots.sumOf { treeSize(src, it, job) }
            var ok = 0
            for (e in roots) {
                if (!isSafeEntryName(e.name)) {
                    t.errors += "${e.name}: unsafe file name"
                    continue
                }
                if (send(t, job, src, e, dst, rjoin(op.destDir, e.name), op.move, sameServer, localDestRoot)) ok++
            }
            return t.result("$ok items ${if (op.move) "moved" else "copied"} to ${op.to?.name ?: "Phone"}")
        } finally {
            src.close()
            dst.close()
        }
    }

    private fun treeSize(fs: RemoteFs, e: Entry, job: Job): Long {
        job.ensureActive()
        return if (e.isDir) fs.list(e.path).sumOf { treeSize(fs, it, job) } else e.size
    }

    /** Returns true when [e] fully arrived at [target0]. */
    private suspend fun send(
        t: Task, job: Job, src: RemoteFs, e: Entry, dst: RemoteFs, target0: String,
        move: Boolean, sameServer: Boolean, localDestRoot: File?,
    ): Boolean {
        t.checkpoint()
        var target = target0
        try {
            if (!isSafeEntryName(e.name)) throw IOException("unsafe file name")
            if (localDestRoot != null && !isWithin(localDestRoot, File(target))) throw IOException("path escapes destination folder")
            if (sameServer && target.trimEnd('/') == e.path.trimEnd('/')) {
                if (move) return true
                target = freeRemoteName(dst, target, e.isDir)
            } else {
                val existing = dst.stat(target)
                if (existing != null) {
                    val merge = e.isDir && existing.isDir
                    when (resolve(t, e.name, e.size, e.modified, existing.size, existing.modified, merge)) {
                        Resolution.Skip -> {
                            t.done += if (e.isDir) treeSize(src, e, job) else e.size
                            return false
                        }
                        Resolution.Rename -> target = freeRemoteName(dst, target, e.isDir)
                        Resolution.Overwrite -> if (!merge) dst.deleteTree(existing)
                    }
                }
            }
            if (e.isDir) {
                if (dst.stat(target) == null) dst.mkdir(target)
                var all = true
                for (c in src.list(e.path)) {
                    if (!isSafeEntryName(c.name)) {
                        t.errors += "${c.name}: unsafe file name"
                        all = false
                        continue
                    }
                    if (!send(t, job, src, c, dst, rjoin(target, c.name), move, sameServer, localDestRoot)) all = false
                }
                if (move && all) src.deleteDir(e.path)
                return all
            }
            t.current = e.name
            try {
                src.read(e.path).use { input ->
                    dst.write(target, e.size) { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            t.checkpointBlocking(job)
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            t.done += n
                        }
                    }
                }
            } catch (x: Throwable) {
                runCatching { dst.deleteFile(target) } // no half files
                throw x
            }
            if (dst === LocalStore && e.modified > 0) File(target).setLastModified(e.modified)
            if (move) src.deleteFile(e.path)
            return true
        } catch (x: IOException) {
            t.errors += "${e.name}: ${x.message}"
            return false
        }
    }

    private fun freeRemoteName(fs: RemoteFs, path: String, isDir: Boolean): String {
        val parent = rparent(path)
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val (base, ext) = if (isDir || dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot)
        var i = 1
        while (true) {
            val c = rjoin(parent, "$base ($i)$ext")
            if (fs.stat(c) == null) return c
            i++
        }
    }

    private suspend fun sizeOf(f: File): Long {
        if (!f.isDirectory) return f.length()
        var sum = 0L
        var n = 0
        for (c in f.walkTopDown()) {
            if ((++n and 255) == 0) currentCoroutineContext().ensureActive()
            if (c.isFile) sum += c.length()
        }
        return sum
    }

    /** Runs 7zz for [t]: percent progress maps onto [Task.total]; cancelling the op kills the process. */
    private suspend fun sevenZip(t: Task, args: List<String>, dir: File? = null): SevenZip.Result {
        val total = t.total
        val run = SevenZip.Run { pct, file ->
            t.done = total * pct / 100
            if (file.isNotEmpty()) t.current = file.substringAfterLast('/')
        }
        return SevenZip.runCancellable(args, run, dir)
    }

    /**
     * 7zz extracts the selection with full paths into a hidden temp folder next to the target; each selected
     * item is then renamed into place by its own name ("docs/bab" lands as dest/bab), with the usual conflict dialog.
     */
    private suspend fun extract(t: Task, op: Op.Extract): OpResult {
        val idx = Archive.index(op.archive)
        val dest = File(op.destDir)
        val names = op.inners.flatMap { idx.filesUnder(it) }.distinct()
        if (names.isEmpty()) return t.result("No files to extract")
        t.total = names.sumOf { idx.files.getValue(it).size.coerceAtLeast(0) }
        t.pausable = false
        val tmp = File(dest, ".nfile-x-${t.id}-${System.currentTimeMillis()}")
        val list = File(app.cacheDir, "x${t.id}.txt")
        try {
            val r = sevenZip(
                t,
                listOf("x", "-y", "-bso0", "-bsp1", "-spd", "-scsUTF-8", "-o${tmp.path}") +
                    SevenZip.pw(Archive.passwords[op.archive]) + op.archive + Archive.selection(idx, names, list),
            )
            if (!r.ok) {
                if (r.needsPassword) Archive.passwords.remove(op.archive)
                throw IOException(r.message)
            }
            stripSymlinks(tmp)
            t.done = t.total
            t.pausable = true
            val tops = op.inners.flatMap { if (it.isEmpty()) tmp.listFiles().orEmpty().toList() else listOf(File(tmp, it)) }
                .filter { it.exists() && isWithin(tmp, it) }.distinct()
            var ok = 0
            for (src in tops) if (transfer(t, src, File(dest, src.name), move = true, sameVolume = true)) ok++
            return t.result("$ok items extracted to ${dest.name}")
        } finally {
            list.delete()
            deleteTreeNoFollow(tmp)
        }
    }

    private suspend fun compress(t: Task, op: Op.Compress): OpResult {
        val out = File(op.out)
        val sevenZ = out.extension.equals("7z", ignoreCase = true)
        t.total = op.srcs.sumOf { sizeOf(File(it)) }
        t.pausable = false
        val list = File(app.cacheDir, "c${t.id}.txt")
        try {
            // Sources share one folder (they come from one selection): archive them by name, relative to it.
            list.writeText(op.srcs.joinToString("\n") { File(it).name })
            val encrypt = if (op.password == null) emptyList() else listOf(if (sevenZ) "-mhe=on" else "-mem=AES256")
            val r = sevenZip(
                t,
                listOf("a", "-y", "-bso0", "-bsp1", "-spd", "-scsUTF-8", if (sevenZ) "-t7z" else "-tzip", "-mx=5") +
                    SevenZip.pw(op.password) + encrypt + out.path + "@${list.path}",
                dir = File(op.srcs.first()).parentFile,
            )
            if (!r.ok) throw IOException(r.message)
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            list.delete()
        }
        return t.result("${op.srcs.size} items compressed to ${out.name}")
    }

    /** Drops from other apps (DeX): content URIs, always renamed on conflict. */
    private suspend fun import(t: Task, op: Op.Import): OpResult {
        val cr = app.contentResolver
        val meta = op.uris.map { uri ->
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) (c.getString(0) ?: "file") to c.getLong(1) else null
            } ?: (uri.lastPathSegment ?: "file") to 0L
        }
        t.total = meta.sumOf { it.second }
        val buf = ByteArray(1 shl 20)
        var ok = 0
        for ((i, uri) in op.uris.withIndex()) {
            t.checkpoint()
            val rawName = meta[i].first.replace('/', '_').replace('\\', '_').replace('\u0000', '_').trim()
            val name = if (rawName.isEmpty() || rawName == "." || rawName == "..") "file" else rawName
            var dst = safeChild(File(op.destDir), name)
            if (dst.exists()) dst = freeName(dst)
            t.current = name
            try {
                (cr.openInputStream(uri) ?: throw IOException("cannot be read")).use { input ->
                    FileOutputStream(dst).use { out ->
                        while (true) {
                            t.checkpoint()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            t.done += n
                        }
                    }
                }
                ok++
            } catch (e: IOException) {
                dst.delete()
                t.errors += "$name: ${e.message}"
            } catch (e: CancellationException) {
                dst.delete()
                throw e
            }
        }
        return t.result("$ok items imported to ${File(op.destDir).name}")
    }
}
