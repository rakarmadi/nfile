@file:OptIn(ExperimentalMaterial3Api::class)

package dev.raka.nfile.ui

import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.raka.nfile.AppState
import dev.raka.nfile.Dialog
import dev.raka.nfile.Fmt
import dev.raka.nfile.Viewer
import dev.raka.nfile.fs.LocalFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

@Composable
fun ViewerHost(s: AppState, v: Viewer) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        when (v) {
            is Viewer.Image -> ImageViewer(s, v)
            is Viewer.Text -> TextViewer(s, v)
            is Viewer.Pdf -> PdfViewer(s, v)
        }
    }
}

@Composable
private fun ViewerBar(s: AppState, path: String, subtitle: String, extra: @Composable () -> Unit = {}) {
    TopAppBar(
        title = {
            Column {
                Text(path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = { IconButton(onClick = { s.viewer = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close") } },
        actions = {
            extra()
            IconButton(onClick = { Intents.view(s.activity, path, chooser = true) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open with") }
        },
    )
}

// ---------------- Image ----------------

/** Long side cap. Hardware bitmaps keep this off the Java heap. */
private const val IMAGE_MAX = 4096

@Composable
private fun ImageViewer(s: AppState, v: Viewer.Image) {
    val pager = rememberPagerState(v.index) { v.paths.size }
    var zoomed by remember { mutableStateOf(false) }
    var chrome by remember { mutableStateOf(true) }
    LaunchedEffect(pager.currentPage) { zoomed = false }
    val path = v.paths.getOrNull(pager.currentPage) ?: return
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { v.paths[it] }) { page ->
            ZoomableImage(v.paths[page], onZoom = { if (page == pager.currentPage) zoomed = it }, onTap = { chrome = !chrome })
        }
        if (chrome) {
            val e = remember(path) { LocalFs.stat(path) }
            var menu by remember(path) { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { s.viewer = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(path.substringAfterLast('/'), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${pager.currentPage + 1} / ${v.paths.size}" + (e?.let { " · ${Fmt.size(it.size)} · ${Fmt.date(it.modified)}" } ?: ""),
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { Intents.share(s.activity, listOfNotNull(e)) }) { Icon(Icons.Filled.Share, "Share", tint = Color.White) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More", tint = Color.White) }
                    DropdownMenu(menu, { menu = false }) {
                        e?.let { entry -> MenuItem("Properties", Icons.Filled.Info) { menu = false; s.dialog = Dialog.Props(entry) } }
                        MenuItem("Show in folder", Icons.Filled.Folder) { menu = false; s.reveal(path) }
                        HorizontalDivider()
                        MenuItem("Delete", Icons.Filled.Delete, destructive = true) {
                            menu = false
                            s.trash(listOf(path))
                            val rest = v.paths - path
                            s.viewer = if (rest.isEmpty()) null else Viewer.Image(rest, pager.currentPage.coerceAtMost(rest.lastIndex))
                        }
                    }
                }
            }
        }
    }
}

// ponytail: one sampled decode (≤ 4096 px long side), no tiles. 200 MP photos go soft past ~4× zoom; add BitmapRegionDecoder tiles if that matters.
@Composable
private fun ZoomableImage(path: String, onZoom: (Boolean) -> Unit, onTap: () -> Unit) {
    val img by produceState<Result<ImageBitmap>?>(null, path) {
        value = withContext(Dispatchers.IO) { runCatching { decodeImage(path).asImageBitmap() } }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        fun clamp(o: Offset) = Offset(
            o.x.coerceIn(-(w * (scale - 1) / 2), w * (scale - 1) / 2),
            o.y.coerceIn(-(h * (scale - 1) / 2), h * (scale - 1) / 2),
        )
        val state = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 8f)
            offset = if (scale <= 1f) Offset.Zero else clamp(offset + pan)
            onZoom(scale > 1.01f)
        }
        when (val r = img) {
            null -> CircularProgressIndicator()
            else -> r.onSuccess { bmp ->
                Image(
                    bmp, null,
                    Modifier.fillMaxSize()
                        .pointerInput(path) {
                            detectTapGestures(
                                onTap = { onTap() },
                                onDoubleTap = { at ->
                                    if (scale > 1.01f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                        offset = clamp(Offset((w / 2 - at.x) * 1.5f, (h / 2 - at.y) * 1.5f))
                                    }
                                    onZoom(scale > 1.01f)
                                },
                            )
                        }
                        .transformable(state, canPan = { scale > 1.01f })
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
                    contentScale = ContentScale.Fit,
                )
            }.onFailure {
                Text("Cannot display: ${it.message}", color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
            }
        }
    }
}

/** ImageDecoder: EXIF rotation, HEIC/AVIF, hardware bitmaps. Animated GIF/WebP show their first frame. */
private fun decodeImage(path: String): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
        val long = maxOf(info.size.width, info.size.height)
        if (long > IMAGE_MAX) {
            val f = long.toFloat() / IMAGE_MAX
            decoder.setTargetSize((info.size.width / f).toInt().coerceAtLeast(1), (info.size.height / f).toInt().coerceAtLeast(1))
        }
    }

// ---------------- Text ----------------

/** Start offset of every line, filled in while the file is scanned. Readers only touch indices below [count]. */
private class LineIndex {
    @Volatile var starts = LongArray(1 shl 12)
    @Volatile var count = 0

    fun add(offset: Long) {
        if (count == starts.size) starts = starts.copyOf(starts.size * 2)
        starts[count] = offset
        count++
    }
}

private const val BLOCK = 256
private const val LINE_MAX = 5000
private const val EDIT_MAX = 1_000_000L

private val SLASH_COMMENTS = setOf("js", "ts", "kt", "kts", "java", "c", "cpp", "h", "go", "rs", "gradle", "css")
private val HASH_COMMENTS = setOf("py", "sh", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties")
private val PLAIN = setOf("txt", "md", "csv", "log", "srt", "vtt", "tex", "bib")
private val TOKENS = Regex(
    "\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'|(?<c1>//.*)|(?<c2>#.*)|\\b\\d+(?:\\.\\d+)?\\b|" +
        "\\b(?:true|false|null|None|True|False|fun|val|var|if|else|for|while|return|class|object|import|package|def|function|const|let|public|private|static|void|int|new|in|is|when|from|struct|impl|fn|pub|use)\\b",
)

@Composable
private fun TextViewer(s: AppState, v: Viewer.Text) {
    val file = remember(v.path) { File(v.path) }
    var version by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    val ext = file.extension.lowercase()
    val size = remember(version) { file.length() }
    val index = remember(v.path, version) { LineIndex() }
    var lines by remember(v.path, version) { mutableIntStateOf(0) }
    var done by remember(v.path, version) { mutableStateOf(false) }
    val blocks = remember(v.path, version) { mutableStateMapOf<Int, List<String>>() }
    val loading = remember(v.path, version) { HashSet<Int>() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(v.path, version) {
        var lastPublished = 0
        withContext(Dispatchers.IO) {
            val buf = ByteArray(1 shl 16)
            var pos = 0L
            runCatching {
                file.inputStream().use { input ->
                    if (size > 0) index.add(0)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) if (buf[i] == '\n'.code.toByte() && pos + i + 1 < size) index.add(pos + i + 1)
                        pos += n
                        val cur = index.count
                        if (cur - lastPublished >= 4096) {
                            lastPublished = cur
                            withContext(Dispatchers.Main) { lines = cur }
                        }
                    }
                }
            }
        }
        lines = index.count
        done = true
    }

    val crlf = blocks[0]?.firstOrNull()?.endsWith('\r') == true
    // NUL in the first 4 KB: binary (e.g. AndroidManifest.xml inside an APK). Text rendering would be noise.
    val binary by produceState(false, v.path, version) {
        value = withContext(Dispatchers.IO) { file.inputStream().use { i -> ByteArray(4096).let { b -> val n = i.read(b); (0 until maxOf(n, 0)).any { b[it] == 0.toByte() } } } }
    }
    if (editing) return TextEditor(s, file) { saved -> editing = false; if (saved) version++ }
    if (binary) {
        Column(Modifier.fillMaxSize()) {
            ViewerBar(s, v.path, "${Fmt.size(size)} · binary")
            Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Text("Binary file, not text.", textAlign = TextAlign.Center) }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        ViewerBar(s, v.path, "${Fmt.size(size)} · ${Fmt.count(lines)} lines · UTF-8 · ${if (crlf) "CRLF" else "LF"}") {
            if (v.editable && size <= EDIT_MAX) IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, "Edit") }
        }
        if (!done) LinearProgressIndicator(Modifier.fillMaxWidth())
        val cs = MaterialTheme.colorScheme
        val colors = Triple(Kind.Image.color(), Kind.Archive.color(), Kind.Audio.color())
        val digits = lines.toString().length.coerceAtLeast(2)
        val mono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp)
        LazyColumn(Modifier.fillMaxSize().background(cs.surfaceContainerLowest)) {
            items(lines) { i ->
                val b = i / BLOCK
                val end = minOf((b + 1) * BLOCK, lines)
                val ready = end < lines || done
                LaunchedEffect(b, ready) {
                    if (!ready || b in blocks || !loading.add(b)) return@LaunchedEffect
                    scope.launch {
                        val loaded = withContext(Dispatchers.IO) {
                            runCatching {
                                val st = index.starts
                                val from = st[b * BLOCK]
                                val to = if (end < index.count) st[end] else size
                                // A minified file can be one 50 MB line: read at most 8 MB per block.
                                val len = minOf((to - from).coerceAtLeast(0L), 8L shl 20).toInt()
                                val bytes = ByteArray(len)
                                val read = RandomAccessFile(file, "r").use { raf ->
                                    if (from >= raf.length()) 0 else {
                                        raf.seek(from)
                                        var got = 0
                                        while (got < len) {
                                            val n = raf.read(bytes, got, len - got)
                                            if (n <= 0) break
                                            got += n
                                        }
                                        got
                                    }
                                }
                                val text = String(bytes, 0, read, Charsets.UTF_8).removeSuffix("\n").split('\n')
                                text.map { if (it.length > LINE_MAX) it.take(LINE_MAX) + " …" else it }
                            }.getOrElse { emptyList() }
                        }
                        blocks[b] = loaded
                    }
                }
                val line = blocks[b]?.getOrNull(i - b * BLOCK)
                Row(Modifier.fillMaxWidth().padding(end = 12.dp)) {
                    Text(
                        (i + 1).toString().padStart(digits), Modifier.padding(start = 8.dp, end = 12.dp),
                        style = mono, color = cs.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                    Text(
                        if (line == null) AnnotatedString("") else remember(line) { highlight(line.trimEnd('\r'), ext, colors, cs.onSurfaceVariant) },
                        style = mono,
                    )
                }
            }
        }
    }
}

private fun highlight(line: String, ext: String, c: Triple<Color, Color, Color>, comment: Color): AnnotatedString {
    if (ext in PLAIN) return AnnotatedString(line)
    return buildAnnotatedString {
        append(line)
        for (m in TOKENS.findAll(line)) {
            val t = m.value
            val style = when {
                m.groups["c1"] != null -> if (ext in SLASH_COMMENTS) SpanStyle(color = comment, fontStyle = FontStyle.Italic) else continue
                m.groups["c2"] != null -> if (ext in HASH_COMMENTS) SpanStyle(color = comment, fontStyle = FontStyle.Italic) else continue
                t[0] == '"' || t[0] == '\'' -> SpanStyle(color = c.first)
                t[0].isDigit() -> SpanStyle(color = c.second)
                else -> SpanStyle(color = c.third)
            }
            addStyle(style, m.range.first, m.range.last + 1)
        }
    }
}

/** Whole-file editor for files ≤ 1 MB. Saves via temp file + rename, so a crash never leaves half a file. */
@Composable
private fun TextEditor(s: AppState, file: File, onClose: (saved: Boolean) -> Unit) {
    val original by produceState<String?>(null, file) { value = withContext(Dispatchers.IO) { file.readText() } }
    var text by remember(original) { mutableStateOf(original ?: "") }
    var confirm by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(original) { if (original != null) focus.requestFocus() }
    val dirty = original != null && text != original
    val scope = rememberCoroutineScope()
    BackHandler { if (dirty) confirm = true else onClose(false) }
    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            title = { Text(file.name + if (dirty) " •" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = { if (dirty) confirm = true else onClose(false) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Finish editing") } },
            actions = {
                IconButton(enabled = dirty, onClick = {
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching {
                                val tmp = File(file.parentFile, ".${file.name}.nfile-tmp")
                                tmp.writeText(text)
                                if (!tmp.renameTo(file)) { tmp.delete(); error("Failed to save") }
                            }
                        }
                        r.onSuccess { onClose(true) }.onFailure { s.snackbar.showSnackbar(it.message ?: "Failed to save") }
                    }
                }) { Icon(Icons.Filled.Check, "Save") }
            },
        )
        if (original == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            BasicTextField(
                text, { text = it },
                // BasicTextField scrolls itself once its height is bounded.
                Modifier.fillMaxSize().padding(12.dp).focusRequester(focus),
                textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 21.sp, color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            )
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Discard changes?") },
            confirmButton = { TextButton(onClick = { confirm = false; onClose(false) }) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep editing") } },
        )
    }
}

// ---------------- PDF ----------------

/** PdfRenderer allows one open page at a time: every render and close synchronizes on [ioLock]. */
private class PdfDoc(path: String) : Closeable {
    private val fd = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    private val ioLock = Any()
    @Volatile private var closed = false
    val ratios: List<Float> = (0 until renderer.pageCount).map { i -> renderer.openPage(i).use { it.height.toFloat() / it.width } }
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    suspend fun render(page: Int, width: Int): Bitmap? {
        val key = "$page@$width"
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(ioLock) {
                if (closed) return@synchronized null
                renderer.openPage(page).use { p ->
                    val bmp = Bitmap.createBitmap(width, (width * p.height.toFloat() / p.width).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(AColor.WHITE)
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }?.also { cache.put(key, it) }
    }

    override fun close() {
        synchronized(ioLock) {
            if (closed) return
            closed = true
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
    }
}

@Composable
private fun PdfViewer(s: AppState, v: Viewer.Pdf) {
    val doc by produceState<Result<PdfDoc>?>(null, v.path) {
        val d = withContext(Dispatchers.IO) { runCatching { PdfDoc(v.path) } }
        value = d
        awaitDispose { d.getOrNull()?.close() }
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    Column(Modifier.fillMaxSize()) {
        ViewerBar(s, v.path, doc?.getOrNull()?.let { "${it.ratios.size} pages · ${(zoom * 100).toInt()}%" } ?: "PDF")
        when (val r = doc) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else -> r.onSuccess { d ->
                val state = rememberTransformableState { z, _, _ -> zoom = (zoom * z).coerceIn(1f, 4f) }
                BoxWithConstraints(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .transformable(state, canPan = { false }),
                ) {
                    val density = LocalDensity.current
                    val screenPx = constraints.maxWidth
                    // Re-render at 2× once zoomed in; beyond that the 2× bitmap is scaled.
                    val renderPx = if (zoom < 1.5f) screenPx else screenPx * 2
                    Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                        LazyColumn(
                            Modifier.width(with(density) { (screenPx * zoom).toDp() }).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(d.ratios.size) { i ->
                                val bmp by produceState<ImageBitmap?>(null, i, renderPx) {
                                    value = runCatching { d.render(i, renderPx)?.asImageBitmap() }.getOrNull()
                                }
                                Box(Modifier.fillMaxWidth().aspectRatio(1f / d.ratios[i]).background(Color.White)) {
                                    bmp?.let { Image(it, "Page ${i + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                                }
                            }
                        }
                    }
                }
            }.onFailure {
                Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (it is SecurityException) "This PDF is password-protected." else "Cannot open: ${it.message}",
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = { Intents.view(s.activity, v.path, chooser = true) }, Modifier.padding(top = 16.dp)) { Text("Open with another app") }
                }
            }
        }
    }
}
