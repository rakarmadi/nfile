@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package dev.raka.nfile.ui

import android.util.LruCache
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import dev.raka.nfile.AppState
import dev.raka.nfile.Clip
import dev.raka.nfile.Dialog
import dev.raka.nfile.Fmt
import dev.raka.nfile.Location
import dev.raka.nfile.PaneState
import dev.raka.nfile.TabState
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.Sort
import dev.raka.nfile.fs.SortBy
import dev.raka.nfile.fs.Volumes
import dev.raka.nfile.fs.Archive
import dev.raka.nfile.ops.Op
import dev.raka.nfile.ops.Ops
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// ---------------- Phone ----------------

@Composable
fun PhoneFiles(s: AppState) {
    val tab = s.tab
    val selecting = tab.selected.isNotEmpty()
    Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionTopBar(s, tab) else FilesTopBar(s, tab)
        Breadcrumbs(s, tab, Modifier.padding(horizontal = 12.dp))
        if (!selecting && s.pane.tabs.size > 1) TabsRow(s, s.pane)
        if (!selecting) SortBar(s, tab)
        HorizontalDivider()
        Box(Modifier.weight(1f)) {
            EntryList(s, tab, wide = false)
            val dir = tab.target
            if (!selecting && dir != null) {
                ExtendedFloatingActionButton(
                    onClick = { s.dialog = Dialog.Create(dir) },
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("New") },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                )
            }
        }
        val loc = tab.location
        when {
            selecting -> SelectionActions(s, tab)
            s.clip != null -> PasteBar(s, tab)
            loc is Location.Archive -> ArchiveBar(s, loc.archive)
        }
    }
}

@Composable
private fun FilesTopBar(s: AppState, tab: TabState) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text(s.titleOf(tab), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = { s.onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        },
        actions = {
            IconButton(onClick = { s.openSearch() }) { Icon(Icons.Filled.Search, "Search") }
            IconButton(onClick = { s.newTab() }) { Icon(Icons.Filled.Tab, "New tab") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Menu") }
                DropdownMenu(menu, { menu = false }) {
                    val dir = tab.dir
                    if (dir != null) {
                        MenuItem("Type path", Icons.Filled.Edit) { menu = false; s.dialog = Dialog.EditPath }
                        val marked = dir in s.bookmarks
                        MenuItem(if (marked) "Remove bookmark" else "Bookmark this folder", if (marked) Icons.Filled.Star else Icons.Filled.StarBorder) {
                            menu = false; s.toggleBookmark(dir)
                        }
                    }
                    MenuItem(if (s.showHidden) "Hide hidden files" else "Show hidden files", if (s.showHidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility) {
                        menu = false; s.toggleHidden()
                    }
                    MenuItem("Reload", Icons.Filled.Refresh) { menu = false; s.load(tab) }
                }
            }
        },
    )
}

@Composable
private fun SelectionTopBar(s: AppState, tab: TabState) {
    val sel = tab.selectedEntries()
    TopAppBar(
        title = {
            Column {
                Text("${sel.size} selected")
                Text(Fmt.size(sel.sumOf { it.size }), style = MaterialTheme.typography.bodySmall)
            }
        },
        navigationIcon = { IconButton(onClick = { tab.selected = emptySet() }) { Icon(Icons.Filled.Close, "Deselect") } },
        actions = { IconButton(onClick = { s.selectAll(tab) }) { Icon(Icons.Filled.SelectAll, "Select all") } },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@Composable
private fun SortBar(s: AppState, tab: TabState) {
    val files = tab.entries.count { !it.isDir }
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        SortButton(s)
        Text(
            "${Fmt.count(tab.entries.size)} items" + if (files > 0) " · ${Fmt.size(tab.entries.sumOf { if (it.isDir) 0 else it.size })}" else "",
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SortButton(s: AppState) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp))
            Text(" ${s.sort.by.label} ${if (s.sort.desc) "↓" else "↑"}")
        }
        DropdownMenu(open, { open = false }) {
            SortBy.entries.forEach { by ->
                DropdownMenuItem(
                    text = { Text(by.label, fontWeight = if (by == s.sort.by) FontWeight.Bold else null) },
                    onClick = { open = false; s.changeSort(Sort(by, if (by == s.sort.by) !s.sort.desc else by != SortBy.Name)) },
                    trailingIcon = if (by == s.sort.by) {
                        { Icon(if (s.sort.desc) Icons.Filled.ArrowDownward else Icons.Filled.ArrowUpward, null) }
                    } else null,
                )
            }
        }
    }
}

