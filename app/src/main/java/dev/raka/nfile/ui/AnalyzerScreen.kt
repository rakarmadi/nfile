@file:OptIn(ExperimentalMaterial3Api::class)

package dev.raka.nfile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.raka.nfile.AnalyzerView
import dev.raka.nfile.AppState
import dev.raka.nfile.Fmt
import dev.raka.nfile.Location
import dev.raka.nfile.fs.Analyzer
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.LocalFs
import dev.raka.nfile.fs.Volumes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AnalyzerScreen(s: AppState) {
    val state by Analyzer.state.collectAsStateWithLifecycle()
    val defaultPath = s.primary?.path ?: s.volumes.firstOrNull()?.path ?: return
    var selectedPath by remember(s.volumes) {
        val current = (state as? Analyzer.State.Done)?.result?.root
        mutableStateOf(if (current != null && s.volumes.any { it.path == current }) current else defaultPath)
    }
    val root = if (s.volumes.any { it.path == selectedPath }) selectedPath else defaultPath
    val start = { Analyzer.start(s.activity.lifecycleScope, root, "$root/Download") }
    LaunchedEffect(root) {
        val doneRoot = (state as? Analyzer.State.Done)?.result?.root
        if (state is Analyzer.State.Idle || (doneRoot != null && doneRoot != root)) start()
    }
    val view = s.analyzerStack.lastOrNull()
    val done = (state as? Analyzer.State.Done)?.result
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        when (view) {
                            null -> "Storage analyzer"
                            is AnalyzerView.Folder -> view.path.substringAfterLast('/')
                            AnalyzerView.Dupes -> "Duplicates"
                            AnalyzerView.Large -> "Large files"
                            AnalyzerView.Old -> "Old downloads"
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (view == null && done != null) {
                        Text("Scanned ${Fmt.date(done.at)} · ${Fmt.count(done.files)} files", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            navigationIcon = { IconButton(onClick = { s.onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (view is AnalyzerView.Folder) {
                    IconButton(onClick = { s.openLocation(Location.Dir(view.path)) }) { Icon(Icons.Filled.FolderOpen, "Open in Files") }
                }
                if (view == null && state !is Analyzer.State.Scanning) IconButton(onClick = start) { Icon(Icons.Filled.Refresh, "Rescan") }
            },
        )
        if (view == null && s.volumes.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                s.volumes.forEach { vol ->
                    FilterChip(
                        selected = vol.path == root,
                        onClick = {
                            if (vol.path != root) {
                                s.analyzerStack.clear()
                                selectedPath = vol.path
                                Analyzer.start(s.activity.lifecycleScope, vol.path, "${vol.path}/Download")
                            }
                        },
                        label = { Text(vol.label) },
                    )
                }
            }
        }
        when (val st = state) {
            Analyzer.State.Idle, is Analyzer.State.Scanning -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    val sc = st as? Analyzer.State.Scanning
                    Text(
                        if (sc == null) "Starting…" else "${sc.phase}… ${Fmt.count(sc.count)}",
                        Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            is Analyzer.State.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(st.message)
                    Button(onClick = start, Modifier.padding(top = 12.dp)) { Text("Try again") }
                }
            }
            is Analyzer.State.Done -> when (view) {
                null -> Overview(s, st.result)
                is AnalyzerView.Folder -> FolderSizes(s, st.result, view.path)
                AnalyzerView.Dupes -> Dupes(s, st.result)
                AnalyzerView.Large -> Pickable(s, st.result.large, emptySet())
                AnalyzerView.Old -> Pickable(s, st.result.oldDownloads, emptySet())
            }
        }
    }
}

@Composable
private fun Overview(s: AppState, r: Analyzer.Result) {
    val folders = remember(r) { children(r, r.root) }
    val max = folders.firstOrNull()?.second ?: 1L
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column {
                    SummaryRow(
                        "Duplicates",
                        "${Fmt.count(r.dupes.sumOf { it.paths.size })} files",
                        Fmt.size(r.dupes.sumOf { it.wasted }),
                    ) { s.analyzerStack += AnalyzerView.Dupes }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SummaryRow(
                        "Files ≥ ${Fmt.size(Analyzer.LARGE)}",
                        "${Fmt.count(r.large.size)} files",
                        Fmt.size(r.large.sumOf { it.size }),
                    ) { s.analyzerStack += AnalyzerView.Large }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SummaryRow(
                        "Downloads > ${Analyzer.OLD_DAYS} days",
                        "${Fmt.count(r.oldDownloads.size)} files",
                        Fmt.size(r.oldDownloads.sumOf { it.size }),
                    ) { s.analyzerStack += AnalyzerView.Old }
                }
            }
            SectionHeader("Largest folders")
        }
        items(folders, key = { it.first }) { (path, size) ->
            SizeRow(path.substringAfterLast('/'), size, max, kindOf(Entry(path, "", true, 0, 0))) { s.analyzerStack += AnalyzerView.Folder(path) }
        }
    }
}

