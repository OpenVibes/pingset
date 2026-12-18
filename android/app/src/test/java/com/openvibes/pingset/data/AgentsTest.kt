package com.openvibes.pingset.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Agents (CONTRACT §10): decoding against JSON captured from a demo server, plus the pure helpers. */
class AgentsTest {
    private val captured: JsonObject = PingsetJson.parseToJsonElement(Fixtures.text("agents")).jsonObject

    private inline fun <reified T> part(key: String): T = PingsetJson.decodeFromJsonElement(captured[key]!!)

    private val messages get() = part<MessagesPage>("messages").messages
    private val chat get() = part<ChatEnvelope>("chat").chat
    private val scout get() = chat.members.first { it.isAgent }
    private val maya get() = chat.members.first { !it.isAgent }

    // ------------------------------------------------------------------ models

    @Test fun agentListDecodesKindAndAgentBlock() {
        val agents = part<AgentsEnvelope>("agents").agents
        assertEquals(listOf("Ledger", "Scout"), agents.map { it.displayName })
        assertTrue(agents.all { it.isAgent && it.email.isEmpty() })
        val ledger = agents.first()
        assertEquals("Keeps the house accounts", ledger.about)
        assertEquals("idle", ledger.agent?.state)
        assertFalse(ledger.agent!!.disabled)
        assertTrue(ledger.agent!!.ownerId.startsWith("usr_"))
    }

    @Test fun peopleWithoutKindArePersons() {
        val users = Fixtures.parse<UsersEnvelope>("users").users
        assertTrue(users.isNotEmpty())
        assertTrue(users.none { it.isAgent || it.agent != null })
    }

    @Test fun chatMembersCarryKind() {
        assertEquals("Scout", scout.displayName)
        assertEquals("maya@example.com", maya.email)
        assertEquals(scout.userId, chat.peer(maya.userId)?.userId)
    }

    @Test fun cardDecodesWithButtonsAndPress() {
        val m = messages.first { it.card != null }
        val card = m.card!!
        assertEquals("text", m.kind)
        assertEquals("Memory updated", card.title)
        assertEquals("Maya prefers window seats", card.text)
        assertEquals(listOf("undo" to "plain", "keep" to "primary"), card.buttons.map { it.id to it.style })
        assertTrue(card.singleUse)
        assertEquals("undo", card.pressed?.buttonId)
        assertEquals(maya.userId, card.pressed?.userId)
        assertTrue(card.locked)
        assertTrue("body is the plain-text fallback", m.body.contains("[Undo] [Keep]"))
        assertEquals("Memory updated", previewText(m))
    }

    @Test fun notesAndPlainMessages() {
        val note = messages.single { it.note }
        assertEquals("Memory updated", note.body)
        assertNull(note.card)
        val reply = messages.first { it.body == "Sure. Which dates?" }
        assertFalse(reply.note)
        assertNull(reply.card)
        assertNull("bot replies are not marked edited", reply.editedAt)
    }

    @Test fun unknownCardFieldsAreIgnoredAndPressIsOptional() {
        val m = PingsetJson.decodeFromString<Message>(
            """{"id":"m1","kind":"text","body":"x","card":{"title":"Go?","text":"t","buttons":[{"id":"y","label":"Yes","glow":true}],"future":1},"note":null}""",
        )
        val card = m.card!!
        assertEquals("plain", card.buttons.single().style)
        assertNull(card.pressed)
        assertFalse(card.singleUse)
        assertFalse(card.locked)
        assertFalse(m.note)
    }

    @Test fun lockedOnlyWhenSingleUseAndPressed() {
        val pressed = CardPress(buttonId = "y", userId = "u")
        assertFalse(Card(singleUse = false, pressed = pressed).locked)
        assertFalse(Card(singleUse = true).locked)
        assertTrue(Card(singleUse = true, pressed = pressed).locked)
    }

    // ------------------------------------------------------------------ profile

