package dev.raka.nfile.fs

import android.content.ContentResolver
import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns

enum class Category(val label: String) {
    Images("Images"), Videos("Videos"), Audio("Audio"), Documents("Documents"),
    Archives("Archives"), Apks("APK"), Recent("Recent"),
}

/** Category views come from MediaStore: indexed, no folder walk. */
object Media {
    private val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

    private fun ext(vararg e: String) = e.joinToString(" OR ", "(", ")") { "${FileColumns.DISPLAY_NAME} LIKE '%.$it'" }

    private fun kindClause(c: Category): String = when (c) {
        Category.Images -> "${FileColumns.MEDIA_TYPE}=${FileColumns.MEDIA_TYPE_IMAGE}"
        Category.Videos -> "${FileColumns.MEDIA_TYPE}=${FileColumns.MEDIA_TYPE_VIDEO}"
        Category.Audio -> "${FileColumns.MEDIA_TYPE}=${FileColumns.MEDIA_TYPE_AUDIO}"
        Category.Documents -> ext("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "rtf", "csv", "epub", "md")
        Category.Archives -> ext("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "lz4")
        Category.Apks -> ext("apk", "apks", "xapk")
        Category.Recent -> "${FileColumns.MIME_TYPE} IS NOT NULL"
    }

    private const val NOT_HIDDEN = "${FileColumns.DATA} NOT LIKE '%/.%'" // hidden folders, including our trash

    private fun selection(c: Category) = "(${kindClause(c)}) AND $NOT_HIDDEN"

    data class SearchQuery(val text: String, val kind: Category?, val minSize: Long, val sinceMs: Long, val scope: String?, val hidden: Boolean)

    private fun like(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /**
     * Name search over MediaStore.Files. On Android 11+ every write through /storage goes via FUSE, which keeps
     * MediaStore current, so it doubles as the filename index. Rows are stat'ed: stale rows drop out.
     */
    fun search(ctx: Context, q: SearchQuery, limit: Int = 1000): List<Entry> {
        val sel = ArrayList<String>()
        val args = ArrayList<String>()
        if (q.text.isNotBlank()) {
            sel += "${FileColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'"
            args += "%${like(q.text.trim())}%"
        }
        q.kind?.let { sel += "(${kindClause(it)})" }
        if (q.minSize > 0) sel += "${FileColumns.SIZE} >= ${q.minSize}"
        if (q.sinceMs > 0) sel += "${FileColumns.DATE_MODIFIED} >= ${q.sinceMs / 1000}"
        q.scope?.let {
            sel += "${FileColumns.DATA} LIKE ? ESCAPE '\\'"
            args += "${like(it)}/%"
        }
        if (!q.hidden) sel += NOT_HIDDEN
        val bundle = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel.joinToString(" AND ").ifEmpty { null })
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${FileColumns.DATE_MODIFIED} DESC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(uri, arrayOf(FileColumns.DATA), bundle, null)?.use { cur ->
            while (cur.moveToNext()) {
                val p = cur.getString(0) ?: continue
                if (seen.add(p)) LocalFs.stat(p)?.let { out += it }
            }
        }
        return out
    }

    fun query(ctx: Context, c: Category): List<Entry> {
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection(c))
            if (c == Category.Recent) {
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${FileColumns.DATE_MODIFIED} DESC")
                putInt(ContentResolver.QUERY_ARG_LIMIT, 300)
            }
        }
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        ctx.contentResolver.query(uri, arrayOf(FileColumns.DATA, FileColumns.SIZE, FileColumns.DATE_MODIFIED), args, null)?.use { cur ->
            while (cur.moveToNext()) {
                val p = cur.getString(0) ?: continue
                if (seen.add(p)) out += Entry(p, p.substringAfterLast('/'), false, cur.getLong(1), cur.getLong(2) * 1000)
            }
        }
        return out
    }

    /** Bytes per category for the storage bar. Summed here: MediaStore rejects aggregate projections. */
    fun breakdown(ctx: Context): Map<Category, Long> =
        listOf(Category.Images, Category.Videos, Category.Audio, Category.Documents).associateWith { c ->
            var sum = 0L
            ctx.contentResolver.query(uri, arrayOf(FileColumns.SIZE), Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection(c))
            }, null)?.use { cur -> while (cur.moveToNext()) sum += cur.getLong(0) }
            sum
        }
}
