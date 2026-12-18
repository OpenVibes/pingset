package com.openvibes.pingset.data

const val TYPING_TTL_MS = 6000L

data class TypingEntry(val name: String, val until: Long)

/** Everything the chat screens render from, as one immutable value the reducer maps over. */
data class ChatState(
    val chats: List<Chat> = emptyList(),
    /** Per chat, oldest first. A missing key means "not loaded yet". */
    val messages: Map<String, List<Message>> = emptyMap(),
    val hasMore: Map<String, Boolean> = emptyMap(),
    /** chatId → userId → entry */
    val typing: Map<String, Map<String, TypingEntry>> = emptyMap(),
    /** Latest `agent.status` per agent user id. */
    val agentStatus: Map<String, AgentStatus> = emptyMap(),
    /** Set when an event referenced something we do not have; the store then refetches chats. */
    val needsChatRefresh: Boolean = false,
)

data class ReduceContext(val myId: String, val openChatId: String?, val nowMs: Long)

fun sortChats(chats: List<Chat>): List<Chat> =
    chats.sortedWith(compareByDescending<Chat> { it.pinned }.thenByDescending { it.updatedAt })

/** Insert or replace by id, keeping oldest-first order. Local (pending) messages stay at the end. */
fun upsertMessage(list: List<Message>, m: Message): List<Message> {
    val idx = list.indexOfFirst { it.id == m.id }
    if (idx >= 0) {
        val out = list.toMutableList()
        out[idx] = m
        return out
    }
    if (m.isLocal) return list + m
    val firstLocal = list.indexOfFirst { it.isLocal }
    var pos = if (firstLocal >= 0) firstLocal else list.size
    while (pos > 0 && list[pos - 1].createdAt > m.createdAt) pos--
    val out = list.toMutableList()
    out.add(pos, m)
    return out
}

private fun ChatState.mapMessages(chatId: String, f: (List<Message>) -> List<Message>): ChatState {
    val cur = messages[chatId] ?: return this
    return copy(messages = messages + (chatId to f(cur)))
}

private fun ChatState.mapChat(chatId: String, f: (Chat) -> Chat): ChatState =
    copy(chats = chats.map { if (it.id == chatId) f(it) else it })

