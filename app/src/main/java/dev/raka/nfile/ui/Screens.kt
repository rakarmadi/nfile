@file:OptIn(ExperimentalMaterial3Api::class)

package dev.raka.nfile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.raka.nfile.AppState
import dev.raka.nfile.Dialog
import dev.raka.nfile.Fmt
import dev.raka.nfile.Location
import dev.raka.nfile.Section
import dev.raka.nfile.ToolsPage
import dev.raka.nfile.priv.Priv
import dev.raka.nfile.priv.ShizukuShell
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.raka.nfile.fs.Category
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.Media
import dev.raka.nfile.fs.TrashBin
import dev.raka.nfile.fs.Volume
import dev.raka.nfile.fs.Volumes
import dev.raka.nfile.ops.Op
import dev.raka.nfile.ops.Ops
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------- Onboarding ----------------

@Composable
fun Onboarding(onGrant: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.primary), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Folder, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onPrimary)
        }
        Text("Selamat datang di nFile", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineMedium)
        Text(
            "Satu izin wajib supaya nFile bisa membaca dan mengelola semua file.",
            Modifier.padding(top = 10.dp, bottom = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider()
        PermRow(Icons.Filled.PhoneAndroid, "Wajib", "Akses semua file", "Tanpa ini, nFile tidak bisa membuka folder.")
        HorizontalDivider()
        PermRow(Icons.Filled.Notifications, "Diminta nanti", "Notifikasi", "Untuk progress salin dan pindah di background.")
        Spacer(Modifier.weight(1f))
        Button(onGrant, Modifier.fillMaxWidth().height(48.dp)) { Text("Beri akses semua file") }
    }
}

