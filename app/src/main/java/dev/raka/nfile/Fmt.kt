package dev.raka.nfile

import android.content.Context
import dev.raka.nfile.fs.Sort
import dev.raka.nfile.fs.SortBy
import org.json.JSONObject
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

object Fmt {
    private val EN = Locale.forLanguageTag("en")
    private val time = DateTimeFormatter.ofPattern("HH.mm", EN)
    private val dayMonth = DateTimeFormatter.ofPattern("d MMM", EN)
    private val dayMonthYear = DateTimeFormatter.ofPattern("d MMM yyyy", EN)
    private val full = DateTimeFormatter.ofPattern("d MMM yyyy, HH.mm", EN)
    private val short = DateTimeFormatter.ofPattern("dd/MM/yy HH.mm", EN)
    private val units = arrayOf("KB", "MB", "GB", "TB")

    /** Decimal units, like One UI's storage screen: "4.2 MB". */
    fun size(b: Long): String {
        if (b < 1000) return "$b B"
        var v = b / 1000.0
        var i = 0
        while (v >= 1000 && i < units.lastIndex) { v /= 1000; i++ }
        return if (v >= 100) "${v.roundToLong()} ${units[i]}" else String.format(EN, "%.1f %s", v, units[i])
    }

    fun count(n: Number): String = NumberFormat.getIntegerInstance(EN).format(n)

    /** "08.32", "yesterday 08.32", "9 Oct", "9 Oct 2025", or "" when timestamp is unknown. */
    fun date(ms: Long): String {
        if (ms <= 0L) return ""
        val t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val today = LocalDate.now()
        val d = t.toLocalDate()
        return when {
            d == today -> time.format(t)
            d == today.minusDays(1) -> "yesterday " + time.format(t)
            d.year == today.year -> dayMonth.format(t)
            else -> dayMonthYear.format(t)
        }
    }

    fun dateFull(ms: Long): String = if (ms <= 0L) "—" else full.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    fun dateShort(ms: Long): String = if (ms <= 0L) "" else short.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("nfile", Context.MODE_PRIVATE)

    var sort: Sort
        get() = Sort(SortBy.entries.getOrElse(sp.getInt("sortBy", 0)) { SortBy.Name }, sp.getBoolean("sortDesc", false))
        set(v) = sp.edit().putInt("sortBy", v.by.ordinal).putBoolean("sortDesc", v.desc).apply()

    var showHidden: Boolean
        get() = sp.getBoolean("showHidden", false)
        set(v) = sp.edit().putBoolean("showHidden", v).apply()

    /** Ordered; NUL-separated because paths may contain any other character. */
    var bookmarks: List<String>
        get() = sp.getString("bookmarks", null)?.split('\u0000')?.filter { it.isNotEmpty() } ?: emptyList()
        set(v) = sp.edit().putString("bookmarks", v.joinToString("\u0000")).apply()

    var askedNotifications: Boolean
        get() = sp.getBoolean("askedNotif", false)
        set(v) = sp.edit().putBoolean("askedNotif", v).apply()

    var root: Boolean
        get() = sp.getBoolean("root", false)
        set(v) = sp.edit().putBoolean("root", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("lastUpdateCheck", 0L)
        set(v) = sp.edit().putLong("lastUpdateCheck", v).apply()

    var gridView: Boolean
        get() = sp.getBoolean("gridView", false)
        set(v) = sp.edit().putBoolean("gridView", v).apply()

    fun sortFor(key: String): Sort? {
        val raw = runCatching { JSONObject(sp.getString("folderSort", "{}") ?: "{}").optString(key, "") }.getOrNull().orEmpty()
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val by = SortBy.entries.getOrNull(parts[0].toIntOrNull() ?: return null) ?: return null
        return Sort(by, parts[1] == "1")
    }

    fun setSortFor(key: String, sort: Sort?) {
        val obj = runCatching { JSONObject(sp.getString("folderSort", "{}") ?: "{}") }.getOrElse { JSONObject() }
        if (sort == null) obj.remove(key) else obj.put(key, "${sort.by.ordinal}:${if (sort.desc) 1 else 0}")
        trimJson(obj)
        sp.edit().putString("folderSort", obj.toString()).apply()
    }

    fun gridFor(key: String): Boolean? {
        val obj = runCatching { JSONObject(sp.getString("folderGrid", "{}") ?: "{}") }.getOrNull() ?: return null
        return if (obj.has(key)) obj.optBoolean(key) else null
    }

    fun setGridFor(key: String, grid: Boolean?) {
        val obj = runCatching { JSONObject(sp.getString("folderGrid", "{}") ?: "{}") }.getOrElse { JSONObject() }
        if (grid == null) obj.remove(key) else obj.put(key, grid)
        trimJson(obj)
        sp.edit().putString("folderGrid", obj.toString()).apply()
    }

    private fun trimJson(obj: JSONObject, max: Int = 200) {
        if (obj.length() <= max) return
        val keys = obj.keys()
        val drop = ArrayList<String>()
        while (keys.hasNext() && obj.length() - drop.size > max) drop += keys.next()
        drop.forEach { obj.remove(it) }
    }
}
