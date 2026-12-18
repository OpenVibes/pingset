package com.openvibes.pingset.data

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Server → client WebSocket events (CONTRACT §8). */
sealed interface WsEvent {
    data object Pong : WsEvent
    data class Presence(val userId: String, val online: Boolean, val lastSeen: String?) : WsEvent
    data class Typing(val chatId: String, val userId: String, val displayName: String, val isTyping: Boolean) : WsEvent
    data class MessageNew(val message: Message) : WsEvent
    data class MessageUpdate(val message: Message) : WsEvent
    data class MessageDelete(val chatId: String, val messageId: String, val scope: String) : WsEvent
    data class MessageReaction(val chatId: String, val messageId: String, val reactions: List<Reaction>) : WsEvent
    data class ChatRead(val chatId: String, val userId: String, val upToMessageId: String?) : WsEvent
    data class ChatUpdate(val chat: Chat) : WsEvent
    data class CallRing(val call: CallInfo) : WsEvent
    data class CallUpdate(val call: CallInfo) : WsEvent
    data class CallSignal(
        val callId: String,
        val fromUserId: String,
        val signalType: String,
        val payload: JsonElement?,
    ) : WsEvent
    data class AgentStatusChanged(val userId: String, val status: AgentStatus) : WsEvent
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** Parses one WebSocket text frame; null for unknown or malformed frames. */
fun parseWsEvent(text: String): WsEvent? {
    val obj = try {
        PingsetJson.parseToJsonElement(text).jsonObject
    } catch (_: Exception) {
        return null
    }
    return try {
        when (obj.str("type")) {
            "pong" -> WsEvent.Pong
            "presence" -> WsEvent.Presence(
                obj.str("user_id") ?: return null,
                obj["online"]?.jsonPrimitive?.booleanOrNull ?: false,
                obj.str("last_seen"),
            )
            "typing" -> WsEvent.Typing(
                obj.str("chat_id") ?: return null,
                obj.str("user_id") ?: return null,
                obj.str("display_name") ?: "",
                obj["is_typing"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
            "message.new" -> WsEvent.MessageNew(PingsetJson.decodeFromJsonElement(Message.serializer(), obj["message"] ?: return null))
            "message.update" -> WsEvent.MessageUpdate(PingsetJson.decodeFromJsonElement(Message.serializer(), obj["message"] ?: return null))
            "message.delete" -> WsEvent.MessageDelete(
                obj.str("chat_id") ?: return null,
                obj.str("message_id") ?: return null,
                obj.str("scope") ?: "everyone",
            )
            "message.reaction" -> WsEvent.MessageReaction(
                obj.str("chat_id") ?: return null,
                obj.str("message_id") ?: return null,
                PingsetJson.decodeFromJsonElement(
                    kotlinx.serialization.builtins.ListSerializer(Reaction.serializer()),
                    obj["reactions"] ?: return null,
                ),
            )
            "chat.read" -> WsEvent.ChatRead(
                obj.str("chat_id") ?: return null,
                obj.str("user_id") ?: return null,
                obj.str("up_to_message_id"),
            )
            "chat.update" -> WsEvent.ChatUpdate(PingsetJson.decodeFromJsonElement(Chat.serializer(), obj["chat"] ?: return null))
            "call.ring" -> WsEvent.CallRing(PingsetJson.decodeFromJsonElement(CallInfo.serializer(), obj["call"] ?: return null))
            "call.update" -> WsEvent.CallUpdate(PingsetJson.decodeFromJsonElement(CallInfo.serializer(), obj["call"] ?: return null))
            "call.signal" -> WsEvent.CallSignal(
                obj.str("call_id") ?: return null,
                obj.str("from_user_id") ?: return null,
                obj.str("signal_type") ?: return null,
                obj["payload"],
            )
            "agent.status" -> WsEvent.AgentStatusChanged(
                obj.str("user_id") ?: return null,
                AgentStatus(obj.str("state") ?: return null, obj.str("line").orEmpty(), obj.str("chat_id")),
            )
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}
