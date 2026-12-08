package dev.raka.nfile.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Local loopback HTTP/1.1 Range proxy (`127.0.0.1`) for streaming video/audio from SMB, SFTP, FTP, and WebDAV
 * into external media players without downloading the whole file first.
 */
object StreamProxy {
    private data class Target(val conn: Conn, val path: String, val name: String, val size: Long, val mime: String)

    private const val MAX_TOKENS = 16
    private val rng = SecureRandom()
    private val pool = Executors.newCachedThreadPool()
    private val targets = object : LinkedHashMap<String, Target>(MAX_TOKENS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Target>) = size > MAX_TOKENS
    }
    private var server: ServerSocket? = null
    private var port = 0
    private val lastActivity = AtomicLong(0L)
    private val active = AtomicInteger(0)

    val lastActivityMs: Long get() = lastActivity.get()
    val activeStreams: Int get() = active.get()
    val isRunning: Boolean get() = synchronized(this) { server?.isClosed == false }

    @Synchronized
    fun register(conn: Conn, path: String, name: String, size: Long, mime: String): String {
        ensureStarted()
        val bytes = ByteArray(16).also(rng::nextBytes)
        val token = bytes.joinToString("") { "%02x".format(Locale.US, it) }
        targets[token] = Target(conn, path, name, size, mime)
        lastActivity.set(System.currentTimeMillis())
        return "http://127.0.0.1:$port/$token/${s3UriEncode(name)}"
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
        port = 0
        targets.clear()
    }

    private fun ensureStarted() {
        if (server?.isClosed == false) return
        val ss = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        server = ss
        port = ss.localPort
        pool.execute {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                pool.execute { runCatching { handle(client) }.also { runCatching { client.close() } } }
            }
        }
    }

    private fun handle(socket: Socket) {
        active.incrementAndGet()
        lastActivity.set(System.currentTimeMillis())
        try {
            handleInner(socket)
        } finally {
            active.decrementAndGet()
            lastActivity.set(System.currentTimeMillis())
        }
    }

    private fun handleInner(socket: Socket) {
        socket.soTimeout = 30_000
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        val reqLine = readLine(input) ?: return
        val parts = reqLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase(Locale.US)
        val rawPath = parts[1].substringBefore('?')
        var rangeHeader: String? = null
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) rangeHeader = line.substringAfter(':').trim()
        }
        if (method != "GET" && method != "HEAD") {
            writeStatus(out, "405 Method Not Allowed", "Content-Length: 0")
            return
        }
        val token = rawPath.trimStart('/').substringBefore('/')
        val target = synchronized(this) { targets[token] }
        if (target == null) {
            writeStatus(out, "404 Not Found", "Content-Length: 0")
            return
        }

        val total = target.size
        val range = if (total > 0 && rangeHeader != null) parseByteRange(rangeHeader, total) else null
        if (total > 0 && rangeHeader != null && range == null) {
            writeStatus(out, "416 Range Not Satisfiable", "Content-Range: bytes */$total", "Content-Length: 0")
            return
        }

        val start = range?.first ?: 0L
        val length = when {
            range != null -> range.last - range.first + 1
            total > 0 -> total
            else -> -1L
        }
        val headers = buildList {
            add("Content-Type: ${target.mime}")
            add("Accept-Ranges: bytes")
            if (range != null) add("Content-Range: bytes ${range.first}-${range.last}/$total")
            if (length >= 0) add("Content-Length: $length")
            add("Connection: close")
        }
        writeStatus(out, if (range != null) "206 Partial Content" else "200 OK", *headers.toTypedArray())
        if (method == "HEAD") return

        Remotes.open(target.conn).use { fs ->
            fs.readAt(target.path, start).use { stream ->
                val buf = ByteArray(1 shl 16)
                var remaining = length
                while (remaining != 0L) {
                    val want = if (remaining < 0) buf.size else minOf(buf.size.toLong(), remaining).toInt()
                    val n = stream.read(buf, 0, want)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    lastActivity.set(System.currentTimeMillis())
                    if (remaining > 0) remaining -= n
                }
                out.flush()
            }
        }
    }

    private fun writeStatus(out: OutputStream, status: String, vararg headers: String) {
        val sb = StringBuilder("HTTP/1.1 ").append(status).append("\r\n")
        for (h in headers) sb.append(h).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(64)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (baos.size() == 0) null else baos.toString("US-ASCII")
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.US_ASCII)
            }
            if (baos.size() < 4096) baos.write(b)
            prev = b
        }
    }

    /** Parses a single HTTP `Range: bytes=...` header against [totalSize]; returns null if invalid or unsatisfiable. */
    internal fun parseByteRange(header: String?, totalSize: Long): LongRange? {
        if (header == null || totalSize <= 0) return null
        val spec = header.trim()
        if (!spec.startsWith("bytes=", ignoreCase = true)) return null
        val firstRange = spec.substring(6).substringBefore(',').trim()
        val dash = firstRange.indexOf('-')
        if (dash < 0) return null
        val a = firstRange.substring(0, dash).trim()
        val b = firstRange.substring(dash + 1).trim()
        return if (a.isEmpty()) {
            val suffix = b.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val start = (totalSize - suffix).coerceAtLeast(0L)
            start until totalSize
        } else {
            val start = a.toLongOrNull()?.takeIf { it in 0 until totalSize } ?: return null
            val end = if (b.isEmpty()) totalSize - 1 else b.toLongOrNull()?.coerceAtMost(totalSize - 1) ?: return null
            if (end < start) null else start..end
        }
    }
}
