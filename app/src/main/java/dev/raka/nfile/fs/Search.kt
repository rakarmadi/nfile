package dev.raka.nfile.fs

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

object TextFiles {
    val EXTS = setOf(
        "txt", "md", "csv", "log", "json", "xml", "html", "htm", "css", "js", "ts", "kt", "kts", "java", "py", "c", "cpp", "h",
        "sh", "yaml", "yml", "toml", "ini", "conf", "cfg", "gradle", "properties", "sql", "go", "rs", "srt", "vtt", "bib", "tex",
    )
    const val CONTENT_SEARCH_MAX = 8_000_000L
}

/** "Search file contents": walks [root] and greps text files. Slow by nature, so results stream through [onHit]. */
object ContentSearch {
    suspend fun run(root: String, query: String, hidden: Boolean, onHit: suspend (Entry, String) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) return
        val ctx = currentCoroutineContext()
        val files = File(root).walkTopDown().onEnter { hidden || !it.name.startsWith('.') || it.path == root }
        for (f in files) {
            ctx.ensureActive()
            if (!f.isFile || f.extension.lowercase() !in TextFiles.EXTS || f.length() > TextFiles.CONTENT_SEARCH_MAX) continue
            if (!hidden && f.name.startsWith('.')) continue
            val line = runCatching { f.useLines { lines -> lines.firstOrNull { it.contains(q, ignoreCase = true) } } }.getOrNull() ?: continue
            onHit(Entry(f.path, f.name, false, f.length(), f.lastModified()), snippet(line, q))
        }
    }

    fun snippet(line: String, q: String, width: Int = 60): String {
        val i = line.indexOf(q, ignoreCase = true).coerceAtLeast(0)
        val start = (i - width / 3).coerceAtLeast(0)
        val end = (start + width).coerceAtMost(line.length)
        return (if (start > 0) "…" else "") + line.substring(start, end).trim() + if (end < line.length) "…" else ""
    }
}
