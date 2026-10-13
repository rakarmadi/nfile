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
import okhttp3.Credentials
import okhttp3.HttpUrl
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
import org.w3c.dom.Element
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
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

/** Library exceptions → IOException with a readable message, so callers handle one type. */
private inline fun <T> io(block: () -> T): T = try {
    block()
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
        share.list(p(dir)).filter { it.fileName != "." && it.fileName != ".." }.map {
            val isDir = (it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            Entry(rjoin(dir, it.fileName), it.fileName, isDir, if (isDir) 0 else it.endOfFile, it.lastWriteTime.toEpochMillis())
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
        knownHosts.parentFile?.mkdirs()
        knownHosts.createNewFile()
        val jsch = JSch().apply { setKnownHosts(knownHosts.path) }
        jsch.getSession(c.user, c.host, c.port).apply {
            setPassword(c.password)
            userInfo = PasswordInfo(c.password)
            setConfig("StrictHostKeyChecking", "accept-new")
            setConfig("PreferredAuthentications", "password,keyboard-interactive")
            connect(15_000)
        }
    }
    private val sftp = io { (session.openChannel("sftp") as ChannelSftp).apply { connect(15_000) } }
    override val home: String = c.root.ifEmpty { io { sftp.home } }

    override fun list(dir: String) = io {
        sftp.ls(dir).filter { it.filename != "." && it.filename != ".." }.map { e ->
            val attrs = if (e.attrs.isLink) runCatching { sftp.stat(rjoin(dir, e.filename)) }.getOrDefault(e.attrs) else e.attrs
            Entry(rjoin(dir, e.filename), e.filename, attrs.isDir, if (attrs.isDir) 0 else attrs.size, attrs.mTime * 1000L)
        }
    }

    override fun stat(path: String): Entry? = runCatching {
        val a = sftp.stat(path)
        Entry(path, path.trimEnd('/').substringAfterLast('/'), a.isDir, if (a.isDir) 0 else a.size, a.mTime * 1000L)
    }.getOrNull()

    override fun read(path: String): InputStream = io { sftp.get(path) }
    override fun write(path: String, size: Long, body: (OutputStream) -> Unit) = io { sftp.put(path, ChannelSftp.OVERWRITE).use(body) }
    override fun mkdir(path: String) = io { sftp.mkdir(path) }
    override fun deleteFile(path: String) = io { sftp.rm(path) }
    override fun deleteDir(path: String) = io { sftp.rmdir(path) }
    override fun rename(from: String, to: String) = io { sftp.rename(from, to) }

    override fun close() {
        runCatching { sftp.disconnect() }
        runCatching { session.disconnect() }
    }

    /** Answers both "password" and "keyboard-interactive" auth with the saved password. */
    private class PasswordInfo(private val pw: String) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword() = pw
        override fun promptPassword(message: String?) = true
        override fun promptPassphrase(message: String?) = false
        override fun promptYesNo(message: String?) = false
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(destination: String?, name: String?, instruction: String?, prompt: Array<out String>, echo: BooleanArray) =
            Array(prompt.size) { pw }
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

    private fun entry(dir: String, f: FTPFile) = Entry(rjoin(dir, f.name), f.name, f.isDirectory, if (f.isDirectory) 0 else f.size, f.timestamp?.timeInMillis ?: 0)

    @Synchronized override fun list(dir: String) = io {
        val files = if (mlsd) ftp.mlistDir(dir) else ftp.listFiles(dir)
        if (files == null) fail("Failed to read folder")
        files.filter { it != null && it.name != "." && it.name != ".." }.map { entry(dir, it) }
    }

    @Synchronized override fun stat(path: String): Entry? = runCatching {
        if (mlsd) ftp.mlistFile(path)?.let { entry(rparent(path), it).copy(path = path) }
        else ftp.listFiles(rparent(path))?.firstOrNull { it?.name == path.substringAfterLast('/') }?.let { entry(rparent(path), it) }
    }.getOrNull()

    @Synchronized override fun read(path: String): InputStream = io {
        val s = ftp.retrieveFileStream(path) ?: fail("Failed to open")
        ClosingStream(s) { ftp.completePendingCommand() }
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
    private val base: HttpUrl = HttpUrl.Builder().scheme(if (c.https) "https" else "http").host(c.host).port(c.port).apply {
        c.root.trim('/').split('/').filter { it.isNotEmpty() }.forEach { addPathSegment(it) }
    }.build()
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
            throw IOException(
                when (r.code) {
                    401 -> "Login rejected"
                    403 -> "Access denied"
                    404 -> "Not found"
                    else -> "HTTP ${r.code}"
                },
            )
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
            val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
                .parse(xml.byteInputStream())
            val responses = doc.getElementsByTagNameNS("DAV:", "response")
            return (0 until responses.length).mapNotNull { i ->
                val r = responses.item(i) as Element
                fun text(name: String) = r.getElementsByTagNameNS("DAV:", name).item(0)?.textContent?.trim()
                val href = text("href") ?: return@mapNotNull null
                val segs = base.resolve(href)?.pathSegments?.filter { it.isNotEmpty() } ?: return@mapNotNull null
                val baseSegs = base.pathSegments.filter { it.isNotEmpty() }
                if (segs.take(baseSegs.size) != baseSegs) return@mapNotNull null
                val rel = segs.drop(baseSegs.size)
                val isDir = r.getElementsByTagNameNS("DAV:", "collection").length > 0
                val modified = text("getlastmodified")?.let { runCatching { ZonedDateTime.parse(it, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull() } ?: 0
                Entry("/" + rel.joinToString("/"), rel.lastOrNull() ?: "/", isDir, if (isDir) 0 else text("getcontentlength")?.toLongOrNull() ?: 0, modified)
            }
        }
    }
}
