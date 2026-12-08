package dev.raka.nfile.fs

import java.util.Locale

enum class BatchRenameMode(val label: String) {
    Replace("Find & replace"),
    Affix("Prefix / suffix"),
    Number("Numbering"),
}

data class BatchRenameItem(
    val oldName: String,
    val newName: String,
    val error: String? = null,
)

/**
 * Computes target file names for a batch rename and flags invalid names or collisions.
 * Pure Kotlin (no Android framework deps) so JVM unit tests exercise it directly.
 */
fun computeBatchRename(
    names: List<String>,
    isDirs: List<Boolean>,
    mode: BatchRenameMode,
    find: String = "",
    replace: String = "",
    prefix: String = "",
    suffix: String = "",
    base: String = "Item",
    start: Int = 1,
    pad: Int = 2,
    keepExt: Boolean = true,
): List<BatchRenameItem> {
    val raw = names.mapIndexed { idx, name ->
        val isDir = isDirs.getOrElse(idx) { false }
        val dot = if (isDir) -1 else name.lastIndexOf('.').takeIf { it > 0 } ?: -1
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        when (mode) {
            BatchRenameMode.Replace -> {
                if (find.isEmpty()) name
                else if (keepExt) stem.replace(find, replace) + ext
                else name.replace(find, replace)
            }
            BatchRenameMode.Affix -> {
                if (keepExt) "$prefix$stem$suffix$ext" else "$prefix$name$suffix"
            }
            BatchRenameMode.Number -> {
                val n = (start + idx).toString().padStart(pad.coerceIn(1, 6), '0')
                val cleanBase = base.trim()
                val joined = if (cleanBase.isEmpty()) n else "${cleanBase}_$n"
                if (keepExt) "$joined$ext" else joined
            }
        }.trim()
    }

    val counts = HashMap<String, Int>()
    raw.forEach { n ->
        val k = n.lowercase(Locale.ROOT)
        counts[k] = (counts[k] ?: 0) + 1
    }

    return names.mapIndexed { idx, old ->
        val target = raw[idx]
        val err = when {
            !isSafeEntryName(target) -> "Invalid name"
            (counts[target.lowercase(Locale.ROOT)] ?: 0) > 1 -> "Duplicate name"
            else -> null
        }
        BatchRenameItem(old, target, err)
    }
}
