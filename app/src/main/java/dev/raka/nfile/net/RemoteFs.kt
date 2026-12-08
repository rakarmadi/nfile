package dev.raka.nfile.net

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import dev.raka.nfile.fs.Entry
import dev.raka.nfile.fs.LocalFs
import dev.raka.nfile.fs.isSafeEntryName
import kotlinx.coroutines.CancellationException
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.apache.commons.net.util.TrustManagerUtils
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * One file system the transfer engine can read from and write to. Paths are absolute ("/a/b") inside the
 * connection's own view: SMB relative to the share, WebDAV relative to the base URL, SFTP/FTP server paths.
 */
interface RemoteFs : Closeable {
    /** Where browsing starts. */
    val home: String
    fun list(dir: String): List<Entry>
    fun stat(path: String): Entry?
    fun read(path: String): InputStream
    /** Opens [path] starting at byte [offset] (used for streaming Range seek). */
    fun readAt(path: String, offset: Long): InputStream {
        val s = read(path)
        if (offset <= 0L) return s
        var left = offset
        val buf = ByteArray(1 shl 16)
        while (left > 0L) {
            val n = s.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            left -= n
        }
        return s
    }
    /** Creates or overwrites [path]; [body] writes the content. [size] may be -1 when unknown. */
    fun write(path: String, size: Long, body: (OutputStream) -> Unit)
    fun mkdir(path: String)
    fun deleteFile(path: String)
    /** Only empty folders; see [deleteTree]. */
    fun deleteDir(path: String)
    fun rename(from: String, to: String)
}

fun rjoin(dir: String, name: String) = if (dir.endsWith('/')) dir + name else "$dir/$name"
fun rparent(path: String) = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

fun RemoteFs.deleteTree(e: Entry) {
    if (!e.isDir) return deleteFile(e.path)
    list(e.path).forEach { deleteTree(it) }
    deleteDir(e.path)
}

/** Local disk behind the same interface, so one copy loop covers every direction. */
object LocalStore : RemoteFs {
    override val home = "/"
    override fun list(dir: String) = LocalFs.list(dir)
    override fun stat(path: String) = LocalFs.stat(path)
    override fun read(path: String): InputStream = FileInputStream(path)
    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) = FileOutputStream(path).use(body)
    override fun mkdir(path: String) {
        if (!File(path).mkdir()) throw IOException("Failed to create folder")
    }
    override fun deleteFile(path: String) {
        if (!File(path).delete()) throw IOException("Failed to delete")
    }
    override fun deleteDir(path: String) = deleteFile(path)
    override fun rename(from: String, to: String) {
        if (!File(from).renameTo(File(to))) throw IOException("Rename failed")
    }
    override fun close() {}
}

/** Application/validation/auth error that should not drop a healthy cached session or retry. */
class NonRetryableIoException(message: String) : IOException(message)

internal fun safeRemoteName(name: String?): String? = name?.takeIf { isSafeEntryName(it) }

/** Library exceptions → IOException with a readable message, so callers handle one type. */
private inline fun <T> io(block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    throw e
} catch (e: Exception) {
    throw IOException(e.message ?: e.javaClass.simpleName, e)
}

private class ClosingStream(input: InputStream, private val after: () -> Unit) : FilterInputStream(input) {
    override fun close() {
        try { super.close() } finally { after() }
    }
}

internal fun parseXmlSecure(xml: String, namespaceAware: Boolean = true): Document {
    if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
        throw IOException("Unsupported XML DTD in server response")
    }
    val dbf = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = namespaceAware
        // Android's Harmony DocumentBuilderFactory throws UnsupportedOperationException on setXIncludeAware.
        runCatching { isXIncludeAware = false }
        runCatching { isExpandEntityReferences = false }
        runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
    }
    return dbf.newDocumentBuilder().parse(xml.byteInputStream())
}

// ---------------- SMB 2/3 (smbj) ----------------

class SmbFs(c: Conn) : RemoteFs {
    private val client = SMBClient(SmbConfig.builder().withTimeout(30, TimeUnit.SECONDS).withSoTimeout(60, TimeUnit.SECONDS).build())
    private val connection = io { client.connect(c.host, c.port) }
    private val share: DiskShare = io {
        val (domain, user) = if ('\\' in c.user) c.user.substringBefore('\\') to c.user.substringAfter('\\') else "" to c.user
        val auth = if (user.isEmpty()) AuthenticationContext.anonymous() else AuthenticationContext(user, c.password.toCharArray(), domain)
        val name = c.root.trim('/')
        if (name.isEmpty()) throw IOException("Enter a share name, e.g. “media”")
        connection.authenticate(auth).connectShare(name) as? DiskShare ?: throw IOException("“$name” is not a folder share")
    }
    override val home = "/"

    private fun p(path: String) = path.trim('/').replace('/', '\\')

