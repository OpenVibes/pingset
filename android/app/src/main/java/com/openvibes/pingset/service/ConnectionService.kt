package com.openvibes.pingset.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.openvibes.pingset.MainActivity
import com.openvibes.pingset.PingsetApp
import com.openvibes.pingset.R
import com.openvibes.pingset.data.ApiException
import com.openvibes.pingset.data.Phase
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.WsStatus
import com.openvibes.pingset.data.watchFeed
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * "Stay connected": a foreground service that keeps the process (and its WebSocket) alive. While the socket
 * is down it reads the feed every 15 seconds, and it catches up from the feed once after every reconnect.
 */
class ConnectionService : Service() {
    private var job: Job? = null
    private var feedJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = (application as PingsetApp).store
        Channels.create(this)
        try {
            startForeground(
                Channels.CONNECTION_ID, build(store, WsStatus.Connecting),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        feedJob?.cancel()
        val feedSync = (application as PingsetApp).feedSync
        feedJob = store.scope.launch {
            watchFeed(store.ws.status.map { it == WsStatus.Open }) {
                try {
                    feedSync.run()
                } catch (_: ApiException) {
                    // Server unreachable too: the next check tries again.
                }
            }
        }
        job?.cancel()
        job = store.scope.launch {
            combine(store.ws.status, store.prefsStore.prefs, store.phase, store.me) { s, p, ph, _ -> Triple(s, p.stayConnected && store.mayChat, ph) }.collect { (status, stay, phase) ->
                if (!stay || phase != Phase.SignedIn) {
                    stopSelf()
                } else {
                    val url = store.tokens.serverUrl()
                    val t = store.tokens.load()
                    if (status == WsStatus.Closed && url != null && t != null) store.ws.connect(url, t)
                    getSystemService(android.app.NotificationManager::class.java).notify(Channels.CONNECTION_ID, build(store, status))
                }
            }
        }
        return START_STICKY
    }

    private fun build(store: PingsetStore, status: WsStatus): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when (status) {
            WsStatus.Open -> "Connected — messages and calls will arrive"
            WsStatus.Connecting -> "Connecting…"
            WsStatus.Closed -> "Offline — retrying"
        }
        return NotificationCompat.Builder(this, Channels.CONNECTION)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Pingset")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        running = false
        job?.cancel()
        feedJob?.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile var running = false
            private set

        /** Starts or stops the service to match the "Stay connected" switch and the sign-in state. */
        fun sync(ctx: Context, enabled: Boolean) {
            val i = Intent(ctx, ConnectionService::class.java)
            if (enabled) {
                try {
                    ContextCompat.startForegroundService(ctx, i)
                } catch (_: Exception) {
                    // Not allowed from the background right now; the next app start retries.
                }
            } else {
                ctx.stopService(i)
            }
        }
    }
}
