package dev.raka.nfile.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import dev.raka.nfile.MainActivity
import dev.raka.nfile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.DataConnectionConfigurationFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.ClearTextPasswordEncryptor
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.ConcurrentLoginPermission
import org.apache.ftpserver.usermanager.impl.WritePermission
import java.io.IOException
import java.net.Inet4Address
import java.security.SecureRandom

/**
 * "FTP server": the phone serves its internal storage to PCs on the same Wi-Fi (Apache FtpServer).
 * Plain FTP, so one random Keystore-encrypted password per install and only while this foreground service runs.
 */
class FtpServerService : Service() {
    data class Running(val url: String, val user: String, val password: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var server: FtpServer? = null
    private var startJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "FTP server", NotificationManager.IMPORTANCE_LOW))
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Always satisfy startForegroundService contract before deciding to stop.
        startForeground(NOTIF_ID, notification("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val root = intent?.getStringExtra(EXTRA_ROOT)
        if (root == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (server == null && startJob?.isActive != true) {
            startJob = scope.launch {
                val r = runCatching { start(root) }
                r.onSuccess { running ->
                    nm.notify(NOTIF_ID, notification("${running.url} · Open nFile to view credentials"))
                }.onFailure {
                    _state.value = null
                    error.value = it.message ?: "Failed to start server"
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(startId)
                }
            }
        } else {
            _state.value?.let { nm.notify(NOTIF_ID, notification("${it.url} · Open nFile to view credentials")) }
        }
        return START_NOT_STICKY
    }

    private fun start(root: String): Running {
        val bindIp = wifiIpv4() ?: throw IOException("Connect to Wi-Fi before starting the FTP server")
        val password = password(this)
        val user = BaseUser().apply {
            name = USER
            this.password = password
            homeDirectory = root
            authorities = listOf(WritePermission(), ConcurrentLoginPermission(10, 10))
        }
        val users = PropertiesUserManagerFactory().apply { passwordEncryptor = ClearTextPasswordEncryptor() }.createUserManager()
        users.save(user)
        val listener = ListenerFactory().apply {
            serverAddress = bindIp
            port = PORT
            dataConnectionConfiguration = DataConnectionConfigurationFactory().apply {
                passivePorts = "$PORT_PASV_FROM-$PORT_PASV_TO"
                passiveAddress = bindIp
                isActiveIpCheck = true
            }.createDataConnectionConfiguration()
        }.createListener()
        val s = FtpServerFactory().apply {
            addListener("default", listener)
            userManager = users
        }.createServer()
        s.start()
        server = s
        error.value = null
        val running = Running("ftp://$bindIp:$PORT", USER, password)
        _state.value = running
        return running
    }

    /** Active Wi-Fi IPv4 address so FTP never binds to cellular or VPN-only interfaces. */
    private fun wifiIpv4(): String? {
        val cm = getSystemService(ConnectivityManager::class.java)
        val net = cm.activeNetwork?.takeIf {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: return null
        return cm.getLinkProperties(net)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, FtpServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ops)
            .setContentTitle("FTP server active")
            .setContentText(text)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        startJob?.cancel()
        scope.cancel()
        runCatching { server?.stop() }
        server = null
        _state.value = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val PORT = 2121
        private const val PORT_PASV_FROM = 2122
        private const val PORT_PASV_TO = 2130
        const val USER = "nfile"
        private const val CHANNEL = "ftp"
        private const val NOTIF_ID = 2
        private const val EXTRA_ROOT = "root"
        private const val ACTION_STOP = "stop"

        private val _state = MutableStateFlow<Running?>(null)
        val state: StateFlow<Running?> = _state.asStateFlow()
        val error = MutableStateFlow<String?>(null)

        fun start(ctx: Context, root: String) {
            ctx.startForegroundService(Intent(ctx, FtpServerService::class.java).putExtra(EXTRA_ROOT, root))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, FtpServerService::class.java))
        }

        /** Generated once per install and stored encrypted with Android Keystore, so PC clients can remember it. */
        fun password(ctx: Context): String {
            val sp = ctx.getSharedPreferences("net", Context.MODE_PRIVATE)
            sp.getString("ftpPwEnc", null)?.let { enc ->
                runCatching { KeystoreCrypto.decrypt(enc) }.getOrNull()?.let { return it }
            }
            // Migrate any legacy plaintext password into Keystore-encrypted storage.
            val legacy = sp.getString("ftpPw", null)
            val pw = legacy ?: run {
                val chars = "abcdefghjkmnpqrstuvwxyz23456789"
                val rnd = SecureRandom()
                (1..10).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
            }
            runCatching { KeystoreCrypto.encrypt(pw) }.onSuccess { enc ->
                sp.edit().putString("ftpPwEnc", enc).remove("ftpPw").apply()
            }
            return pw
        }
    }
}