    override fun list(dir: String) = io {
        share.list(p(dir)).mapNotNull {
            val name = safeRemoteName(it.fileName) ?: return@mapNotNull null
            val isDir = (it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            Entry(rjoin(dir, name), name, isDir, if (isDir) 0 else it.endOfFile, it.lastWriteTime.toEpochMillis())
        }
    }

    override fun stat(path: String): Entry? = runCatching {
        val info = share.getFileInformation(p(path))
        val isDir = info.standardInformation.isDirectory
        Entry(path, path.trimEnd('/').substringAfterLast('/'), isDir, if (isDir) 0 else info.standardInformation.endOfFile, info.basicInformation.lastWriteTime.toEpochMillis())
    }.getOrNull()

    override fun read(path: String): InputStream = io {
        val f = share.openFile(p(path), EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        ClosingStream(f.inputStream) { f.close() }
    }

    override fun readAt(path: String, offset: Long): InputStream = io {
        if (offset <= 0L) return@io read(path)
        val f = share.openFile(p(path), EnumSet.of(AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
        object : InputStream() {
            private var pos = offset
            private val one = ByteArray(1)
            override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = f.read(b, pos, off, len)
                if (n > 0) pos += n
                return n
            }
            override fun close() = f.close()
        }
    }

    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) = io {
        share.openFile(p(path), EnumSet.of(AccessMask.GENERIC_WRITE), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OVERWRITE_IF, null)
            .use { f -> f.outputStream.use(body) }
    }

    override fun mkdir(path: String) = io { share.mkdir(p(path)) }
    override fun deleteFile(path: String) = io { share.rm(p(path)) }
    override fun deleteDir(path: String) = io { share.rmdir(p(path), false) }
    override fun rename(from: String, to: String) = io {
        share.open(p(from), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
            .use { it.rename(p(to)) }
    }

    override fun close() {
        runCatching { share.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }
}

// ---------------- SFTP (JSch) ----------------

/** Host keys are trusted on first use and pinned in [knownHosts]; a changed key refuses to connect. */
class SftpFs(c: Conn, knownHosts: File) : RemoteFs {
    private val session = io {
        synchronized(knownHostsLock) {
            knownHosts.parentFile?.mkdirs()
            knownHosts.createNewFile()
            val jsch = JSch().apply {
                setKnownHosts(knownHosts.path)
                if (c.privateKey.isNotBlank()) {
                    val pass = c.keyPassphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                    addIdentity("nfile-key", c.privateKey.toByteArray(Charsets.UTF_8), null, pass)
                }
            }
            jsch.getSession(c.user, c.host, c.port).apply {
                if (c.password.isNotEmpty()) setPassword(c.password)
                userInfo = PasswordInfo(c.password, c.keyPassphrase)
                setConfig("StrictHostKeyChecking", "accept-new")
                setConfig(
                    "PreferredAuthentications",
                    if (c.privateKey.isNotBlank()) "publickey,password,keyboard-interactive" else "password,keyboard-interactive",
                )
                connect(15_000)
            }
        }
    }
    private val sftp = io { (session.openChannel("sftp") as ChannelSftp).apply { connect(15_000) } }
    override val home: String = c.root.ifEmpty { io { sftp.home } }

    override fun list(dir: String) = io {
        sftp.ls(dir).mapNotNull { e ->
            val name = safeRemoteName(e.filename) ?: return@mapNotNull null
            val full = rjoin(dir, name)
            val attrs = if (e.attrs.isLink) runCatching { sftp.stat(full) }.getOrDefault(e.attrs) else e.attrs
            Entry(full, name, attrs.isDir, if (attrs.isDir) 0 else attrs.size, attrs.mTime * 1000L)
        }
    }

    override fun stat(path: String): Entry? = runCatching {
        val a = sftp.stat(path)
        Entry(path, path.trimEnd('/').substringAfterLast('/'), a.isDir, if (a.isDir) 0 else a.size, a.mTime * 1000L)
    }.getOrNull()

    override fun read(path: String): InputStream = io { sftp.get(path) }
    override fun readAt(path: String, offset: Long): InputStream = io { if (offset <= 0L) sftp.get(path) else sftp.get(path, null, offset) }
    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) = io { sftp.put(path, ChannelSftp.OVERWRITE).use(body) }
    override fun mkdir(path: String) = io { sftp.mkdir(path) }
    override fun deleteFile(path: String) = io { sftp.rm(path) }
    override fun deleteDir(path: String) = io { sftp.rmdir(path) }
    override fun rename(from: String, to: String) = io { sftp.rename(from, to) }

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session.disconnect() }
    }

    /** Answers password, keyboard-interactive, and key passphrase prompts. */
    private class PasswordInfo(private val pw: String, private val pass: String = "") : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = pass.ifEmpty { null }
        override fun getPassword() = pw
        override fun promptPassword(message: String?) = pw.isNotEmpty()
        override fun promptPassphrase(message: String?) = pass.isNotEmpty()
        override fun promptYesNo(message: String?) = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(destination: String?, name: String?, instruction: String?, prompt: Array<out String>, echo: BooleanArray): Array<String>? =
            if (pw.isNotEmpty() && prompt.size == 1 && echo.size == 1 && !echo[0]) arrayOf(pw) else null
    }

    private companion object {
        val knownHostsLock = Any()
    }
}

// ---------------- FTP / FTPS (commons-net) ----------------

/** One control connection: methods are synchronized, and a transfer must close its stream before the next call. */
class FtpFs(c: Conn, tls: Boolean) : RemoteFs {
    private val ftp: FTPClient = if (tls) {
        FTPSClient(false).apply {
            // Default commons-net only checks certificate dates; use the platform trust store + hostname check.
            trustManager = TrustManagerUtils.getDefaultTrustManager(null as KeyStore?)
            hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
            isEndpointCheckingEnabled = true
        }
    } else {
        FTPClient()
    }
    private val mlsd: Boolean
    override val home: String

