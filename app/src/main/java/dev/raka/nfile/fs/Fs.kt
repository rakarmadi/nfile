package dev.raka.nfile.fs

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

data class Entry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
) {
    val ext: String get() = name.substringAfterLast('.', "").lowercase()
    val parent: String get() = path.substringBeforeLast('/')
}

// Local-only fast paths (rename, transferTo) stay here; cross-source copies go through net.RemoteFs / LocalStore.
object LocalFs {
    /** Blocking; call off the main thread. DirectoryStream avoids File.listFiles' extra File objects + stat per call. */
    fun list(path: String): List<Entry> = Files.newDirectoryStream(Paths.get(path)).use { stream ->
        stream.mapNotNull { p ->
            runCatching {
                val a = Files.readAttributes(p, BasicFileAttributes::class.java)
                Entry(p.toString(), p.fileName.toString(), a.isDirectory, a.size(), a.lastModifiedTime().toMillis())
            }.getOrNull()
        }
    }

    fun stat(path: String): Entry? {
        val f = File(path)
        if (!f.exists()) return null
        return Entry(f.path, f.name, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified())
    }
}

/** "name (1).ext", "name (2).ext", … first path that does not exist. */
fun freeName(f: File): File {
    val dir = f.isDirectory
    val dot = f.name.lastIndexOf('.')
    val (base, ext) = if (dir || dot <= 0) f.name to "" else f.name.substring(0, dot) to f.name.substring(dot)
    var i = 1
    while (true) {
        val c = File(f.parentFile, "$base ($i)$ext")
        if (!c.exists()) return c
        i++
    }
}

/** Single path component with no traversal, separators, or NUL bytes. */
fun isSafeEntryName(name: String): Boolean =
    name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name

/** True when [child]'s canonical path is inside [base] (or equals [base] when [allowEqual] is true). */
fun isWithin(base: File, child: File, allowEqual: Boolean = false): Boolean {
    val b = base.canonicalFile.toPath()
    val c = child.canonicalFile.toPath()
    return c.startsWith(b) && (allowEqual || c != b)
}

/** Resolves [name] as a direct child of [base], rejecting traversal or separator characters. */
fun safeChild(base: File, name: String): File {
    if (!isSafeEntryName(name)) throw IOException("Unsafe file name: $name")
    val out = File(base, name)
    if (!isWithin(base, out)) throw IOException("Path escapes target folder: $name")
    return out
}

/**
 * Deletes [file] or directory tree without ever following symbolic links.
 * Unlike Kotlin's [File.deleteRecursively], a directory symlink is unlinked itself rather than wiping its target.
 */
fun deleteTreeNoFollow(file: File): Boolean {
    val root = file.toPath()
    if (!Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true
    var ok = true
    runCatching {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun visitFile(f: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!runCatching { Files.deleteIfExists(f) }.getOrDefault(false)) ok = false
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(f: Path, exc: IOException): FileVisitResult {
                if (!runCatching { Files.deleteIfExists(f) }.getOrDefault(false)) ok = false
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(d: Path, exc: IOException?): FileVisitResult {
                if (!runCatching { Files.deleteIfExists(d) }.getOrDefault(false)) ok = false
                return FileVisitResult.CONTINUE
            }
        })
    }.onFailure { ok = false }
    return ok && !Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)
}

/** Removes any symbolic links found inside [root] without following them. */
fun stripSymlinks(root: File) {
    val start = root.toPath()
    if (!Files.exists(start, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
        override fun visitFile(f: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isSymbolicLink) Files.deleteIfExists(f)
            return FileVisitResult.CONTINUE
        }

        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isSymbolicLink) {
                Files.deleteIfExists(dir)
                return FileVisitResult.SKIP_SUBTREE
            }
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(f: Path, exc: IOException) = FileVisitResult.CONTINUE
    })
}

enum class SortBy(val label: String) { Name("Name"), Size("Size"), Modified("Modified"), Type("Type") }

data class Sort(val by: SortBy = SortBy.Name, val desc: Boolean = false)

/** Folders first, then by [sort]. Names compare naturally: IMG_2 before IMG_10. */
fun List<Entry>.sortedWith(sort: Sort): List<Entry> {
    val name = compareBy(NaturalOrder) { e: Entry -> e.name }
    val by: Comparator<Entry> = when (sort.by) {
        SortBy.Name -> name
        SortBy.Size -> compareBy<Entry> { it.size }.then(name)
        SortBy.Modified -> compareBy<Entry> { it.modified }.then(name)
        SortBy.Type -> compareBy<Entry> { it.ext }.then(name)
    }
    return sortedWith(compareBy<Entry> { !it.isDir }.then(if (sort.desc) by.reversed() else by))
}

object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                while (i < a.length && a[i] == '0') i++
                while (j < b.length && b[j] == '0') j++
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                if (ei - i != ej - j) return (ei - i) - (ej - j)
                while (i < ei) {
                    val c = a[i] - b[j]
                    if (c != 0) return c
                    i++; j++
                }
            } else {
                val c = a[i].lowercaseChar() - b[j].lowercaseChar()
                if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

data class Volume(val path: String, val label: String, val primary: Boolean, val removable: Boolean) {
    val free: Long get() = runCatching { StatFs(path).availableBytes }.getOrDefault(0)
    val total: Long get() = runCatching { StatFs(path).totalBytes }.getOrDefault(0)
}

object Volumes {
    fun list(ctx: Context): List<Volume> =
        ctx.getSystemService(StorageManager::class.java).storageVolumes.mapNotNull { v ->
            val dir = v.directory ?: return@mapNotNull null
            if (v.state != Environment.MEDIA_MOUNTED) return@mapNotNull null
            Volume(dir.path, if (v.isPrimary) "Internal storage" else v.getDescription(ctx), v.isPrimary, v.isRemovable)
        }

    fun of(volumes: List<Volume>, path: String): Volume? =
        volumes.filter { path == it.path || path.startsWith(it.path + "/") }.maxByOrNull { it.path.length }
}
