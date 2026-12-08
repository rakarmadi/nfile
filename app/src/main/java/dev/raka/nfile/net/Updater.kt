package dev.raka.nfile.net

import android.content.Context
import android.content.pm.PackageManager
import dev.raka.nfile.fs.deleteTreeNoFollow
import dev.raka.nfile.fs.safeChild
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app updater backed by GitHub Releases (`rakarmadi/nfile`).
 * Verifies HTTPS transport, SHA-256 digest (from GitHub asset metadata or `.sha256` sidecar),
 * package name, and signing certificate match before handing the APK to the system installer.
 */
object Updater {
    private const val RELEASES_URL = "https://api.github.com/repos/rakarmadi/nfile/releases?per_page=10"
    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    data class Release(
        val version: String,
        val name: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val apkSize: Long,
        val expectedSha256: String?,
        val sha256Url: String?,
    )

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** Returns the newest release ahead of [currentVersion], or null when already up to date. */
    suspend fun check(currentVersion: String): Release? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(RELEASES_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "nFile/$currentVersion")
            .build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                throw IOException(
                    when (r.code) {
                        403, 429 -> "GitHub rate limit reached; try again later"
                        else -> "Update check failed (HTTP ${r.code})"
                    },
                )
            }
            parseLatestRelease(r.body.string(), currentVersion)
        }
    }

    /** Downloads [release] into app-private cache, verifies digest + signature, and returns the APK file. */
    suspend fun downloadAndVerify(
        ctx: Context,
        release: Release,
        onProgress: (done: Long, total: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val corCtx = currentCoroutineContext()
        val expectedSha = release.expectedSha256 ?: release.sha256Url?.let { fetchSha256(it, release.version) }
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { deleteTreeNoFollow(it) }
        val target = safeChild(dir, release.apkName)
        val part = File(dir, "${target.name}.part")

        val req = Request.Builder()
            .url(release.apkUrl)
            .header("User-Agent", "nFile")
            .build()
        val call = http.newCall(req)
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) throw IOException("Download failed (HTTP ${r.code})")
                if (!r.request.url.isHttps) throw IOException("Refused non-HTTPS download redirect")
                val body = r.body
                val total = body.contentLength().takeIf { it > 0 } ?: release.apkSize
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(1 shl 16)
                var done = 0L
                var lastReport = 0L
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        while (true) {
                            corCtx.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            if (done - lastReport >= 131_072L || (total > 0 && done >= total)) {
                                lastReport = done
                                withContext(Dispatchers.Main) { onProgress(done, total) }
                            }
                        }
                    }
                }
                if (done != lastReport) withContext(Dispatchers.Main) { onProgress(done, total) }
                val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                if (expectedSha != null && !actualSha.equals(expectedSha, ignoreCase = true)) {
                    throw IOException("Downloaded APK checksum mismatch")
                }
            }
            verifyApkMatchesInstalled(ctx, part)
            if (!part.renameTo(target)) throw IOException("Failed to stage update APK")
            target
        } catch (t: Throwable) {
            call.cancel()
            part.delete()
            if (t is CancellationException) throw t
            if (t is IOException) throw t
            throw IOException(t.message ?: "Update download failed", t)
        }
    }

    private fun fetchSha256(url: String, version: String): String? = runCatching {
        if (!isTrustedGitHubHttpsUrl(url)) return null
        val req = Request.Builder().url(url).header("User-Agent", "nFile/$version").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful || !r.request.url.isHttps) return null
            parseSha256Sidecar(r.body.string())
        }
    }.getOrNull()

    private fun verifyApkMatchesInstalled(ctx: Context, apk: File) {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val pkg = pm.getPackageArchiveInfo(apk.path, flags) ?: throw IOException("Downloaded file is not a valid APK")
        if (pkg.packageName != ctx.packageName) {
            throw IOException("Package name mismatch (${pkg.packageName})")
        }
        val installed = pm.getPackageInfo(ctx.packageName, flags)
        val downloadedSigners = pkg.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        val installedSigners = installed.signingInfo?.apkContentsSigners?.toSet().orEmpty()
        if (downloadedSigners.isEmpty() || downloadedSigners != installedSigners) {
            throw IOException("APK signing certificate does not match installed nFile")
        }
    }

    internal fun isTrustedGitHubHttpsUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps) return false
        val host = parsed.host.lowercase()
        return host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com")
    }

    internal fun parseSha256Sidecar(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { HEX64.matches(it) }?.lowercase()

    @Suppress("UNCHECKED_CAST")
    internal fun parseLatestRelease(json: String, currentVersion: String): Release? {
        val arr = Json.parse(json) as? List<*> ?: return null
        var best: Release? = null
        for (item in arr) {
            val o = item as? Map<String, Any?> ?: continue
            if (o["draft"] == true) continue
            val tag = (o["tag_name"] as? String)?.trim().orEmpty()
            if (tag.isEmpty()) continue
            val version = tag.removePrefix("v").removePrefix("V")
            if (compareVersions(version, currentVersion) <= 0) continue

            val assets = o["assets"] as? List<*> ?: continue
            var apkUrl: String? = null
            var apkName: String? = null
            var apkSize = 0L
            var digest: String? = null
            var shaUrl: String? = null
            for (assetItem in assets) {
                val a = assetItem as? Map<String, Any?> ?: continue
                val name = (a["name"] as? String)?.trim().orEmpty()
                val url = (a["browser_download_url"] as? String)?.trim().orEmpty()
                if (!isTrustedGitHubHttpsUrl(url)) continue
                if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                    apkUrl = url
                    apkName = safeRemoteName(name) ?: "nfile-$version.apk"
                    apkSize = (a["size"] as? Number)?.toLong() ?: 0L
                    val rawDigest = (a["digest"] as? String)?.trim().orEmpty()
                    if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                        digest = rawDigest.substringAfter(':').takeIf { HEX64.matches(it) }?.lowercase()
                    }
                } else if (name.endsWith(".apk.sha256", ignoreCase = true) && shaUrl == null) {
                    shaUrl = url
                }
            }
            if (apkUrl == null || apkName == null) continue
            val candidate = Release(
                version = version,
                name = (o["name"] as? String)?.trim().orEmpty().ifEmpty { "nFile $version" },
                notes = (o["body"] as? String)?.trim().orEmpty(),
                apkUrl = apkUrl,
                apkName = apkName,
                apkSize = apkSize,
                expectedSha256 = digest,
                sha256Url = shaUrl,
            )
            if (best == null || compareVersions(candidate.version, best.version) > 0) best = candidate
        }
        return best
    }

    /** Minimal pure-Kotlin JSON parser so release parsing works identically in JVM unit tests and on Android. */
    private object Json {
        fun parse(s: String): Any? {
            var i = 0
            fun ws() { while (i < s.length && s[i] <= ' ') i++ }
            fun str(): String {
                i++ // opening "
                val sb = StringBuilder()
                while (i < s.length) {
                    val c = s[i++]
                    if (c == '"') return sb.toString()
                    if (c == '\\' && i < s.length) {
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> if (i + 4 <= s.length) {
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> sb.append(e)
                        }
                    } else {
                        sb.append(c)
                    }
                }
                throw IOException("Unterminated JSON string")
            }
            fun value(): Any? {
                ws()
                if (i >= s.length) throw IOException("Unexpected end of JSON")
                return when (s[i]) {
                    '"' -> str()
                    '[' -> {
                        i++
                        val list = ArrayList<Any?>()
                        ws()
                        if (i < s.length && s[i] == ']') { i++; return list }
                        while (true) {
                            list += value()
                            ws()
                            if (i < s.length && s[i] == ',') { i++; continue }
                            if (i < s.length && s[i] == ']') { i++; return list }
                            throw IOException("Expected ',' or ']' in JSON array")
                        }
                    }
                    '{' -> {
                        i++
                        val map = LinkedHashMap<String, Any?>()
                        ws()
                        if (i < s.length && s[i] == '}') { i++; return map }
                        while (true) {
                            ws()
                            val k = str()
                            ws()
                            if (i >= s.length || s[i++] != ':') throw IOException("Expected ':' in JSON object")
                            map[k] = value()
                            ws()
                            if (i < s.length && s[i] == ',') { i++; continue }
                            if (i < s.length && s[i] == '}') { i++; return map }
                            throw IOException("Expected ',' or '}' in JSON object")
                        }
                    }
                    't' -> { i += 4; true }
                    'f' -> { i += 5; false }
                    'n' -> { i += 4; null }
                    else -> {
                        val start = i
                        while (i < s.length && s[i] in "-0123456789.eE+") i++
                        val num = s.substring(start, i)
                        num.toLongOrNull() ?: num.toDoubleOrNull() ?: throw IOException("Invalid JSON number: $num")
                    }
                }
            }
            return value()
        }
    }

    /** SemVer-aware comparison supporting optional `v` prefix and `-beta`/`-rc.1` pre-release suffixes. */
    internal fun compareVersions(a: String, b: String): Int {
        fun split(v: String): Pair<List<Int>, String?> {
            val clean = v.trim().removePrefix("v").removePrefix("V")
            val dash = clean.indexOf('-')
            val coreStr = if (dash < 0) clean else clean.substring(0, dash)
            val pre = if (dash < 0) null else clean.substring(dash + 1).takeIf { it.isNotEmpty() }
            val core = coreStr.split('.').map { it.toIntOrNull() ?: 0 }
            return core to pre
        }
        val (ca, pa) = split(a)
        val (cb, pb) = split(b)
        val len = maxOf(ca.size, cb.size)
        for (i in 0 until len) {
            val d = ca.getOrElse(i) { 0 }.compareTo(cb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        if (pa == pb) return 0
        if (pa == null) return 1
        if (pb == null) return -1
        val ta = pa.split('.')
        val tb = pb.split('.')
        val plen = maxOf(ta.size, tb.size)
        for (i in 0 until plen) {
            val sa = ta.getOrNull(i) ?: return -1
            val sb = tb.getOrNull(i) ?: return 1
            val na = sa.toIntOrNull()
            val nb = sb.toIntOrNull()
            val d = if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb, ignoreCase = true)
            if (d != 0) return d
        }
        return 0
    }
}