@Composable
private fun SelectionActions(s: AppState, tab: TabState) {
    var more by remember { mutableStateOf(false) }
    val sel = tab.selectedEntries()
    val zip = tab.location as? Location.Archive
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp)) {
            if (zip != null) {
                ActionButton(Icons.Filled.ContentCopy, "Extract to…", Modifier.weight(1f)) { s.setClip(tab, move = false) }
                ActionButton(Icons.Filled.Unarchive, "Extract here", Modifier.weight(1f)) {
                    File(zip.archive).parent?.let { dir ->
                        Ops.enqueue(s.ctx, Op.Extract(zip.archive, sel.mapNotNull { Archive.split(it.path)?.inner }, dir))
                        tab.selected = emptySet()
                    }
                }
                return@Row
            }
            ActionButton(Icons.Filled.ContentCopy, "Copy", Modifier.weight(1f)) { s.setClip(tab, move = false) }
            ActionButton(Icons.Filled.ContentCut, "Move", Modifier.weight(1f)) { s.setClip(tab, move = true) }
            val local = tab.location !is Location.Remote
            ActionButton(Icons.Filled.Share, "Share", Modifier.weight(1f), enabled = local && sel.any { !it.isDir }) { Intents.share(s.activity, sel) }
            ActionButton(Icons.Filled.Delete, "Delete", Modifier.weight(1f), tint = MaterialTheme.colorScheme.error) { s.trash(sel.map { it.path }) }
            Box(Modifier.weight(1f)) {
                ActionButton(Icons.Filled.MoreVert, "More", Modifier.fillMaxWidth()) { more = true }
                DropdownMenu(more, { more = false }) {
                    val one = sel.singleOrNull()
                    if (one != null) {
                        MenuItem("Rename", Icons.Filled.Edit) { more = false; s.dialog = Dialog.Rename(one) }
                        if (local) MenuItem("Properties", Icons.Filled.Info) { more = false; s.dialog = Dialog.Props(one) }
                        // Bookmarks and "open with" need a local path.
                        if (local && one.isDir) {
                            MenuItem(if (one.path in s.bookmarks) "Remove bookmark" else "Bookmark", Icons.Filled.StarBorder) { more = false; s.toggleBookmark(one.path) }
                        } else if (local) {
                            MenuItem("Open with…", Icons.AutoMirrored.Filled.OpenInNew) { more = false; Intents.view(s.activity, one.path, chooser = true) }
                        }
                    }
                    if (local && sel.isNotEmpty()) {
                        MenuItem("Compress", Icons.Filled.FolderZip) { more = false; s.dialog = Dialog.Compress(sel.map { it.path }, sel[0].parent) }
                    }
                    HorizontalDivider()
                    MenuItem("Delete permanently", Icons.Filled.DeleteForever, destructive = true) { more = false; s.deleteForever(sel.map { it.path }) }
                }
            }
        }
    }
}

/** Bottom of an open archive: extract everything next to it, or pick files first. */
@Composable
private fun ArchiveBar(s: AppState, archive: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            OutlinedButton(onClick = {
                s.clip = Clip(listOf(""), move = false, archive = archive)
                s.up(s.tab)
            }) { Text("Extract to…") }
            Button(onClick = { s.extractHere(archive) }) { Text("Extract here") }
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    val color = if (!enabled) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f) else if (tint != Color.Unspecified) tint else MaterialTheme.colorScheme.onSurface
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PasteBar(s: AppState, tab: TabState) {
    val c = s.clip ?: return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${c.paths.size} items ready to ${if (c.move) "move" else "copy"}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { s.clip = null }) { Text("Cancel") }
            Button(onClick = { s.paste(tab) }, enabled = tab.target != null) {
                Icon(Icons.Filled.ContentPaste, null, Modifier.size(18.dp))
                Text(" Paste")
            }
        }
    }
}