    init {
        io {
            ftp.controlEncoding = "UTF-8"
            ftp.connectTimeout = 15_000
            ftp.connect(c.host, c.port)
            if (!FTPReply.isPositiveCompletion(ftp.replyCode)) fail("Server refused the connection")
            if (!ftp.login(c.user.ifEmpty { "anonymous" }, c.password.ifEmpty { if (c.user.isEmpty()) "nfile@" else "" })) fail("Login rejected")
            if (ftp is FTPSClient) {
                ftp.execPBSZ(0)
                ftp.execPROT("P")
            }
            ftp.soTimeout = 60_000
            ftp.enterLocalPassiveMode()
            ftp.setFileType(FTP.BINARY_FILE_TYPE)
            runCatching { ftp.sendCommand("OPTS UTF8 ON") }
        }
        mlsd = runCatching { ftp.hasFeature("MLSD") }.getOrDefault(false)
        home = c.root.ifEmpty { ftp.printWorkingDirectory() ?: "/" }
    }

    private fun fail(what: String): Nothing = throw IOException("$what: ${ftp.replyString?.trim().orEmpty()}")
    private fun ok(b: Boolean, what: String) {
        if (!b) fail(what)
    }

    private fun entry(dir: String, name: String, f: FTPFile) = Entry(rjoin(dir, name), name, f.isDirectory, if (f.isDirectory) 0 else f.size, f.timestamp?.timeInMillis ?: 0)

    @Synchronized override fun list(dir: String) = io {
        val files = if (mlsd) ftp.mlistDir(dir) else ftp.listFiles(dir)
        if (files == null) fail("Failed to read folder")
        files.mapNotNull { f ->
            val name = safeRemoteName(f?.name) ?: return@mapNotNull null
            entry(dir, name, f)
        }
    }

    @Synchronized override fun stat(path: String): Entry? = runCatching {
        val leaf = path.trimEnd('/').substringAfterLast('/')
        if (mlsd) {
            ftp.mlistFile(path)?.let { f ->
                val name = safeRemoteName(f.name?.trimEnd('/')?.substringAfterLast('/')) ?: leaf
                Entry(path, name, f.isDirectory, if (f.isDirectory) 0 else f.size, f.timestamp?.timeInMillis ?: 0)
            }
        } else {
            ftp.listFiles(rparent(path))?.firstOrNull { it?.name == leaf }?.let { f ->
                val name = safeRemoteName(f.name) ?: return@let null
                entry(rparent(path), name, f)
            }
        }
    }.getOrNull()

    @Synchronized override fun read(path: String): InputStream = io {
        val s = ftp.retrieveFileStream(path) ?: fail("Failed to open")
        ClosingStream(s) { synchronized(this@FtpFs) { runCatching { ftp.completePendingCommand() } } }
    }

    @Synchronized override fun readAt(path: String, offset: Long): InputStream = io {
        if (offset > 0L) ftp.restartOffset = offset
        val s = ftp.retrieveFileStream(path) ?: fail("Failed to open")
        ClosingStream(s) { synchronized(this@FtpFs) { runCatching { ftp.completePendingCommand() } } }
    }

    @Synchronized override fun write(path: String, size: Long, body: (OutputStream) -> Unit) = io {
        val out = ftp.storeFileStream(path) ?: fail("Failed to write")
        out.use(body)
        ok(ftp.completePendingCommand(), "Upload failed")
    }

    @Synchronized override fun mkdir(path: String) = io { ok(ftp.makeDirectory(path), "Failed to create folder") }
    @Synchronized override fun deleteFile(path: String) = io { ok(ftp.deleteFile(path), "Failed to delete") }
    @Synchronized override fun deleteDir(path: String) = io { ok(ftp.removeDirectory(path), "Failed to delete folder") }
    @Synchronized override fun rename(from: String, to: String) = io { ok(ftp.rename(from, to), "Rename failed") }

    override fun close() {
        runCatching { ftp.logout() }
        runCatching { ftp.disconnect() }
    }
}

// ---------------- WebDAV (OkHttp) ----------------

class DavFs(c: Conn, private val http: OkHttpClient) : RemoteFs {
    private val base: HttpUrl = io {
        HttpUrl.Builder().scheme(if (c.https) "https" else "http").host(c.host.trim()).port(c.port).apply {
            c.root.trim('/').split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
        }.build()
    }
    private val auth = if (c.user.isEmpty()) null else Credentials.basic(c.user, c.password, Charsets.UTF_8)
    override val home = "/"

    init {
        // Plain HTTP is the user's explicit choice (LAN NAS boxes); the form warns about it.
        if (propfind("/", 0).isEmpty()) throw IOException("WebDAV folder not found")
    }

    private fun url(path: String) = base.newBuilder().apply {
        path.split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
    }.build()

    private fun call(method: String, path: String, body: RequestBody? = null, headers: Map<String, String> = emptyMap()): okhttp3.Response {
        val rb = Request.Builder().url(url(path)).method(method, body)
        auth?.let { rb.header("Authorization", it) }
        headers.forEach { (k, v) -> rb.header(k, v) }
        val r = io { http.newCall(rb.build()).execute() }
        if (!r.isSuccessful) {
            r.close()
            when (r.code) {
                401 -> throw NonRetryableIoException("Login rejected")
                403 -> throw NonRetryableIoException("Access denied")
                404 -> throw NonRetryableIoException("Not found")
                else -> throw IOException("HTTP ${r.code}")
            }
        }
        return r
    }

