package dev.raka.nfile.fs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext

/** One full walk of a volume: folder sizes, large files, old downloads, duplicates. */
object Analyzer {
    const val LARGE = 100_000_000L
    const val DUP_MIN = 100_000L
    const val OLD_DAYS = 90
    private const val PARTIAL = 64 * 1024L

    class DupGroup(val size: Long, val paths: List<String>) {
        val wasted: Long get() = size * (paths.size - 1)
    }

    class Result(
        val root: String, val at: Long, val files: Int,
        val dirSizes: Map<String, Long>, val large: List<Entry>, val oldDownloads: List<Entry>, val dupes: List<DupGroup>,
    )

    sealed interface State {
        data object Idle : State
        data class Scanning(val phase: String, val count: Int) : State
        data class Done(val result: Result) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    fun start(scope: CoroutineScope, root: String, downloads: String) {
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            _state.value = State.Scanning("Scanning", 0)
            _state.value = try {
                State.Done(scan(root, downloads) { phase, n -> _state.value = State.Scanning(phase, n) })
            } catch (e: IOException) {
                State.Failed(e.message ?: "Scan failed")
            }
        }
    }

    /** Drops trashed/deleted paths from the current result without a rescan. */
    fun forget(paths: Collection<String>) {
        val r = (_state.value as? State.Done)?.result ?: return
        val gone = paths.toHashSet()
        _state.value = State.Done(
            Result(
                r.root, r.at, r.files, r.dirSizes,
                r.large.filter { it.path !in gone }, r.oldDownloads.filter { it.path !in gone },
                r.dupes.map { DupGroup(it.size, it.paths.filter { p -> p !in gone }) }.filter { it.paths.size > 1 },
            ),
        )
    }

    suspend fun scan(root: String, downloads: String, now: Long = System.currentTimeMillis(), progress: (String, Int) -> Unit = { _, _ -> }): Result {
        val ctx = currentCoroutineContext()
        val sizes = HashMap<String, Long>()
        val stack = ArrayDeque<Long>()
        val bySize = HashMap<Long, MutableList<String>>()
        val large = PriorityQueue<Entry>(compareBy { it.size })
        val old = ArrayList<Entry>()
        val trash = "$root/${TrashBin.DIR}/"
        val oldCutoff = now - OLD_DAYS * 86_400_000L
        var count = 0
        Files.walkFileTree(Paths.get(root), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                stack.addLast(0)
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                val size = attrs.size()
                stack[stack.lastIndex] += size
                if (++count % 2000 == 0) {
                    ctx.ensureActive()
                    progress("Scanning", count)
                }
                val p = file.toString()
                if (p.startsWith(trash)) return FileVisitResult.CONTINUE
                val e by lazy { Entry(p, file.fileName.toString(), false, size, attrs.lastModifiedTime().toMillis()) }
                if (size >= DUP_MIN) bySize.getOrPut(size) { ArrayList(2) } += p
                if (size >= LARGE) {
                    large += e
                    if (large.size > 100) large.poll()
                }
                if (p.startsWith("$downloads/") && attrs.lastModifiedTime().toMillis() < oldCutoff) old += e
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                val total = stack.removeLast()
                sizes[dir.toString()] = total
                if (stack.isNotEmpty()) stack[stack.lastIndex] += total
                return FileVisitResult.CONTINUE
            }
        })
        val dupes = duplicates(bySize.values.filter { it.size > 1 }, ctx) { n -> progress("Finding duplicates", n) }
        return Result(
            root, now, count, sizes,
            large.sortedByDescending { it.size }, old.sortedByDescending { it.size }, dupes,
        )
    }

    /** Same size → same first 64 KB → same full hash. Each stage only reads what the previous one could not rule out. */
    private fun duplicates(sameSize: List<List<String>>, ctx: CoroutineContext, progress: (Int) -> Unit): List<DupGroup> {
        val out = ArrayList<DupGroup>()
        sameSize.forEachIndexed { i, group ->
            ctx.ensureActive()
            progress(i)
            val size = File(group[0]).length()
            val partial = group.groupBy { hash(it, PARTIAL) }.filterKeys { it != null }.values.filter { it.size > 1 }
            for (candidates in partial) {
                val full = if (size <= PARTIAL) listOf(candidates)
                else candidates.groupBy { hash(it, Long.MAX_VALUE) }.filterKeys { it != null }.values.filter { it.size > 1 }
                full.forEach { out += DupGroup(size, it.sortedBy { p -> File(p).lastModified() }) }
            }
        }
        return out.sortedByDescending { it.wasted }
    }

    private fun hash(path: String, limit: Long): String? = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        var left = limit
        FileInputStream(path).use { input ->
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                md.update(buf, 0, n)
                left -= n
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
