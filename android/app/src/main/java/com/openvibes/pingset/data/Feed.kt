package com.openvibes.pingset.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** CONTRACT §11 feed: what happened while the live connection was down. */
@Serializable
data class FeedPage(
    val seq: Long = 0,
    val events: List<FeedEvent> = emptyList(),
    val more: Boolean = false,
)

@Serializable
data class FeedEvent(
    val seq: Long = 0,
    val at: String = "",
    val type: String = "",
    @SerialName("chat_id") val chatId: String? = null,
    val message: Message? = null,
    val call: CallInfo? = null,
    val agent: FeedAgent? = null,
)

@Serializable
data class FeedAgent(
    @SerialName("user_id") val userId: String = "",
    val state: String = "",
    val line: String = "",
    @SerialName("chat_id") val chatId: String? = null,
)

/** A feed event as the live connection would have sent it, so both go through the same notifier code. */
fun FeedEvent.toWsEvent(): WsEvent? = when (type) {
    "message" -> message?.let { WsEvent.MessageNew(it) }
    "call" -> call?.takeIf { it.status == "ringing" }?.let { WsEvent.CallRing(it) }
    "agent" -> agent?.takeIf { it.userId.isNotEmpty() }?.let {
        WsEvent.AgentStatusChanged(it.userId, AgentStatus(it.state, it.line, it.chatId ?: chatId))
    }
    else -> null
}

/**
 * Remembers what was already shown so the feed doesn't show it again after the live connection did.
 * Messages and calls are tracked by id. An agent's `needs_you` has no id: one live sighting
 * cancels out the one matching feed event, so the same question asked again later still rings.
 */
class SeenFilter(private val max: Int = 500) {
    private val keys = LinkedHashSet<String>()

    /** True when [e] should be shown; records it either way. */
    fun firstSight(e: WsEvent, fromFeed: Boolean): Boolean = when (e) {
        is WsEvent.MessageNew -> add("m:${e.message.id}")
        is WsEvent.CallRing -> add("c:${e.call.id}")
        is WsEvent.AgentStatusChanged -> {
            if (e.status.state != "needs_you") {
                keys.removeAll { it.startsWith("a:${e.userId}:") }
                false
            } else {
                val key = "a:${e.userId}:${e.status.line.replace('\n', ' ')}"
                if (fromFeed) !keys.remove(key) else add(key)
            }
        }
        else -> true
    }

    private fun add(key: String): Boolean {
        if (!keys.add(key)) return false
        while (keys.size > max) keys.remove(keys.first())
        return true
    }

    fun clear() = keys.clear()

    fun save(): String = keys.joinToString("\n")

    fun load(saved: String?) {
        keys.clear()
        saved?.split('\n')?.filter { it.isNotBlank() }?.forEach { add(it) }
    }
}

/**
 * Stay connected's feed reading: one catch-up each time the socket opens, and a check every
 * [intervalMs] for as long as it is down. Runs until cancelled.
 */
suspend fun watchFeed(socketOpen: Flow<Boolean>, intervalMs: Long = 15_000L, check: suspend () -> Unit) {
    socketOpen.distinctUntilChanged().collectLatest { open ->
        if (open) {
            check()
        } else {
            while (true) {
                delay(intervalMs)
                check()
            }
        }
    }
}
