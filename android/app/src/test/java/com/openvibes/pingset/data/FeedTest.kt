package com.openvibes.pingset.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** Feed (CONTRACT §11): JSON captured from the demo server walk-through, the duplicate filter and Stay connected's timing. */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedTest {
    private val captured: JsonObject = PingsetJson.parseToJsonElement(Fixtures.text("feed")).jsonObject

    private inline fun <reified T> part(key: String): T = PingsetJson.decodeFromJsonElement(captured[key]!!)

    private val feed get() = part<FeedPage>("feed")

    // ------------------------------------------------------------------ parsing

    @Test fun cursorOnlyAnswerHasNoEvents() {
        val cursor = part<FeedPage>("cursor")
        assertTrue(cursor.seq > 0)
        assertTrue(cursor.events.isEmpty())
        assertFalse(cursor.more)
    }

    @Test fun feedDecodesAllThreeEventTypesOldestFirst() {
        val f = feed
        assertEquals(listOf("message", "call", "message", "agent"), f.events.map { it.type })
        assertEquals(f.events.map { it.seq }.sorted(), f.events.map { it.seq })
        assertEquals(f.events.last().seq, f.seq)
        assertTrue(f.events.all { it.at.isNotEmpty() && it.chatId != null })
    }

    @Test fun messageEventCarriesTheFullMessage() {
        val e = feed.events.first()
        val m = e.message!!
        assertEquals("Walk-through: are you there?", m.body)
        assertEquals("Leo Park", m.senderName)
        assertEquals(e.chatId, m.chatId)
        assertNull(e.call)
        assertNull(e.agent)
    }

    @Test fun callEventCarriesTheRingingCall() {
        val call = feed.events[1].call!!
        assertEquals("ringing", call.status)
        assertEquals("Leo Park", call.callerName)
        assertFalse(call.isVideo)
    }

    @Test fun agentEventCarriesTheQuestion() {
        val a = feed.events[3].agent!!
        assertEquals("needs_you", a.state)
        assertEquals("Delete old backups?", a.line)
        assertEquals(feed.events[3].chatId, a.chatId)
        assertTrue(a.userId.startsWith("usr_"))
    }

    @Test fun eventsBecomeLiveConnectionEvents() {
        val ws = feed.events.map { it.toWsEvent() }
        assertTrue(ws[0] is WsEvent.MessageNew)
        assertTrue(ws[1] is WsEvent.CallRing)
        assertTrue(ws[2] is WsEvent.MessageNew)
        val agent = ws[3] as WsEvent.AgentStatusChanged
        assertEquals(AgentStatus("needs_you", "Delete old backups?", feed.events[3].chatId), agent.status)
    }

    @Test fun endedCallsAndUnknownTypesAreDropped() {
        val ended = feed.events[1].copy(call = feed.events[1].call!!.copy(status = "missed"))
        assertNull(ended.toWsEvent())
        assertNull(FeedEvent(seq = 9, type = "sticker_party").toWsEvent())
        assertNull(FeedEvent(seq = 9, type = "message").toWsEvent())
    }

    @Test fun unknownFieldsAreIgnored() {
        val page = PingsetJson.decodeFromString(FeedPage.serializer(), """{"seq":5,"events":[{"seq":5,"type":"agent","chat_id":null,"agent":{"user_id":"usr_1","state":"needs_you","line":"Ok?","chat_id":null},"new_field":1}],"extra":true}""")
        assertEquals(5L, page.seq)
        assertFalse(page.more)
        assertEquals("Ok?", page.events.single().agent!!.line)
    }

    // ------------------------------------------------------------------ duplicate filter

    private fun msg(id: String) = WsEvent.MessageNew(Message(id = id, chatId = "c1"))
    private fun needs(agent: String, line: String) = WsEvent.AgentStatusChanged(agent, AgentStatus("needs_you", line, "c1"))

    @Test fun messageShownLiveIsNotShownFromTheFeed() {
        val f = SeenFilter()
        assertTrue(f.firstSight(msg("m1"), fromFeed = false))
        assertFalse(f.firstSight(msg("m1"), fromFeed = true))
        assertTrue(f.firstSight(msg("m2"), fromFeed = true))
        assertFalse(f.firstSight(msg("m2"), fromFeed = false)) // the feed won the race: live doesn't repeat it
        assertFalse(f.firstSight(msg("m2"), fromFeed = true))
    }

    @Test fun ringingCallIsShownOnce() {
        val f = SeenFilter()
        val ring = WsEvent.CallRing(CallInfo(id = "cal_1"))
        assertTrue(f.firstSight(ring, fromFeed = false))
        assertFalse(f.firstSight(ring, fromFeed = true))
    }

    @Test fun liveNeedsYouCancelsOneMatchingFeedEvent() {
        val f = SeenFilter()
        assertTrue(f.firstSight(needs("a1", "Buy?"), fromFeed = false))
        assertFalse(f.firstSight(needs("a1", "Buy?"), fromFeed = false)) // repeated live status doesn't ring again
        assertFalse(f.firstSight(needs("a1", "Buy?"), fromFeed = true))
        assertTrue(f.firstSight(needs("a1", "Buy?"), fromFeed = true)) // asked again later, while closed
        assertTrue(f.firstSight(needs("a1", "Sell?"), fromFeed = true))
    }

    @Test fun agentLeavingNeedsYouResetsIt() {
        val f = SeenFilter()
        assertTrue(f.firstSight(needs("a1", "Buy?"), fromFeed = false))
        assertFalse(f.firstSight(WsEvent.AgentStatusChanged("a1", AgentStatus("working", "On it", "c1")), fromFeed = false))
        assertTrue(f.firstSight(needs("a1", "Buy?"), fromFeed = false))
    }

    @Test fun otherEventsPassThrough() {
        assertTrue(SeenFilter().firstSight(WsEvent.ChatRead("c1", "u1", null), fromFeed = false))
    }

    @Test fun filterSurvivesSaveAndLoadAndStaysBounded() {
        val f = SeenFilter(max = 3)
        listOf("m1", "m2", "m3").forEach { f.firstSight(msg(it), fromFeed = false) }
        f.firstSight(needs("a1", "two\nlines"), fromFeed = false) // evicts m1, the oldest
        val g = SeenFilter(max = 3).apply { load(f.save()) }
        assertFalse(g.firstSight(msg("m3"), fromFeed = true))
        assertFalse(g.firstSight(msg("m2"), fromFeed = true))
        assertFalse(g.firstSight(needs("a1", "two\nlines"), fromFeed = true))
        assertTrue(g.firstSight(msg("m1"), fromFeed = true))
        g.load(null)
        assertTrue(g.firstSight(msg("m3"), fromFeed = true))
    }

    // ------------------------------------------------------------------ Stay connected

    @Test fun socketDownChecksEvery15sAndReconnectCatchesUpOnce() = runTest {
        val open = MutableStateFlow(false)
        val checks = mutableListOf<Long>()
        val job = launch { watchFeed(open) { checks.add(currentTime) } }
        advanceTimeBy(46_000)
        assertEquals(listOf(15_000L, 30_000L, 45_000L), checks)

        open.value = true
        runCurrent()
        assertEquals(46_000L, checks.last()) // one catch-up right after the reconnect
        advanceTimeBy(120_000)
        assertEquals(4, checks.size) // nothing more while the socket is up

        open.value = false
        advanceTimeBy(14_000)
        assertEquals(4, checks.size)
        advanceTimeBy(2_000)
        assertEquals(5, checks.size)
        job.cancel()
    }

    @Test fun aSocketThatStaysUpOnlyCatchesUpOnce() = runTest {
        val open = MutableStateFlow(true)
        var checks = 0
        val job = launch { watchFeed(open) { checks++ } }
        advanceTimeBy(10 * 60_000L)
        open.value = true // the same state again is not a reconnect
        runCurrent()
        assertEquals(1, checks)
        job.cancel()
    }
}
