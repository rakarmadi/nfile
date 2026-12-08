@file:OptIn(ExperimentalMaterial3Api::class)

package dev.raka.nfile.ui

import android.content.pm.PackageManager
import android.system.Os
import android.system.OsConstants
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.raka.nfile.AppState
import dev.raka.nfile.Dialog
import dev.raka.nfile.Fmt
import dev.raka.nfile.RemoteDownload
import dev.raka.nfile.STREAMABLE
import dev.raka.nfile.fs.BatchRenameMode
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.computeBatchRename
import dev.raka.nfile.Location
import dev.raka.nfile.Section
import dev.raka.nfile.fs.Archive
import dev.raka.nfile.net.Conn
import dev.raka.nfile.net.Proto
import dev.raka.nfile.ops.Conflict
import dev.raka.nfile.ops.Op
import dev.raka.nfile.ops.OpStatus
import dev.raka.nfile.ops.Ops
import dev.raka.nfile.ops.Resolution
import dev.raka.nfile.net.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

@Composable
fun Dialogs(s: AppState) {
    val close = { s.dialog = null }
    when (val d = s.dialog) {
        null -> {}
        is Dialog.Rename -> NameDialog("Rename", d.entry.name, d.entry.isDir, "Save", close) { name, _ ->
            s.rename(d.entry, name); close()
        }
        is Dialog.BatchRename -> BatchRenameDialog(s, d, close)
        is Dialog.Create -> NameDialog("New", "", true, "Create", close, chooseKind = true) { name, folder ->
            s.create(d.dir, name, folder); close()
        }
        is Dialog.EditPath -> PathDialog(s, close)
        is Dialog.ConfirmDelete -> AlertDialog(
            onDismissRequest = close,
            title = { Text("Delete ${d.paths.size} items permanently?") },
            text = { Text(if (d.conn != null) "Deleted from ${d.conn.name}. This cannot be undone." else "Skips Trash and cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { Ops.enqueue(s.ctx, Op.Delete(d.paths, d.conn)); close() }) {
                    Text("Delete permanently", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        )
        is Dialog.EmptyTrash -> TrashEmptyDialog(s, close)
        is Dialog.Props -> PropsSheet(s, d.entry, d.conn, close)
        is Dialog.Compress -> CompressDialog(s, d, close)
        is Dialog.Password -> PasswordDialog(d, close)
        is Dialog.EditConn -> ConnDialog(s, d, close)
        is Dialog.Update -> UpdateDialog(s, d.release, close)
    }
    if (s.showOps) OpsSheet { s.showOps = false }
    s.remoteDownload?.let { DownloadDialog(it) }
    val conflict by Ops.conflict.collectAsStateWithLifecycle()
    conflict?.let { ConflictDialog(it) }
}

@Composable
private fun CompressDialog(s: AppState, d: Dialog.Compress, onDismiss: () -> Unit) {
    val first = File(d.paths[0])
    val base = if (d.paths.size == 1) (if (first.isDirectory) first.name else first.nameWithoutExtension) else File(d.dir).name.ifEmpty { "Archive" }
    var name by remember { mutableStateOf(base) }
    var sevenZ by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val ok = name.isNotBlank() && '/' !in name
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compress ${d.paths.size} items") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!sevenZ, { sevenZ = false }, { Text("ZIP") })
                    FilterChip(sevenZ, { sevenZ = true }, { Text("7z") })
                }
                OutlinedTextField(
                    name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                    suffix = { Text(if (sevenZ) ".7z" else ".zip") },
                )
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password (optional)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    supportingText = { Text(if (sevenZ) "AES-256, file names are encrypted too" else "AES-256 (file names stay visible)") },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { s.compress(d.paths, d.dir, name.trim() + if (sevenZ) ".7z" else ".zip", password); onDismiss() }) { Text("Compress") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordDialog(d: Dialog.Password, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val go = {
        Archive.passwords[d.archive] = password
        onDismiss()
        d.then()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Archive password") },
        text = {
            Column {
                Text(d.archive.substringAfterLast('/'), Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    password, { password = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Password") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) go() }),
                )
            }
        },
        confirmButton = { TextButton(onClick = go, enabled = password.isNotEmpty()) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/** Selects the base name (not the extension) so typing replaces just the name. */
@Composable
private fun NameDialog(
    title: String, initial: String, isDir: Boolean, confirm: String, onDismiss: () -> Unit,
    chooseKind: Boolean = false, onConfirm: (String, Boolean) -> Unit,
) {
    val baseEnd = if (isDir) initial.length else initial.lastIndexOf('.').takeIf { it > 0 } ?: initial.length
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, baseEnd))) }
    var folder by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    val name = value.text.trim()
    val error = when {
        name.isEmpty() -> null
        '/' in name -> "Name cannot contain /"
        name == "." || name == ".." -> "Invalid name"
        else -> null
    }
    val ok = name.isNotEmpty() && error == null && name != initial
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                if (chooseKind) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(folder, { folder = true }, { Text("Folder") })
                        FilterChip(!folder, { folder = false }, { Text("File") })
                    }
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text("Name") }, singleLine = true, isError = error != null,
                    supportingText = error?.let { { Text(it) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (ok) onConfirm(name, folder) }),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name, folder) }, enabled = ok) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun PathDialog(s: AppState, onDismiss: () -> Unit) {
    val initial = s.tab.dir ?: s.primary?.path ?: "/"
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val go = { if (s.goToPath(value.text)) onDismiss() else error = "Folder not found" }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open path") },
        text = {
            OutlinedTextField(
                value, { value = it; error = null }, Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true, isError = error != null, supportingText = error?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() }),
            )
        },
        confirmButton = { TextButton(onClick = go) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun TrashEmptyDialog(s: AppState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Empty Trash?") },
        text = { Text("All items in Trash will be permanently deleted.") },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                val items = dev.raka.nfile.fs.TrashBin.list(s.volumes.map { it.path })
                if (items.isNotEmpty()) Ops.enqueue(s.ctx, Op.Purge(items))
            }) { Text("Empty", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun BatchRenameDialog(s: AppState, d: Dialog.BatchRename, onDismiss: () -> Unit) {
    var mode by remember { mutableStateOf(BatchRenameMode.Replace) }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var base by remember { mutableStateOf("Item") }
    var startText by remember { mutableStateOf("1") }
    var padText by remember { mutableStateOf("2") }
    var keepExt by remember { mutableStateOf(true) }

    val plan = remember(d.entries, mode, find, replace, prefix, suffix, base, startText, padText, keepExt) {
        computeBatchRename(
            names = d.entries.map { it.name },
            isDirs = d.entries.map { it.isDir },
            mode = mode,
            find = find,
            replace = replace,
            prefix = prefix,
            suffix = suffix,
            base = base,
            start = startText.toIntOrNull() ?: 1,
            pad = padText.toIntOrNull() ?: 2,
            keepExt = keepExt,
        )
    }
    val hasErrors = plan.any { it.error != null }
    val changedCount = plan.count { it.oldName != it.newName }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Batch rename (${d.entries.size} items)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BatchRenameMode.entries.forEach { m ->
                        FilterChip(mode == m, { mode = m }, { Text(m.label) })
                    }
                }
                when (mode) {
                    BatchRenameMode.Replace -> {
                        OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Find") }, singleLine = true)
                        OutlinedTextField(replace, { replace = it }, Modifier.fillMaxWidth(), label = { Text("Replace with") }, singleLine = true)
                    }
                    BatchRenameMode.Affix -> {
                        OutlinedTextField(prefix, { prefix = it }, Modifier.fillMaxWidth(), label = { Text("Prefix") }, singleLine = true)
                        OutlinedTextField(suffix, { suffix = it }, Modifier.fillMaxWidth(), label = { Text("Suffix") }, singleLine = true)
                    }
                    BatchRenameMode.Number -> {
                        OutlinedTextField(base, { base = it }, Modifier.fillMaxWidth(), label = { Text("Base name") }, singleLine = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                startText, { startText = it.filter(Char::isDigit) }, Modifier.weight(1f),
                                label = { Text("Start") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                            OutlinedTextField(
                                padText, { padText = it.filter(Char::isDigit) }, Modifier.weight(1f),
                                label = { Text("Digits") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            )
                        }
                    }
                }
                Row(Modifier.clickable { keepExt = !keepExt }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(keepExt, { keepExt = it })
                    Text("Keep file extensions", style = MaterialTheme.typography.bodyMedium)
                }
                HorizontalDivider()
                Text("Preview", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 170.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    plan.forEach { item ->
                        Column {
                            Text(
                                item.oldName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (item.error != null) "→ ${item.newName} (${item.error})" else "→ ${item.newName}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (item.oldName != item.newName) FontWeight.Medium else null,
                                color = when {
                                    item.error != null -> MaterialTheme.colorScheme.error
                                    item.oldName != item.newName -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !hasErrors && changedCount > 0,
                onClick = {
                    val pairs = d.entries.zip(plan.map { it.newName })
                    s.batchRename(pairs, d.conn)
                    onDismiss()
                },
            ) { Text("Rename ($changedCount)") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------- Properties ----------------

private class Details(val size: String, val mode: String?, val hash: String?, val apk: String?)

@Composable
private fun PropsSheet(s: AppState, e: Entry, conn: Conn?, onDismiss: () -> Unit) {
    val details by produceState<Details?>(null, e, conn) {
        value = if (conn != null) {
            Details(
                size = if (e.isDir) "Folder" else "${Fmt.size(e.size)} (${Fmt.count(e.size)} bytes)",
                mode = null, hash = null, apk = null,
            )
        } else {
            withContext(Dispatchers.IO) { details(s, e) }
        }
    }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                EntryIcon(e, false, 42.dp, local = conn == null, onToggle = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(e.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    details?.apk?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Kv("Location", if (conn != null) "${conn.name}:${e.parent.ifEmpty { "/" }}" else e.parent)
            Kv("Size", details?.size ?: "Calculating…")
            Kv("Modified", Fmt.dateFull(e.modified))
            details?.mode?.let { Kv("Permissions", it, mono = true) }
            if (conn == null && !e.isDir && details?.let { it.hash != null } != false) {
                Kv("SHA-256", details?.hash ?: "Calculating…", mono = true, onClick = details?.hash?.takeIf { it.length == 64 }?.let { h -> { s.copyPath(h) } })
            }
            Spacer(Modifier.height(8.dp))
            val act = { f: () -> Unit -> { onDismiss(); f() } }
            if (conn != null) {
                if (!e.isDir && e.ext in STREAMABLE) {
                    SheetAction(Icons.Filled.PlayArrow, "Stream with…", act { s.openRemote(conn, e, forceDownload = false, chooser = true) })
                }
                if (!e.isDir) {
                    SheetAction(Icons.AutoMirrored.Filled.OpenInNew, "Download & open", act { s.openRemote(conn, e, forceDownload = true) })
                    SheetAction(Icons.Filled.Download, "Download to Downloads", act { s.downloadToDownloads(conn, e) })
                }
                if (conn.proto == Proto.S3 && !e.isDir) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Copy link", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        listOf(
                            "1h" to 3_600,
                            "6h" to 21_600,
                            "24h" to 86_400,
                        ).forEach { (label, secs) ->
                            OutlinedButton(
                                onClick = act { s.shareS3Link(conn, e.path, secs, label) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            ) { Text(label) }
                        }
                    }
                }
                SheetAction(Icons.Filled.Edit, "Rename", act { s.dialog = Dialog.Rename(e) })
                SheetAction(Icons.Filled.ContentCopy, "Copy", act { s.clip = dev.raka.nfile.Clip(listOf(e.path), false, conn = conn) })
                SheetAction(Icons.Filled.ContentCut, "Move", act { s.clip = dev.raka.nfile.Clip(listOf(e.path), true, conn = conn) })
                SheetAction(Icons.Filled.ContentCopy, "Copy path", act { s.copyPath(e.path) })
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                SheetAction(
                    Icons.Filled.Delete,
                    "Delete permanently",
                    act { s.deleteForever(listOf(e.path)) },
                    destructive = true,
                )
            } else {
                val open = { loc: Location -> act { s.section = Section.Files; s.navigate(s.tab, loc) } }
                when {
                    e.ext == "apk" -> {
                        SheetAction(Icons.Filled.InstallMobile, "Install", act { Intents.install(s.activity, e.path) })
                        SheetAction(Icons.Filled.FolderZip, "Browse APK contents", open(Location.Archive(e.path, "")))
                    }
                    e.ext in Archive.EXTS -> SheetAction(Icons.Filled.FolderZip, "Browse contents", open(Location.Archive(e.path, "")))
                }
                if (e.ext in Archive.OPEN) SheetAction(Icons.Filled.Unarchive, "Extract here", act { s.extractHere(e.path) })
                SheetAction(Icons.Filled.FolderZip, "Compress", act { s.dialog = Dialog.Compress(listOf(e.path), e.parent) })
                if (!e.isDir) {
                    SheetAction(Icons.AutoMirrored.Filled.OpenInNew, "Open with…", act { Intents.view(s.activity, e.path, chooser = true) })
                    SheetAction(Icons.Filled.Share, "Share", act { Intents.share(s.activity, listOf(e)) })
                } else {
                    val marked = e.path in s.bookmarks
                    SheetAction(if (marked) Icons.Filled.Star else Icons.Filled.StarBorder, if (marked) "Remove bookmark" else "Bookmark", act { s.toggleBookmark(e.path) })
                }
                SheetAction(Icons.Filled.Edit, "Rename", act { s.dialog = Dialog.Rename(e) })
                SheetAction(Icons.Filled.ContentCopy, "Copy", act { s.clip = dev.raka.nfile.Clip(listOf(e.path), false) })
                SheetAction(Icons.Filled.ContentCut, "Move", act { s.clip = dev.raka.nfile.Clip(listOf(e.path), true) })
                SheetAction(Icons.Filled.ContentCopy, "Copy path", act { s.copyPath(e.path) })
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                val permanent = dev.raka.nfile.priv.Priv.restricted(e.path, s.volumes)
                SheetAction(
                    Icons.Filled.Delete,
                    if (permanent) "Delete permanently" else "Delete",
                    act { s.trash(listOf(e.path)) },
                    destructive = true,
                )
            }
        }
    }
}

@Composable
private fun Kv(key: String, value: String, mono: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(key, Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = if (mono) FontFamily.Monospace else null)
    }
}

@Composable
private fun SheetAction(icon: ImageVector, label: String, onClick: () -> Unit, destructive: Boolean = false) {
    val fg = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified
    ListItem(
        headlineContent = { Text(label, color = fg) },
        leadingContent = { Icon(icon, null, tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    )
}

private const val HASH_LIMIT = 2_000_000_000L

private fun details(s: AppState, e: Entry): Details {
    // The app cannot read these; show what the shell listing gave.
    if (dev.raka.nfile.priv.Priv.restricted(e.path, s.volumes)) return Details(if (e.isDir) "—" else Fmt.size(e.size), null, null, null)
    val f = File(e.path)
    val size = if (e.isDir) {
        var bytes = 0L
        var files = 0
        var dirs = 0
        f.walkTopDown().forEach { if (it.isFile) { bytes += it.length(); files++ } else if (it != f) dirs++ }
        "${Fmt.size(bytes)} · ${Fmt.count(files)} files, ${Fmt.count(dirs)} folders"
    } else {
        "${Fmt.size(e.size)} (${Fmt.count(e.size)} bytes)"
    }
    val mode = runCatching { Os.stat(e.path) }.getOrNull()?.let { st -> "${modeString(st.st_mode)} uid ${st.st_uid}" }
    val hash = when {
        e.isDir -> null
        e.size > HASH_LIMIT -> "Too large (> 2 GB)"
        else -> runCatching { sha256(f) }.getOrElse { "Failed: ${it.message}" }
    }
    val apk = if (kindOf(e) == Kind.Apk) apkInfo(s, e.path) else null
    return Details(size, mode, hash, apk)
}

private fun sha256(f: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(1 shl 20)
    FileInputStream(f).use { input -> while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}

private fun modeString(m: Int): String {
    val type = when {
        OsConstants.S_ISDIR(m) -> 'd'
        OsConstants.S_ISLNK(m) -> 'l'
        else -> '-'
    }
    val bits = "rwxrwxrwx"
    return type + bits.indices.joinToString("") { i -> if (m and (1 shl (8 - i)) != 0) bits[i].toString() else "-" }
}

/** "dev.raka.nfile · v0.1.0 · installed, signature match" */
private fun apkInfo(s: AppState, path: String): String? {
    val pm = s.ctx.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val info = pm.getPackageArchiveInfo(path, flags) ?: return null
    val base = "${info.packageName} · v${info.versionName} (${info.longVersionCode})"
    val installed = runCatching { pm.getPackageInfo(info.packageName, flags) }.getOrNull() ?: return "$base · not installed"
    val a = info.signingInfo?.apkContentsSigners?.toSet()
    val b = installed.signingInfo?.apkContentsSigners?.toSet()
    val sig = if (a != null && a == b) "signature matches" else "signature DIFFERS"
    return "$base · installed v${installed.versionName}, $sig"
}

// ---------------- Operations ----------------

@Composable
fun OpsStrip(s: AppState) {
    val ops by Ops.status.collectAsStateWithLifecycle()
    val op = ops.firstOrNull() ?: return
    Surface(Modifier.fillMaxWidth().clickable { s.showOps = true }, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row {
                Text(op.title + if (ops.size > 1) " (+${ops.size - 1})" else "", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (op.queued) "Queued" else if (op.paused) "Paused" else "${(op.fraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            }
            LinearProgressIndicator({ op.fraction }, Modifier.fillMaxWidth().padding(top = 6.dp))
        }
    }
}

@Composable
private fun OpsSheet(onDismiss: () -> Unit) {
    val ops by Ops.status.collectAsStateWithLifecycle()
    LaunchedEffect(ops.isEmpty()) { if (ops.isEmpty()) onDismiss() }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Running operations", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
            Text("Keeps running in the background via a notification.", Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ops.forEach { OpCard(it) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun OpCard(op: OpStatus) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(op.title, style = MaterialTheme.typography.titleSmall)
                    if (op.detail.isNotEmpty()) Text(op.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!op.queued && op.pausable) {
                    IconButton(onClick = { Ops.togglePause(op.id) }) {
                        Icon(if (op.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (op.paused) "Resume" else "Pause")
                    }
                }
                IconButton(onClick = { Ops.cancel(op.id) }) { Icon(Icons.Filled.Close, "Cancel") }
            }
            if (op.queued) {
                Text("Queued · waiting for another operation on the same storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LinearProgressIndicator({ op.fraction }, Modifier.fillMaxWidth().padding(end = 8.dp, top = 4.dp, bottom = 6.dp))
                Row(Modifier.padding(end = 8.dp)) {
                    Text(
                        (if (op.bytes) "${Fmt.size(op.done)} / ${Fmt.size(op.total)}" else "${op.done} / ${op.total}") + " · ${op.current}",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (op.bytes && !op.paused) Text("${Fmt.size(op.speed)}/s", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ConflictDialog(c: Conflict) {
    var all by remember(c) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(if (c.merge) "Folder “${c.name}” already exists" else "“${c.name}” already exists") },
        text = {
            Column {
                if (c.merge) {
                    Text("Merge folder contents? Files with the same name will be asked again.")
                } else {
                    Text("Destination: ${Fmt.size(c.dstSize)} · ${Fmt.dateFull(c.dstModified)}")
                    Text("Source: ${Fmt.size(c.srcSize)} · ${Fmt.dateFull(c.srcModified)}")
                }
                Row(Modifier.padding(top = 8.dp).clickable { all = !all }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(all, { all = it })
                    Text("Apply to all conflicts")
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (c.merge) {
                    FilledTonalButton(onClick = { c.answer(Resolution.Overwrite, all) }, Modifier.fillMaxWidth()) { Text("Merge") }
                    OutlinedButton(onClick = { c.answer(Resolution.Rename, all) }, Modifier.fillMaxWidth()) { Text("Rename") }
                    OutlinedButton(onClick = { c.answer(Resolution.Skip, all) }, Modifier.fillMaxWidth()) { Text("Skip") }
                } else {
                    FilledTonalButton(onClick = { c.answer(Resolution.Rename, all) }, Modifier.fillMaxWidth()) { Text("Rename") }
                    OutlinedButton(onClick = { c.answer(Resolution.Skip, all) }, Modifier.fillMaxWidth()) { Text("Skip") }
                    OutlinedButton(onClick = { c.answer(Resolution.Overwrite, all) }, Modifier.fillMaxWidth()) {
                        Text("Overwrite", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
    )
}

@Composable
private fun DownloadDialog(d: RemoteDownload) {
    AlertDialog(
        onDismissRequest = d.cancel,
        title = { Text("Downloading") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(d.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (d.total > 0) {
                    val fraction = (d.done.toFloat() / d.total).coerceIn(0f, 1f)
                    LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            "${Fmt.size(d.done)} / ${Fmt.size(d.total)} · ${(fraction * 100).toInt()}%",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (d.speed > 0) {
                            Text("${Fmt.size(d.speed)}/s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(Modifier.fillMaxWidth()) {
                        Text(Fmt.size(d.done), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (d.speed > 0) {
                            Text("${Fmt.size(d.speed)}/s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = d.cancel) { Text("Cancel") } },
    )
}

@Composable
private fun UpdateDialog(s: AppState, release: Updater.Release, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(release.apkSize) }
    var apk by remember { mutableStateOf<File?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val downloading = downloadJob?.isActive == true
    val cancelAndDismiss = {
        downloadJob?.cancel()
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = cancelAndDismiss,
        title = { Text(release.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    buildString {
                        append("v${release.version}")
                        if (release.apkSize > 0) append(" · ${Fmt.size(release.apkSize)}")
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (release.notes.isNotEmpty()) {
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        Text(release.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (downloading) {
                    if (total > 0) {
                        LinearProgressIndicator({ (done.toFloat() / total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                        Text(
                            if (done >= total) "Verifying signature…" else "${Fmt.size(done)} / ${Fmt.size(total)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Downloading… ${Fmt.size(done)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (apk != null) {
                    Text("Verified and ready to install.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val ready = apk
            when {
                downloading -> {}
                ready != null -> Button(onClick = { Intents.install(s.activity, ready.path) }) { Text("Install") }
                else -> Button(onClick = {
                    error = null
                    done = 0L
                    total = release.apkSize
                    downloadJob = scope.launch {
                        try {
                            val file = Updater.downloadAndVerify(s.ctx, release) { d, t ->
                                done = d
                                if (t > 0) total = t
                            }
                            apk = file
                            Intents.install(s.activity, file.path)
                        } catch (_: CancellationException) {
                            // User cancelled.
                        } catch (e: Exception) {
                            error = e.message ?: "Update failed"
                        } finally {
                            downloadJob = null
                        }
                    }
                }) { Text("Download & install") }
            }
        },
        dismissButton = { TextButton(onClick = cancelAndDismiss) { Text(if (downloading) "Cancel" else "Close") } },
    )
}