    private fun propfind(path: String, depth: Int): List<Entry> =
        call("PROPFIND", path, PROPS.toRequestBody(XML), mapOf("Depth" to depth.toString())).use { r ->
            parseMultistatus(r.body.string(), base)
        }

    override fun list(dir: String): List<Entry> {
        val self = dir.trimEnd('/').ifEmpty { "/" }
        return propfind(dir, 1).filter { it.path.trimEnd('/').ifEmpty { "/" } != self }
    }

    override fun stat(path: String): Entry? = runCatching { propfind(path, 0).firstOrNull() }.getOrNull()

    override fun read(path: String): InputStream {
        val r = call("GET", path)
        return ClosingStream(r.body.byteStream()) { r.close() }
    }

    override fun readAt(path: String, offset: Long): InputStream {
        if (offset <= 0L) return read(path)
        val r = call("GET", path, headers = mapOf("Range" to "bytes=$offset-"))
        return ClosingStream(r.body.byteStream()) { r.close() }
    }

    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) {
        val rb = object : RequestBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = size
            override fun writeTo(sink: BufferedSink) = body(sink.outputStream())
        }
        call("PUT", path, rb).close()
    }

    override fun mkdir(path: String) = call("MKCOL", path).close()
    override fun deleteFile(path: String) = call("DELETE", path).close()
    override fun deleteDir(path: String) = call("DELETE", path).close()
    override fun rename(from: String, to: String) =
        call("MOVE", from, headers = mapOf("Destination" to url(to).toString(), "Overwrite" to "F")).close()

    override fun close() {}

    companion object {
        private val XML = "application/xml; charset=utf-8".toMediaType()
        private const val PROPS = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"""

        /** PROPFIND multistatus → entries with paths relative to [base]. Pure, for unit tests. */
        fun parseMultistatus(xml: String, base: HttpUrl): List<Entry> {
            val doc = parseXmlSecure(xml, namespaceAware = true)
            val responses = doc.getElementsByTagNameNS("DAV:", "response")
            return (0 until responses.length).mapNotNull { i ->
                val r = responses.item(i) as Element
                fun text(name: String) = r.getElementsByTagNameNS("DAV:", name).item(0)?.textContent?.trim()
                val href = text("href") ?: return@mapNotNull null
                val segs = base.resolve(href)?.pathSegments?.filter { it.isNotEmpty() } ?: return@mapNotNull null
                val baseSegs = base.pathSegments.filter { it.isNotEmpty() }
                if (segs.take(baseSegs.size) != baseSegs) return@mapNotNull null
                val rel = segs.drop(baseSegs.size)
                if (rel.any { !isSafeEntryName(it) }) return@mapNotNull null
                val isDir = r.getElementsByTagNameNS("DAV:", "collection").length > 0
                val modified = text("getlastmodified")?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() } ?: 0
                Entry("/" + rel.joinToString("/"), rel.lastOrNull() ?: "/", isDir, if (isDir) 0 else text("getcontentlength")?.toLongOrNull() ?: 0, modified)
            }
        }
    }
}

// ---------------- S3-compatible storage (OkHttp + AWS SigV4) ----------------

internal data class S3Location(val bucket: String, val prefix: String)

internal fun s3Location(root: String): S3Location {
    val parts = root.trim('/').split('/', limit = 2)
    return S3Location(parts.firstOrNull().orEmpty(), parts.getOrNull(1).orEmpty().trim('/'))
}

internal fun s3Key(prefix: String, path: String): String =
    listOf(prefix.trim('/'), path.trim('/')).filter { it.isNotEmpty() }.joinToString("/")

internal fun s3Path(prefix: String, key: String): String =
    "/" + key.removePrefix(prefix.trim('/').let { if (it.isEmpty()) "" else "$it/" }).trimEnd('/')

internal fun s3Marker(key: String) = key.endsWith('/')

internal fun s3EndpointUrl(c: Conn): HttpUrl {
    val raw = c.host.trim()
    val scheme = if (c.https) "https" else "http"
    val parsed = (if ("://" in raw) raw else "$scheme://$raw").toHttpUrlOrNull()
        ?: throw IOException("Invalid S3 host: ${c.host}")
    val explicitPort = raw.substringAfter("://").substringBefore('/').let { h ->
        if (h.startsWith('[')) h.substringAfter("]:", "").isNotEmpty() else ':' in h
    }
    return parsed.newBuilder().scheme(scheme).apply { if (!explicitPort) port(c.port) }.build()
}

internal fun s3EndpointUri(c: Conn): URI = s3EndpointUrl(c).toUri()

private val S3_REGION_RE = Regex("""(?:^|[.-])((?:us|eu|ap|sa|ca|me|af|il|cn)-(?:gov-)?[a-z]+-\d+)(?:$|[.-])""")

/** Infers an S3 signing region from host (e.g. `s3.ap-southeast-1.onidel.cloud` → `ap-southeast-1`, R2 → `auto`). */
internal fun s3RegionFromHost(host: String): String {
    val h = host.lowercase(Locale.US)
    if (h.endsWith(".r2.cloudflarestorage.com")) return "auto"
    return S3_REGION_RE.find(h)?.groupValues?.get(1) ?: "us-east-1"
}

/** RFC 3986 percent-encoding required by AWS Signature Version 4 (uppercase hex, keeps `-_.~`). */
internal fun s3UriEncode(value: String, encodeSlash: Boolean = true): String {
    val sb = StringBuilder(value.length)
    for (b in value.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xFF
        val unreserved = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code || (!encodeSlash && c == '/'.code)
        if (unreserved) sb.append(c.toChar()) else sb.append("%%%02X".format(Locale.US, c))
    }
    return sb.toString()
}

private const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
private const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
private val AMZ_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)
private val AMZ_DAY_FMT = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US).withZone(ZoneOffset.UTC)
private val EMPTY_BODY = ByteArray(0).toRequestBody(null)

private fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.US, it) }

private fun hmacSha256(key: ByteArray, data: String): ByteArray =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data.toByteArray(Charsets.UTF_8))

/** Builds AWS SigV4 signed headers (including `Authorization`, `x-amz-date`, and `x-amz-content-sha256`). Pure, for tests. */
internal fun s3SignHeaders(
    method: String,
    hostHeader: String,
    canonicalUri: String,
    query: List<Pair<String, String>>,
    extraHeaders: Map<String, String>,
    payloadHash: String,
    accessKey: String,
    secretKey: String,
    region: String,
    now: Instant = Instant.now(),
): Map<String, String> {
    val amzDate = AMZ_DATE_FMT.format(now)
    val dateStamp = AMZ_DAY_FMT.format(now)
    val lower = sortedMapOf<String, String>()
    lower["host"] = hostHeader
    lower["x-amz-content-sha256"] = payloadHash
    lower["x-amz-date"] = amzDate
    extraHeaders.forEach { (k, v) -> lower[k.lowercase(Locale.US)] = v.trim() }

    val out = LinkedHashMap<String, String>(extraHeaders)
    out["x-amz-content-sha256"] = payloadHash
    out["x-amz-date"] = amzDate
    if (accessKey.isEmpty()) return out

    val canonicalQuery = query
        .map { (k, v) -> s3UriEncode(k) to s3UriEncode(v) }
        .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
        .joinToString("&") { (k, v) -> "$k=$v" }
    val canonicalHeaders = lower.entries.joinToString("") { (k, v) -> "$k:$v\n" }
    val signedHeaders = lower.keys.joinToString(";")
    val canonicalRequest = "$method\n$canonicalUri\n$canonicalQuery\n$canonicalHeaders\n$signedHeaders\n$payloadHash"
    val scope = "$dateStamp/$region/s3/aws4_request"
    val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${sha256Hex(canonicalRequest)}"

    val kDate = hmacSha256("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
    val kRegion = hmacSha256(kDate, region)
    val kService = hmacSha256(kRegion, "s3")
    val kSigning = hmacSha256(kService, "aws4_request")
    val sig = hmacSha256(kSigning, stringToSign).joinToString("") { "%02x".format(Locale.US, it) }

    out["Authorization"] = "AWS4-HMAC-SHA256 Credential=$accessKey/$scope, SignedHeaders=$signedHeaders, Signature=$sig"
    return out
}

/** Builds an AWS SigV4 presigned GET URL so external media players can stream and seek directly. Pure, for tests. */
internal fun s3PresignGet(
    scheme: String,
    hostHeader: String,
    canonicalUri: String,
    accessKey: String,
    secretKey: String,
    region: String,
    expiresSeconds: Int = 21_600,
    now: Instant = Instant.now(),
): String {
    if (accessKey.isEmpty()) return "$scheme://$hostHeader$canonicalUri"
    val amzDate = AMZ_DATE_FMT.format(now)
    val dateStamp = AMZ_DAY_FMT.format(now)
    val scope = "$dateStamp/$region/s3/aws4_request"
    val query = listOf(
        "X-Amz-Algorithm" to "AWS4-HMAC-SHA256",
        "X-Amz-Credential" to "$accessKey/$scope",
        "X-Amz-Date" to amzDate,
        "X-Amz-Expires" to expiresSeconds.toString(),
        "X-Amz-SignedHeaders" to "host",
    )
    val canonicalQuery = query
        .map { (k, v) -> s3UriEncode(k) to s3UriEncode(v) }
        .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
        .joinToString("&") { (k, v) -> "$k=$v" }
    val canonicalRequest = "GET\n$canonicalUri\n$canonicalQuery\nhost:$hostHeader\n\nhost\n$UNSIGNED_PAYLOAD"
    val stringToSign = "AWS4-HMAC-SHA256\n$amzDate\n$scope\n${sha256Hex(canonicalRequest)}"
    val kDate = hmacSha256("AWS4$secretKey".toByteArray(Charsets.UTF_8), dateStamp)
    val kRegion = hmacSha256(kDate, region)
    val kService = hmacSha256(kRegion, "s3")
    val kSigning = hmacSha256(kService, "aws4_request")
    val sig = hmacSha256(kSigning, stringToSign).joinToString("") { "%02x".format(Locale.US, it) }
    return "$scheme://$hostHeader$canonicalUri?$canonicalQuery&X-Amz-Signature=$sig"
}

internal data class S3ListPage(val entries: List<Entry>, val nextToken: String?)

internal fun parseS3ListXml(xml: String, prefix: String, requestPrefix: String): S3ListPage {
    val doc = parseXmlSecure(xml, namespaceAware = false)
    val out = ArrayList<Entry>()
    val contents = doc.getElementsByTagName("Contents")
    for (i in 0 until contents.length) {
        val el = contents.item(i) as? Element ?: continue
        val key = el.childText("Key") ?: continue
        if (key == requestPrefix) continue
        val size = el.childText("Size")?.toLongOrNull() ?: 0L
        val modified = el.childText("LastModified")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
        val dir = s3Marker(key)
        val leaf = key.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        if (safeRemoteName(leaf) != null) {
            out += Entry(s3Path(prefix, key).trimEnd('/').ifEmpty { "/" }, leaf, dir, if (dir) 0L else size, modified)
        }
    }
    val prefixes = doc.getElementsByTagName("CommonPrefixes")
    for (i in 0 until prefixes.length) {
        val el = prefixes.item(i) as? Element ?: continue
        val k = el.childText("Prefix") ?: continue
        val leaf = k.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        if (safeRemoteName(leaf) != null) {
            out += Entry(s3Path(prefix, k).trimEnd('/').ifEmpty { "/" }, leaf, true, 0L, 0L)
        }
    }
    val truncated = doc.getElementsByTagName("IsTruncated").item(0)?.textContent?.trim().equals("true", ignoreCase = true)
    val nextToken = if (truncated) doc.getElementsByTagName("NextContinuationToken").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() } else null
    return S3ListPage(out, nextToken)
}

private fun Element.childText(tag: String): String? =
    getElementsByTagName(tag).item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

private fun parseS3Error(xml: String): Triple<String?, String?, String?> = runCatching {
    val doc = parseXmlSecure(xml, namespaceAware = false)
    val code = doc.getElementsByTagName("Code").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    val msg = doc.getElementsByTagName("Message").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    val region = doc.getElementsByTagName("Region").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        ?: msg?.let { Regex("""expecting '([^']+)'""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
    Triple(code, msg, region)
}.getOrDefault(Triple(null, null, null))

