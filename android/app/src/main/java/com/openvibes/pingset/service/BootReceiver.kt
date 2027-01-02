package com.openvibes.pingset.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.openvibes.pingset.PingsetApp
import com.openvibes.pingset.data.Phase

/** Restarts "Stay connected" after a reboot or an app update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = (context.applicationContext as PingsetApp).store
        if (store.phase.value == Phase.SignedIn && store.mayChat && store.prefsStore.prefs.value.stayConnected) {
            ConnectionService.sync(context, true)
        }
    }
}
