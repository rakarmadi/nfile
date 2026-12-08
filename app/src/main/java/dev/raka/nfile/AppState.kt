package dev.raka.nfile

import android.content.ClipData
import android.content.ClipboardManager
import android.view.DragEvent
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import dev.raka.nfile.fs.Category
import dev.raka.nfile.fs.TextFiles
import dev.raka.nfile.fs.Archive
import dev.raka.nfile.fs.SevenZip
import dev.raka.nfile.priv.Priv
import dev.raka.nfile.priv.RootShell
import dev.raka.nfile.priv.ShizukuShell
import dev.raka.nfile.net.Conn
import dev.raka.nfile.net.ConnStore
import dev.raka.nfile.net.NonRetryableIoException
import dev.raka.nfile.net.Proto
import dev.raka.nfile.net.Remotes
import dev.raka.nfile.net.S3Fs
import dev.raka.nfile.net.StreamProxy
import dev.raka.nfile.net.StreamService
import dev.raka.nfile.net.Updater
import dev.raka.nfile.net.rjoin
import dev.raka.nfile.net.rparent
import dev.raka.nfile.fs.deleteTreeNoFollow
import dev.raka.nfile.fs.freeName
import dev.raka.nfile.fs.isWithin
import dev.raka.nfile.fs.safeChild
import dev.raka.nfile.fs.stripSymlinks
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.LocalFs
import dev.raka.nfile.fs.Media
import dev.raka.nfile.fs.Sort
import dev.raka.nfile.fs.TrashBin
import dev.raka.nfile.fs.Volume
import dev.raka.nfile.fs.Volumes
import dev.raka.nfile.fs.sortedWith
import dev.raka.nfile.ops.Op
import dev.raka.nfile.ops.Ops
import dev.raka.nfile.ui.Intents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException

/** Decodable by ImageDecoder, shown in the in-app viewer. */
val IMAGES = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "avif")