internal fun parseS3UploadId(xml: String): String {
    val doc = parseXmlSecure(xml, namespaceAware = false)
    return doc.getElementsByTagName("UploadId").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException("S3 did not return a multipart UploadId")
}

internal fun parseS3CopyPartEtag(xml: String): String {
    val doc = parseXmlSecure(xml, namespaceAware = false)
    return doc.getElementsByTagName("ETag").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw IOException("S3 did not return an ETag for UploadPartCopy")
}

private fun escapeXml(s: String): String = buildString(s.length) {
    for (ch in s) when (ch) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&apos;")
        else -> append(ch)
    }
}

internal fun buildS3CompleteMultipartXml(parts: List<Pair<Int, String>>): String = buildString {
    append("<CompleteMultipartUpload>")
    for ((num, etag) in parts) {
        append("<Part><PartNumber>").append(num).append("</PartNumber><ETag>")
        append(escapeXml(etag)).append("</ETag></Part>")
    }
    append("</CompleteMultipartUpload>")
}

private const val S3_MULTIPART_THRESHOLD = 64L * 1024 * 1024
private const val S3_MULTIPART_PART_SIZE = 16 * 1024 * 1024
private const val S3_COPY_MULTIPART_THRESHOLD = 100L * 1024 * 1024
private const val S3_COPY_PART_SIZE = 64L * 1024 * 1024
private val S3_XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()

