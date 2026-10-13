package dev.raka.nfile.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Proto(val label: String, val defaultPort: Int) {
    SMB("SMB", 445), SFTP("SFTP", 22), FTP("FTP", 21), FTPS("FTPS", 21), WEBDAV("WebDAV", 443),
}

/**
 * One saved server. [root]: SMB share name; WebDAV base path; SFTP/FTP start folder ("" = server default).
 * [https] only matters for WebDAV.
 */
data class Conn(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val proto: Proto,
    val host: String,
    val port: Int = proto.defaultPort,
    val user: String = "",
    val password: String = "",
    val root: String = "",
    val https: Boolean = true,
) {
    val subtitle: String
        get() = "${proto.label} · " + (if (user.isNotEmpty()) "$user@" else "") + host +
            (if (port != proto.defaultPort) ":$port" else "") + (if (root.isNotEmpty()) "/" + root.trim('/') else "")
}

/** Saved connections in SharedPreferences; passwords AES-GCM encrypted with a non-exportable Keystore key. */
class ConnStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("net", Context.MODE_PRIVATE)

    fun load(): List<Conn> {
        val arr = JSONArray(sp.getString("conns", "[]"))
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.getJSONObject(i)
            runCatching {
                Conn(
                    id = o.getString("id"), name = o.getString("name"), proto = Proto.valueOf(o.getString("proto")),
                    host = o.getString("host"), port = o.getInt("port"), user = o.optString("user"),
                    password = o.optString("pw").takeIf { it.isNotEmpty() }?.let(::decrypt) ?: "",
                    root = o.optString("root"), https = o.optBoolean("https", true),
                )
            }.getOrNull()
        }
    }

    fun save(list: List<Conn>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().put("id", c.id).put("name", c.name).put("proto", c.proto.name).put("host", c.host)
                    .put("port", c.port).put("user", c.user).put("pw", if (c.password.isEmpty()) "" else encrypt(c.password))
                    .put("root", c.root).put("https", c.https),
            )
        }
        sp.edit().putString("conns", arr.toString()).apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }

    private companion object {
        const val ALIAS = "nfile-creds"
    }
}
