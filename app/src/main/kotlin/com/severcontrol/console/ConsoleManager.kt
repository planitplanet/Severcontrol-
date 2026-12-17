package com.severcontrol.console

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.severcontrol.MainActivity
import com.severcontrol.R
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** Process-wide owner of console sessions, so they outlive the activity and the ViewModel. */
object ConsoleManager {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val term = MutableStateFlow<TerminalSession?>(null)
    val vnc = MutableStateFlow<VncSession?>(null)
    val title = MutableStateFlow("")
    val active = combine(term, vnc) { t, v -> (if (t != null) 1 else 0) + (if (v != null) 1 else 0) }

    fun closeAll() { term.value?.close(); vnc.value?.close(); term.value = null; vnc.value = null; title.value = "" }
}

/** Foreground service that keeps the process (and so the open console websocket) alive in the background. */
class ConsoleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    companion object {
        private const val CHANNEL = "console"; private const val ID = 42; private const val STOP = "com.severcontrol.STOP_CONSOLE"
        fun start(ctx: Context) { ctx.startForegroundService(Intent(ctx, ConsoleService::class.java)) }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { ConsoleManager.closeAll(); stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Console sessions", NotificationManager.IMPORTANCE_LOW))
        startForeground(ID, notification("Console session open"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        scope.coroutineContext.cancelChildren()
        scope.launch {
            combine(ConsoleManager.active, ConsoleManager.title) { n, t -> n to t }.collect { (n, t) ->
                if (n == 0) { stopSelf() } else nm.notify(ID, notification(if (t.isBlank()) "Console session open" else t))
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ConsoleService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle("Severcontrol").setContentText(text)
            .setContentIntent(open).addAction(0, "Disconnect", stop).setOngoing(true).build()
    }

    override fun onDestroy() { scope.cancel() }
}
