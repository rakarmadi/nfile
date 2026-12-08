package dev.raka.nfile.ui

import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import dev.raka.nfile.fs.Entry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun NFileTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    // Material You from the One UI wallpaper; blue seed is the fallback.
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFFA8C4FF))
        else -> lightColorScheme(primary = Color(0xFF2563EB))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

enum class Kind(val icon: ImageVector, val light: Long, val dark: Long) {
    Folder(Icons.Filled.Folder, 0, 0),
    Image(Icons.Filled.Image, 0xFF15803D, 0xFF7BD88F),
    Video(Icons.Filled.Movie, 0xFFDC2626, 0xFFFF8A80),
    Audio(Icons.Filled.MusicNote, 0xFF7C3AED, 0xFFC4A8FF),
    Doc(Icons.Filled.Description, 0xFF0369A1, 0xFF7CC4F2),
    Archive(Icons.Filled.FolderZip, 0xFFB45309, 0xFFF6B04F),
    Apk(Icons.Filled.Android, 0xFF0F766E, 0xFF5FD4C4),
    Code(Icons.Filled.Code, 0xFF475569, 0xFFA3ADBD),
    Other(Icons.AutoMirrored.Filled.InsertDriveFile, 0xFF475569, 0xFFA3ADBD),
}

private val IMG = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif", "dng", "svg")
private val VID = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts")
private val AUD = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr", "mid")
private val DOC = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "rtf", "csv", "epub", "md")
private val ARC = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "zst", "lz4", "jar")
private val APK = setOf("apk", "apks", "xapk")
private val CODE = setOf("json", "xml", "html", "htm", "css", "js", "kt", "kts", "java", "py", "c", "cpp", "h", "sh", "yaml", "yml", "toml", "ini", "gradle", "properties", "log", "sql", "go", "rs")

fun kindOf(e: Entry): Kind = if (e.isDir) Kind.Folder else when (e.ext) {
    in IMG -> Kind.Image
    in VID -> Kind.Video
    in AUD -> Kind.Audio
    in DOC -> Kind.Doc
    in ARC -> Kind.Archive
    in APK -> Kind.Apk
    in CODE -> Kind.Code
    else -> Kind.Other
}

@Composable
fun Kind.color(): Color {
    val cs = MaterialTheme.colorScheme
    if (this == Kind.Folder) return cs.primary
    return Color(if (cs.background.luminance() < 0.5f) dark else light)
}

/** Image/video frames and APK icons, cached by path + mtime. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val io = Dispatchers.IO.limitedParallelism(4)

    fun key(e: Entry) = "${e.path}@${e.modified}"
    fun cached(e: Entry): Bitmap? = cache.get(key(e))

    suspend fun load(ctx: android.content.Context, e: Entry, px: Int): Bitmap? = cached(e) ?: withContext(io) {
        runCatching {
            val f = File(e.path)
            when (kindOf(e)) {
                Kind.Image -> ThumbnailUtils.createImageThumbnail(f, Size(px, px), null)
                Kind.Video -> ThumbnailUtils.createVideoThumbnail(f, Size(px, px), null)
                Kind.Apk -> {
                    val pm = ctx.packageManager
                    pm.getPackageArchiveInfo(e.path, 0)?.applicationInfo?.let { ai ->
                        ai.sourceDir = e.path
                        ai.publicSourceDir = e.path
                        ai.loadIcon(pm).toBitmap(px, px)
                    }
                }
                else -> null
            }
        }.getOrNull()?.also { cache.put(key(e), it) }
    }
}

private val THUMB_KINDS = setOf(Kind.Image, Kind.Video, Kind.Apk)

@Composable
fun rememberThumb(e: Entry, px: Int): ImageBitmap? {
    val ctx = LocalContext.current
    val kind = kindOf(e)
    val bmp by produceState(Thumbs.cached(e), Thumbs.key(e)) {
        if (value == null && kind in THUMB_KINDS) value = Thumbs.load(ctx, e, px)
    }
    return bmp?.asImageBitmap()
}

/** Type icon or thumbnail. Tapping it toggles selection (Gmail-style), so touch users can select without long-press. */
@Composable
fun EntryIcon(e: Entry, selected: Boolean, size: Dp, local: Boolean = true, onToggle: (() -> Unit)?) {
    val kind = kindOf(e)
    val color = kind.color()
    // Server files: type icon only; thumbnails would download every image.
    val thumb = if (local) rememberThumb(e, 160) else null
    val touch = if (onToggle != null) Modifier.clip(CircleShape).toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() }) else Modifier
    Box(touch.size(maxOf(size + 6.dp, 36.dp)), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(color.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(kind.icon, null, Modifier.size(size * 0.55f), tint = color)
            }
        }
        if (selected) {
            Box(
                Modifier.align(Alignment.BottomEnd).size(20.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimary) }
        }
    }
}

@Composable
fun IconBadge(icon: ImageVector, color: Color = MaterialTheme.colorScheme.primary, size: Dp = 42.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(color.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size * 0.55f), tint = color)
    }
}

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String? = null) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        if (body != null) {
            Text(body, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
