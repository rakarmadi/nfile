package dev.raka.nfile.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Sessions per connection. Browsing reuses one cached session per server (serialized by a mutex);
 * transfers [open] their own, so a long copy never blocks or corrupts listing.
 */
object Remotes {
    lateinit var knownHosts: File
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }
    private val shared = ConcurrentHashMap<String, RemoteFs>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** New session; the caller closes it. Blocking. */
    fun open(c: Conn): RemoteFs = when (c.proto) {
        Proto.SMB -> SmbFs(c)
        Proto.SFTP -> SftpFs(c, knownHosts)
        Proto.FTP -> FtpFs(c, tls = false)
        Proto.FTPS -> FtpFs(c, tls = true)
        Proto.WEBDAV -> DavFs(c, http)
        Proto.S3 -> S3Fs(c, http)
    }

    /** Runs [block] on the cached session; a transport failure on a reused session retries once on a fresh one. */
    suspend fun <T> use(c: Conn, block: (RemoteFs) -> T): T = locks.getOrPut(c.id) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val cached = shared[c.id]
            if (cached != null) {
                try {
                    return@withContext block(cached)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NonRetryableIoException) {
                    throw e
                } catch (_: Exception) {
                    shared.remove(c.id)
                    runCatching { cached.close() }
                }
            }
            val fs = open(c)
            shared[c.id] = fs
            block(fs)
        }
    }

    /** Drops the cached session (connection edited or deleted). */
    fun forget(id: String) {
        shared.remove(id)?.let { runCatching { it.close() } }
    }
}
