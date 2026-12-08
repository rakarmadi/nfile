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
        if (!src.exists()) throw IOException("Not found")
        if (path.startsWith("$volumeRoot/$DIR/") || path == "$volumeRoot/$DIR") throw IOException("Already in Trash")
        val base = File(volumeRoot, DIR)
        val files = File(base, "files")
        val info = File(base, "info")
        if (!files.isDirectory && !files.mkdirs() || !info.isDirectory && !info.mkdirs()) throw IOException("Failed to create Trash folder")
        File(base, ".nomedia").createNewFile() // keep trashed photos out of the gallery
        val stamp = now.toString(36)
        var id = stamp
        var k = 0
        while (File(files, id).exists() || File(info, "$id.trashinfo").exists()) id = "${stamp}_${++k}"
        val item = Item(id, volumeRoot, path, now, src.isDirectory, if (src.isDirectory) 0 else src.length())
        item.info.writeText("$now\n$path")
        if (!src.renameTo(item.file)) {
            item.info.delete()
            throw IOException("Failed to move to Trash")
        }
        return item
    }

    private fun withinRoot(root: String, target: String): Boolean {
        val r = File(root).toPath().toAbsolutePath().normalize()
        val t = File(target).toPath().toAbsolutePath().normalize()
        return t.startsWith(r) && t != r
    }

    fun list(roots: List<String>): List<Item> = roots.flatMap { root ->
        File(root, "$DIR/info").listFiles().orEmpty().mapNotNull { f ->
            val parts = runCatching { f.readText() }.getOrNull()?.split('\n', limit = 2) ?: return@mapNotNull null
            val at = parts[0].toLongOrNull() ?: return@mapNotNull null
            val id = f.name.removeSuffix(".trashinfo")
            if (!isSafeEntryName(id)) return@mapNotNull null
            val file = File(root, "$DIR/files/$id")
            if (parts.size < 2 || !file.exists()) {
                f.delete() // orphan info
                return@mapNotNull null
            }
            val orig = parts[1]
            if (!withinRoot(root, orig)) return@mapNotNull null
            Item(id, root, orig, at, file.isDirectory, if (file.isDirectory) 0 else file.length())
        }
    }.sortedByDescending { it.deletedAt }

    /** Returns the restored path; renames to "name (1)" if the original path is taken. */
    fun restore(item: Item): String {
        val rootDir = File(item.root)
        var dst = File(item.originalPath)
        if (!withinRoot(item.root, dst.path) || !isWithin(rootDir, dst)) throw IOException("Invalid restore path")
        dst.parentFile?.mkdirs()
        if (dst.exists()) dst = freeName(dst)
        if (!isWithin(rootDir, dst)) throw IOException("Invalid restore path")
        if (!item.file.renameTo(dst)) throw IOException("Failed to restore")
        item.info.delete()
        return dst.path
    }

    fun purge(item: Item) {
        if (!deleteTreeNoFollow(item.file)) throw IOException("Failed to delete")
        item.info.delete()
    }

    fun purgeExpired(roots: List<String>, now: Long = System.currentTimeMillis()) {
        val cutoff = now - KEEP_DAYS * 86_400_000L
        list(roots).filter { it.deletedAt < cutoff }.forEach { runCatching { purge(it) } }
    }
}
