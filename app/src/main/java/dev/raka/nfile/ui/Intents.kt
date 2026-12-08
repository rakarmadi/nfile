package dev.raka.nfile.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dev.raka.nfile.fs.Entry
import java.io.File

object Intents {
    const val DRAG_LABEL = "nfile"

    fun uri(ctx: Context, path: String): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(path))

    fun mime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: when (ext) {
            "mkv" -> "video/x-matroska"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "ts" -> "video/mp2t"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "opus" -> "audio/opus"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            else -> "application/octet-stream"
        }
    }

    /** No matching app falls back to the system chooser, which explains itself. */
    fun view(act: Activity, path: String, chooser: Boolean = false, writable: Boolean = false) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (writable) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri(act, path), mime(path))
            .addFlags(flags)
        val pick = Intent.createChooser(i, "Open with")
        try {
            act.startActivity(if (chooser) pick else i)
        } catch (_: android.content.ActivityNotFoundException) {
            act.startActivity(pick)
        }
    }

    /** Streams an HTTP/HTTPS URL directly in an external player (e.g. VLC, MX Player, MPV). */
    fun stream(act: Activity, url: String, mime: String, title: String, chooser: Boolean = false) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(url), mime)
            .putExtra("title", title)
        val pick = Intent.createChooser(i, "Open with")
        try {
            act.startActivity(if (chooser) pick else i)
        } catch (_: android.content.ActivityNotFoundException) {
            act.startActivity(pick)
        }
    }

    /** System installer. First time: send the user to "Install unknown apps" for nFile. */
    fun install(act: Activity, path: String) {
        if (!act.packageManager.canRequestPackageInstalls()) {
            act.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            return
        }
        act.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri(act, path), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
    }

    fun share(act: Activity, entries: List<Entry>) {
        val files = entries.filter { !it.isDir }
        if (files.isEmpty()) return
        val uris = files.map { uri(act, it.path) }
        val types = files.map { mime(it.name) }.distinct()
        val type = types.singleOrNull() ?: types.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
        val i = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        i.type = type
        i.clipData = ClipData(ClipDescription("files", types.toTypedArray()), ClipData.Item(uris[0])).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        act.startActivity(Intent.createChooser(i, "Share"))
    }

    /** Drag payload: path as text (for our own panes), content URI (for other apps). */
    fun dragClip(ctx: Context, entries: List<Entry>): ClipData {
        val types = entries.map { if (it.isDir) "resource/folder" else mime(it.name) }.distinct()
        fun item(e: Entry) = ClipData.Item(e.path, null, uri(ctx, e.path))
        return ClipData(ClipDescription(DRAG_LABEL, types.toTypedArray()), item(entries[0])).apply {
            entries.drop(1).forEach { addItem(item(it)) }
        }
    }
}