    @Test fun pingBuddyProfile() {
        val env = part<ProfileEnvelope>("profile")
        assertEquals("idle", env.status?.state)
        val p = parseProfile(env.profile) as AgentProfile.PingBuddy
        assertEquals("Scout", p.name)
        assertEquals("Trip planner", p.role)
        assertTrue("shown as text, never as HTML", p.instructions!!.contains("<b>not html</b>"))
        assertTrue(p.instructions!!.contains("\n"))
        assertEquals(listOf("Maya prefers window seats", "Leo is allergic to peanuts"), p.facts)
        assertEquals(listOf("flights", "hotels"), p.skills)
        assertEquals(listOf("Agent", "Model", "Effort", "Folder"), p.runsOn.map { it.first })
        assertEquals("~/Desktop/pingbuddy-tasks/scout", p.runsOn.last().second)
        val s = p.schedules.single()
        assertEquals("Morning check", s.title)
        assertEquals("Every day at 08:00", s.scheduleText)
        assertEquals("2026-12-19T08:00:00Z", s.nextRunAt)
        val h = p.history.single()
        assertEquals("a1b2c3d4e5f6", h.commit)
        assertEquals("Remember: Leo is allergic to peanuts", h.subject)
        assertEquals(listOf("memory.md"), h.files)
        assertEquals("2026-12-18T09:12:00Z", p.updatedAt)
    }

    @Test fun otherShapesAreKeyValue() {
        val p = parseProfile(part<ProfileEnvelope>("plain_profile").profile) as AgentProfile.Plain
        val byKey = p.entries.associateBy { it.key }
        assertEquals(setOf("version", "tools", "note"), byKey.keys)
        assertEquals(PlainEntry("note", "Runs nightly", code = false), byKey["note"])
        assertEquals("2", byKey["version"]!!.value)
        assertTrue(byKey["version"]!!.code)
        assertTrue(byKey["tools"]!!.value.contains("\"sheets\""))
    }

    @Test fun pingBuddyNeedsAStringInstructionsOrMemory() {
        fun parse(json: String) = parseProfile(PingsetJson.parseToJsonElement(json).jsonObject)
        assertEquals(AgentProfile.Plain(emptyList()), parse("{}"))
        assertTrue(parse("""{"instructions": 3, "memory": ["a"]}""") is AgentProfile.Plain)
        val onlyMemory = parse("""{"memory": "", "skills": [1, "ok"], "history": [{"subject": "x"}, "junk"], "runs_on": "laptop"}""")
        onlyMemory as AgentProfile.PingBuddy
        assertNull(onlyMemory.instructions)
        assertEquals("", onlyMemory.memory)
        assertTrue(onlyMemory.facts.isEmpty())
        assertEquals(listOf("ok"), onlyMemory.skills)
        assertEquals("", onlyMemory.history.single().commit)
        assertTrue(onlyMemory.runsOn.isEmpty())
    }

    @Test fun memoryFactsAreTheDashLines() {
        assertEquals(listOf("a", "b", "c"), memoryFacts("# Memory\n- a\n* b\n   - c\nplain\n-nospace\n- \n"))
    }

    // ------------------------------------------------------------------ status events & reducer

    @Test fun agentStatusEventsParse() {
        val raw = captured["ws_events"] as JsonArray
        val parsed = raw.map { parseWsEvent(it.toString()) }
        assertTrue("unparsed: $raw", parsed.none { it == null })
        val statuses = parsed.filterIsInstance<WsEvent.AgentStatusChanged>()
        assertEquals(listOf("working", "idle"), statuses.map { it.status.state })
        assertEquals(scout.userId, statuses.first().userId)
        assertEquals(AgentStatus("working", "Checking flights", chat.id), statuses.first().status)
        assertEquals(AgentStatus("idle", "", null), statuses.last().status)
        assertNull("needs user_id and state", parseWsEvent("""{"type":"agent.status","user_id":"u"}"""))
    }

    @Test fun reducerKeepsLatestStatusPerAgent() {
        val ctx = ReduceContext("me", null, 0)
        var s = reduce(ChatState(), WsEvent.AgentStatusChanged("a1", AgentStatus("working", "Reading", "c1")), ctx)
        s = reduce(s, WsEvent.AgentStatusChanged("a2", AgentStatus("needs_you")), ctx)
        s = reduce(s, WsEvent.AgentStatusChanged("a1", AgentStatus("idle")), ctx)
        assertEquals(mapOf("a1" to AgentStatus("idle"), "a2" to AgentStatus("needs_you")), s.agentStatus)
        assertTrue(s.chats.isEmpty() && s.messages.isEmpty())
    }