@Composable
fun TabsRow(s: AppState, pane: PaneState, showAdd: Boolean = false) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        pane.tabs.forEachIndexed { i, t ->
            val on = i == pane.active
            Row(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (on) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { s.selectTab(pane, i) }
                    .padding(start = 12.dp, end = if (pane.tabs.size > 1) 2.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    s.titleOf(t), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                )
                if (pane.tabs.size > 1) {
                    IconButton(onClick = { s.closeTab(pane, i) }, Modifier.size(40.dp)) {
                        Icon(
                            Icons.Filled.Close, "Close tab", Modifier.size(16.dp),
                            tint = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (showAdd) {
            IconButton(onClick = { s.newTab(pane) }, Modifier.size(40.dp)) {
                Icon(Icons.Filled.Add, "New tab", Modifier.size(20.dp))
            }
        }
    }
}

/** Volume label, then folders. Tap jumps; long-press copies the path. */
@Composable
fun Breadcrumbs(s: AppState, tab: TabState, modifier: Modifier = Modifier) {
    // label, where tapping goes, what long-press copies
    val crumbs: List<Triple<String, Location?, String?>> = when (val l = tab.location) {
        is Location.Cat -> listOf(Triple(l.category.label, null, null))
        is Location.Dir -> dirCrumbs(s, l.path)
        is Location.Remote -> {
            val c = s.conn(l.connId)
            var acc = ""
            listOf(Triple(c?.name ?: "?", Location.Remote(l.connId, "/"), null as String?)) +
                l.path.split('/').filter { it.isNotEmpty() }.map { seg ->
                    acc = "$acc/$seg"
                    Triple(seg, Location.Remote(l.connId, acc), acc)
                }
        }
        is Location.Archive -> {
            val parent = File(l.archive).parent ?: "/"
            var acc = ""
            listOf(
                Triple(parent.substringAfterLast('/').ifEmpty { "/" }, Location.Dir(parent), parent),
                Triple(l.archive.substringAfterLast('/'), Location.Archive(l.archive, ""), l.archive),
            ) + l.dir.split('/').filter { it.isNotEmpty() }.map { seg ->
                acc = if (acc.isEmpty()) seg else "$acc/$seg"
                Triple(seg, Location.Archive(l.archive, acc), null)
            }
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(crumbs.size) { scroll.scrollTo(scroll.maxValue) }
    Row(modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        crumbs.forEachIndexed { i, (label, target, copy) ->
            if (i > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            val last = i == crumbs.lastIndex
            Text(
                label,
                Modifier.clip(RoundedCornerShape(8.dp))
                    .background(if (last) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                    .combinedClickable(
                        onClick = { if (target != null && !last) s.navigate(tab, target) },
                        onLongClick = { copy?.let(s::copyPath) },
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, maxLines = 1,
                fontWeight = if (last) FontWeight.SemiBold else null,
                color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun dirCrumbs(s: AppState, path: String): List<Triple<String, Location?, String?>> {
    val vol = Volumes.of(s.volumes, path)
    val root = vol?.path ?: ""
    var acc = root
    return listOf(Triple(vol?.label ?: "/", Location.Dir(vol?.path ?: "/"), vol?.path ?: "/")) +
        path.removePrefix(root).split('/').filter { it.isNotEmpty() }.map { seg ->
            acc = "$acc/$seg"
            Triple(seg, Location.Dir(acc), acc)
        }
}

// ---------------- Shared list ----------------

private class RowInput {
    var mouse = false
    var ctrl = false
    var shift = false
}

private val childCounts = LruCache<String, Int>(2048)

@Composable
fun EntryList(s: AppState, tab: TabState, wide: Boolean, modifier: Modifier = Modifier, paneActive: Boolean = true) {
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = tab.list) {
            itemsIndexed(tab.entries, key = { _, e -> e.path }) { i, e ->
                EntryRow(s, tab, i, e, wide, selected = e.path in tab.selected, cursor = i == tab.cursor, paneActive = paneActive)
            }
            item { Spacer(Modifier.height(if (wide) 24.dp else 88.dp)) }
        }
        when {
            tab.loading && tab.entries.isEmpty() -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            tab.error != null -> Box(Modifier.align(Alignment.Center)) { EmptyState(Icons.Filled.Warning, tab.error!!) }
            tab.entries.isEmpty() -> Box(Modifier.align(Alignment.Center)) { EmptyState(Icons.Filled.FolderOff, "Empty") }
        }
    }
}

@Composable
private fun EntryRow(s: AppState, tab: TabState, i: Int, e: Entry, wide: Boolean, selected: Boolean, cursor: Boolean, paneActive: Boolean) {
    val cs = MaterialTheme.colorScheme
    val input = remember { RowInput() }
    var menuAt by remember { mutableStateOf<Offset?>(null) }
    var dropHover by remember { mutableStateOf(false) }
    val onSecondary by rememberUpdatedState { s.secondaryClick(tab, i) }
    val ctx = s.ctx

    val bg = when {
        dropHover -> cs.primary.copy(alpha = 0.18f)
        selected -> cs.primaryContainer
        else -> Color.Transparent
    }
    var mod = Modifier.fillMaxWidth().background(bg)
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    if (ev.type != PointerEventType.Press) continue
                    input.mouse = ev.changes.firstOrNull()?.type == PointerType.Mouse
                    input.ctrl = ev.keyboardModifiers.isCtrlPressed
                    input.shift = ev.keyboardModifiers.isShiftPressed
                    if (ev.buttons.isSecondaryPressed) {
                        onSecondary()
                        menuAt = ev.changes.first().position
                        ev.changes.forEach { it.consume() }
                    }
                }
            }
        }
    if (wide && tab.location !is Location.Archive && tab.location !is Location.Remote) {
        // Mouse drag (or touch long-press-drag) starts DnD; payload is the selection if this row is in it.
        mod = mod.dragAndDropSource { _ ->
            val items = if (e.path in tab.selected) tab.selectedEntries() else listOf(e)
            DragAndDropTransferData(Intents.dragClip(ctx, items), flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
        }
        if (e.isDir) {
            val target = remember(e.path) {
                object : DragAndDropTarget {
                    override fun onDrop(event: DragAndDropEvent): Boolean {
                        dropHover = false
                        s.drop(event.toAndroidDragEvent(), e.path)
                        return true
                    }
                    override fun onEntered(event: DragAndDropEvent) { dropHover = true }
                    override fun onExited(event: DragAndDropEvent) { dropHover = false }
                    override fun onEnded(event: DragAndDropEvent) { dropHover = false }
                }
            }
            mod = mod.dragAndDropTarget(shouldStartDragAndDrop = { true }, target = target)
        }
    }
    mod = mod.combinedClickable(
        onClick = { if (wide && input.mouse) s.mouseClick(tab, i, input.ctrl, input.shift) else s.tap(tab, i) },
        onLongClick = if (wide) null else ({ s.toggle(tab, i) }),
        onDoubleClick = if (wide) ({ s.open(tab, e) }) else null,
    )
    if (cursor && wide && paneActive) mod = mod.border(1.dp, cs.primary)

    Box(mod) {
        if (wide) TableRow(e, selected, tab, s, i) else PhoneRow(s, tab, i, e, selected)
        val at = menuAt
        if (at != null) {
            val density = LocalDensity.current
            ContextMenu(s, tab, onDismiss = { menuAt = null }, offset = with(density) { DpOffset(at.x.toDp(), at.y.toDp() - (if (wide) 40.dp else 64.dp)) })
        }
    }
}

@Composable
private fun PhoneRow(s: AppState, tab: TabState, i: Int, e: Entry, selected: Boolean) {
    val cs = MaterialTheme.colorScheme
    val fg = if (selected) cs.onPrimaryContainer else cs.onSurface
    val sub = if (selected) cs.onPrimaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant
    Row(Modifier.heightIn(min = 64.dp).padding(start = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        EntryIcon(e, selected, 42.dp, local = tab.location !is Location.Remote) { s.toggle(tab, i) }
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta(s, tab, e), style = MaterialTheme.typography.bodySmall, color = sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (tab.location !is Location.Archive && tab.location !is Location.Remote) {
            IconButton(onClick = { s.dialog = Dialog.Props(e) }) { Icon(Icons.Filled.MoreVert, "Options for ${e.name}", tint = fg) }
        }
    }
}

@Composable
private fun meta(s: AppState, tab: TabState, e: Entry): String {
    val where = if (tab.location is Location.Cat) " · " + e.parent.removePrefix(Volumes.of(s.volumes, e.path)?.path ?: "").ifEmpty { "/" } else ""
    val date = Fmt.date(e.modified)
    if (!e.isDir) return listOfNotNull(Fmt.size(e.size), date.ifEmpty { null }).joinToString(" · ") + where
    if (tab.location is Location.Remote) return date.ifEmpty { "Folder" }
    val n by produceState(childCounts.get(e.path), e.path, e.modified) {
        value = withContext(Dispatchers.IO) { File(e.path).list()?.size }?.also { childCounts.put(e.path, it) }
    }
    return listOfNotNull(n?.let { "${Fmt.count(it)} items" }, date.ifEmpty { null }).joinToString(" · ")
}

@Composable
private fun TableRow(e: Entry, selected: Boolean, tab: TabState, s: AppState, i: Int) {
    val color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Row(Modifier.heightIn(min = 40.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        EntryIcon(e, selected, 24.dp, local = tab.location !is Location.Remote) { s.toggle(tab, i) }
        Text(e.name, Modifier.weight(1f).padding(start = 6.dp), color = color, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (e.isDir) "" else Fmt.size(e.size), Modifier.width(88.dp), color = color, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End, maxLines = 1)
        Text(Fmt.dateShort(e.modified), Modifier.width(128.dp).padding(start = 16.dp), color = color, style = MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

@Composable
private fun ContextMenu(s: AppState, tab: TabState, onDismiss: () -> Unit, offset: DpOffset) {
    val targets = tab.targets()
    val one = targets.singleOrNull()
    fun run(f: () -> Unit) = { onDismiss(); f() }
    DropdownMenu(true, onDismiss, offset = offset) {
        if (one != null) MenuItem("Open", Icons.AutoMirrored.Filled.OpenInNew, "Enter", onClick = run { s.open(tab, one) })
        val zip = tab.location as? Location.Archive
        if (zip != null) {
            MenuItem("Copy (extract)", Icons.Filled.ContentCopy, "Ctrl+C", onClick = run { s.setClip(tab, false) })
            if (s.wide) MenuItem("Extract to other pane", Icons.Filled.ViewColumn, "F5", onClick = run { s.toOtherPane(false) })
            return@DropdownMenu
        }
        val remote = tab.location is Location.Remote
        if (!remote && one != null && !one.isDir) MenuItem("Open with…", Icons.AutoMirrored.Filled.OpenInNew, onClick = run { Intents.view(s.activity, one.path, chooser = true) })
        HorizontalDivider()
        MenuItem("Copy", Icons.Filled.ContentCopy, "Ctrl+C", onClick = run { s.setClip(tab, false) })
        MenuItem("Cut", Icons.Filled.ContentCut, "Ctrl+X", onClick = run { s.setClip(tab, true) })
        if (s.clip != null && tab.target != null) MenuItem("Paste", Icons.Filled.ContentPaste, "Ctrl+V", onClick = run { s.paste(tab) })
        if (s.wide) {
            MenuItem("Copy to other pane", Icons.Filled.ViewColumn, "F5", onClick = run { s.toOtherPane(false) })
            MenuItem("Move to other pane", Icons.AutoMirrored.Filled.DriveFileMove, "F6", onClick = run { s.toOtherPane(true) })
        }
        if (one != null) MenuItem("Rename", Icons.Filled.Edit, "F2", onClick = run { s.dialog = Dialog.Rename(one) })
        if (!remote && one != null && one.isDir) {
            MenuItem(if (one.path in s.bookmarks) "Remove bookmark" else "Bookmark", Icons.Filled.StarBorder, onClick = run { s.toggleBookmark(one.path) })
        }
        val local = !remote
        if (local && targets.any { !it.isDir }) MenuItem("Share", Icons.Filled.Share, onClick = run { Intents.share(s.activity, targets) })
        if (local && targets.isNotEmpty()) MenuItem("Compress…", Icons.Filled.FolderZip, onClick = run { s.dialog = Dialog.Compress(targets.map { it.path }, targets[0].parent) })
        if (local && one != null && one.ext in Archive.OPEN) MenuItem("Extract here", Icons.Filled.Unarchive, onClick = run { s.extractHere(one.path) })
        HorizontalDivider()
        if (local && one != null) MenuItem("Properties", Icons.Filled.Info, "Alt+Enter", onClick = run { s.dialog = Dialog.Props(one) })
        MenuItem("Delete", Icons.Filled.Delete, "Del", destructive = true, onClick = run { s.trash(targets.map { it.path }) })
        MenuItem("Delete permanently", Icons.Filled.DeleteForever, "Shift+Del", destructive = true, onClick = run { s.deleteForever(targets.map { it.path }) })
    }
}

@Composable
fun MenuItem(text: String, icon: ImageVector, shortcut: String? = null, destructive: Boolean = false, onClick: () -> Unit) {
    val fg = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified
    DropdownMenuItem(
        text = { Text(text, color = fg) },
        onClick = onClick,
        leadingIcon = { Icon(icon, null, tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
        trailingIcon = shortcut?.let { { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
    )
}

// ---------------- Wide (DeX / landscape) ----------------

@Composable
fun PaneView(s: AppState, index: Int, modifier: Modifier = Modifier) {
    val pane = s.panes[index]
    val tab = pane.tab
    val active = s.activePane == index
    val cs = MaterialTheme.colorScheme
    val dropTarget = remember(tab) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val dir = tab.dir ?: return false
                s.drop(event.toAndroidDragEvent(), dir)
                return true
            }
        }
    }
    Column(
        modifier.pointerInput(index) {
            awaitPointerEventScope {
                while (true) {
                    if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) s.activePane = index
                }
            }
        },
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (active) cs.primary else Color.Transparent))
        TabsRow(s, pane, showAdd = true)
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { s.back(tab) }, enabled = tab.backStack.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            IconButton(onClick = { s.up(tab) }, enabled = s.canGoUp(tab)) { Icon(Icons.Filled.ArrowUpward, "Parent folder") }
            Breadcrumbs(s, tab, Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(cs.surfaceContainer).clickable { s.activePane = index; s.dialog = Dialog.EditPath })
            tab.target?.let { dir -> IconButton(onClick = { s.dialog = Dialog.Create(dir) }) { Icon(Icons.Filled.CreateNewFolder, "New (F7)") } }
            IconButton(onClick = { s.load(tab) }) { Icon(Icons.Filled.Refresh, "Reload (Ctrl+R)") }
        }
        HeaderRow(s)
        HorizontalDivider()
        EntryList(s, tab, wide = true, modifier = Modifier.weight(1f).dragAndDropTarget(shouldStartDragAndDrop = { true }, target = dropTarget), paneActive = active)
        HorizontalDivider()
        val sel = tab.selectedEntries()
        val vol = tab.dir?.let { Volumes.of(s.volumes, it) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Text(
                if (sel.isEmpty()) "${Fmt.count(tab.entries.size)} items" else "${sel.size} of ${Fmt.count(tab.entries.size)} selected · ${Fmt.size(sel.sumOf { it.size })}",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            if (vol != null) Text("${Fmt.size(vol.free)} free", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun HeaderRow(s: AppState) {
    @Composable
    fun Head(by: SortBy, label: String, modifier: Modifier, align: TextAlign = TextAlign.Start) {
        val on = s.sort.by == by
        Text(
            label + if (on) (if (s.sort.desc) " ↓" else " ↑") else "",
            modifier.clickable { s.changeSort(Sort(by, if (on) !s.sort.desc else by != SortBy.Name)) }.padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align,
            fontWeight = if (on) FontWeight.Bold else null,
        )
    }
    Row(Modifier.padding(horizontal = 6.dp)) {
        Head(SortBy.Name, "Name", Modifier.weight(1f).padding(start = 36.dp))
        Head(SortBy.Size, "Size", Modifier.width(88.dp), TextAlign.End)
        Head(SortBy.Modified, "Modified", Modifier.width(128.dp).padding(start = 16.dp))
    }
}
