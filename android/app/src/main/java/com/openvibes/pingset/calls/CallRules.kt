package com.openvibes.pingset.calls

import com.openvibes.pingset.data.CallInfo
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The signalling rules copied from the web client (`web/webrtc.js`), kept free of WebRTC types
 * so they can be unit-tested.
 */

/** On `call.update`, a participant we have no peer for is offered to only when myId < theirId (string compare). */
fun shouldOfferToNewPeer(myUserId: String, theirUserId: String): Boolean = myUserId < theirUserId

/** When both sides have an offer in flight, the smaller id keeps its offer; the other one yields. */
fun keepsOfferInGlare(myUserId: String, theirUserId: String): Boolean = myUserId < theirUserId

fun isCallOver(status: String): Boolean = status == "ended" || status == "declined" || status == "missed"

data class PeerPlan(val remove: List<String>, val offerTo: List<String>)

/**
 * What to do with our peer connections after a `call.update`:
 * drop peers that left, and offer to newcomers we have no peer for when the tie-break says so.
 */
fun planPeers(call: CallInfo, myUserId: String, currentPeers: Set<String>): PeerPlan {
    val others = call.participants.filter { it.isNotEmpty() && it != myUserId }.toSet()
    val remove = currentPeers.filter { it !in others }
    val offer = others.filter { it !in currentPeers && shouldOfferToNewPeer(myUserId, it) }
    return PeerPlan(remove.sorted(), offer.sorted())
}

/** Participants (other than me) a joiner connects to right after starting or joining. */
fun initialPeers(call: CallInfo, myUserId: String): List<String> =
    call.participants.filter { it.isNotEmpty() && it != myUserId }

// ---- signal payload shapes (CONTRACT §8 / NATIVE-APPS "Calls must interoperate")

fun sdpPayload(type: String, sdp: String): JsonObject = buildJsonObject { put("type", type); put("sdp", sdp) }

fun icePayload(candidate: String, sdpMid: String?, sdpMLineIndex: Int): JsonObject = buildJsonObject {
    put("candidate", candidate)
    if (sdpMid != null) put("sdpMid", sdpMid) else put("sdpMid", JsonPrimitive(null as String?))
    put("sdpMLineIndex", sdpMLineIndex)
}

fun mediaStatePayload(muted: Boolean, videoEnabled: Boolean): JsonObject = buildJsonObject {
    put("muted", muted)
    put("videoEnabled", videoEnabled)
}

data class IcePayload(val candidate: String, val sdpMid: String?, val sdpMLineIndex: Int)

fun parseIcePayload(p: JsonElement?): IcePayload? {
    val o = p as? JsonObject ?: return null
    val cand = (o["candidate"] as? JsonPrimitive)?.contentOrNull ?: return null
    if (cand.isEmpty()) return null
    val mid = (o["sdpMid"] as? JsonPrimitive)?.contentOrNull
    val idx = (o["sdpMLineIndex"] as? JsonPrimitive)?.intOrNull ?: 0
    return IcePayload(cand, mid, idx)
}

fun parseSdp(p: JsonElement?): String? = ((p as? JsonObject)?.get("sdp") as? JsonPrimitive)?.contentOrNull
