package dev.raka.nfile.fs

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Archives as read-only folders, listed by 7zz. Paths inside an archive look like `/x/a.7z!/dir/file`.
 * Extraction always goes through 7zz into a temp folder, so entry names never reach our own file writes.
 */
object Archive {
    const val SEP = "!/"
    /** Tapping these opens them as folders. */
    val OPEN = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "tzst", "lz4", "iso", "cab", "lzh", "arj", "cbz", "cbr", "cb7", "wim")
    /** Can be browsed from "View contents" (APK and friends are ZIPs). */
    val EXTS = OPEN + setOf("apk", "apks", "xapk", "jar", "aar", "epub")

    class PasswordNeeded : IOException("This archive is password-protected")

    /** In memory only, per archive path, for this app session. */
    val passwords = ConcurrentHashMap<String, String>()

    data class Ref(val archive: String, val inner: String)

    fun join(archive: String, inner: String) = if (inner.isEmpty()) archive + SEP.dropLast(1) else "$archive$SEP$inner"

    fun split(path: String): Ref? {
        val i = path.indexOf(SEP).takeIf { it >= 0 } ?: return path.takeIf { it.endsWith("!") }?.let { Ref(it.dropLast(1), "") }
        return Ref(path.substring(0, i), path.substring(i + SEP.length))
    }

    /** dir ("" = root) → children. Directories missing from the listing are synthesized. */
    class Index(val children: Map<String, List<Entry>>, val files: Map<String, SevenZip.Item>, val encrypted: Boolean) {
        /** Every file entry at or below [inner] ("" = all). */
        fun filesUnder(inner: String): List<String> =
            if (inner in files) listOf(inner) else files.keys.filter { inner.isEmpty() || it.startsWith("$inner/") }

        /** Single top-level folder holding everything? Then "extract here" needs no wrapper folder. */
        val singleRoot: Boolean get() = children[""]?.let { it.size == 1 && it[0].isDir } == true
    }

    // Plain JVM LRU (no android.util) so fs/ stays unit-testable.
    private val cache = object : LinkedHashMap<String, Index>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Index>) = size > 4
    }

    fun index(archive: String): Index {
        val f = File(archive)
        val key = "$archive@${f.lastModified()}@${f.length()}@${passwords[archive] != null}"
        synchronized(cache) { cache[key] }?.let { return it }
        val r = SevenZip.run(listOf("l", "-slt", "-sccUTF-8") + SevenZip.pw(passwords[archive]) + archive)
        if (!r.ok) {
            if (r.needsPassword) {
                passwords.remove(archive)
                throw PasswordNeeded()
            }
            throw IOException(r.message)
        }
        return build(archive, SevenZip.parseListing(r.output, innerName(archive))).also { synchronized(cache) { cache[key] = it } }
    }

    /** Name 7-Zip gives the single entry of a .zst/.gz/…: "x.tar.zst" → "x.tar", "x.tgz" → "x.tar". */
    fun innerName(archive: String): String {
        val f = File(archive)
        return if (f.extension.lowercase() in setOf("tgz", "tzst", "txz", "tbz2")) f.nameWithoutExtension + ".tar" else f.nameWithoutExtension
    }

    /**
     * 7zz arguments selecting [names]: an @listfile written to [listFile], or nothing when the archive's only
     * entry is unnamed (it cannot be matched by name, and "everything" is that one entry anyway).
     */
    fun selection(idx: Index, names: List<String>, listFile: File): List<String> {
        if (idx.files.values.any { it.unnamed }) return emptyList()
        listFile.writeText(names.joinToString("\n") { idx.files.getValue(it).path })
        return listOf("@${listFile.path}")
    }

    fun list(archive: String, dir: String): List<Entry> = index(archive).children[dir].orEmpty()

    fun build(archive: String, items: List<SevenZip.Item>): Index {
        val kids = HashMap<String, MutableMap<String, Entry>>()
        val files = HashMap<String, SevenZip.Item>()
        fun ensureDir(path: String, time: Long) {
            if (path.isEmpty()) return
            val parent = path.substringBeforeLast('/', "")
            val siblings = kids.getOrPut(parent) { LinkedHashMap() }
            if (path !in siblings) {
                siblings[path] = Entry(join(archive, path), path.substringAfterLast('/'), true, 0, time)
                ensureDir(parent, time)
            }
        }
        for (it in items) {
            if (it.isSymlink) continue
            val name = clean(it.path) ?: continue
            if (it.isDir) {
                ensureDir(name, it.modified)
                continue
            }
            val parent = name.substringBeforeLast('/', "")
            ensureDir(parent, it.modified)
            files[name] = it
            kids.getOrPut(parent) { LinkedHashMap() }[name] = Entry(join(archive, name), name.substringAfterLast('/'), false, it.size, it.modified)
        }
        return Index(kids.mapValues { it.value.values.toList() }, files, items.any { it.encrypted })
    }

    /** Normalized relative name, or null for names that would escape the target (zip-slip) or are empty. */
    fun clean(raw: String): String? {
        val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }
}