class S3Fs(private val c: Conn, private val http: OkHttpClient) : RemoteFs {
    private val location = s3Location(c.root)
    private val endpoint = io {
        if (location.bucket.isEmpty()) throw NonRetryableIoException("Enter a bucket name")
        s3EndpointUrl(c)
    }
    private val hostHeader = if ((endpoint.scheme == "https" && endpoint.port == 443) || (endpoint.scheme == "http" && endpoint.port == 80)) {
        endpoint.host
    } else {
        "${endpoint.host}:${endpoint.port}"
    }
    @Volatile private var region = s3RegionFromHost(endpoint.host)
    override val home = "/"

    private fun key(path: String) = s3Key(location.prefix, path)
    private fun requestPrefix(path: String): String = key(path).let { if (it.isEmpty()) "" else "$it/" }

    private fun buildUrlAndCanonicalPath(objectKey: String?, query: List<Pair<String, String>> = emptyList()): Pair<HttpUrl, String> {
        val baseSegs = endpoint.pathSegments.filter { it.isNotEmpty() }
        val encodedPath = buildString {
            baseSegs.forEach { append('/').append(s3UriEncode(it)) }
            append('/').append(s3UriEncode(location.bucket))
            if (!objectKey.isNullOrEmpty()) {
                append('/').append(s3UriEncode(objectKey, encodeSlash = false))
            }
        }
        val qs = query.joinToString("&") { (k, v) -> "${s3UriEncode(k)}=${s3UriEncode(v)}" }
        val full = "${endpoint.scheme}://$hostHeader$encodedPath" + if (qs.isEmpty()) "" else "?$qs"
        val url = full.toHttpUrlOrNull() ?: throw IOException("Invalid S3 URL")
        return url to encodedPath
    }

