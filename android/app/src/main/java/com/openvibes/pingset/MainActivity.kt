package com.openvibes.pingset

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.openvibes.pingset.data.Sso
import com.openvibes.pingset.service.FeedWorker
import com.openvibes.pingset.ui.PingsetRoot
import com.openvibes.pingset.ui.StartupIntent

class MainActivity : ComponentActivity() {
    private var startup by mutableStateOf<StartupIntent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Every Pingset theme is dark, so the system bar icons must be light whatever the phone's own mode is.
        // A bare enableEdgeToEdge() follows the system setting and draws dark icons on a light-mode phone.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val store = (application as PingsetApp).store
        if (Sso.isAnswer(intent)) {
            if (savedInstanceState == null) store.backFromBrowser(Sso.answer(this, intent))
        } else startup = readIntent(intent)
        setContent {
            PingsetRoot(
                store = store,
                startup = startup,
                onStartupConsumed = { startup = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (Sso.isAnswer(intent)) (application as PingsetApp).store.backFromBrowser(Sso.answer(this, intent))
        else startup = readIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // An incoming call should light the screen even when locked.
        val store = (application as PingsetApp).store
        val ringing = store.incomingCall.value != null || store.callManager.state.value.call != null
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(ringing)
            setTurnScreenOn(ringing)
        }
    }

    private fun readIntent(i: Intent?): StartupIntent? {
        i ?: return null
        val debug = BuildConfig.DEBUG
        if (debug && i.getStringExtra("test_feed") != null) FeedWorker.runOnce(this)
        val s = StartupIntent(
            openChatId = i.getStringExtra(EXTRA_OPEN_CHAT),
            openTab = i.getStringExtra(EXTRA_OPEN_TAB),
            incomingCallId = i.getStringExtra(EXTRA_INCOMING),
            acceptCall = i.getBooleanExtra(EXTRA_ACCEPT, false),
            acceptVideo = i.getBooleanExtra(EXTRA_ACCEPT_VIDEO, false),
            testServer = if (debug) i.getStringExtra("test_server") else null,
            testEmail = if (debug) i.getStringExtra("test_email") else null,
            testPassword = if (debug) i.getStringExtra("test_password") else null,
            testOpen = if (debug) i.getStringExtra("test_open") else null,
            testTheme = if (debug) i.getStringExtra("test_theme") else null,
        )
        return if (s.isEmpty()) null else s
    }

    companion object {
        const val EXTRA_OPEN_CHAT = "open_chat"
        const val EXTRA_OPEN_TAB = "open_tab"
        const val EXTRA_INCOMING = "open_incoming"
        const val EXTRA_ACCEPT = "accept_call"
        const val EXTRA_ACCEPT_VIDEO = "accept_video"

        fun hasPermission(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
        val CALL_PERMISSIONS = arrayOf(Manifest.permission.RECORD_AUDIO)
    }
}
