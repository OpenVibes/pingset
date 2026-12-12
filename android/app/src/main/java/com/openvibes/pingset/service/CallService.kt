package com.openvibes.pingset.service

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.openvibes.pingset.MainActivity
import com.openvibes.pingset.PingsetApp
import com.openvibes.pingset.R
import kotlinx.coroutines.launch

/** Foreground service (phoneCall | microphone | camera) that keeps a call alive when the app is in the background. */
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Channels.create(this)
        val video = intent?.getBooleanExtra(EXTRA_VIDEO, false) == true
        val store = (application as PingsetApp).store
        val open = PendingIntent.getActivity(
            this, 50, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hang = PendingIntent.getService(
            this, 51, Intent(this, CallService::class.java).setAction(ACTION_HANGUP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (intent?.action == ACTION_HANGUP) {
            store.scope.launch { store.hangUp() }
            return START_NOT_STICKY
        }
        val name = store.callManager.state.value.call?.let { c -> c.chatName.ifBlank { c.callerName } } ?: "Pingset call"
        val n = NotificationCompat.Builder(this, Channels.ONGOING_CALL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setContentText(if (video) "Video call in progress" else "Voice call in progress")
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(Person.Builder().setName(name).build(), hang))
            .setColor(0xFF14B8A6.toInt())
            .build()

        val mic = granted(Manifest.permission.RECORD_AUDIO)
        val cam = granted(Manifest.permission.CAMERA) && video
        val attempts = buildList {
            var t = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            if (mic) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (cam) t = t or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            add(t)
            var t2 = 0
            if (mic) t2 = t2 or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (cam) t2 = t2 or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (t2 != 0) add(t2)
        }
        var started = false
        for (type in attempts) {
            try {
                startForeground(Channels.CALL_SERVICE_ID, n, type)
                started = true
                break
            } catch (_: Exception) {
            }
        }
        if (!started) stopSelf()
        return START_NOT_STICKY
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val EXTRA_VIDEO = "video"
        const val ACTION_HANGUP = "com.openvibes.pingset.HANGUP"

        fun start(ctx: Context, video: Boolean) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, CallService::class.java).putExtra(EXTRA_VIDEO, video))
            } catch (_: Exception) {
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CallService::class.java))
        }
    }
}
