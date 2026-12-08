package dev.raka.nfile.ops

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.raka.nfile.Fmt
import dev.raka.nfile.MainActivity
import dev.raka.nfile.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the process alive while [Ops] has work and mirrors progress into a notification. */
class OpService : Service() {
    private val scope = MainScope()
    private var job: Job? = null
    private var lastStartId = 0
    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "File operations", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val id = intent?.getLongExtra(EXTRA_ID, -1) ?: -1
        when (intent?.action) {
            ACTION_PAUSE -> Ops.togglePause(id)
            ACTION_CANCEL -> Ops.cancel(id)
        }
        // Must be called on every start, even if the work already finished.
        startForeground(NOTIF_ID, build(Ops.status.value.firstOrNull(), null), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (job == null) job = scope.launch {
            Ops.status.combine(Ops.conflict) { s, c -> s to c }.collect { (list, conflict) ->
                if (list.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStartId)
                } else {
                    nm.notify(NOTIF_ID, build(list.first(), conflict))
                }
            }
        }
        return START_NOT_STICKY
    }

    // Android 15+: dataSync services get ~6 h per day.
    override fun onTimeout(startId: Int, fgsType: Int) {
        Ops.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun build(s: OpStatus?, conflict: Conflict?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ops)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(s?.title ?: "File operations")
        if (s == null) return b.build()
        val text = when {
            conflict != null -> "Needs a decision: ${conflict.name} already exists"
            s.queued -> "Queued"
            s.paused -> "Paused"
            s.bytes -> "${Fmt.size(s.done)} / ${Fmt.size(s.total)} · ${Fmt.size(s.speed)}/s"
            else -> "${s.done} / ${s.total} · ${s.current}"
        }
        b.setContentText(text).setProgress(1000, (s.fraction * 1000).toInt(), s.total <= 0)
        if (s.pausable) b.addAction(Notification.Action.Builder(null, if (s.paused) "Resume" else "Pause", action(ACTION_PAUSE, s.id)).build())
        return b.addAction(Notification.Action.Builder(null, "Cancel", action(ACTION_CANCEL, s.id)).build()).build()
    }

    private fun action(name: String, id: Long) = PendingIntent.getService(
        this, name.hashCode(),
        Intent(this, OpService::class.java).setAction(name).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val CHANNEL = "ops"
        const val NOTIF_ID = 1
        const val EXTRA_ID = "id"
        const val ACTION_PAUSE = "pause"
        const val ACTION_CANCEL = "cancel"
    }
}
