package dev.raka.nfile.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.raka.nfile.AppState
import dev.raka.nfile.Fmt
import dev.raka.nfile.Location
import dev.raka.nfile.SearchState
import dev.raka.nfile.fs.Category
import dev.raka.nfile.fs.ContentSearch
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.Media
import dev.raka.nfile.fs.Volumes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val KINDS = listOf(Category.Documents, Category.Images, Category.Videos, Category.Audio, Category.Archives, Category.Apks)

@Composable
fun SearchScreen(s: AppState, st: SearchState) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val hidden = s.showHidden
    LaunchedEffect(st.query, st.kind, st.big, st.recent, st.inFolder, st.content, hidden) {
        val q = st.query.trim()
        if (q.isEmpty() && st.kind == null && !st.big && !st.recent) {
            st.results = emptyList()
            st.tookMs = -1
            return@LaunchedEffect
        }
        delay(200) // typing debounce: a new key restarts this effect
        st.busy = true
        val t0 = System.nanoTime()
        val scope = if (st.inFolder) st.folder else null
        val found = withContext(Dispatchers.IO) {
            Media.search(
                s.ctx,
                Media.SearchQuery(
                    q, st.kind, if (st.big) 10_000_000 else 0,
                    if (st.recent) System.currentTimeMillis() - 7 * 86_400_000L else 0, scope, hidden,
                ),
            )
        }
        st.results = found.sortedBy { if (it.name.startsWith(q, ignoreCase = true)) 0 else 1 }
        st.snippets = emptyMap()
        st.tookMs = (System.nanoTime() - t0) / 1_000_000
        if (st.content && q.isNotEmpty()) {
            val root = scope ?: s.primary?.path
            if (root != null) {
                val known = st.results.mapTo(HashSet()) { it.path }
                withContext(Dispatchers.IO) {
                    ContentSearch.run(root, q, hidden) { e, snippet ->
                        withContext(Dispatchers.Main) {
                            st.snippets = st.snippets + (e.path to snippet)
                            if (known.add(e.path)) st.results = st.results + e
                        }
                    }
                }
            }
        }
        st.busy = false
    }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            TextField(
                st.query, { st.query = it },
                Modifier.fillMaxWidth().padding(12.dp).focusRequester(focus),
                placeholder = { Text("Search file names") },
                leadingIcon = { IconButton(onClick = { s.search = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") } },
                trailingIcon = if (st.query.isNotEmpty()) { { IconButton(onClick = { st.query = "" }) { Icon(Icons.Filled.Close, "Clear text") } } } else null,
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                st.folder?.let { f ->
                    FilterChip(st.inFolder, { st.inFolder = !st.inFolder }, { Text("In ${f.substringAfterLast('/')}") })
                }
                KINDS.forEach { k -> FilterChip(st.kind == k, { st.kind = if (st.kind == k) null else k }, { Text(k.label) }) }
                FilterChip(st.big, { st.big = !st.big }, { Text("> 10 MB") })
                FilterChip(st.recent, { st.recent = !st.recent }, { Text("7 days") })
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    when {
                        st.busy && st.content -> "Searching file contents… ${st.results.size} results"
                        st.tookMs >= 0 -> "${Fmt.count(st.results.size)} results"
                        else -> "Type a name, or pick a filter"
                    },
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier.clickable { st.content = !st.content },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Search contents", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Switch(st.content, { st.content = it })
                }
            }
            if (st.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(st.results, key = { it.path }) { e -> ResultRow(s, st, e) }
                }
                if (!st.busy && st.tookMs >= 0 && st.results.isEmpty()) {
                    Box(Modifier.align(Alignment.Center)) { EmptyState(Icons.Filled.SearchOff, "No results") }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(s: AppState, st: SearchState, e: Entry) {
    val where = e.parent.removePrefix(Volumes.of(s.volumes, e.path)?.path ?: "").ifEmpty { "/" }
    val snippet = st.snippets[e.path]
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clickable {
                if (e.isDir) {
                    s.search = null
                    s.openLocation(Location.Dir(e.path))
                } else {
                    s.openFile(e.path, siblings = st.results)
                }
            }
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EntryIcon(e, false, 42.dp, onToggle = null)
        Column(Modifier.weight(1f).padding(start = 10.dp, top = 8.dp, bottom = 8.dp)) {
            Text(mark(e.name, st.query.trim(), MaterialTheme.colorScheme.primary), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                snippet?.let { "content: $it" } ?: "$where · ${if (e.isDir) "folder" else Fmt.size(e.size)} · ${Fmt.date(e.modified)}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { s.reveal(e.path) }) { Icon(Icons.Filled.FolderOpen, "Show containing folder of ${e.name}") }
    }
}

private fun mark(name: String, q: String, color: Color): AnnotatedString {
    val i = if (q.isEmpty()) -1 else name.indexOf(q, ignoreCase = true)
    if (i < 0) return AnnotatedString(name)
    return buildAnnotatedString {
        append(name)
        addStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold), i, i + q.length)
    }
}
