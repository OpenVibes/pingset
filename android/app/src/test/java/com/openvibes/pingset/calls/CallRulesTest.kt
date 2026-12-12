package com.openvibes.pingset.calls

import com.openvibes.pingset.data.CallInfo
import com.openvibes.pingset.data.Fixtures
import com.openvibes.pingset.data.CallsEnvelope
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRulesTest {
    @Test fun offerTieBreakIsAStringCompare() {
        assertTrue(shouldOfferToNewPeer("usr_a", "usr_b"))
        assertFalse(shouldOfferToNewPeer("usr_b", "usr_a"))
        assertFalse(shouldOfferToNewPeer("usr_a", "usr_a"))
        // lexicographic, not numeric — same as JS `String(a) < String(b)`
        assertTrue(shouldOfferToNewPeer("usr_10", "usr_9"))
        assertTrue(shouldOfferToNewPeer("usr_Z", "usr_a"))
        assertTrue(shouldOfferToNewPeer("usr_ab", "usr_abc"))
    }

    @Test fun exactlyOneSideOffersForAnyPair() {
        val ids = listOf("usr_050f", "usr_2a99", "usr_49ee", "usr_ce86", "usr_cbd3")
        for (a in ids) for (b in ids) if (a != b) assertTrue(shouldOfferToNewPeer(a, b) != shouldOfferToNewPeer(b, a))
    }

    private fun call(status: String, vararg who: String) = CallInfo(id = "cal_1", chatId = "c", status = status, participants = who.toList())

    @Test fun newcomerIsOfferedToOnlyWhenIAmSmaller() {
        assertEquals(PeerPlan(emptyList(), listOf("usr_b")), planPeers(call("active", "usr_a", "usr_b"), "usr_a", emptySet()))
        assertEquals(PeerPlan(emptyList(), emptyList()), planPeers(call("active", "usr_a", "usr_b"), "usr_b", emptySet()))
    }

    @Test fun existingPeersAreNotOfferedAgain() {
        assertEquals(PeerPlan(emptyList(), emptyList()), planPeers(call("active", "usr_a", "usr_b"), "usr_a", setOf("usr_b")))
    }

    @Test fun departedPeersAreRemoved() {
        val plan = planPeers(call("active", "usr_a", "usr_c"), "usr_a", setOf("usr_b", "usr_c"))
        assertEquals(listOf("usr_b"), plan.remove)
        assertTrue(plan.offerTo.isEmpty())
    }

    @Test fun groupCallMixesRemovalAndOffers() {
        val plan = planPeers(call("active", "usr_m", "usr_a", "usr_z", "usr_x"), "usr_m", setOf("usr_a", "usr_gone"))
        assertEquals(listOf("usr_gone"), plan.remove)
        assertEquals(listOf("usr_x", "usr_z"), plan.offerTo)
    }

    @Test fun joinerConnectsToEveryoneElse() {
        assertEquals(listOf("usr_a", "usr_c"), initialPeers(call("active", "usr_a", "usr_me", "usr_c", ""), "usr_me"))
    }

    @Test fun terminalStatuses() {
        listOf("ended", "declined", "missed").forEach { assertTrue(isCallOver(it)) }
        listOf("ringing", "active").forEach { assertFalse(isCallOver(it)) }
    }

    @Test fun capturedCallsAgreeWithTheModel() {
        val calls = Fixtures.parse<CallsEnvelope>("calls").calls
        calls.forEach { assertEquals(isCallOver(it.status), it.isTerminal) }
    }

    @Test fun signalPayloadShapes() {
        val offer = sdpPayload("offer", "v=0")
        assertEquals("offer", offer["type"]!!.jsonPrimitive.content)
        assertEquals("v=0", offer["sdp"]!!.jsonPrimitive.content)
        assertEquals(setOf("type", "sdp"), offer.keys)

        val ice = icePayload("candidate:1 1 udp 1 1.2.3.4 5 typ host", "0", 1)
        assertEquals(setOf("candidate", "sdpMid", "sdpMLineIndex"), ice.keys)
        assertEquals(1, ice["sdpMLineIndex"]!!.jsonPrimitive.int)

        val ms = mediaStatePayload(muted = true, videoEnabled = false)
        assertEquals(setOf("muted", "videoEnabled"), ms.keys)
        assertEquals("true", ms["muted"]!!.jsonPrimitive.content)
        assertEquals("false", ms["videoEnabled"]!!.jsonPrimitive.content)
    }

    @Test fun parsesWhatABrowserSends() {
        val browserIce = buildJsonObject {
            put("candidate", "candidate:842163049 1 udp 1677729535 203.0.113.9 46154 typ srflx")
            put("sdpMid", "0")
            put("sdpMLineIndex", 0)
            put("usernameFragment", "abcd")
        }
        val p = parseIcePayload(browserIce)!!
        assertEquals("0", p.sdpMid)
        assertEquals(0, p.sdpMLineIndex)
        assertTrue(p.candidate.startsWith("candidate:"))
        assertNull(parseIcePayload(buildJsonObject { put("candidate", "") }))
        assertNull(parseIcePayload(JsonPrimitive("x")))
        assertEquals("v=0", parseSdp(buildJsonObject { put("type", "answer"); put("sdp", "v=0") }))
        assertNull(parseSdp(null))
    }

    @Test fun glareKeepsTheSmallerId() {
        assertTrue(keepsOfferInGlare("usr_a", "usr_b"))
        assertFalse(keepsOfferInGlare("usr_b", "usr_a"))
    }

}