    @Test fun capturedEventsPressTheCardInState() {
        val myId = maya.userId
        var s = ChatState(chats = listOf(chat.copy(lastMessage = null)), messages = mapOf(chat.id to emptyList()))
        for (e in captured["ws_events"] as JsonArray) s = reduce(s, parseWsEvent(e.toString())!!, ReduceContext(myId, chat.id, 0))
        val card = s.messages[chat.id]!!.single { it.card != null }.card!!
        assertEquals("undo", card.pressed?.buttonId)
        assertEquals(AgentStatus("idle", "", null), s.agentStatus[scout.userId])
        assertEquals(1, s.messages[chat.id]!!.count { it.note })
    }

    // ------------------------------------------------------------------ helpers

    private fun direct() = Chat(id = "c1", members = listOf(Member(userId = "me"), Member(userId = "bot", displayName = "Scout", kind = "agent")))
    private fun group() = Chat(
        id = "g1", type = "group",
        members = listOf(Member(userId = "me"), Member(userId = "bot", displayName = "Scout", kind = "agent"), Member(userId = "leo", displayName = "Leo")),
    )

    @Test fun workingAgentsInThisChatOnly() {
        fun working(c: Chat, s: AgentStatus?) = workingAgents(c, "me") { if (it == "bot") s else null }.map { it.first.userId }
        assertEquals(listOf("bot"), working(direct(), AgentStatus("working", "x", "c1")))
        assertEquals("no chat_id counts in its direct chat", listOf("bot"), working(direct(), AgentStatus("working")))
        assertEquals(emptyList<String>(), working(direct(), AgentStatus("working", "", "elsewhere")))
        assertEquals(emptyList<String>(), working(direct(), AgentStatus("idle", "", "c1")))
        assertEquals(emptyList<String>(), working(group(), AgentStatus("working")))
        assertEquals(listOf("bot"), working(group(), AgentStatus("working", "", "g1")))
    }

    @Test fun headerLines() {
        fun line(c: Chat, s: AgentStatus?, working: Int = 0) = agentHeaderLine(c, "me", { if (it == "bot") s else null }, working)
        assertEquals("Working", line(direct(), AgentStatus("working", "x"), working = 1))
        assertEquals("Idle", line(direct(), AgentStatus("idle")))
        assertEquals("Agent", line(direct(), null))
        assertEquals("Scout: Needs you · Pick a hotel", line(group(), AgentStatus("needs_you", "Pick a hotel", "g1")))
        assertNull(line(group(), AgentStatus("needs_you", "", "other")))
        val people = Chat(id = "p", members = listOf(Member(userId = "me"), Member(userId = "leo")))
        assertNull(line(people, null))
    }

    @Test fun statusText() {
        assertEquals("Agent", agentStatusText(null))
        assertEquals("Idle", agentStatusText(AgentStatus("idle")))
        assertEquals("Working · Checking flights", agentStatusText(AgentStatus("working", "Checking flights")))
        assertEquals("Needs you", agentStatusText(AgentStatus("needs_you")))
        assertEquals("Off", agentStatusText(AgentStatus("off")))
        assertEquals("Agent", agentStatusText(AgentStatus("sleeping")))
    }

    @Test fun liveStatusWinsOverLists() {
        val listed = User(id = "bot", kind = "agent", agent = AgentInfo(state = "idle"))
        val user = User(id = "u2", kind = "agent", agent = AgentInfo(state = "off"))
        val lookup = statusLookup(mapOf("bot" to AgentStatus("working")), listOf(listed), listOf(user))
        assertEquals("working", lookup("bot")?.state)
        assertEquals("idle", statusLookup(emptyMap(), listOf(listed), emptyList())("bot")?.state)
        assertEquals("off", lookup("u2")?.state)
        assertNull(lookup("nobody"))
    }

    @Test fun whoPressed() {
        val card = Card(buttons = listOf(CardButton("undo", "Undo")), pressed = CardPress("undo", "me"))
        assertEquals("You chose Undo", pressedText(card, direct(), "me"))
        assertEquals("Scout chose Undo", pressedText(card.copy(pressed = CardPress("undo", "bot")), direct(), "me"))
        assertEquals("Someone chose gone", pressedText(card.copy(pressed = CardPress("gone", "x")), null, "me"))
        assertNull(pressedText(Card(), direct(), "me"))
    }
}