    private fun call(
        method: String,
        objectKey: String?,
        query: List<Pair<String, String>> = emptyList(),
        extraHeaders: Map<String, String> = emptyMap(),
        body: RequestBody? = null,
        payloadHash: String = EMPTY_SHA256,
        allowNotFound: Boolean = false,
        allowRetryRegion: Boolean = true,
    ): okhttp3.Response {
        val (url, canonicalUri) = buildUrlAndCanonicalPath(objectKey, query)
        val headers = s3SignHeaders(method, hostHeader, canonicalUri, query, extraHeaders, payloadHash, c.user, c.password, region)
        val rb = Request.Builder().url(url).method(method, body)
        headers.forEach { (k, v) -> rb.header(k, v) }
        val r = io { http.newCall(rb.build()).execute() }
        if (r.isSuccessful || (allowNotFound && r.code == 404)) return r

        val headerRegion = r.header("x-amz-bucket-region")?.trim()?.takeIf { it.isNotEmpty() }
        val errBody = if (method == "HEAD") "" else runCatching { r.body.string() }.getOrDefault("")
        val code = r.code
        r.close()

        val (errCode, errMsg, bodyRegion) = if (errBody.isNotEmpty()) parseS3Error(errBody) else Triple(null, null, null)
        val hintedRegion = headerRegion ?: bodyRegion
        if (allowRetryRegion && hintedRegion != null && hintedRegion != region && (code == 301 || code == 400) && (body == null || body === EMPTY_BODY)) {
            region = hintedRegion
            return call(method, objectKey, query, extraHeaders, body, payloadHash, allowNotFound, allowRetryRegion = false)
        }
        val detail = listOfNotNull(errCode, errMsg).joinToString(": ").ifEmpty { "HTTP $code" }
        when (code) {
            400, 401, 403, 404 -> throw NonRetryableIoException(detail)
            else -> throw IOException(detail)
        }
    }

    override fun list(dir: String): List<Entry> {
        val reqPrefix = requestPrefix(dir)
        val all = ArrayList<Entry>()
        var token: String? = null
        while (true) {
            val q = buildList {
                add("list-type" to "2")
                add("delimiter" to "/")
                if (reqPrefix.isNotEmpty()) add("prefix" to reqPrefix)
                token?.let { add("continuation-token" to it) }
            }
            val page = call("GET", null, query = q).use { r ->
                parseS3ListXml(r.body.string(), location.prefix, reqPrefix)
            }
            all += page.entries
            token = page.nextToken ?: break
        }
        return all
    }

    override fun stat(path: String): Entry? {
        if (path.trimEnd('/').isEmpty()) return Entry("/", "/", true, 0, 0)
        val objectKey = key(path)
        val head = call("HEAD", objectKey, allowNotFound = true)
        head.use { r ->
            if (r.isSuccessful) {
                val size = r.header("Content-Length")?.toLongOrNull() ?: 0L
                val modified = r.header("Last-Modified")?.let {
                    runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                } ?: 0L
                val leaf = objectKey.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
                return Entry(s3Path(location.prefix, objectKey).trimEnd('/').ifEmpty { "/" }, leaf, false, size, modified)
            }
        }
        val reqPrefix = "$objectKey/"
        val hasChildren = call("GET", null, query = listOf("list-type" to "2", "max-keys" to "1", "prefix" to reqPrefix)).use { r ->
            val xml = r.body.string()
            val doc = parseXmlSecure(xml, namespaceAware = false)
            doc.getElementsByTagName("Contents").length > 0 || doc.getElementsByTagName("CommonPrefixes").length > 0
        }
        if (!hasChildren) return null
        val leaf = objectKey.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        return Entry(s3Path(location.prefix, reqPrefix).trimEnd('/').ifEmpty { "/" }, leaf, true, 0L, 0L)
    }

    override fun read(path: String): InputStream {
        val r = call("GET", key(path))
        return ClosingStream(r.body.byteStream()) { r.close() }
    }

    override fun readAt(path: String, offset: Long): InputStream {
        if (offset <= 0L) return read(path)
        val r = call("GET", key(path), extraHeaders = mapOf("Range" to "bytes=$offset-"))
        return ClosingStream(r.body.byteStream()) { r.close() }
    }

