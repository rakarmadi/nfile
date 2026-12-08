package dev.raka.nfile.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.raka.nfile.MainActivity
import dev.raka.nfile.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the loopback [StreamProxy] alive while an external video/audio player streams a network file
 * (SMB/SFTP/FTP/WebDAV) with nFile in the background. Auto-stops after 15 minutes of inactivity.
 */
class StreamService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var idleJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Media streaming", NotificationManager.IMPORTANCE_LOW))
        if (intent?.action == ACTION_STOP) {
            StreamProxy.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val label = intent?.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() } ?: "Network file"
        startForeground(NOTIF_ID, notification(label), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (idleJob?.isActive != true) {
            idleJob = scope.launch {
                while (isActive) {
                    delay(60_000L)
                    val idle = System.currentTimeMillis() - StreamProxy.lastActivityMs
                    if (!StreamProxy.isRunning || (StreamProxy.activeStreams == 0 && idle > IDLE_TIMEOUT_MS)) {
                        StreamProxy.stop()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        break
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(label: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ops)
            .setContentTitle("Streaming to player")
            .setContentText(label)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    override fun onDestroy() {
        idleJob?.cancel()
        scope.cancel()
        StreamProxy.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "stream"
        private const val NOTIF_ID = 3
        private const val EXTRA_LABEL = "label"
        private const val ACTION_STOP = "stop"
        private const val IDLE_TIMEOUT_MS = 15 * 60_000L

        fun start(ctx: Context, label: String) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, StreamService::class.java).putExtra(EXTRA_LABEL, label))
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }
    }
}
