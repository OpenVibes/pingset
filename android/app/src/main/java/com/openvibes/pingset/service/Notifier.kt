package com.openvibes.pingset.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.openvibes.pingset.MainActivity
import com.openvibes.pingset.R
import com.openvibes.pingset.data.AgentStatus
import com.openvibes.pingset.data.CallInfo
import com.openvibes.pingset.data.Chat
import com.openvibes.pingset.data.Message
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.SeenFilter
import com.openvibes.pingset.data.User
import com.openvibes.pingset.data.WsEvent
import com.openvibes.pingset.data.previewText
import kotlinx.coroutines.launch

object Channels {
    const val MESSAGES = "messages"
    const val CALLS = "calls"
    const val CONNECTION = "connection"
    const val ONGOING_CALL = "ongoing_call"
    const val GROUP_KEY = "pingset_messages"
    const val SUMMARY_ID = 1
    const val CONNECTION_ID = 2
    const val CALL_SERVICE_ID = 3
    const val RING_ID = 4
    const val MISSED_ID = 5

    fun create(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "New messages"
                enableVibration(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CALLS, "Calls", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Rings when someone calls you"
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CONNECTION, "Stay connected", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Keeps Pingset connected so messages and calls arrive while the app is closed"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(ONGOING_CALL, "Call in progress", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        nm.createNotificationChannelGroup(NotificationChannelGroup(AgentChannels.GROUP_ID, AgentChannels.GROUP_NAME))
    }

    /** Makes (or renames) the agent's own channel, so each agent can be muted or set silent in Android settings. */
    fun agent(ctx: Context, agentId: String, displayName: String): String {
        val id = AgentChannels.id(agentId)
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(id, AgentChannels.name(displayName), NotificationManager.IMPORTANCE_HIGH).apply {
                group = AgentChannels.GROUP_ID
                description = "Messages and questions from this agent"
                enableVibration(true)
            }
        )
        return id
    }
}

/**
 * Turns server events into notifications while the app is not looking at them. Events come from the
 * live connection and from the feed (the 15-minute check, or Stay connected while its socket is down);
 * [seen] keeps them from showing twice.
 */
class Notifier(private val ctx: Context, private val store: PingsetStore) {
    private val nm = NotificationManagerCompat.from(ctx)
    private val history = HashMap<String, MutableList<Triple<String, String, Long>>>() // chatId → (sender, text, time)
    private val seenPrefs = ctx.getSharedPreferences("pingset_seen", Context.MODE_PRIVATE)
    private val seen = SeenFilter().apply { load(seenPrefs.getString(KEY_SEEN, null)) }
    private var savedSeen = seen.save()

    fun start() {
        Channels.create(ctx)
        store.scope.launch { store.serverEvents.collect { show(it, fromFeed = false) } }
        store.scope.launch { store.agents.collect { list -> list.forEach { Channels.agent(ctx, it.id, it.displayName) } } }
        store.scope.launch {
            store.openChatId.collect { id -> if (id != null && store.inForeground.value) cancelChat(id) }
        }
        store.scope.launch {
            store.inForeground.collect { fg -> if (fg) store.openChatId.value?.let { cancelChat(it) } }
        }
    }