@Composable
private fun PermRow(icon: ImageVector, tag: String, title: String, body: String) {
    Row(Modifier.padding(vertical = 14.dp)) {
        Icon(icon, null, Modifier.padding(end = 14.dp, top = 4.dp), tint = MaterialTheme.colorScheme.primary)
        Column {
            Text(tag.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---------------- Home ----------------

private val categoryIcons = mapOf(
    Category.Images to Kind.Image, Category.Videos to Kind.Video, Category.Audio to Kind.Audio,
    Category.Documents to Kind.Doc, Category.Archives to Kind.Archive, Category.Apks to Kind.Apk,
)

@Composable
fun HomeScreen(s: AppState, showTopBar: Boolean = true) {
    Column(Modifier.fillMaxSize()) {
        if (showTopBar) {
            TopAppBar(
                title = { Text("nFile") },
                actions = { IconButton(onClick = { s.openSearch() }) { Icon(Icons.Filled.Search, "Cari") } },
            )
        }
        val places = privPlaces(s)
        LazyColumn(Modifier.fillMaxSize()) {
            s.primary?.let { v -> item { StorageCard(s, v) } }
            item { CategoryGrid(s) }
            item { SectionHeader("Lokasi") }
            items(s.volumes, key = { it.path }) { v ->
                PlaceRow(volumeIcon(v), v.label, "${Fmt.size(v.free)} kosong dari ${Fmt.size(v.total)}") { s.openLocation(Location.Dir(v.path)) }
            }
            items(places, key = { "p:${it.path}" }) { p ->
                PlaceRow(p.icon, p.label, p.subtitle) { s.openLocation(Location.Dir(p.path)) }
            }
            item { SectionHeader("Bookmark") }
            if (s.bookmarks.isEmpty()) {
                item {
                    Text(
                        "Belum ada. Tambah dari menu ⋮ di folder.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(s.bookmarks, key = { "b:$it" }) { p ->
                PlaceRow(Icons.Filled.Star, bookmarkLabel(s.volumes, p), p) { s.openLocation(Location.Dir(p)) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

fun volumeIcon(v: Volume): ImageVector = when {
    v.primary -> Icons.Filled.PhoneAndroid
    "usb" in v.label.lowercase() || !v.removable -> Icons.Filled.Usb
    else -> Icons.Filled.SdCard
}

fun bookmarkLabel(volumes: List<Volume>, path: String): String =
    path.removePrefix(Volumes.of(volumes, path)?.path ?: "").trimStart('/').ifEmpty { path }

@Composable
private fun StorageCard(s: AppState, v: Volume) {
    val parts by produceState<Map<Category, Long>?>(null) { value = withContext(Dispatchers.IO) { runCatching { Media.breakdown(s.ctx) }.getOrNull() } }
    val used = v.total - v.free
    val segments = parts?.let { p ->
        val media = p.values.sum()
        p.map { (c, b) -> Triple(c.label, b, categoryIcons[c]!!.color()) } + Triple("App & lain", (used - media).coerceAtLeast(0), MaterialTheme.colorScheme.outline)
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.clickable { s.openLocation(Location.Dir(v.path)) }.padding(16.dp)) {
            Row {
                Text(v.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("${Fmt.size(used)} / ${Fmt.size(v.total)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.padding(vertical = 12.dp).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                if (v.total > 0) segments?.forEach { (_, bytes, color) ->
                    if (bytes > 0) Box(Modifier.weight(bytes.toFloat() / v.total).fillMaxSize().background(color))
                }
                val rest = if (segments == null) 1f else (v.free.toFloat() / v.total.coerceAtLeast(1))
                if (rest > 0f) Spacer(Modifier.weight(rest))
            }
            segments?.let {
                Text(
                    it.joinToString("   ") { (label, bytes, _) -> "$label ${Fmt.size(bytes)}" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CategoryGrid(s: AppState) {
    val download = s.primary?.path?.let { "$it/Download" }
    val cells: List<Triple<String, ImageVector, Color?>> =
        categoryIcons.map { (c, k) -> Triple(c.label, k.icon, k.color()) } +
            Triple("Unduhan", Icons.Filled.Download, null) + Triple("Terbaru", Icons.Filled.History, null)
    val actions: List<() -> Unit> = categoryIcons.keys.map { c -> { s.openLocation(Location.Cat(c)) } } +
        { if (download != null) s.openLocation(Location.Dir(download)) } + { s.openLocation(Location.Cat(Category.Recent)) }
    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        cells.chunked(4).forEachIndexed { row, chunk ->
            Row {
                chunk.forEachIndexed { col, (label, icon, tint) ->
                    val color = tint ?: MaterialTheme.colorScheme.primary
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = actions[row * 4 + col]).padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(color.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                            Icon(icon, null, tint = color)
                        }
                        Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

// ---------------- Tools ----------------

@Composable
fun ToolsScreen(s: AppState, showTopBar: Boolean = true) {
    when (s.tools) {
        ToolsPage.Trash -> return TrashScreen(s)
        ToolsPage.Analyzer -> return AnalyzerScreen(s)
        ToolsPage.Menu -> {}
    }
    Column(Modifier.fillMaxSize()) {
        if (showTopBar) TopAppBar(title = { Text("Alat") })
        val version = rememberOpsVersion()
        val trash by produceState<List<TrashBin.Item>?>(null, version, s.volumes) {
            value = withContext(Dispatchers.IO) { TrashBin.list(s.volumes.map { it.path }) }
        }
        ListItem(
            headlineContent = { Text("Sampah") },
            supportingContent = { Text(trash?.let { "${it.size} item · ${Fmt.size(it.sumOf { i -> i.size })}" } ?: "…") },
            leadingContent = { Icon(Icons.Filled.Delete, null) },
            modifier = Modifier.clickable { s.tools = ToolsPage.Trash },
        )
        ListItem(
            headlineContent = { Text("Analisis penyimpanan") },
            supportingContent = { Text("Folder terbesar, file besar, duplikat, unduhan lama") },
            leadingContent = { Icon(Icons.Filled.PieChart, null) },
            modifier = Modifier.clickable { s.analyzerStack.clear(); s.tools = ToolsPage.Analyzer },
        )
        SectionHeader("Akses folder sistem")
        ShizukuRow(s)
        val privVersion by Priv.version.collectAsStateWithLifecycle()
        val root = remember(privVersion) { Priv.rootEnabled }
        ListItem(
            headlineContent = { Text("Root") },
            supportingContent = { Text("Buka seluruh sistem (/) lewat su. Hanya untuk HP yang sudah di-root.") },
            leadingContent = { Icon(Icons.Filled.Lock, null) },
            trailingContent = { Switch(root, { s.setRoot(it) }) },
            modifier = Modifier.clickable { s.setRoot(!root) },
        )
        SectionHeader("Pengaturan")
        ListItem(
            headlineContent = { Text("Tampilkan file tersembunyi") },
            supportingContent = { Text("File dan folder yang namanya diawali titik") },
            leadingContent = { Icon(Icons.Filled.Visibility, null) },
            trailingContent = { Switch(s.showHidden, { s.toggleHidden() }) },
            modifier = Modifier.clickable { s.toggleHidden() },
        )
        ListItem(
            headlineContent = { Text("Versi") },
            supportingContent = { Text(s.ctx.packageManager.getPackageInfo(s.ctx.packageName, 0).versionName ?: "") },
            leadingContent = { Icon(Icons.Filled.Info, null) },
        )
        ListItem(
            headlineContent = { Text("Lisensi open source") },
            supportingContent = { Text("7-Zip, smbj, JSch, OkHttp, Apache FtpServer, dan lainnya") },
            leadingContent = { Icon(Icons.Filled.Description, null) },
            modifier = Modifier.clickable { s.showLicenses() },
        )
    }
}

class PrivPlace(val icon: ImageVector, val label: String, val path: String, val subtitle: String)

/** Android/data, Android/obb, and / (with root). Recomposes when Shizuku/root availability changes. */
@Composable
fun privPlaces(s: AppState): List<PrivPlace> {
    val version by Priv.version.collectAsStateWithLifecycle()
    val root = s.primary?.path ?: return emptyList()
    return remember(version, root) {
        val via = Priv.shell?.let { "via ${it.label}" } ?: "Butuh Shizuku atau root"
        listOfNotNull(
            PrivPlace(Icons.Filled.Shield, "Android/data", "$root/Android/data", via),
            PrivPlace(Icons.Filled.Shield, "Android/obb", "$root/Android/obb", via),
            if (Priv.rootEnabled) PrivPlace(Icons.Filled.Lock, "Root (/)", "/", "via root") else null,
        )
    }
}

@Composable
private fun ShizukuRow(s: AppState) {
    val version by Priv.version.collectAsStateWithLifecycle()
    val (running, granted) = remember(version) { ShizukuShell.running to ShizukuShell.granted }
    ListItem(
        headlineContent = { Text("Shizuku") },
        supportingContent = {
            Text(
                when {
                    granted -> "Aktif · Android/data dan Android/obb bisa dibuka"
                    running -> "Berjalan · ketuk untuk memberi izin ke nFile"
                    else -> "Tidak berjalan · ketuk untuk membuka Shizuku"
                },
            )
        },
        leadingContent = { Icon(Icons.Filled.Shield, null) },
        modifier = Modifier.clickable {
            when {
                granted -> {}
                running -> ShizukuShell.requestPermission()
                else -> {
                    val launch = s.ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                    s.activity.startActivity(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                }
            }
        },
    )
}

/** Bumps whenever an operation finishes, so screens re-read disk. */
@Composable
fun rememberOpsVersion(): Int {
    var v by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { Ops.changed.collect { v++ } }
    return v
}

@Composable
private fun TrashScreen(s: AppState) {
    val version = rememberOpsVersion()
    val items by produceState<List<TrashBin.Item>?>(null, version, s.volumes) {
        value = withContext(Dispatchers.IO) { TrashBin.list(s.volumes.map { it.path }) }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("Sampah")
                    items?.let { Text("${it.size} item · ${Fmt.size(it.sumOf { i -> i.size })}", style = MaterialTheme.typography.bodySmall) }
                }
            },
            navigationIcon = { IconButton(onClick = { s.tools = ToolsPage.Menu }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Kembali") } },
            actions = { TextButton(onClick = { s.dialog = Dialog.EmptyTrash }, enabled = !items.isNullOrEmpty()) { Text("Kosongkan") } },
        )
        Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.Info, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    "Dihapus permanen setelah ${TrashBin.KEEP_DAYS} hari. File tetap di penyimpanan yang sama, jadi hapus dan pulihkan instan.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        val list = items
        if (list != null && list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyState(Icons.Filled.Delete, "Sampah kosong") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(list.orEmpty(), key = { it.root + it.id }) { item ->
                val left = TrashBin.KEEP_DAYS - ((System.currentTimeMillis() - item.deletedAt) / 86_400_000L).toInt()
                val from = item.originalPath.substringBeforeLast('/').removePrefix(item.root).ifEmpty { "/" }
                val asEntry = Entry(item.file.path, item.name, item.isDir, item.size, item.deletedAt)
                Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    EntryIcon(asEntry, false, 42.dp, onToggle = null)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "dari $from · ${if (item.isDir) "folder" else Fmt.size(item.size)} · sisa ${left.coerceAtLeast(0)} hari",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = { Ops.enqueue(s.ctx, Op.Restore(listOf(item))) }) { Icon(Icons.Filled.Restore, "Pulihkan ${item.name}") }
                    IconButton(onClick = { Ops.enqueue(s.ctx, Op.Purge(listOf(item))) }) { Icon(Icons.Filled.DeleteForever, "Hapus permanen ${item.name}") }
                }
            }
        }
    }
}

// ---------------- Sidebar (wide) ----------------

@Composable
fun Sidebar(s: AppState, modifier: Modifier = Modifier) {
    val dir = if (s.section == Section.Files) s.tab.dir else null
    val currentVol = dir?.let { Volumes.of(s.volumes, it) }
    val places = privPlaces(s)
    LazyColumn(modifier.padding(8.dp)) {
        item {
            Text("nFile", Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            SideItem(Icons.Filled.Folder, "Beranda", s.section == Section.Home) { s.section = Section.Home }
            SideHeader("Lokasi")
        }
        items(s.volumes, key = { it.path }) { v ->
            SideItem(volumeIcon(v), v.label, currentVol == v) { s.openLocation(Location.Dir(v.path)) }
        }
        items(places, key = { "p:${it.path}" }) { p ->
            SideItem(p.icon, p.label, dir == p.path) { s.openLocation(Location.Dir(p.path)) }
        }
        item { SideHeader("Bookmark") }
        items(s.bookmarks, key = { "b:$it" }) { p ->
            SideItem(Icons.Filled.Star, bookmarkLabel(s.volumes, p), dir == p) { s.openLocation(Location.Dir(p)) }
        }
        item { SideHeader("Server") }
        items(s.conns, key = { "c:${it.id}" }) { c ->
            val here = s.section == Section.Files && (s.tab.location as? Location.Remote)?.connId == c.id
            SideItem(c.proto.icon(), c.name, here) { s.openConn(c) }
        }
        item {
            SideHeader("Lainnya")
            SideItem(Icons.Filled.Cloud, "Jaringan & FTP server", s.section == Section.Network) { s.section = Section.Network }
            SideItem(Icons.Filled.Search, "Cari (Ctrl+F)", false) { s.openSearch() }
            SideItem(Icons.Filled.PieChart, "Analisis", s.section == Section.Tools && s.tools == ToolsPage.Analyzer) {
                s.section = Section.Tools; s.analyzerStack.clear(); s.tools = ToolsPage.Analyzer
            }
            SideItem(Icons.Filled.Delete, "Sampah", s.section == Section.Tools && s.tools == ToolsPage.Trash) { s.section = Section.Tools; s.tools = ToolsPage.Trash }
            SideItem(Icons.Filled.Info, "Alat & pengaturan", s.section == Section.Tools && s.tools == ToolsPage.Menu) { s.section = Section.Tools; s.tools = ToolsPage.Menu }
        }
    }
}

@Composable
private fun SideHeader(text: String) {
    Text(
        text.uppercase(), Modifier.padding(start = 12.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SideItem(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (selected) cs.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (selected) cs.onPrimaryContainer else cs.onSurfaceVariant)
        Text(
            label, Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, fontWeight = if (selected) FontWeight.SemiBold else null,
            color = if (selected) cs.onPrimaryContainer else cs.onSurface,
        )
    }
}
