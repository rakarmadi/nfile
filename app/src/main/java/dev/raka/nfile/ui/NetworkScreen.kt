@file:OptIn(ExperimentalMaterial3Api::class)

package dev.raka.nfile.ui

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.raka.nfile.AppState
import dev.raka.nfile.Dialog
import dev.raka.nfile.net.Conn
import dev.raka.nfile.net.FtpServerService
import dev.raka.nfile.net.Proto
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicBoolean

fun Proto.icon(): ImageVector = when (this) {
    Proto.SMB -> Icons.Filled.Dns
    Proto.SFTP, Proto.FTPS -> Icons.Filled.Lock
    Proto.FTP -> Icons.Filled.Dns
    Proto.WEBDAV -> Icons.Filled.Cloud
    Proto.S3 -> Icons.Filled.Storage
}

@Composable
fun NetworkScreen(s: AppState, showTopBar: Boolean = true) {
    val found = rememberDiscovery()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize()) {
            if (showTopBar) item { TopAppBar(title = { Text("Network") }) }
            item { SectionHeader("Saved") }
            if (s.conns.isEmpty()) {
                item {
                    Text(
                        "None yet. Add SMB, SFTP, FTP, FTPS, WebDAV, or S3.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            items(s.conns, key = { it.id }) { c -> ConnRow(s, c) }
            val fresh = found.filter { f -> s.conns.none { it.host == f.host && it.proto == f.proto } }
            if (fresh.isNotEmpty()) {
                item { SectionHeader("Discovered on this Wi-Fi") }
                items(fresh, key = { "${it.proto}:${it.host}:${it.port}" }) { f ->
                    ListItem(
                        headlineContent = { Text(f.name) },
                        supportingContent = { Text(f.subtitle) },
                        leadingContent = { IconBadge(f.proto.icon()) },
                        trailingContent = { Icon(Icons.Filled.Add, "Save") },
                        modifier = Modifier.clickable { s.dialog = Dialog.EditConn(null, preset = f) },
                    )
                }
            }
            item {
                SectionHeader("FTP server")
                FtpServerCard(s)
                Spacer(Modifier.height(96.dp))
            }
        }
        ExtendedFloatingActionButton(
            onClick = { s.dialog = Dialog.EditConn(null) },
            icon = { Icon(Icons.Filled.Add, null) },
            text = { Text("Add") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

@Composable
private fun ConnRow(s: AppState, c: Conn) {
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(c.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { IconBadge(c.proto.icon()) },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Options for ${c.name}") }
                DropdownMenu(menu, { menu = false }) {
                    MenuItem("Edit", Icons.Filled.Edit) { menu = false; s.dialog = Dialog.EditConn(c) }
                    MenuItem("Delete", Icons.Filled.Delete, destructive = true) { menu = false; confirm = true }
                }
            }
        },
        modifier = Modifier.clickable { s.openConn(c) },
    )
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete connection “${c.name}”?") },
            text = { Text("Only the connection is removed; files on the server are untouched.") },
            confirmButton = { TextButton(onClick = { confirm = false; s.deleteConn(c) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FtpServerCard(s: AppState) {
    val running by FtpServerService.state.collectAsStateWithLifecycle()
    val error by FtpServerService.error.collectAsStateWithLifecycle()
    val root = s.primary?.path ?: return
    Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text("Share phone with PC", style = MaterialTheme.typography.titleSmall)
                    Text("Internal storage over FTP, on the same Wi-Fi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(running != null, { on -> if (on) FtpServerService.start(s.ctx, root) else FtpServerService.stop(s.ctx) })
            }
            running?.let { r ->
                Spacer(Modifier.height(12.dp))
                Text(r.url, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { s.copyPath(r.url) })
                Text("User ${r.user} · password ${r.password}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "FTP is unencrypted: turn it on only on networks you trust, and switch it off when finished.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun ConnDialog(s: AppState, d: Dialog.EditConn, onDismiss: () -> Unit) {
    val start = d.conn ?: d.preset ?: Conn(name = "", proto = Proto.SMB, host = "")
    var proto by remember { mutableStateOf(start.proto) }
    var name by remember { mutableStateOf(start.name) }
    var host by remember { mutableStateOf(start.host) }
    var port by remember { mutableStateOf(start.port.toString()) }
    var user by remember { mutableStateOf(start.user) }
    var password by remember { mutableStateOf(start.password) }
    var privateKey by remember { mutableStateOf(start.privateKey) }
    var keyPassphrase by remember { mutableStateOf(start.keyPassphrase) }
    var root by remember { mutableStateOf(start.root) }
    var https by remember { mutableStateOf(start.https) }
    var tried by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { stream ->
                val bytes = stream.readNBytes(64 * 1024)
                privateKey = String(bytes, Charsets.UTF_8).trim()
                result = null
            }
        }.onFailure { result = "Could not read key file: ${it.message}" }
    }
    fun build() = Conn(
        id = d.conn?.id ?: start.id, name = name.trim().ifEmpty { host.trim() }, proto = proto, host = host.trim(),
        port = port.toIntOrNull() ?: proto.defaultPort, user = user.trim(), password = password, root = root.trim(), https = https,
        privateKey = if (proto == Proto.SFTP) privateKey.trim() else "",
        keyPassphrase = if (proto == Proto.SFTP && privateKey.isNotBlank()) keyPassphrase else "",
    )
    val hostErr = tried && host.isBlank()
    val portErr = port.isNotEmpty() && port.toIntOrNull() !in 1..65535
    val rootRequired = proto == Proto.SMB || proto == Proto.S3
    val rootErr = tried && rootRequired && root.isBlank()
    val ok = host.isNotBlank() && !portErr && (!rootRequired || root.isNotBlank())
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (d.conn == null) "Add connection" else "Edit connection",
                style = MaterialTheme.typography.titleLarge,
            )
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Proto.entries.forEach { p ->
                    FilterChip(proto == p, {
                        if (port == proto.defaultPort.toString() || port.isEmpty()) port = p.defaultPort.toString()
                        proto = p
                    }, { Text(p.label) })
                }
            }
            Field("Name (optional)", name) { name = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(
                    "Host / IP",
                    host,
                    Modifier.weight(2f),
                    KeyboardType.Uri,
                    isError = hostErr,
                    supporting = if (hostErr) "Host or IP is required" else null,
                ) { host = it }
                Field(
                    "Port",
                    port,
                    Modifier.weight(1f),
                    KeyboardType.Number,
                    isError = portErr,
                    supporting = if (portErr) "1–65535" else null,
                ) { port = it.filter(Char::isDigit) }
            }
            Field(
                "User",
                user,
                placeholder = if (proto == Proto.SMB) "DOMAIN\\user (blank = guest)" else null,
            ) { user = it }
            OutlinedTextField(
                password, { password = it }, Modifier.fillMaxWidth(),
                label = { Text(if (proto == Proto.SFTP) "Password (optional with key)" else "Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            if (proto == Proto.SFTP) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { pickKey.launch(arrayOf("*/*")) }) {
                        Text(if (privateKey.isBlank()) "Import SSH private key" else "Replace SSH key")
                    }
                    if (privateKey.isNotBlank()) {
                        TextButton(onClick = { privateKey = ""; keyPassphrase = "" }) { Text("Clear key") }
                    }
                }
                OutlinedTextField(
                    privateKey, { privateKey = it }, Modifier.fillMaxWidth(),
                    label = { Text("SSH private key (PEM / OpenSSH, optional)") },
                    placeholder = { Text("-----BEGIN OPENSSH PRIVATE KEY-----") },
                    minLines = 2, maxLines = 4,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
                if (privateKey.isNotBlank()) {
                    OutlinedTextField(
                        keyPassphrase, { keyPassphrase = it }, Modifier.fillMaxWidth(),
                        label = { Text("Key passphrase (optional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
            Field(
                when (proto) {
                    Proto.SMB -> "Share name"
                    Proto.WEBDAV -> "Base path (optional)"
                    Proto.S3 -> "Bucket / prefix"
                    else -> "Initial folder (optional)"
                },
                root,
                placeholder = when (proto) {
                    Proto.WEBDAV -> "e.g. remote.php/dav/files/user"
                    Proto.S3 -> "e.g. photos/2026"
                    else -> null
                },
                isError = rootErr,
                supporting = when {
                    rootErr && proto == Proto.SMB -> "Share name is required"
                    rootErr && proto == Proto.S3 -> "Bucket name is required"
                    proto == Proto.S3 -> "Bucket required; prefix optional"
                    else -> null
                },
            ) { root = it }
            if (proto == Proto.WEBDAV || proto == Proto.S3) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("HTTPS", Modifier.weight(1f))
                    Switch(https, { https = it; if (port == "443" || port == "80") port = if (it) "443" else "80" })
                }
            }
            if (proto == Proto.SFTP) {
                Text("The host key is saved on first connect; if it changes, the connection is refused.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (proto == Proto.FTP || (proto == Proto.WEBDAV && !https) || (proto == Proto.S3 && !https)) {
                Text("Unencrypted: the password is sent as-is.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it == "Connected successfully") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                OutlinedButton(enabled = !testing, onClick = {
                    tried = true
                    if (!ok) return@OutlinedButton
                    testing = true
                    result = "Connecting…"
                    scope.launch {
                        result = s.testConn(build()) ?: "Connected successfully"
                        testing = false
                    }
                }) { Text("Test") }
                Button(onClick = {
                    tried = true
                    if (!ok) return@Button
                    s.saveConn(build())
                    onDismiss()
                }) { Text("Save") }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    type: KeyboardType = KeyboardType.Text,
    placeholder: String? = null,
    isError: Boolean = false,
    supporting: String? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        onChange,
        modifier,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supporting?.let { { Text(it) } },
        isError = isError,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
    )
}

/**
 * SMB and SFTP servers announcing themselves over mDNS (Samba/avahi, NAS boxes, macOS) while the screen is shown.
 * Windows PCs do not announce SMB this way; add them by IP.
 */
@Composable
private fun rememberDiscovery(): List<Conn> {
    val ctx = LocalContext.current
    val found = remember { mutableStateListOf<Conn>() }
    DisposableEffect(Unit) {
        val active = AtomicBoolean(true)
        val main = Handler(Looper.getMainLooper())
        val nsd = ctx.getSystemService(NsdManager::class.java)
        val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("nfile-nsd").apply { setReferenceCounted(false); acquire() }
        val types = mapOf("_smb._tcp." to Proto.SMB, "_sftp-ssh._tcp." to Proto.SFTP)
        // NsdManager resolves one service at a time; queue the rest.
        val queue = ArrayDeque<Pair<NsdServiceInfo, Proto>>()
        var resolving = false
        lateinit var next: () -> Unit
        next = {
            if (active.get()) {
                val job = synchronized(queue) { if (resolving) null else queue.removeFirstOrNull()?.also { resolving = true } }
                if (job != null) {
                    val (info, proto) = job
                    @Suppress("DEPRECATION")
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(r: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = (r.host as? Inet4Address)?.hostAddress
                            if (host != null && active.get()) {
                                val c = Conn(name = r.serviceName, proto = proto, host = host, port = r.port)
                                main.post {
                                    if (active.get() && found.none { it.host == host && it.proto == proto }) found += c
                                }
                            }
                            synchronized(queue) { resolving = false }
                            next()
                        }
                        override fun onResolveFailed(r: NsdServiceInfo, errorCode: Int) {
                            synchronized(queue) { resolving = false }
                            next()
                        }
                    })
                }
            }
        }
        val listeners = types.map { (type, proto) ->
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    if (!active.get()) return
                    synchronized(queue) { queue += info to proto }
                    next()
                }
                override fun onServiceLost(info: NsdServiceInfo) {}
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }.also { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, it) } to proto
        }
        onDispose {
            active.set(false)
            listeners.forEach { (l, _) -> runCatching { nsd.stopServiceDiscovery(l) } }
            lock.release()
        }
    }
    return found
}
