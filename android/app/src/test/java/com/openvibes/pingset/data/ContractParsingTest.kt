package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractParsingTest {
    @Test fun healthAndStatus() {
        val h = Fixtures.parse<Health>("health")
        assertEquals("pingset", h.app)
        assertEquals("ok", h.status)
        assertTrue(h.registrationOpen)
        val s = Fixtures.parse<AuthStatus>("status")
        assertTrue(s.hasUsers)
        assertFalse(s.inviteRequired)
    }

    @Test fun login() {
        val r = Fixtures.parse<AuthResponse>("login")
        assertTrue(r.token.startsWith("pss_"))
        assertEquals("maya@example.com", r.user.email)
        assertEquals("owner", r.user.role)
        assertTrue(r.user.isAdmin)
        assertNull(r.user.avatarUrl)
    }

    @Test fun chats() {
        val chats = Fixtures.parse<ChatsEnvelope>("chats").chats
        assertEquals(5, chats.size)
        val group = chats.first { it.isGroup }
        assertEquals("Weekend trip", group.name)
        assertTrue(group.pinned)
        assertEquals(4, group.unreadCount)
        assertEquals(4, group.members.size)
        assertEquals("admin", group.members.first { it.displayName == "Maya Chen" }.role)
        assertEquals("image", group.lastMessage?.kind)
        assertEquals("cabin.png", group.lastMessage?.media?.filename)
        assertEquals(640, group.lastMessage?.media?.width)
        assertNull(group.lastMessage?.media?.durationMs)
        val direct = chats.first { !it.isGroup }
        val me = direct.members.first { it.displayName == "Maya Chen" }
        assertEquals(direct.members.first { it.userId != me.userId }.userId, direct.peer(me.userId)?.userId)
    }

    @Test fun messagesOldestFirstWithEveryKind() {
        val page = Fixtures.parse<MessagesPage>("messages")
        assertFalse(page.hasMore)
        assertEquals(page.messages.sortedBy { it.createdAt }, page.messages)
        val pdf = page.messages.first { it.kind == "pdf" }
        assertEquals("application/pdf", pdf.media?.mimeType)
        assertTrue(pdf.media!!.url.startsWith("/api/v1/media/"))
        assertTrue(pdf.media!!.downloadUrl.endsWith("download=1"))
    }

    @Test fun richMessages() {
        val msgs = Fixtures.parse<MessagesPage>("messages_rich").messages
        val reply = msgs.first { it.replyTo != null && it.pinned }
        assertEquals("Leo Park", reply.replyTo?.senderName)
        assertTrue(reply.starred)
        assertNotNull(reply.editedAt)
        assertTrue(msgs.any { it.forwarded })
        val sticker = msgs.first { it.kind == "sticker" }
        assertTrue(sticker.sticker!!.url.contains("/stickers/items/"))
        assertTrue(sticker.sticker!!.emoji.isNotEmpty())
        assertTrue(msgs.first { it.reactions.isNotEmpty() }.reactions.first().emoji.isNotEmpty())
        val voice = msgs.first { it.kind == "audio" }
        assertEquals("audio", voice.media?.category)
        assertTrue(voice.media!!.sizeBytes > 0)
    }

    @Test fun unknownKeysAndNullsDoNotBreakParsing() {
        val m = PingsetJson.decodeFromString<Message>(
            """{"id":"m1","chat_id":"c1","body":null,"future_field":{"a":1},"reactions":null,"status":"delivered","brand_new":true}""",
        )
        assertEquals("", m.body)
        assertTrue(m.reactions.isEmpty())
        assertEquals("delivered", m.status)
        assertEquals("text", m.kind)
        val c = PingsetJson.decodeFromString<Chat>("""{"id":"c","unknown":[1,2,3]}""")
        assertEquals("direct", c.type)
        assertEquals(0, c.unreadCount)
    }

    @Test fun usersCallsStickersStorage() {
        val users = Fixtures.parse<UsersEnvelope>("users").users
        assertEquals(5, users.size)
        assertTrue(users.all { it.email.endsWith("@example.com") })
        val calls = Fixtures.parse<CallsEnvelope>("calls").calls
        assertTrue(calls.isNotEmpty())
        assertTrue(calls.any { it.status == "missed" })
        assertTrue(calls.first { it.status == "missed" }.isTerminal)
        val packs = Fixtures.parse<PacksEnvelope>("packs").packs
        assertTrue(packs.first().builtIn)
        assertTrue(packs.first().stickers.isNotEmpty())
        val st = Fixtures.parse<Storage>("storage")
        assertEquals(st.totalBytes, st.byCategory.values.sum())
        assertTrue(st.byChat.isNotEmpty())
        assertTrue(st.largestFiles.isNotEmpty())
        assertTrue(Fixtures.parse<KeysEnvelope>("keys").keys.isEmpty())
        assertTrue(Fixtures.parse<ActivityEnvelope>("activity").items.isEmpty())
    }

    @Test fun iceServers() {
        val cfg = Fixtures.parse<CallConfig>("callcfg")
        assertEquals(1, cfg.iceServers.size)
        assertNotNull(cfg.iceServers[0].urls)
    }

    @Test fun everyCapturedWebSocketEventParses() {
        val raw = PingsetJson.parseToJsonElement(Fixtures.text("ws_events")) as kotlinx.serialization.json.JsonArray
        val parsed = raw.map { parseWsEvent(it.toString()) }
        assertTrue("unparsed: $raw", parsed.none { it == null })
        assertTrue(parsed.any { it is WsEvent.Presence })
        assertTrue(parsed.any { it is WsEvent.Typing })
        assertTrue(parsed.any { it is WsEvent.MessageNew })
        assertTrue(parsed.any { it is WsEvent.MessageUpdate })
        assertTrue(parsed.any { it is WsEvent.MessageReaction })
        assertTrue(parsed.any { it is WsEvent.ChatRead })
        assertTrue(parsed.any { it is WsEvent.CallRing })
        assertTrue(parsed.any { it is WsEvent.CallUpdate })
        val sig = parsed.filterIsInstance<WsEvent.CallSignal>().single()
        assertEquals("offer", sig.signalType)
        assertEquals("pong", "pong".let { if (parseWsEvent("""{"type":"pong"}""") == WsEvent.Pong) it else "?" })
    }

    @Test fun malformedFramesAreIgnored() {
        assertNull(parseWsEvent("not json"))
        assertNull(parseWsEvent("""{"type":"mystery"}"""))
        assertNull(parseWsEvent("""{"type":"message.new"}"""))
        assertNull(parseWsEvent("""{"foo":1}"""))
    }

    @Test fun errorBodies() {
        assertEquals("Invalid email or password", errorMessage(401, """{"detail":"Invalid email or password"}"""))
        assertEquals("body: Field required", errorMessage(422, """{"detail":[{"msg":"body: Field required"}]}"""))
        assertEquals("That file is too large for this server", errorMessage(413, ""))
        assertEquals("Not found", errorMessage(404, "<html>nope</html>"))
    }
}