    /** Presigned GET URL (6 hours) using the resolved region for direct streaming in external media players. */
    fun presignGetUrl(path: String, expiresSeconds: Int = 21_600): String {
        val (_, canonicalUri) = buildUrlAndCanonicalPath(key(path))
        return s3PresignGet(endpoint.scheme, hostHeader, canonicalUri, c.user, c.password, region, expiresSeconds)
    }

    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) {
        val objectKey = key(path)
        if (size == 0L) {
            call("PUT", objectKey, body = EMPTY_BODY, payloadHash = EMPTY_SHA256).close()
            return
        }
        if (size < 0L || size > S3_MULTIPART_THRESHOLD) {
            writeMultipart(objectKey, body)
            return
        }
        val rb = object : RequestBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = size
            override fun isOneShot(): Boolean = true
            override fun writeTo(sink: BufferedSink) = body(sink.outputStream())
        }
        call("PUT", objectKey, body = rb, payloadHash = UNSIGNED_PAYLOAD, allowRetryRegion = false).close()
    }

    private fun writeMultipart(objectKey: String, body: (OutputStream) -> Unit) {
        val uploadId = call("POST", objectKey, query = listOf("uploads" to ""), body = EMPTY_BODY, payloadHash = EMPTY_SHA256).use {
            parseS3UploadId(it.body.string())
        }
        val parts = ArrayList<Pair<Int, String>>()
        try {
            val buf = ByteArray(S3_MULTIPART_PART_SIZE)
            var pos = 0
            fun flushPart(len: Int) {
                val partNum = parts.size + 1
                val partBody = buf.toRequestBody(null, 0, len)
                val etag = call(
                    "PUT",
                    objectKey,
                    query = listOf("partNumber" to partNum.toString(), "uploadId" to uploadId),
                    body = partBody,
                    payloadHash = UNSIGNED_PAYLOAD,
                    allowRetryRegion = false,
                ).use { r ->
                    r.header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: throw IOException("Missing ETag for part $partNum")
                }
                parts += partNum to etag
                pos = 0
            }
            val out = object : OutputStream() {
                override fun write(b: Int) {
                    buf[pos++] = b.toByte()
                    if (pos == buf.size) flushPart(pos)
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    var o = off
                    var left = len
                    while (left > 0) {
                        val take = minOf(left, buf.size - pos)
                        System.arraycopy(b, o, buf, pos, take)
                        pos += take
                        o += take
                        left -= take
                        if (pos == buf.size) flushPart(pos)
                    }
                }
            }
            body(out)
            if (pos > 0 || parts.isEmpty()) flushPart(pos)
            val completeXml = buildS3CompleteMultipartXml(parts)
            call(
                "POST",
                objectKey,
                query = listOf("uploadId" to uploadId),
                body = completeXml.toRequestBody(S3_XML_MEDIA_TYPE),
                payloadHash = sha256Hex(completeXml),
                allowRetryRegion = false,
            ).close()
        } catch (t: Throwable) {
            runCatching { call("DELETE", objectKey, query = listOf("uploadId" to uploadId)).close() }
            throw t
        }
    }

    override fun mkdir(path: String) {
        val marker = key(path).trimEnd('/') + "/"
        call("PUT", marker, body = EMPTY_BODY, payloadHash = EMPTY_SHA256).close()
    }

    override fun deleteFile(path: String) {
        call("DELETE", key(path)).close()
    }

    override fun deleteDir(path: String) {
        call("DELETE", key(path).trimEnd('/') + "/").close()
    }

    private fun copyObject(srcKey: String, dstKey: String, knownSize: Long = -1L) {
        val copySource = "/${s3UriEncode(location.bucket)}/${s3UriEncode(srcKey, encodeSlash = false)}"
        val size = if (knownSize >= 0L) {
            knownSize
        } else {
            call("HEAD", srcKey, allowNotFound = true).use { r ->
                if (r.isSuccessful) r.header("Content-Length")?.toLongOrNull() ?: -1L else -1L
            }
        }
        if (size <= S3_COPY_MULTIPART_THRESHOLD) {
            call("PUT", dstKey, extraHeaders = mapOf("x-amz-copy-source" to copySource), body = EMPTY_BODY, payloadHash = EMPTY_SHA256).close()
            return
        }
        val uploadId = call("POST", dstKey, query = listOf("uploads" to ""), body = EMPTY_BODY, payloadHash = EMPTY_SHA256).use {
            parseS3UploadId(it.body.string())
        }
        val parts = ArrayList<Pair<Int, String>>()
        try {
            var offset = 0L
            while (offset < size) {
                val end = minOf(offset + S3_COPY_PART_SIZE - 1L, size - 1L)
                val partNum = parts.size + 1
                val etag = call(
                    "PUT",
                    dstKey,
                    query = listOf("partNumber" to partNum.toString(), "uploadId" to uploadId),
                    extraHeaders = mapOf(
                        "x-amz-copy-source" to copySource,
                        "x-amz-copy-source-range" to "bytes=$offset-$end",
                    ),
                    body = EMPTY_BODY,
                    payloadHash = EMPTY_SHA256,
                    allowRetryRegion = false,
                ).use { parseS3CopyPartEtag(it.body.string()) }
                parts += partNum to etag
                offset = end + 1L
            }
            val completeXml = buildS3CompleteMultipartXml(parts)
            call(
                "POST",
                dstKey,
                query = listOf("uploadId" to uploadId),
                body = completeXml.toRequestBody(S3_XML_MEDIA_TYPE),
                payloadHash = sha256Hex(completeXml),
                allowRetryRegion = false,
            ).close()
        } catch (t: Throwable) {
            runCatching { call("DELETE", dstKey, query = listOf("uploadId" to uploadId)).close() }
            throw t
        }
    }

    override fun rename(from: String, to: String) {
        val source = key(from)
        val target = key(to)
        var headSize = -1L
        val isObject = call("HEAD", source, allowNotFound = true).use {
            if (it.isSuccessful) {
                headSize = it.header("Content-Length")?.toLongOrNull() ?: -1L
                true
            } else {
                false
            }
        }
        val marker = source.trimEnd('/') + "/"
        if (isObject) {
            copyObject(source, target, headSize)
            call("DELETE", source).close()
            return
        }
        val keys = ArrayList<String>()
        var token: String? = null
        while (true) {
            val q = buildList {
                add("list-type" to "2")
                add("prefix" to marker)
                token?.let { add("continuation-token" to it) }
            }
            val xml = call("GET", null, query = q).use { it.body.string() }
            val doc = parseXmlSecure(xml, namespaceAware = false)
            val nodes = doc.getElementsByTagName("Contents")
            for (i in 0 until nodes.length) {
                val k = (nodes.item(i) as? Element)?.childText("Key") ?: continue
                if (k != marker) keys += k
            }
            val truncated = doc.getElementsByTagName("IsTruncated").item(0)?.textContent?.trim().equals("true", ignoreCase = true)
            token = if (truncated) doc.getElementsByTagName("NextContinuationToken").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() } else null
            if (token == null) break
        }
        keys.forEach { old -> copyObject(old, target.trimEnd('/') + "/" + old.removePrefix(marker)) }
        keys.forEach { old -> call("DELETE", old).close() }
        call("DELETE", marker).close()
        call("PUT", target.trimEnd('/') + "/", body = EMPTY_BODY, payloadHash = EMPTY_SHA256).close()
    }

    override fun close() {}
}