/** Direct sub-folders of [dir] with their total size, largest first. */
private fun children(r: Analyzer.Result, dir: String): List<Pair<String, Long>> =
    r.dirSizes.filter { (p, _) -> p.length > dir.length && p.startsWith("$dir/") && p.indexOf('/', dir.length + 1) < 0 }
        .toList().sortedByDescending { it.second }

@Composable
private fun SummaryRow(title: String, subtitle: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.padding(start = 6.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SizeRow(name: String, size: Long, max: Long, kind: Kind, onClick: () -> Unit) {
    val color = kind.color()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(kind.icon, color, size = 40.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Row {
                Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Fmt.size(size), fontWeight = FontWeight.SemiBold)
            }
            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                Box(Modifier.fillMaxWidth((size.toFloat() / max.coerceAtLeast(1)).coerceIn(0.01f, 1f)).height(6.dp).background(color))
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FolderSizes(s: AppState, r: Analyzer.Result, dir: String) {
    val rows by produceState<List<Entry>?>(null, r, dir) {
        value = withContext(Dispatchers.IO) {
            val dirs = children(r, dir).map { (p, size) -> Entry(p, p.substringAfterLast('/'), true, size, 0) }
            val files = runCatching { LocalFs.list(dir) }.getOrDefault(emptyList()).filter { !it.isDir }
            (dirs + files).sortedByDescending { it.size }
        }
    }
    val list = rows ?: return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    val max = list.firstOrNull()?.size ?: 1L
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.path }) { e ->
            SizeRow(e.name, e.size, max, kindOf(e)) {
                if (e.isDir) s.analyzerStack += AnalyzerView.Folder(e.path) else s.openFile(e.path)
            }
        }
    }
}

@Composable
private fun Dupes(s: AppState, r: Analyzer.Result) {
    // Keep the oldest copy of each group; select the rest.
    var picked by remember(r) { mutableStateOf(r.dupes.flatMap { it.paths.drop(1) }.toSet()) }
    val sizes = remember(r) { r.dupes.flatMap { g -> g.paths.map { it to g.size } }.toMap() }
    Column(Modifier.fillMaxSize()) {
        if (r.dupes.isEmpty()) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyState(Icons.Filled.CheckCircle, "No duplicates") }
        LazyColumn(Modifier.weight(1f)) {
            r.dupes.forEachIndexed { gi, g ->
                item(key = "g$gi") {
                    SectionHeader("${g.paths.size} × ${Fmt.size(g.size)} · ${Fmt.size(g.wasted)} wasted")
                }
                items(g.paths, key = { "g$gi:$it" }) { p ->
                    PickRow(s, p, g.size, p in picked) { picked = if (p in picked) picked - p else picked + p }
                }
            }
        }
        TrashBar(s, picked, picked.sumOf { sizes[it] ?: 0L }) { picked = emptySet() }
    }
}

@Composable
private fun Pickable(s: AppState, files: List<Entry>, initial: Set<String>) {
    var picked by remember(files) { mutableStateOf(initial) }
    if (files.isEmpty()) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyState(Icons.Filled.CheckCircle, "Nothing found") }
    val sizes = remember(files) { files.associate { it.path to it.size } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            items(files, key = { it.path }) { e ->
                PickRow(s, e.path, e.size, e.path in picked) { picked = if (e.path in picked) picked - e.path else picked + e.path }
            }
        }
        TrashBar(s, picked, picked.sumOf { sizes[it] ?: 0L }) { picked = emptySet() }
    }
}

@Composable
private fun PickRow(s: AppState, path: String, size: Long, checked: Boolean, onToggle: () -> Unit) {
    val e = remember(path) { Entry(path, path.substringAfterLast('/'), false, size, File(path).lastModified()) }
    Row(Modifier.fillMaxWidth().clickable { s.openFile(path) }.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, { onToggle() })
        EntryIcon(e, false, 40.dp, onToggle = null)
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                e.parent.removePrefix(Volumes.of(s.volumes, path)?.path ?: "").ifEmpty { "/" } + " · ${Fmt.size(size)} · ${Fmt.date(e.modified)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { s.reveal(path) }) { Icon(Icons.Filled.FolderOpen, "Show containing folder of ${e.name}") }
    }
}

@Composable
private fun TrashBar(s: AppState, picked: Set<String>, bytes: Long, onDone: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${picked.size} selected · ${Fmt.size(bytes)}", Modifier.weight(1f))
            Button(onClick = {
                s.trash(picked.toList())
                Analyzer.forget(picked)
                onDone()
            }, enabled = picked.isNotEmpty()) {
                Icon(Icons.Filled.Delete, null)
                Text(" Move to Trash")
            }
        }
    }
}
