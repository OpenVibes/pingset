package com.openvibes.pingset.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.openvibes.pingset.PingsetApp
import kotlinx.coroutines.launch

/** Handles notification actions: inline reply, mark as read, decline call. */
class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as PingsetApp
        val store = app.store
        val pending = goAsync()
        store.scope.launch {
            try {
                when (intent.action) {
                    ACTION_REPLY -> {
                        val chatId = intent.getStringExtra(EXTRA_CHAT) ?: return@launch
                        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString().orEmpty()
                        if (text.isNotBlank()) {
                            store.sendText(chatId, text, null)
                            app.notifier.appendReply(chatId, text.trim())
                        }
                    }
                    ACTION_READ -> {
                        val chatId = intent.getStringExtra(EXTRA_CHAT) ?: return@launch
                        store.markRead(chatId)
                        app.notifier.cancelChat(chatId)
                    }
                    ACTION_DECLINE -> {
                        val id = intent.getStringExtra(EXTRA_CALL) ?: return@launch
                        val call = store.incomingCall.value?.takeIf { it.id == id }
                        app.notifier.cancelRing()
                        if (call != null) store.declineIncoming(call) else runCatching { store.api?.declineCall(id) }
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "com.openvibes.pingset.REPLY"
        const val ACTION_READ = "com.openvibes.pingset.MARK_READ"
        const val ACTION_DECLINE = "com.openvibes.pingset.DECLINE_CALL"
        const val EXTRA_CHAT = "chat_id"
        const val EXTRA_CALL = "call_id"
        const val KEY_REPLY = "reply_text"
    }
}