/** Media streamed directly over HTTP(S) Range to external players instead of downloading the whole file. */
val STREAMABLE = setOf("mp4", "mkv", "webm", "avi", "mov", "3gp", "m4v", "ts", "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "amr", "mid")

class RemoteDownload(val name: String, val total: Long, val cancel: () -> Unit) {
    var done by mutableLongStateOf(0L)
    var speed by mutableLongStateOf(0L)
}

sealed interface Location {
    data class Dir(val path: String) : Location
    data class Cat(val category: Category) : Location
    /** Inside an archive; [dir] is "" for the archive root. Read-only. */
    data class Archive(val archive: String, val dir: String) : Location
    /** On a saved server ([connId]); [path] as that server sees it. */
    data class Remote(val connId: String, val path: String) : Location
}

enum class Section { Home, Files, Network, Tools }

enum class ToolsPage { Menu, Trash, Analyzer }

sealed interface AnalyzerView {
    data class Folder(val path: String) : AnalyzerView
    data object Dupes : AnalyzerView
    data object Large : AnalyzerView
    data object Old : AnalyzerView
}

/** Full-screen in-app viewers. */
sealed interface Viewer {
    data class Image(val paths: List<String>, val index: Int) : Viewer
    data class Text(val path: String, val editable: Boolean) : Viewer
    data class Pdf(val path: String) : Viewer
}

/** [archive] set: [paths] are paths inside it and pasting extracts. [conn] set: [paths] are on that server. */
data class Clip(val paths: List<String>, val move: Boolean, val archive: String? = null, val conn: Conn? = null)

class SearchState(val folder: String?) {
    var query by mutableStateOf("")
    var kind by mutableStateOf<Category?>(null)
    var big by mutableStateOf(false)
    var recent by mutableStateOf(false)
    var inFolder by mutableStateOf(folder != null)
    var content by mutableStateOf(false)
    var results by mutableStateOf<List<Entry>>(emptyList())
    var snippets by mutableStateOf<Map<String, String>>(emptyMap())
    var busy by mutableStateOf(false)
    var tookMs by mutableLongStateOf(-1)
}

sealed interface Dialog {
    data class Rename(val entry: Entry) : Dialog
    data class BatchRename(val entries: List<Entry>, val conn: Conn? = null) : Dialog
    data class Create(val dir: String) : Dialog
    data class Props(val entry: Entry, val conn: Conn? = null) : Dialog
    data class ConfirmDelete(val paths: List<String>, val conn: Conn? = null) : Dialog
    /** Add ([conn] null) or edit a server; [preset] fills the form from LAN discovery. */
    data class EditConn(val conn: Conn?, val preset: Conn? = null) : Dialog
    data object EditPath : Dialog
    data object EmptyTrash : Dialog
    data class Compress(val paths: List<String>, val dir: String) : Dialog
    /** Asks for [archive]'s password, stores it in [Archive.passwords], then runs [then]. */
    data class Password(val archive: String, val then: () -> Unit) : Dialog
    data class Update(val release: Updater.Release) : Dialog
}

class TabState(start: Location) {
    var location by mutableStateOf(start)
    val backStack = ArrayList<Pair<Location, Int>>()
    var entries by mutableStateOf<List<Entry>>(emptyList())
    var loading by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
    var selected by mutableStateOf<Set<String>>(emptySet())
    var cursor by mutableIntStateOf(-1)
    var anchor = -1
    var pendingScroll = -1
    val list = LazyListState()
    val grid = LazyGridState()
    var job: Job? = null

    val dir: String? get() = (location as? Location.Dir)?.path
    /** Folder that paste/create write into: a local folder or a server folder. */
    val target: String? get() = dir ?: (location as? Location.Remote)?.path
    fun selectedEntries() = entries.filter { it.path in selected }
    /** Selection, or the keyboard cursor row when nothing is selected. */
    fun targets(): List<Entry> = selectedEntries().ifEmpty { listOfNotNull(entries.getOrNull(cursor)) }
}

class PaneState(start: Location) {
    val tabs = mutableStateListOf(TabState(start))
    var active by mutableIntStateOf(0)
    val tab: TabState get() = tabs[active.coerceIn(0, tabs.lastIndex)]
}

class AppState(val activity: ComponentActivity) {
    val ctx = activity.applicationContext!!
    private val scope = activity.lifecycleScope
    val prefs = Prefs(ctx)

    var section by mutableStateOf(Section.Home)
    var tools by mutableStateOf(ToolsPage.Menu)
    val analyzerStack = mutableStateListOf<AnalyzerView>()
    var viewer by mutableStateOf<Viewer?>(null)
    var search by mutableStateOf<SearchState?>(null)
    // Canonical: /data/user/0 is a symlink; prefix checks below compare canonical paths.
    private val zipCache = File(activity.cacheDir, "zip").canonicalFile
    private val netCache = File(activity.cacheDir, "net").canonicalFile
    private val privCache = File(activity.cacheDir, "priv").canonicalFile
    var volumes by mutableStateOf(Volumes.list(ctx))
    val primary: Volume? get() = volumes.firstOrNull { it.primary } ?: volumes.firstOrNull()
    val panes = List(2) { PaneState(Location.Dir(primary?.path ?: "/sdcard")) }
    var activePane by mutableIntStateOf(0)
    val pane: PaneState get() = panes[activePane]
    val tab: TabState get() = pane.tab
    /** Set by the layout: ≥ 840dp shows sidebar + dual pane. */
    var wide by mutableStateOf(false)

    var clip by mutableStateOf<Clip?>(null)
    private val connStore = ConnStore(ctx)
    var conns by mutableStateOf(connStore.load())
        private set
    var bookmarks by mutableStateOf(prefs.bookmarks)
        private set
    var sort by mutableStateOf(prefs.sort)
        private set
    var folderPrefsVersion by mutableIntStateOf(0)
        private set
    var showHidden by mutableStateOf(prefs.showHidden)
        private set
    var dialog by mutableStateOf<Dialog?>(null)
    var showOps by mutableStateOf(false)
    var remoteDownload by mutableStateOf<RemoteDownload?>(null)
        private set
    private var downloadJob: Job? = null
    var availableUpdate by mutableStateOf<Updater.Release?>(null)
        private set
    var checkingUpdate by mutableStateOf(false)
        private set
    var updateCheckedUpToDate by mutableStateOf(false)
        private set
    val snackbar = SnackbarHostState()

    val appVersion: String by lazy {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName.orEmpty() }.getOrDefault("")
    }

    init {
        ShizukuShell.init(ctx)
        Remotes.knownHosts = File(ctx.filesDir, "known_hosts")
        Priv.rootEnabled = prefs.root
        panes.forEach { load(it.tab) }
        scope.launch { Ops.changed.collect { reloadVisible() } }
        scope.launch { Priv.version.collect { if (it > 0) reloadVisible() } }
        scope.launch {
            Ops.results.collect { r ->
                val res = snackbar.showSnackbar(r.message, if (r.undo != null) "Undo" else null, duration = SnackbarDuration.Short)
                if (res == SnackbarResult.ActionPerformed) r.undo?.let { Ops.enqueue(ctx, it) }
            }
        }
        scope.launch(Dispatchers.IO) {
            TrashBin.purgeExpired(volumes.map { it.path })
            val stale = System.currentTimeMillis() - 86_400_000L
            // Entries opened from archives/servers/privileged locations; external viewers may still hold today's.
            listOf(zipCache, netCache, privCache, File(activity.cacheDir, "updates")).forEach { dir ->
                dir.listFiles()?.filter { it.lastModified() < stale }?.forEach { deleteTreeNoFollow(it) }
            }
            // Remove any legacy external-storage privileged preview directory.
            primary?.let { File(it.path, ".nfile-tmp") }?.takeIf { it.exists() }?.let { deleteTreeNoFollow(it) }
            // Quietly check GitHub Releases at most once per day.
            if (System.currentTimeMillis() - prefs.lastUpdateCheck >= 86_400_000L && appVersion.isNotEmpty()) {
                runCatching { Updater.check(appVersion) }.onSuccess { rel ->
                    prefs.lastUpdateCheck = System.currentTimeMillis()
                    if (rel != null) withContext(Dispatchers.Main) { availableUpdate = rel }
                }
            }
        }
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (checkingUpdate) return
        val existing = availableUpdate
        if (manual && existing != null) {
            dialog = Dialog.Update(existing)
            return
        }
        checkingUpdate = true
        updateCheckedUpToDate = false
        scope.launch {
            val r = runCatching { Updater.check(appVersion) }
            checkingUpdate = false
            r.onSuccess { rel ->
                prefs.lastUpdateCheck = System.currentTimeMillis()
                availableUpdate = rel
                if (rel != null) {
                    if (manual) dialog = Dialog.Update(rel)
                } else {
                    updateCheckedUpToDate = true
                    if (manual) snackbar.showSnackbar("nFile $appVersion is up to date")
                }
            }.onFailure {
                if (manual) snackbar.showSnackbar(it.message ?: "Failed to check for updates")
            }
        }
    }

    /** Turning root on asks the root manager first; it only sticks when `su` really gives uid 0. */
    fun setRoot(enabled: Boolean) {
        scope.launch {
            if (enabled && !RootShell.available()) {
                snackbar.showSnackbar("Root unavailable or denied")
                return@launch
            }
            prefs.root = enabled
            Priv.rootEnabled = enabled
            Priv.changed()
        }
    }

    fun onResume() {
        volumes = Volumes.list(ctx)
        reloadVisible()
    }

    // ---- Navigation ----

    fun titleOf(tab: TabState): String = when (val l = tab.location) {
        is Location.Cat -> l.category.label
        is Location.Dir -> volumes.firstOrNull { it.path == l.path }?.label ?: l.path.substringAfterLast('/').ifEmpty { "/" }
        is Location.Archive -> if (l.dir.isEmpty()) l.archive.substringAfterLast('/') else l.dir.substringAfterLast('/')
        is Location.Remote -> if (l.path.trimEnd('/').isEmpty()) conn(l.connId)?.name ?: "?" else l.path.trimEnd('/').substringAfterLast('/')
    }

    // ---- Servers ----

    fun conn(id: String) = conns.firstOrNull { it.id == id }
    fun remoteOf(tab: TabState) = (tab.location as? Location.Remote)?.let { conn(it.connId) }

    fun saveConn(c: Conn) {
        val next = if (conns.any { it.id == c.id }) conns.map { if (it.id == c.id) c else it } else conns + c
        runCatching { connStore.save(next) }
            .onSuccess {
                conns = next
                Remotes.forget(c.id)
            }
            .onFailure { scope.launch { snackbar.showSnackbar(it.message ?: "Failed to save connection") } }
    }

    fun deleteConn(c: Conn) {
        val next = conns - c
        runCatching { connStore.save(next) }
            .onSuccess {
                conns = next
                Remotes.forget(c.id)
            }
            .onFailure { scope.launch { snackbar.showSnackbar(it.message ?: "Failed to delete connection") } }
    }

    /** Connects, then browses from the server's start folder. */
    fun openConn(c: Conn) {
        scope.launch {
            runCatching { Remotes.use(c) { it.home } }
                .onSuccess { openLocation(Location.Remote(c.id, it)) }
                .onFailure { snackbar.showSnackbar("${c.name}: ${it.message ?: "connection failed"}") }
        }
    }

    /** Tries a fresh session; null = OK, else the error message. For the "Tes" button. */
    suspend fun testConn(c: Conn): String? = withContext(Dispatchers.IO) {
        runCatching { Remotes.open(c).use { it.list(it.home) } }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
    }

    fun openLocation(loc: Location) {
        section = Section.Files
        navigate(tab, loc)
    }

    fun navigate(tab: TabState, loc: Location) {
        if (loc == tab.location) return
        val pos = if (isGrid(tab)) tab.grid.firstVisibleItemIndex else tab.list.firstVisibleItemIndex
        tab.backStack += tab.location to pos
        show(tab, loc, 0)
    }

    fun back(tab: TabState): Boolean {
        val (loc, index) = tab.backStack.removeLastOrNull() ?: return false
        show(tab, loc, index)
        return true
    }

    fun canGoUp(tab: TabState): Boolean = when (val l = tab.location) {
        is Location.Archive -> true
        is Location.Dir -> volumes.none { it.path == l.path } && File(l.path).parent != null
        is Location.Cat -> false
        is Location.Remote -> l.path.trimEnd('/').isNotEmpty()
    }

    fun up(tab: TabState) {
        if (!canGoUp(tab)) return
        when (val l = tab.location) {
            is Location.Archive -> navigate(
                tab,
                if (l.dir.isEmpty()) Location.Dir(File(l.archive).parent!!) else Location.Archive(l.archive, l.dir.substringBeforeLast('/', "")),
            )
            is Location.Dir -> navigate(tab, Location.Dir(File(l.path).parent!!))
            is Location.Cat -> {}
            is Location.Remote -> navigate(tab, Location.Remote(l.connId, rparent(l.path)))
        }
    }

    private fun show(tab: TabState, loc: Location, scrollTo: Int) {
        tab.location = loc
        tab.selected = emptySet()
        tab.cursor = -1
        tab.anchor = -1
        tab.entries = emptyList()
        tab.pendingScroll = scrollTo
        load(tab)
    }

    /** Phone back: viewers, selection, then history, then Home. Returns false when the system should handle it. */
    fun onBack(): Boolean {
        when {
            viewer != null -> viewer = null
            search != null -> search = null
            section == Section.Files && tab.selected.isNotEmpty() -> tab.selected = emptySet()
            section == Section.Files && back(tab) -> {}
            section == Section.Tools && analyzerStack.isNotEmpty() -> analyzerStack.removeAt(analyzerStack.lastIndex)
            section == Section.Tools && tools != ToolsPage.Menu -> tools = ToolsPage.Menu
            section != Section.Home -> section = Section.Home
            else -> return false
        }
        return true
    }

    fun load(tab: TabState) {
        tab.job?.cancel()
        val loc = tab.location
        val sort = sortOf(tab)
        val hidden = showHidden
        tab.loading = true
        tab.job = scope.launch {
            val r = withContext(Dispatchers.Default) {
                runCatching {
                    val raw = withContext(Dispatchers.IO) {
                        when (loc) {
                            is Location.Dir -> if (Priv.restricted(loc.path, volumes)) Priv.list(loc.path) else LocalFs.list(loc.path)
                            is Location.Cat -> Media.query(ctx, loc.category)
                            is Location.Archive -> Archive.list(loc.archive, loc.dir)
                            is Location.Remote -> {
                                val c = conn(loc.connId) ?: throw IOException("Connection was deleted")
                                Remotes.use(c) { it.list(loc.path) }
                            }
                        }
                    }
                    val visible = if (hidden) raw else raw.filter { !it.name.startsWith('.') }
                    if (loc == Location.Cat(Category.Recent)) visible else visible.sortedWith(sort)
                }
            }
            // LazyColumn/LazyVerticalGrid anchors on the first visible key; a new item sorted above it would stay hidden.
            val grid = isGrid(tab)
            val atTop = if (grid) {
                tab.grid.firstVisibleItemIndex == 0 && tab.grid.firstVisibleItemScrollOffset == 0
            } else {
                tab.list.firstVisibleItemIndex == 0 && tab.list.firstVisibleItemScrollOffset == 0
            }
            tab.entries = r.getOrDefault(emptyList())
            if (atTop && tab.pendingScroll < 0) tab.pendingScroll = 0
            val err = r.exceptionOrNull()
            tab.error = err?.let(::describe)
            if (err is Archive.PasswordNeeded && loc is Location.Archive && dialog == null) {
                dialog = Dialog.Password(loc.archive) { load(tab) }
            }
            tab.loading = false
            if (tab.selected.isNotEmpty()) {
                val paths = tab.entries.mapTo(HashSet()) { it.path }
                tab.selected = tab.selected.filterTo(HashSet()) { it in paths }
            }
            if (tab.cursor > tab.entries.lastIndex) tab.cursor = tab.entries.lastIndex
            if (tab.pendingScroll >= 0) {
                if (grid) tab.grid.scrollToItem(tab.pendingScroll) else tab.list.scrollToItem(tab.pendingScroll)
                tab.pendingScroll = -1
            }
        }
    }

    private fun describe(e: Throwable) = when (e) {
        is AccessDeniedException -> "Access denied"
        is NoSuchFileException -> "Folder not found"
        else -> e.message ?: e.javaClass.simpleName
    }

    fun reloadVisible() {
        if (wide) panes.forEach { load(it.tab) } else load(tab)
    }

    fun locationKey(loc: Location): String = when (loc) {
        is Location.Dir -> "dir:${loc.path}"
        is Location.Cat -> "cat:${loc.category.name}"
        is Location.Remote -> "rem:${loc.connId}:${loc.path}"
        is Location.Archive -> "arc:${loc.archive}:${loc.dir}"
    }

    fun sortOf(tab: TabState): Sort {
        @Suppress("UNUSED_EXPRESSION")
        folderPrefsVersion
        return prefs.sortFor(locationKey(tab.location)) ?: sort
    }

    fun isGrid(tab: TabState): Boolean {
        @Suppress("UNUSED_EXPRESSION")
        folderPrefsVersion
        return prefs.gridFor(locationKey(tab.location)) ?: prefs.gridView
    }

    fun toggleGrid(tab: TabState) {
        val key = locationKey(tab.location)
        val next = !isGrid(tab)
        prefs.setGridFor(key, next)
        folderPrefsVersion++
    }

    fun changeSort(s: Sort, tab: TabState? = null) {
        if (tab != null) {
            val key = locationKey(tab.location)
            prefs.setSortFor(key, s)
            folderPrefsVersion++
            panes.forEach { p -> p.tabs.filter { locationKey(it.location) == key }.forEach(::load) }
        } else {
            sort = s
            prefs.sort = s
            panes.forEach { p -> p.tabs.forEach(::load) }
        }
    }

    fun toggleHidden() {
        showHidden = !showHidden
        prefs.showHidden = showHidden
        panes.forEach { p -> p.tabs.forEach(::load) }
    }

    fun newTab(pane: PaneState = this.pane) {
        pane.tabs += TabState(pane.tab.location).also(::load)
        pane.active = pane.tabs.lastIndex
    }

    fun closeTab(pane: PaneState, i: Int) {
        if (pane.tabs.size == 1) return
        pane.tabs.removeAt(i).job?.cancel()
        if (pane.active >= i && pane.active > 0) pane.active--
    }

    fun selectTab(pane: PaneState, i: Int) {
        pane.active = i
        load(pane.tab)
    }

    // ---- Selection ----

    fun toggle(tab: TabState, i: Int) {
        val p = tab.entries.getOrNull(i)?.path ?: return
        tab.selected = if (p in tab.selected) tab.selected - p else tab.selected + p
        tab.cursor = i
        tab.anchor = i
    }

    /** Desktop semantics: click selects one, Ctrl toggles, Shift extends from the anchor. */
    fun mouseClick(tab: TabState, i: Int, ctrl: Boolean, shift: Boolean) {
        when {
            shift && tab.anchor >= 0 -> tab.selected = range(tab, tab.anchor, i)
            ctrl -> return toggle(tab, i)
            else -> {
                tab.selected = setOf(tab.entries[i].path)
                tab.anchor = i
            }
        }
        tab.cursor = i
    }

    /** Touch: tap opens, or toggles while a selection exists. */
    fun tap(tab: TabState, i: Int) {
        if (tab.selected.isNotEmpty()) toggle(tab, i) else open(tab, tab.entries[i])
    }

    /** Right-click on an unselected row selects just that row, like a desktop file manager. */
    fun secondaryClick(tab: TabState, i: Int) {
        val p = tab.entries.getOrNull(i)?.path ?: return
        if (p !in tab.selected) {
            tab.selected = setOf(p)
            tab.anchor = i
        }
        tab.cursor = i
    }

    private fun range(tab: TabState, a: Int, b: Int) =
        (minOf(a, b)..maxOf(a, b)).mapTo(HashSet()) { tab.entries[it].path }

    fun selectAll(tab: TabState) {
        tab.selected = tab.entries.mapTo(HashSet()) { it.path }
    }

    private fun moveCursor(tab: TabState, to: Int, extend: Boolean) {
        if (tab.entries.isEmpty()) return
        val i = to.coerceIn(0, tab.entries.lastIndex)
        if (extend) {
            if (tab.anchor < 0) tab.anchor = tab.cursor.coerceAtLeast(0)
            tab.selected = range(tab, tab.anchor, i)
        } else {
            tab.anchor = i
        }
        tab.cursor = i
        scope.launch {
            val visible = tab.list.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@launch
            if (i <= visible.first().index) tab.list.scrollToItem(i)
            else if (i >= visible.last().index) tab.list.scrollToItem((i - visible.size + 2).coerceAtLeast(0))
        }
    }

    // ---- Actions ----

    fun open(tab: TabState, e: Entry) {
        val loc = tab.location
        if (loc is Location.Archive) {
            val inner = Archive.split(e.path)?.inner ?: return
            if (e.isDir) navigate(tab, Location.Archive(loc.archive, inner)) else withPassword(loc.archive) { openFromArchive(tab, loc.archive, inner) }
            return
        }
        if (loc is Location.Remote) {
            if (e.isDir) navigate(tab, Location.Remote(loc.connId, e.path)) else conn(loc.connId)?.let { openRemote(it, e) }
            return
        }
        when {
            e.isDir -> navigate(tab, Location.Dir(e.path))
            Priv.restricted(e.path, volumes) -> openPrivileged(e)
            else -> openFile(e.path, tab, tab.entries)
        }
    }

    fun openRemote(c: Conn, e: Entry, forceDownload: Boolean = false, chooser: Boolean = false) {
        if (!forceDownload && e.ext in STREAMABLE) {
            scope.launch {
                val r = runCatching {
                    val mime = Intents.mime(e.name)
                    if (c.proto == Proto.S3) {
                        Remotes.use(c) { (it as S3Fs).presignGetUrl(e.path) }
                    } else {
                        withContext(Dispatchers.IO) { StreamProxy.register(c, e.path, e.name, e.size, mime) }
                            .also { StreamService.start(ctx, e.name) }
                    }
                }
                r.onSuccess { url -> Intents.stream(activity, url, Intents.mime(e.name), e.name, chooser = chooser) }
                    .onFailure { snackbar.showSnackbar(it.message ?: "Failed to stream ${e.name}") }
            }
            return
        }
        downloadJob?.cancel()
        val dir = File(netCache, Integer.toHexString("${c.id}${e.path}${e.modified}".hashCode()))
        val out = runCatching { dir.mkdirs(); safeChild(dir, e.name) }.getOrElse {
            scope.launch { snackbar.showSnackbar(it.message ?: "Unsafe file name") }
            return
        }
        if (out.exists() && out.length() == e.size) {
            openFile(out.path)
            return
        }
        lateinit var dl: RemoteDownload
        var job: Job? = null
        dl = RemoteDownload(e.name, e.size) { job?.cancel() }
        remoteDownload = dl
        job = scope.launch {
            val part = File(dir, "${out.name}.part")
            val r = try {
                withContext(Dispatchers.IO) {
                    val fs = Remotes.open(c)
                    try {
                        fs.read(e.path).use { input ->
                            part.outputStream().use { output ->
                                val buf = ByteArray(1 shl 16)
                                var done = 0L
                                var lastBytes = 0L
                                var lastAt = System.nanoTime()
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    output.write(buf, 0, n)
                                    done += n
                                    val now = System.nanoTime()
                                    val elapsedNs = now - lastAt
                                    if (elapsedNs >= 250_000_000L) {
                                        val bps = ((done - lastBytes) * 1_000_000_000L / elapsedNs).coerceAtLeast(0L)
                                        lastBytes = done
                                        lastAt = now
                                        val snapDone = done
                                        withContext(Dispatchers.Main) {
                                            dl.done = snapDone
                                            dl.speed = bps
                                        }
                                    }
                                }
                            }
                        }
                        if (!part.renameTo(out)) throw IOException("Failed to save cached file")
                        Result.success(out)
                    } finally {
                        runCatching { fs.close() }
                    }
                }
            } catch (ce: CancellationException) {
                part.delete()
                throw ce
            } catch (t: Throwable) {
                part.delete()
                Result.failure(t)
            } finally {
                if (remoteDownload === dl) remoteDownload = null
            }
            r.onSuccess { openFile(it.path) }.onFailure { snackbar.showSnackbar(it.message ?: "Download failed") }
        }
        downloadJob = job
    }

    /** Copies privileged files into app-private cache (never shared external storage) before opening. */
    private fun openPrivileged(e: Entry) {
        scope.launch {
            val r = runCatching {
                val dir = File(privCache, Integer.toHexString(e.path.hashCode())).apply { mkdirs() }
                val out = safeChild(dir, e.name)
                Priv.copyOut(e.path, out)
                out.path
            }
            r.onSuccess { openFile(it) }.onFailure { snackbar.showSnackbar(it.message ?: "Failed to open") }
        }
    }

    private fun isCachedCopy(path: String): Boolean {
        val canonical = runCatching { File(path).canonicalPath }.getOrDefault(path)
        return canonical.startsWith(zipCache.path + File.separator) ||
            canonical.startsWith(privCache.path + File.separator) ||
            canonical.startsWith(netCache.path + File.separator)
    }

    /** In-app viewer when we have one, archives as folders, APKs to the installer, the rest to other apps. */
    fun openFile(path: String, tab: TabState? = null, siblings: List<Entry> = emptyList()) {
        val ext = path.substringAfterLast('.', "").lowercase()
        val cached = isCachedCopy(path)
        when {
            ext in Archive.OPEN && tab != null -> navigate(tab, Location.Archive(path, ""))
            ext == "apk" -> Intents.install(activity, path)
            ext in IMAGES -> {
                val imgs = siblings.filter { !it.isDir && it.ext in IMAGES }.map { it.path }.ifEmpty { listOf(path) }
                viewer = Viewer.Image(imgs, imgs.indexOf(path).coerceAtLeast(0))
            }
            ext == "pdf" -> viewer = Viewer.Pdf(path)
            ext in TextFiles.EXTS -> viewer = Viewer.Text(path, editable = !cached)
            else -> Intents.view(activity, path, writable = !cached)
        }
    }

    /** Runs [action] once the archive's password is known (asking if entries are encrypted). */
    fun withPassword(archive: String, action: () -> Unit) {
        scope.launch {
            val needs = withContext(Dispatchers.IO) {
                runCatching { Archive.index(archive).encrypted && Archive.passwords[archive] == null }.getOrElse { it is Archive.PasswordNeeded }
            }
            if (needs) dialog = Dialog.Password(archive, action) else action()
        }
    }

    /** Extracts one entry to the cache (reused while unchanged) and opens it. */
    private fun openFromArchive(tab: TabState, archive: String, inner: String) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val idx = Archive.index(archive)
                    val item = idx.files[inner] ?: throw IOException("Not found in archive")
                    val dir = File(zipCache, Integer.toHexString("$archive@${File(archive).lastModified()}".hashCode()))
                    val out = File(dir, inner)
                    if (!(out.exists() && out.length() == item.size && !Files.isSymbolicLink(out.toPath()))) {
                        val list = File(zipCache, "open.txt").also { zipCache.mkdirs() }
                        val res = SevenZip.run(
                            listOf("x", "-y", "-bso0", "-spd", "-scsUTF-8", "-o${dir.path}") + SevenZip.pw(Archive.passwords[archive]) +
                                archive + Archive.selection(idx, listOf(inner), list),
                        )
                        if (!res.ok) {
                            if (res.needsPassword) Archive.passwords.remove(archive)
                            throw IOException(res.message)
                        }
                        stripSymlinks(dir)
                    }
                    if (!out.exists() || Files.isSymbolicLink(out.toPath()) || !isWithin(dir, out)) {
                        throw IOException("Entry cannot be opened safely")
                    }
                    out
                }
            }
            r.onSuccess { openFile(it.path, tab) }.onFailure { snackbar.showSnackbar(it.message ?: "Failed to open") }
        }
    }

    fun setClip(tab: TabState, move: Boolean) {
        val targets = tab.targets()
        if (targets.isEmpty()) return
        val loc = tab.location
        clip = when (loc) {
            is Location.Archive -> Clip(targets.mapNotNull { Archive.split(it.path)?.inner }, move = false, archive = loc.archive)
            is Location.Remote -> Clip(targets.map { it.path }, move, conn = conn(loc.connId))
            else -> Clip(targets.map { it.path }, move)
        }
        tab.selected = emptySet()
    }

    fun paste(tab: TabState) {
        val c = clip ?: return
        if (send(c.paths, c.move, c.archive, c.conn, tab) && c.move) clip = null
    }

    /** F5 / F6: to the other pane's folder. From an archive both extract. */
    fun toOtherPane(move: Boolean) {
        val targets = tab.targets()
        if (targets.isEmpty()) return
        val loc = tab.location
        val other = panes[1 - activePane].tab
        when (loc) {
            is Location.Archive -> send(targets.mapNotNull { Archive.split(it.path)?.inner }, false, loc.archive, null, other)
            is Location.Remote -> send(targets.map { it.path }, move, null, conn(loc.connId), other)
            else -> send(targets.map { it.path }, move, null, null, other)
        }
        tab.selected = emptySet()
    }

    /** Queues the right op for paths from an archive, a server, or disk into [dest]'s folder. False if it cannot. */
    private fun send(paths: List<String>, move: Boolean, archive: String?, from: Conn?, dest: TabState): Boolean {
        val dir = dest.target ?: return false
        val to = remoteOf(dest)
        when {
            archive != null && to != null -> {
                scope.launch { snackbar.showSnackbar("Extract to a phone folder first, then copy to the server") }
                return false
            }
            archive != null -> withPassword(archive) { Ops.enqueue(ctx, Op.Extract(archive, paths, dir)) }
            from != null || to != null -> Ops.enqueue(ctx, Op.Transfer(from, paths, to, dir, move))
            else -> Ops.enqueue(ctx, Op.Copy(paths, dir, move))
        }
        return true
    }

    /** Next to the archive: into "<name>/", or straight in when the archive already has a single top folder. */
    fun extractHere(archive: String) {
        scope.launch {
            if (archive.startsWith(zipCache.path)) {
                snackbar.showSnackbar("Archive inside archive: select files, Copy, then Paste in the destination folder")
                return@launch
            }
            val dest = withContext(Dispatchers.IO) {
                runCatching {
                    val parent = File(archive).parentFile!!
                    if (Archive.index(archive).singleRoot) parent
                    else File(parent, File(archive).nameWithoutExtension).let { if (it.exists() && !it.isDirectory) freeName(it) else it }.also { it.mkdirs() }
                }
            }
            dest.onSuccess { d -> withPassword(archive) { Ops.enqueue(ctx, Op.Extract(archive, listOf(""), d.path)) } }
                .onFailure { if (it is Archive.PasswordNeeded) dialog = Dialog.Password(archive) { extractHere(archive) } else snackbar.showSnackbar(it.message ?: "Failed") }
        }
    }

    /** [name] keeps its extension when it is .zip or .7z; anything else becomes .zip. */
    fun compress(paths: List<String>, dir: String, name: String, password: String?) {
        val fileName = if (name.endsWith(".zip", true) || name.endsWith(".7z", true)) name else "$name.zip"
        var out = File(dir, fileName)
        if (out.exists()) out = freeName(out)
        Ops.enqueue(ctx, Op.Compress(paths, out.path, password?.takeIf { it.isNotEmpty() }))
        panes.forEach { p -> p.tabs.forEach { it.selected = emptySet() } }
    }

    fun openSearch() {
        search = SearchState(tab.dir.takeIf { section == Section.Files })
    }

    /** The bundled license texts, shown in the read-only text viewer (it needs a real file). */
    fun showLicenses() {
        scope.launch {
            val f = withContext(Dispatchers.IO) {
                privCache.mkdirs()
                File(privCache, "licenses.txt").also { out -> ctx.assets.open("licenses.txt").use { i -> out.outputStream().use { i.copyTo(it) } } }
            }
            viewer = Viewer.Text(f.path, editable = false)
        }
    }

    /** Opens the folder holding [path] in the browser and puts the cursor on it. */
    fun reveal(path: String) {
        search = null
        viewer = null
        section = Section.Files
        val parent = File(path).parent ?: return
        navigate(tab, Location.Dir(parent))
        val t = tab
        scope.launch {
            t.job?.join()
            val i = t.entries.indexOfFirst { it.path == path }
            if (i >= 0) {
                t.cursor = i
                t.selected = setOf(path)
                t.list.scrollToItem(i)
            }
        }
    }

    /** Servers and shell-only folders have no Trash: deleting there is permanent, so it always asks first. */
    fun trash(paths: List<String>) {
        if (paths.isEmpty()) return
        if (remoteOf(tab) != null || paths.any { Priv.restricted(it, volumes) }) return deleteForever(paths)
        Ops.enqueue(ctx, Op.Trash(paths))
        panes.forEach { p -> p.tabs.forEach { it.selected = emptySet() } }
    }

    fun deleteForever(paths: List<String>) {
        if (paths.isNotEmpty()) dialog = Dialog.ConfirmDelete(paths, remoteOf(tab))
    }

    fun shareS3Link(c: Conn, path: String, expiresSeconds: Int, label: String) {
        scope.launch {
            val r = runCatching { Remotes.use(c) { (it as S3Fs).presignGetUrl(path, expiresSeconds) } }
            r.onSuccess { url ->
                copyPath(url)
                snackbar.showSnackbar("Temporary link copied (expires in $label)")
            }.onFailure { snackbar.showSnackbar(it.message ?: "Failed to create link") }
        }
    }

    fun downloadToDownloads(c: Conn, e: Entry) {
        val base = primary?.path ?: "/sdcard"
        val dir = File(base, "Download").apply { mkdirs() }.path
        Ops.enqueue(ctx, Op.Transfer(from = c, srcs = listOf(e.path), to = null, destDir = dir, move = false))
    }

    fun batchRename(pairs: List<Pair<Entry, String>>, conn: Conn?) {
        val changed = pairs.filter { (e, next) -> e.name != next }
        if (changed.isEmpty()) return
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val tag = ".nfile-br-${System.nanoTime()}"
                    val srcPaths = changed.mapTo(HashSet()) { it.first.path }
                    if (conn != null) {
                        Remotes.use(conn) { fs ->
                            changed.forEach { (e, next) ->
                                val dst = rjoin(rparent(e.path), next)
                                if (dst !in srcPaths && fs.stat(dst) != null) {
                                    throw NonRetryableIoException("“$next” already exists")
                                }
                            }
                            val temps = changed.mapIndexed { idx, (e, next) ->
                                val parent = rparent(e.path)
                                val tmp = rjoin(parent, "$tag-$idx")
                                val dst = rjoin(parent, next)
                                fs.rename(e.path, tmp)
                                tmp to dst
                            }
                            temps.forEach { (tmp, dst) -> fs.rename(tmp, dst) }
                        }
                    } else {
                        changed.forEach { (e, next) ->
                            val dst = File(e.parent, next)
                            if (dst.path !in srcPaths) {
                                val exists = if (Priv.restricted(e.path, volumes)) Priv.exists(dst.path) else dst.exists()
                                if (exists) throw IOException("“$next” already exists")
                            }
                        }
                        val temps = changed.mapIndexed { idx, (e, next) ->
                            val tmp = File(e.parent, "$tag-$idx")
                            val dst = File(e.parent, next)
                            if (Priv.restricted(e.path, volumes)) {
                                Priv.run("mv -- ${Priv.q(e.path)} ${Priv.q(tmp.path)}")
                            } else {
                                if (!File(e.path).renameTo(tmp)) throw IOException("Failed to rename ${e.name}")
                            }
                            Triple(e, tmp, dst)
                        }
                        val updatedBookmarks = bookmarks.toMutableList()
                        temps.forEach { (orig, tmp, dst) ->
                            if (Priv.restricted(orig.path, volumes)) {
                                Priv.run("mv -- ${Priv.q(tmp.path)} ${Priv.q(dst.path)}")
                            } else {
                                if (!tmp.renameTo(dst)) throw IOException("Failed to rename to ${dst.name}")
                            }
                            val bi = updatedBookmarks.indexOf(orig.path)
                            if (bi >= 0) updatedBookmarks[bi] = dst.path
                        }
                        if (updatedBookmarks != bookmarks) withContext(Dispatchers.Main) { saveBookmarks(updatedBookmarks) }
                    }
                }
            }
            panes.forEach { p -> p.tabs.forEach { it.selected = emptySet() } }
            reloadVisible()
            r.onSuccess { snackbar.showSnackbar("Renamed ${changed.size} items") }
                .onFailure { snackbar.showSnackbar(it.message ?: "Batch rename failed") }
        }
    }

    fun rename(e: Entry, name: String) {
        val remote = remoteOf(tab)
        io {
            if (remote != null) {
                val to = rjoin(rparent(e.path), name)
                Remotes.use(remote) { fs ->
                    if (fs.stat(to) != null) throw NonRetryableIoException("“$name” already exists")
                    fs.rename(e.path, to)
                }
                return@io
            }
            val dst = File(e.parent, name)
            if (Priv.restricted(e.path, volumes)) {
                if (Priv.exists(dst.path)) throw IOException("“$name” already exists")
                Priv.run("mv -- ${Priv.q(e.path)} ${Priv.q(dst.path)}")
            } else {
                if (dst.exists()) throw IOException("“$name” already exists")
                if (!File(e.path).renameTo(dst)) throw IOException("Rename failed")
            }
            if (e.path in bookmarks) saveBookmarks(bookmarks.map { if (it == e.path) dst.path else it })
        }
    }

    fun create(dir: String, name: String, folder: Boolean) {
        val remote = remoteOf(tab)
        io {
            if (remote != null) {
                val p = rjoin(dir, name)
                Remotes.use(remote) { fs ->
                    if (fs.stat(p) != null) throw NonRetryableIoException("“$name” already exists")
                    if (folder) fs.mkdir(p) else fs.write(p, 0) {}
                }
                return@io
            }
            val f = File(dir, name)
            if (Priv.restricted(dir, volumes)) {
                if (Priv.exists(f.path)) throw IOException("“$name” already exists")
                Priv.run((if (folder) "mkdir -- " else "touch -- ") + Priv.q(f.path))
                return@io
            }
            if (f.exists()) throw IOException("“$name” already exists")
            if (!(if (folder) f.mkdir() else f.createNewFile())) throw IOException("Failed to create “$name”")
        }
    }

    fun toggleBookmark(path: String) =
        saveBookmarks(if (path in bookmarks) bookmarks - path else bookmarks + path)

    private fun saveBookmarks(list: List<String>) {
        bookmarks = list
        prefs.bookmarks = list
    }

    fun copyPath(path: String) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("path", path))
    }

    fun goToPath(path: String): Boolean {
        // Canonical: /sdcard is a symlink to /storage/emulated/0; breadcrumbs need the volume path.
        val f = runCatching { File(path.trim()).canonicalFile }.getOrNull() ?: return false
        if (!f.isDirectory) return false
        navigate(tab, Location.Dir(f.path))
        return true
    }

    /** Drop onto [dir]: our own rows carry paths; other apps send content URIs. */
    fun drop(event: DragEvent, dir: String) {
        val clip = event.clipData ?: return
        if (clip.description.label == Intents.DRAG_LABEL) {
            val paths = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).text?.toString() }
                .filter { it != dir && File(it).parent != dir }
            if (paths.isNotEmpty()) Ops.enqueue(ctx, Op.Copy(paths, dir, move = false))
        } else {
            activity.requestDragAndDropPermissions(event)
            val uris = (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            if (uris.isNotEmpty()) Ops.enqueue(ctx, Op.Import(uris, dir))
        }
    }

    private fun io(block: suspend () -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { block() } }
            r.exceptionOrNull()?.let { snackbar.showSnackbar(it.message ?: "Failed") }
            reloadVisible()
        }
    }

    // ---- Keyboard (DeX / hardware keyboard), Total Commander style ----

    fun onKey(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN || dialog != null || showOps) return false
        if (viewer != null || search != null) {
            return if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) onBack() else false
        }
        if (e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_F) {
            openSearch()
            return true
        }
        if (section != Section.Files) return false
        val tab = tab
        // Archives are read-only: no rename, delete, move or create inside.
        val inArchive = tab.location is Location.Archive
        val ctrl = e.isCtrlPressed
        val shift = e.isShiftPressed
        val alt = e.isAltPressed
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> if (alt) return false else moveCursor(tab, tab.cursor + 1, shift)
            KeyEvent.KEYCODE_DPAD_UP -> if (alt) up(tab) else moveCursor(tab, tab.cursor - 1, shift)
            KeyEvent.KEYCODE_PAGE_DOWN -> moveCursor(tab, tab.cursor + 15, shift)
            KeyEvent.KEYCODE_PAGE_UP -> moveCursor(tab, tab.cursor - 15, shift)
            KeyEvent.KEYCODE_MOVE_HOME -> moveCursor(tab, 0, shift)
            KeyEvent.KEYCODE_MOVE_END -> moveCursor(tab, tab.entries.lastIndex, shift)
            KeyEvent.KEYCODE_DPAD_LEFT -> if (alt) back(tab) else return false
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                val cur = tab.entries.getOrNull(tab.cursor) ?: return false
                if (!alt) open(tab, cur) else if (tab.location !is Location.Archive) dialog = Dialog.Props(cur, remoteOf(tab))
            }
            KeyEvent.KEYCODE_SPACE -> toggle(tab, tab.cursor)
            KeyEvent.KEYCODE_ESCAPE -> if (tab.selected.isEmpty()) return false else tab.selected = emptySet()
            KeyEvent.KEYCODE_DEL -> up(tab)
            KeyEvent.KEYCODE_FORWARD_DEL -> if (inArchive) return false else tab.targets().map { it.path }.let { if (shift) deleteForever(it) else trash(it) }
            KeyEvent.KEYCODE_F2 -> if (inArchive) return false else tab.targets().singleOrNull()?.let { dialog = Dialog.Rename(it) }
            KeyEvent.KEYCODE_F5 -> if (wide) toOtherPane(move = false) else return false
            KeyEvent.KEYCODE_F6 -> if (wide && !inArchive) toOtherPane(move = true) else return false
            KeyEvent.KEYCODE_F7 -> tab.target?.let { dialog = Dialog.Create(it) }
            KeyEvent.KEYCODE_TAB -> when {
                ctrl -> selectTab(pane, (pane.active + 1) % pane.tabs.size)
                wide -> activePane = 1 - activePane
                else -> return false
            }
            else -> if (!ctrl) return false else when (e.keyCode) {
                KeyEvent.KEYCODE_A -> selectAll(tab)
                KeyEvent.KEYCODE_C -> setClip(tab, move = false)
                KeyEvent.KEYCODE_X -> if (inArchive) return false else setClip(tab, move = true)
                KeyEvent.KEYCODE_V -> paste(tab)
                KeyEvent.KEYCODE_T -> newTab()
                KeyEvent.KEYCODE_W -> closeTab(pane, pane.active)
                KeyEvent.KEYCODE_L -> dialog = Dialog.EditPath
                KeyEvent.KEYCODE_R -> load(tab)
                else -> return false
            }
        }
        return true
    }
}