    private fun canPost() =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Must run on the main thread (the store's scope), like the live connection's events. */
    fun show(e: WsEvent, fromFeed: Boolean) {
        if (store.me.value == null) return
        val tracked = e is WsEvent.MessageNew || e is WsEvent.CallRing || e is WsEvent.AgentStatusChanged
        val first = seen.firstSight(e, fromFeed)
        if (tracked) saveSeen()
        when (e) {
            is WsEvent.MessageNew -> if (first) onMessage(e.message)
            is WsEvent.ChatRead -> if (e.userId == store.me.value?.id) cancelChat(e.chatId)
            is WsEvent.CallRing -> if (first) {
                if (fromFeed) store.offerIncoming(e.call)
                onRing(e.call)
            }
            is WsEvent.CallUpdate -> onCallUpdate(e.call)
            is WsEvent.AgentStatusChanged -> if (first) onNeedsYou(e.userId, e.status, fromFeed) else if (e.status.state != "needs_you") cancelNeedsYou(e.userId)
            else -> {}
        }
    }

    private fun saveSeen() {
        val now = seen.save()
        if (now == savedSeen) return
        savedSeen = now
        seenPrefs.edit().putString(KEY_SEEN, now).apply()
    }

    /** Chats were switched off: nothing of them stays on the phone's screen. What was shown is still remembered. */
    fun quiet() {
        history.clear()
        needsYouChats.clear()
        nm.cancelAll()
    }

    /** Forget everything shown (sign-out). */
    fun reset() {
        seen.clear()
        savedSeen = ""
        seenPrefs.edit().remove(KEY_SEEN).apply()
        history.clear()
        nm.cancelAll()
    }

    // ---------------------------------------------------------------- messages

    private fun onMessage(m: Message) {
        val me = store.me.value ?: return
        if (m.senderId == me.id || m.kind == "system") return
        val prefs = store.prefsStore.prefs.value
        if (!prefs.notifyMessages || !canPost()) return
        if (store.inForeground.value && store.openChatId.value == m.chatId) return
        val chat = store.chatById(m.chatId)
        if (chat?.muted == true) return
        val text = if (prefs.notifyPreview) previewText(m) else "New message"
        val list = history.getOrPut(m.chatId) { mutableListOf() }
        list.add(Triple(m.senderName, text, System.currentTimeMillis()))
        while (list.size > 8) list.removeAt(0)
        val agent = agentFor(m.senderId, chat)
        postChat(m.chatId, chat, agent?.let { Channels.agent(ctx, it.id, it.displayName) } ?: Channels.MESSAGES)
    }

    /** The agent behind [userId], from the agent list or the chat's member list; null for people. */
    private fun agentFor(userId: String, chat: Chat?): User? =
        store.agents.value.firstOrNull { it.id == userId }
            ?: chat?.members?.firstOrNull { it.userId == userId && it.isAgent }?.let { User(id = it.userId, displayName = it.displayName, kind = "agent") }

    private fun postChat(chatId: String, chat: Chat?, channel: String = Channels.MESSAGES) {
        val list = history[chatId] ?: return
        val title = chat?.name?.ifBlank { null } ?: list.lastOrNull()?.first ?: "Pingset"
        val isGroup = chat?.isGroup == true
        val meP = Person.Builder().setName("You").build()
        val style = NotificationCompat.MessagingStyle(meP).also { s ->
            if (isGroup) { s.isGroupConversation = true; s.conversationTitle = title }
            list.forEach { (sender, text, time) ->
                s.addMessage(text, time, Person.Builder().setName(sender.ifBlank { title }).setKey(sender).build())
            }
        }
        val open = PendingIntent.getActivity(
            ctx, chatId.hashCode(),
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_CHAT, chatId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val readIntent = PendingIntent.getBroadcast(
            ctx, chatId.hashCode() + 1,
            Intent(ctx, NotificationReceiver::class.java).setAction(NotificationReceiver.ACTION_READ).putExtra(NotificationReceiver.EXTRA_CHAT, chatId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            .setContentTitle(title)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setGroup(Channels.GROUP_KEY)
            .setColor(0xFF14B8A6.toInt())
            .addAction(replyAction(chatId))
            .addAction(NotificationCompat.Action.Builder(R.drawable.ic_notification, "Mark as read", readIntent).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).build())
            .build()
        val summary = NotificationCompat.Builder(ctx, Channels.MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Pingset")
            .setGroup(Channels.GROUP_KEY)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setColor(0xFF14B8A6.toInt())
            .build()
        try {
            nm.notify(chatId.hashCode(), n)
            nm.notify(Channels.SUMMARY_ID, summary)
        } catch (_: SecurityException) {
        }
    }

    private fun replyAction(chatId: String): NotificationCompat.Action {
        val replyInput = RemoteInput.Builder(NotificationReceiver.KEY_REPLY).setLabel("Reply").build()
        val replyIntent = PendingIntent.getBroadcast(
            ctx, chatId.hashCode(),
            Intent(ctx, NotificationReceiver::class.java).setAction(NotificationReceiver.ACTION_REPLY).putExtra(NotificationReceiver.EXTRA_CHAT, chatId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(R.drawable.ic_notification, "Reply", replyIntent).addRemoteInput(replyInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setAllowGeneratedReplies(true).build()
    }

    /** Called after an inline reply so the notification shows what was sent. */
    fun appendReply(chatId: String, text: String) {
        needsYouChats.entries.filter { it.value == chatId }.forEach { cancelNeedsYou(it.key) }
        val list = history[chatId] ?: return
        list.add(Triple("You", text, System.currentTimeMillis()))
        postChat(chatId, store.chatById(chatId))
        // Quietly settle the notification so the spinner goes away.
        store.scope.launch { kotlinx.coroutines.delay(1500); cancelChat(chatId) }
    }

    fun cancelChat(chatId: String) {
        history.remove(chatId)
        nm.cancel(chatId.hashCode())
        if (history.isEmpty()) nm.cancel(Channels.SUMMARY_ID)
    }

    // ---------------------------------------------------------------- agents

    private val needsYouChats = HashMap<String, String?>() // agentId → chat the question is in

    private fun onNeedsYou(agentId: String, status: AgentStatus, fromFeed: Boolean) {
        if (!store.prefsStore.prefs.value.notifyMessages || !canPost()) return
        // The live connection tells every member of the agent's chats; only people it allows get asked (the feed already checks).
        if (!fromFeed && store.agents.value.none { it.id == agentId }) return
        val chatId = status.chatId ?: store.directChatWith(agentId)?.id
        if (chatId != null && store.inForeground.value && store.openChatId.value == chatId) return
        val chat = chatId?.let { store.chatById(it) }
        val name = agentFor(agentId, chat)?.displayName ?: chat?.members?.firstOrNull { it.userId == agentId }?.displayName ?: "Agent"
        val open = PendingIntent.getActivity(
            ctx, notifyIdFor(agentId),
            Intent(ctx, MainActivity::class.java).apply {
                if (chatId != null) putExtra(MainActivity.EXTRA_OPEN_CHAT, chatId) else putExtra(MainActivity.EXTRA_OPEN_TAB, "agents")
            }.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(ctx, Channels.agent(ctx, agentId, name))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(AgentChannels.needsYouTitle(name))
            .setContentText(status.line.ifBlank { "Waiting for your answer" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(status.line.ifBlank { "Waiting for your answer" }))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setColor(0xFF14B8A6.toInt())
        if (chatId != null) b.addAction(replyAction(chatId))
        needsYouChats[agentId] = chatId
        try {
            nm.notify(notifyIdFor(agentId), b.build())
        } catch (_: SecurityException) {
        }
    }

    private fun cancelNeedsYou(agentId: String) {
        needsYouChats.remove(agentId)
        nm.cancel(notifyIdFor(agentId))
    }

    private fun notifyIdFor(agentId: String) = "needs_you:$agentId".hashCode()

    // ---------------------------------------------------------------- calls

    private fun onRing(call: CallInfo) {
        if (!store.prefsStore.prefs.value.notifyCalls || !canPost()) return
        if (store.incomingCall.value?.id != call.id) return
        val person = Person.Builder().setName(call.callerName.ifBlank { "Someone" }).setImportant(true).build()
        val act = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_INCOMING, call.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val full = PendingIntent.getActivity(ctx, 40, act, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val answer = PendingIntent.getActivity(
            ctx, 41,
            Intent(act).putExtra(MainActivity.EXTRA_ACCEPT, true).putExtra(MainActivity.EXTRA_ACCEPT_VIDEO, call.isVideo),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val decline = PendingIntent.getBroadcast(
            ctx, 42,
            Intent(ctx, NotificationReceiver::class.java).setAction(NotificationReceiver.ACTION_DECLINE).putExtra(NotificationReceiver.EXTRA_CALL, call.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, Channels.CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(call.callerName)
            .setContentText(if (call.isVideo) "Incoming video call" else "Incoming voice call")
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(person, decline, answer))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .setTimeoutAfter(45_000)
            .setColor(0xFF14B8A6.toInt())
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        try {
            nm.notify(Channels.RING_ID, n)
        } catch (_: SecurityException) {
        }
    }

    private fun onCallUpdate(call: CallInfo) {
        if (call.status != "ringing") nm.cancel(Channels.RING_ID)
        val me = store.me.value?.id
        if (call.status == "missed" && call.callerId != me && !call.participants.contains(me) && canPost() && store.prefsStore.prefs.value.notifyCalls) {
            val open = PendingIntent.getActivity(
                ctx, 43, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TAB, "calls"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(ctx, Channels.MESSAGES)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Missed ${if (call.isVideo) "video" else "voice"} call")
                .setContentText(call.callerName)
                .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setColor(0xFF14B8A6.toInt())
                .build()
            try {
                nm.notify(Channels.MISSED_ID, n)
            } catch (_: SecurityException) {
            }
        }
    }

    fun cancelRing() = nm.cancel(Channels.RING_ID)

    private companion object {
        const val KEY_SEEN = "seen"
    }
}