/** Applies one server event. Pure: same input, same output. */
fun reduce(state: ChatState, event: WsEvent, ctx: ReduceContext): ChatState = when (event) {
    is WsEvent.Pong, is WsEvent.CallRing, is WsEvent.CallUpdate, is WsEvent.CallSignal -> state

    is WsEvent.Presence -> state.copy(
        chats = state.chats.map { c ->
            if (c.members.none { it.userId == event.userId }) c
            else c.copy(members = c.members.map {
                if (it.userId == event.userId) it.copy(online = event.online, lastSeen = event.lastSeen ?: it.lastSeen) else it
            })
        }
    )

    is WsEvent.Typing -> {
        if (event.userId == ctx.myId) state
        else {
            val forChat = state.typing[event.chatId].orEmpty()
            val next = if (event.isTyping) forChat + (event.userId to TypingEntry(event.displayName, ctx.nowMs + TYPING_TTL_MS))
            else forChat - event.userId
            state.copy(typing = if (next.isEmpty()) state.typing - event.chatId else state.typing + (event.chatId to next))
        }
    }

    is WsEvent.MessageNew -> {
        val m = event.message
        var s = state.mapMessages(m.chatId) { upsertMessage(it, m) }
        val known = s.chats.any { it.id == m.chatId }
        s = if (!known) s.copy(needsChatRefresh = true) else s.mapChat(m.chatId) { c ->
            val fromOther = m.senderId != ctx.myId
            val isNewerThanLast = c.lastMessage == null || c.lastMessage.id != m.id
            c.copy(
                lastMessage = m,
                updatedAt = if (m.createdAt > c.updatedAt) m.createdAt else c.updatedAt,
                unreadCount = if (fromOther && isNewerThanLast && c.id != ctx.openChatId && m.kind != "system") c.unreadCount + 1 else c.unreadCount,
            )
        }
        s = s.copy(chats = sortChats(s.chats))
        // The sender obviously stopped typing.
        val t = s.typing[m.chatId]
        if (t != null && t.containsKey(m.senderId)) {
            val left = t - m.senderId
            s = s.copy(typing = if (left.isEmpty()) s.typing - m.chatId else s.typing + (m.chatId to left))
        }
        s
    }

    is WsEvent.MessageUpdate -> {
        val m = event.message
        state.mapMessages(m.chatId) { list -> list.map { if (it.id == m.id) m else it } }
            .mapChat(m.chatId) { c -> if (c.lastMessage?.id == m.id) c.copy(lastMessage = m) else c }
    }

    is WsEvent.MessageDelete -> {
        if (event.scope == "me") {
            val wasLast = state.chats.firstOrNull { it.id == event.chatId }?.lastMessage?.id == event.messageId
            state.mapMessages(event.chatId) { list -> list.filter { it.id != event.messageId } }
                .let { if (wasLast) it.copy(needsChatRefresh = true) else it }
        } else {
            fun wipe(m: Message) = m.copy(
                deletedForAll = true, body = "", media = null, sticker = null,
                reactions = emptyList(), pinned = false, starred = false,
            )
            state.mapMessages(event.chatId) { list -> list.map { if (it.id == event.messageId) wipe(it) else it } }
                .mapChat(event.chatId) { c ->
                    val last = c.lastMessage
                    if (last != null && last.id == event.messageId) c.copy(lastMessage = wipe(last)) else c
                }
        }
    }

    is WsEvent.MessageReaction -> state.mapMessages(event.chatId) { list ->
        list.map { if (it.id == event.messageId) it.copy(reactions = event.reactions) else it }
    }

    is WsEvent.ChatRead -> {
        if (event.userId == ctx.myId) {
            state.mapChat(event.chatId) { it.copy(unreadCount = 0) }
        } else {
            val list = state.messages[event.chatId]
            val upTo = list?.firstOrNull { it.id == event.upToMessageId }?.createdAt
            if (list == null || upTo == null) state
            else state.mapMessages(event.chatId) { l ->
                l.map { if (it.senderId == ctx.myId && !it.isLocal && it.createdAt <= upTo && it.status != "read") it.copy(status = "read") else it }
            }.mapChat(event.chatId) { c ->
                val last = c.lastMessage
                if (last != null && last.senderId == ctx.myId && last.createdAt <= upTo) c.copy(lastMessage = last.copy(status = "read")) else c
            }
        }
    }

    is WsEvent.AgentStatusChanged -> state.copy(agentStatus = state.agentStatus + (event.userId to event.status))

    is WsEvent.ChatUpdate -> {
        val c = event.chat
        val exists = state.chats.any { it.id == c.id }
        val merged = if (exists) state.chats.map { if (it.id == c.id) c else it } else state.chats + c
        state.copy(chats = sortChats(merged))
    }
}

/** Drops typing indicators whose time is up. */
fun expireTyping(state: ChatState, nowMs: Long): ChatState {
    if (state.typing.isEmpty()) return state
    val next = state.typing.mapValues { (_, m) -> m.filterValues { it.until > nowMs } }.filterValues { it.isNotEmpty() }
    return if (next == state.typing) state else state.copy(typing = next)
}

/** Who is typing in a chat, as display text ("Leo is typing…") or null. */
fun typingText(state: ChatState, chatId: String, isGroup: Boolean): String? {
    val names = state.typing[chatId]?.values?.map { it.name.substringBefore(' ') }?.filter { it.isNotBlank() } ?: return null
    if (state.typing[chatId].isNullOrEmpty()) return null
    return when {
        !isGroup -> "typing…"
        names.isEmpty() -> "Someone is typing…"
        names.size == 1 -> "${names[0]} is typing…"
        else -> "${names.size} people are typing…"
    }
}
