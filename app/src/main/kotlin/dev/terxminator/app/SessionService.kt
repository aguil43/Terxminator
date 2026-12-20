package dev.terxminator.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/** Mantiene el proceso en primer plano mientras haya sesiones. No posee ninguna conexión. */
class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions get() = (application as TerxApp).sessions
    private val transfers get() = (application as TerxApp).transfers

    @OptIn(FlowPreview::class) // sample
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Sesiones de terminal", NotificationManager.IMPORTANCE_LOW),
        )
        showForeground(sessions.sessions.value.size)
        scope.launch {
            sessions.sessions.collect { if (it.isEmpty()) stopSelf() else showForeground(it.size) }
        }
        // Android descarta las notificaciones que se actualizan demasiado a menudo.
        scope.launch {
            transfers.transfers.sample(1_000).collect { showForeground(sessions.sessions.value.size) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showForeground(sessions.sessions.value.size)
        if (intent?.action == ACTION_CLOSE_ALL) sessions.closeAll()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun showForeground(count: Int) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(count), type)
    }

    private fun notification(count: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val closeAll = PendingIntent.getService(
            this, 1, Intent(this, SessionService::class.java).setAction(ACTION_CLOSE_ALL),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("Sesiones abiertas: $count")
            .setContentIntent(open)
            .addAction(0, "Cerrar todas", closeAll)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        val active = transfers.transfers.value.filterNot { it.finished }
        val running = active.firstNotNullOfOrNull { it.status as? Transfer.Status.Running }
        if (active.isNotEmpty()) {
            val idle = if (active.any { it.status is Transfer.Status.Conflict }) {
                "Una transferencia espera tu decisión: hay archivos que ya existen"
            } else {
                "Transferencia en cola"
            }
            val pending = if (active.size > 1) " (+${active.size - 1} más)" else ""
            builder.setContentText(
                (running?.let { "Transfiriendo ${it.file}${it.percent?.let { p -> " $p %" } ?: ""}" } ?: idle) + pending,
            )
            if (running != null) builder.setProgress(100, running.percent ?: 0, running.percent == null)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL = "sessions"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_CLOSE_ALL = "dev.terxminator.CLOSE_ALL"

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
    }
}
