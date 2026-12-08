package dev.raka.nfile.fs

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.InputStream

/**
 * The bundled 7-Zip console binary (lib7zz.so, built by native/build-7zz.sh). One process per call.
 * Covers 7z, ZIP (incl. AES), RAR/RAR5, tar, gz, bz2, xz, zstd, iso, cab, … Same approach as nzip.
 */
object SevenZip {
    lateinit var exe: String

    class Result(val code: Int, val output: String, val cancelled: Boolean = false) {
        val ok get() = code <= 1 && !cancelled // 1 = warnings only
        val needsPassword get() = "Wrong password" in output || "Enter password" in output || "Can not open encrypted archive" in output
        val message: String
            get() = when {
                cancelled -> "Canceled"
                needsPassword -> "Wrong or missing password"
                else -> output.lines().map { it.trim() }
                    .filter { it.startsWith("ERROR") || it.startsWith("Error") || it.startsWith("Can not") || it.startsWith("Cannot") }
                    .distinct().take(2).joinToString(" · ")
                    .ifBlank { "7-Zip failed (code $code)" }
            }
    }

    /** One running operation; [cancel] kills the process. */
    class Run(val onProgress: (percent: Int, file: String) -> Unit = { _, _ -> }) {
        @Volatile var cancelled = false
            private set
        private var proc: Process? = null

        @Synchronized fun cancel() {
            cancelled = true
            proc?.destroy()
        }

        @Synchronized internal fun start(pb: ProcessBuilder): Process = pb.start().also {
            proc = it
            if (cancelled) it.destroy()
        }
    }

    private val progressRe = Regex("""^\s*(\d{1,3})%(?:\s+\d+)?(?:\s+[+\-=UR.])?\s*(.*)$""")

    /** Progress segments (`-bsp1`, separated by \b or \r) go to [run]; everything else is kept for errors. */
    internal fun drain(input: InputStream, run: Run): String {
        val out = StringBuilder()
        val seg = StringBuilder()
        fun flush() {
            val m = progressRe.matchEntire(seg)
            if (m != null) run.onProgress(m.groupValues[1].toInt(), m.groupValues[2].trim()) else out.append(seg).append('\n')
            seg.clear()
        }
        input.bufferedReader().use { r ->
            while (true) {
                val c = r.read()
                if (c < 0) break
                when (c.toChar()) {
                    '\n' -> if (seg.isEmpty()) out.append('\n') else flush() // blank lines separate list entries
                    '\b', '\r' -> if (seg.isNotEmpty()) flush()
                    else -> seg.append(c.toChar())
                }
            }
        }
        if (seg.isNotEmpty()) flush()
        return out.toString()
    }

    /** Blocking. Stdin is closed so a missing password fails instead of hanging. */
    fun run(args: List<String>, run: Run = Run(), dir: File? = null): Result {
        val p = run.start(ProcessBuilder(listOf(exe) + args).directory(dir).redirectErrorStream(true))
        p.outputStream.close()
        val out = drain(p.inputStream, run)
        return Result(p.waitFor(), out, run.cancelled)
    }

    /** [run] that kills the process when the calling coroutine is cancelled. */
    suspend fun runCancellable(args: List<String>, run: Run, dir: File? = null): Result = coroutineScope {
        val killer = launch { try { awaitCancellation() } finally { run.cancel() } }
        try {
            runInterruptible { run(args, run, dir) }
        } finally {
            killer.cancel()
        }
    }

    fun pw(password: String?) = if (password.isNullOrEmpty()) emptyList() else listOf("-p$password")

    /** [unnamed]: single-stream formats (zstd, some gz) store no name; [path] is then derived from the archive name. */
    data class Item(
        val path: String,
        val isDir: Boolean,
        val size: Long,
        val modified: Long,
        val encrypted: Boolean,
        val unnamed: Boolean = false,
        val isSymlink: Boolean = false,
    )

    /** Parses `7zz l -slt`: blank-line separated "Key = Value" blocks after the `----------` line. */
    fun parseListing(text: String, fallbackName: String): List<Item> {
        val items = ArrayList<Item>()
        var cur = HashMap<String, String>()
        var inEntries = false
        fun push() {
            if (cur.isNotEmpty()) {
                val path = cur["Path"]
                val symlink = cur["Symbolic Link"] != null ||
                    cur["Mode"]?.startsWith("l") == true ||
                    cur["Attributes"]?.startsWith("L") == true ||
                    cur["Attributes"]?.contains(" l") == true
                items += Item(
                    path ?: fallbackName,
                    isDir = cur["Folder"] == "+" || cur["Attributes"]?.startsWith("D") == true,
                    size = cur["Size"]?.toLongOrNull() ?: 0,
                    modified = parseTime(cur["Modified"]),
                    encrypted = cur["Encrypted"] == "+",
                    unnamed = path == null,
                    isSymlink = symlink,
                )
            }
            cur = HashMap()
        }
        for (line in text.lineSequence()) {
            when {
                !inEntries -> inEntries = line == "----------"
                line.isBlank() -> push()
                else -> line.indexOf(" = ").takeIf { it > 0 }?.let { cur[line.substring(0, it)] = line.substring(it + 3) }
            }
        }
        push()
        return items
    }

    private val timeFmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)

    private fun parseTime(s: String?): Long =
        if (s.isNullOrBlank() || s.length < 19) 0 else runCatching { synchronized(timeFmt) { timeFmt.parse(s.substring(0, 19))!!.time } }.getOrDefault(0)
}
