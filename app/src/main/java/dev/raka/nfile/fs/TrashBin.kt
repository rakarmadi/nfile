package dev.raka.nfile.fs

import java.io.File
import java.io.IOException

/**
 * Per-volume trash: `<volume>/.nfile-trash/files/<id>` + `info/<id>.trashinfo`.
 * Same volume means trashing and restoring are renames: instant, no copy.
 * Info file: deletion time (ms) on line 1, original path as the rest (newline-safe).
 */
object TrashBin {
    const val DIR = ".nfile-trash"
    const val KEEP_DAYS = 30

    data class Item(val id: String, val root: String, val originalPath: String, val deletedAt: Long, val isDir: Boolean, val size: Long) {
        val name: String get() = originalPath.substringAfterLast('/')
        val file: File get() = File(root, "$DIR/files/$id")
        internal val info: File get() = File(root, "$DIR/info/$id.trashinfo")
    }

    @Synchronized
    fun put(path: String, volumeRoot: String, now: Long = System.currentTimeMillis()): Item {
        val src = File(path)
        if (!src.exists()) throw IOException("Tidak ditemukan")
        if (path.startsWith("$volumeRoot/$DIR/") || path == "$volumeRoot/$DIR") throw IOException("Sudah ada di Sampah")
        val base = File(volumeRoot, DIR)
        val files = File(base, "files")
        val info = File(base, "info")
        if (!files.isDirectory && !files.mkdirs() || !info.isDirectory && !info.mkdirs()) throw IOException("Gagal membuat folder Sampah")
        File(base, ".nomedia").createNewFile() // keep trashed photos out of the gallery
        val stamp = now.toString(36)
        var id = stamp
        var k = 0
        while (File(files, id).exists() || File(info, "$id.trashinfo").exists()) id = "${stamp}_${++k}"
        val item = Item(id, volumeRoot, path, now, src.isDirectory, if (src.isDirectory) 0 else src.length())
        item.info.writeText("$now\n$path")
        if (!src.renameTo(item.file)) {
            item.info.delete()
            throw IOException("Gagal memindah ke Sampah")
        }
        return item
    }

    fun list(roots: List<String>): List<Item> = roots.flatMap { root ->
        File(root, "$DIR/info").listFiles().orEmpty().mapNotNull { f ->
            val parts = runCatching { f.readText() }.getOrNull()?.split('\n', limit = 2) ?: return@mapNotNull null
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            val id = f.name.removeSuffix(".trashinfo")
            val file = File(root, "$DIR/files/$id")
            if (parts.size < 2 || !file.exists()) {
                f.delete() // orphan info
                return@mapNotNull null
            }
            Item(id, root, parts[1], at, file.isDirectory, if (file.isDirectory) 0 else file.length())
        }
    }.sortedByDescending { it.deletedAt }

    /** Returns the restored path; renames to "name (1)" if the original path is taken. */
    fun restore(item: Item): String {
        var dst = File(item.originalPath)
        dst.parentFile?.mkdirs()
        if (dst.exists()) dst = freeName(dst)
        if (!item.file.renameTo(dst)) throw IOException("Gagal memulihkan")
        item.info.delete()
        return dst.path
    }

    fun purge(item: Item) {
        if (!item.file.deleteRecursively()) throw IOException("Gagal menghapus")
        item.info.delete()
    }

    fun purgeExpired(roots: List<String>, now: Long = System.currentTimeMillis()) {
        val cutoff = now - KEEP_DAYS * 86_400_000L
        list(roots).filter { it.deletedAt < cutoff }.forEach { runCatching { purge(it) } }
    }
}
