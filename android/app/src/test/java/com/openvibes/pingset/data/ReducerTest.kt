package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReducerTest {
    private val me = "usr_me"
    private val leo = "usr_leo"
    private val ctx = ReduceContext(me, null, nowMs = 1_000)

    private fun msg(id: String, at: String, from: String = leo, chat: String = "c1", body: String = id, status: String = "sent") =
        Message(id = id, chatId = chat, senderId = from, senderName = "Leo", body = body, createdAt = at, status = status)

    private fun chat(id: String = "c1", unread: Int = 0, last: Message? = null, updated: String = "2026-12-01T00:00:00Z", pinned: Boolean = false) = Chat(
        id = id, name = "Leo", unreadCount = unread, lastMessage = last, updatedAt = updated, pinned = pinned,
        members = listOf(Member(userId = me, displayName = "Me"), Member(userId = leo, displayName = "Leo")),
    )

    private fun base(vararg msgs: Message, chats: List<Chat> = listOf(chat())) = ChatState(chats = chats, messages = mapOf("c1" to msgs.toList()))

    @Test fun newMessageAppendsAndBumpsUnread() {
        val s = reduce(base(msg("m1", "2026-12-02T10:00:00Z")), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z")), ctx)
        assertEquals(listOf("m1", "m2"), s.messages["c1"]!!.map { it.id })
        val c = s.chats.single()
        assertEquals(1, c.unreadCount)
        assertEquals("m2", c.lastMessage?.id)
        assertEquals("2026-12-02T10:01:00Z", c.updatedAt)
    }

    @Test fun duplicateDeliveryDoesNotDoubleCount() {
        val m = msg("m2", "2026-12-02T10:01:00Z")
        val once = reduce(base(), WsEvent.MessageNew(m), ctx)
        val twice = reduce(once, WsEvent.MessageNew(m), ctx)
        assertEquals(1, twice.messages["c1"]!!.count { it.id == "m2" })
        assertEquals(1, twice.chats.single().unreadCount)
    }

    @Test fun openChatDoesNotCountUnread() {
        val s = reduce(base(), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z")), ctx.copy(openChatId = "c1"))
        assertEquals(0, s.chats.single().unreadCount)
    }

    @Test fun ownMessagesNeverCountUnread() {
        val s = reduce(base(), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z", from = me)), ctx)
        assertEquals(0, s.chats.single().unreadCount)
    }

    @Test fun messageForUnloadedChatOnlyUpdatesTheList() {
        val s = reduce(ChatState(chats = listOf(chat())), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z")), ctx)
        assertNull(s.messages["c1"])
        assertEquals("m2", s.chats.single().lastMessage?.id)
    }

    @Test fun messageForUnknownChatAsksForARefresh() {
        val s = reduce(ChatState(), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z", chat = "new")), ctx)
        assertTrue(s.needsChatRefresh)
    }

    @Test fun newestChatFloatsUpButPinnedStayOnTop() {
        val chats = listOf(chat("a", pinned = true, updated = "2026-12-01T00:00:00Z"), chat("b", updated = "2026-12-01T00:00:00Z"), chat("c", updated = "2026-12-01T00:00:00Z"))
        val s = reduce(ChatState(chats = chats), WsEvent.MessageNew(msg("m", "2026-12-05T00:00:00Z", chat = "c")), ctx)
        assertEquals(listOf("a", "c", "b"), s.chats.map { it.id })
    }

    @Test fun pendingMessagesStayAtTheEnd() {
        val pending = msg("local_1", "2026-12-02T10:05:00Z", from = me).copy(localState = LocalState.Sending)
        val s = reduce(base(msg("m1", "2026-12-02T10:00:00Z"), pending), WsEvent.MessageNew(msg("m2", "2026-12-02T10:06:00Z")), ctx)
        assertEquals(listOf("m1", "m2", "local_1"), s.messages["c1"]!!.map { it.id })
    }

    @Test fun olderMessageIsInsertedInOrder() {
        val s = reduce(base(msg("m1", "2026-12-02T10:00:00Z"), msg("m3", "2026-12-02T10:03:00Z")), WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z")), ctx)
        assertEquals(listOf("m1", "m2", "m3"), s.messages["c1"]!!.map { it.id })
    }

    @Test fun updateReplacesInListAndLastMessage() {
        val m1 = msg("m1", "2026-12-02T10:00:00Z")
        val s0 = base(m1, chats = listOf(chat(last = m1)))
        val s = reduce(s0, WsEvent.MessageUpdate(m1.copy(body = "edited", editedAt = "2026-12-02T10:02:00Z")), ctx)
        assertEquals("edited", s.messages["c1"]!!.single().body)
        assertEquals("edited", s.chats.single().lastMessage?.body)
    }

    @Test fun deleteForEveryoneBlanksTheMessage() {
        val m1 = msg("m1", "2026-12-02T10:00:00Z", body = "oops").copy(media = MediaRef(id = "x"), pinned = true)
        val s = reduce(base(m1, chats = listOf(chat(last = m1))), WsEvent.MessageDelete("c1", "m1", "everyone"), ctx)
        val after = s.messages["c1"]!!.single()
        assertTrue(after.deletedForAll)
        assertEquals("", after.body)
        assertNull(after.media)
        assertFalse(after.pinned)
        assertTrue(s.chats.single().lastMessage!!.deletedForAll)
        assertEquals("🚫 This message was deleted", previewText(after))
    }

    @Test fun deleteForMeRemovesItAndRefreshesTheRowIfItWasLast() {
        val m1 = msg("m1", "2026-12-02T10:00:00Z")
        val s = reduce(base(m1, chats = listOf(chat(last = m1))), WsEvent.MessageDelete("c1", "m1", "me"), ctx)
        assertTrue(s.messages["c1"]!!.isEmpty())
        assertTrue(s.needsChatRefresh)
    }

    @Test fun reactionsReplaceTheList() {
        val s = reduce(base(msg("m1", "2026-12-02T10:00:00Z")), WsEvent.MessageReaction("c1", "m1", listOf(Reaction("👍", listOf(leo)))), ctx)
        assertEquals(listOf(leo), s.messages["c1"]!!.single().reactions.single().userIds)
    }

    @Test fun myReadClearsUnread() {
        val s = reduce(base(chats = listOf(chat(unread = 3))), WsEvent.ChatRead("c1", me, "m9"), ctx)
        assertEquals(0, s.chats.single().unreadCount)
    }

    @Test fun theirReadTurnsMyTicksBlue() {
        val mine1 = msg("m1", "2026-12-02T10:00:00Z", from = me, status = "delivered")
        val mine2 = msg("m2", "2026-12-02T10:05:00Z", from = me, status = "delivered")
        val theirs = msg("m3", "2026-12-02T10:03:00Z", from = leo)
        val s = reduce(base(mine1, theirs, mine2), WsEvent.ChatRead("c1", leo, "m3"), ctx)
        val byId = s.messages["c1"]!!.associateBy { it.id }
        assertEquals("read", byId["m1"]!!.status)
        assertEquals("delivered", byId["m2"]!!.status) // sent after the read marker
    }

    @Test fun chatUpdateReplacesOrInserts() {
        val s = reduce(ChatState(chats = listOf(chat())), WsEvent.ChatUpdate(chat().copy(name = "Renamed", muted = true)), ctx)
        assertEquals("Renamed", s.chats.single().name)
        val s2 = reduce(s, WsEvent.ChatUpdate(chat("c2")), ctx)
        assertEquals(2, s2.chats.size)
    }

    @Test fun presenceUpdatesEveryChatThePersonIsIn() {
        val s = reduce(ChatState(chats = listOf(chat("a"), chat("b"))), WsEvent.Presence(leo, true, "2026-12-03T00:00:00Z"), ctx)
        assertTrue(s.chats.all { c -> c.members.first { it.userId == leo }.online })
        assertFalse(s.chats.first().members.first { it.userId == me }.online)
    }

    @Test fun typingSetsExpiresAndClears() {
        val s1 = reduce(ChatState(chats = listOf(chat())), WsEvent.Typing("c1", leo, "Leo Park", true), ctx)
        assertEquals("typing…", typingText(s1, "c1", isGroup = false))
        assertEquals("Leo is typing…", typingText(s1, "c1", isGroup = true))
        assertNull(typingText(s1, "other", false))
        assertTrue(expireTyping(s1, 1_000 + TYPING_TTL_MS - 1).typing.isNotEmpty())
        assertTrue(expireTyping(s1, 1_000 + TYPING_TTL_MS + 1).typing.isEmpty())
        val s2 = reduce(s1, WsEvent.Typing("c1", leo, "Leo Park", false), ctx)
        assertTrue(s2.typing.isEmpty())
    }

    @Test fun myOwnTypingEchoIsIgnored() {
        val s = reduce(ChatState(), WsEvent.Typing("c1", me, "Me", true), ctx)
        assertTrue(s.typing.isEmpty())
    }

    @Test fun aMessageEndsTheSendersTyping() {
        val typing = reduce(base(), WsEvent.Typing("c1", leo, "Leo", true), ctx)
        val s = reduce(typing, WsEvent.MessageNew(msg("m2", "2026-12-02T10:01:00Z")), ctx)
        assertTrue(s.typing.isEmpty())
    }

    @Test fun twoPeopleTyping() {
        var s = ChatState()
        s = reduce(s, WsEvent.Typing("g", "u1", "Ann Lee", true), ctx)
        s = reduce(s, WsEvent.Typing("g", "u2", "Bob Roe", true), ctx)
        assertEquals("2 people are typing…", typingText(s, "g", true))
    }

    @Test fun callEventsDoNotTouchChatState() {
        val s0 = base(msg("m1", "2026-12-02T10:00:00Z"))
        assertEquals(s0, reduce(s0, WsEvent.CallUpdate(CallInfo(id = "x")), ctx))
        assertEquals(s0, reduce(s0, WsEvent.Pong, ctx))
    }

    @Test fun capturedEventsRunThroughTheReducerWithoutSurprises() {
        val chats = Fixtures.parse<ChatsEnvelope>("chats").chats
        val myId = chats.first { !it.isGroup }.members.first { it.displayName == "Maya Chen" }.userId
        val raw = PingsetJson.parseToJsonElement(Fixtures.text("ws_events")) as kotlinx.serialization.json.JsonArray
        var s = ChatState(chats = chats)
        for (e in raw) s = reduce(s, parseWsEvent(e.toString())!!, ReduceContext(myId, null, 0))
        assertEquals(chats.size, s.chats.size)
        assertTrue(s.chats.first { it.name == "Leo Park" }.lastMessage != null)
    }
}
