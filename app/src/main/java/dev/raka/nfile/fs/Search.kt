package dev.raka.nfile.fs

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes

object TextFiles {
    val EXTS = setOf(
        "txt", "md", "csv", "log", "json", "xml", "html", "htm", "css", "js", "ts", "kt", "kts", "java", "py", "c", "cpp", "h",
        "sh", "yaml", "yml", "toml", "ini", "conf", "cfg", "gradle", "properties", "sql", "go", "rs", "srt", "vtt", "bib", "tex",
    )
    const val CONTENT_SEARCH_MAX = 8_000_000L
}

/** "Search file contents": walks [root] without following symlinks and streams text matches through [onHit]. */
object ContentSearch {
    suspend fun run(root: String, query: String, hidden: Boolean, onHit: suspend (Entry, String) -> Unit) {
        val q = query.trim()
        if (q.isEmpty()) return
        val ctx = currentCoroutineContext()
        val stack = ArrayDeque<Path>().apply { addLast(Paths.get(root)) }
        while (stack.isNotEmpty()) {
            ctx.ensureActive()
            val dir = stack.removeLast()
            val children = runCatching { Files.newDirectoryStream(dir).use { it.toList() } }.getOrNull() ?: continue
            for (p in children) {
                ctx.ensureActive()
                val attrs = runCatching { Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull() ?: continue
                if (attrs.isSymbolicLink) continue
                val name = p.fileName?.toString().orEmpty()
                if (attrs.isDirectory) {
                    if (name == TrashBin.DIR) continue
                    if (hidden || !name.startsWith('.')) stack.addLast(p)
                    continue
                }
                if (!attrs.isRegularFile || attrs.size() > TextFiles.CONTENT_SEARCH_MAX) continue
                if (!hidden && name.startsWith('.')) continue
                val f = p.toFile()
                if (f.extension.lowercase() !in TextFiles.EXTS) continue
                val line = runCatching { f.useLines { lines -> lines.firstOrNull { it.contains(q, ignoreCase = true) } } }.getOrNull() ?: continue
                onHit(Entry(f.path, name, false, attrs.size(), attrs.lastModifiedTime().toMillis()), snippet(line, q))
            }
        }
    }

    fun snippet(line: String, q: String, width: Int = 60): String {
        val i = line.indexOf(q, ignoreCase = true).coerceAtLeast(0)
        val start = (i - width / 3).coerceAtLeast(0)
        val end = (start + width).coerceAtMost(line.length)
        return (if (start > 0) "…" else "") + line.substring(start, end).trim() + if (end < line.length) "…" else ""
    }
}
