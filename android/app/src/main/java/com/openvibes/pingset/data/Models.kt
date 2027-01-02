package com.openvibes.pingset.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** One shared Json instance: tolerant of unknown keys and of nulls where a default exists. */
val PingsetJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
    isLenient = true
}

@Serializable
data class Health(
    val status: String = "",
    val app: String = "",
    val version: String = "",
    val users: Int = 0,
    @SerialName("registration_open") val registrationOpen: Boolean = false,
)

@Serializable
data class AuthStatus(
    @SerialName("has_users") val hasUsers: Boolean = false,
    @SerialName("registration_open") val registrationOpen: Boolean = false,
    @SerialName("invite_required") val inviteRequired: Boolean = false,
)

/** `GET /auth/state`. Servers from before single sign-on don't have it. */
@Serializable
data class AuthState(val sso: SsoInfo? = null)

@Serializable
data class SsoInfo(val name: String = "")

@Serializable
data class User(
    val id: String = "",
    val email: String = "",
    @SerialName("display_name") val displayName: String = "",
    val role: String = "member",
    val about: String = "",
    val status: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    val online: Boolean = false,
    @SerialName("last_seen") val lastSeen: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("is_blocked") val isBlocked: Boolean = false,
    val settings: JsonObject? = null,
    val kind: String = "person",
    val agent: AgentInfo? = null,
    // Only on one's own account, and not from older servers: see Accounts.kt.
    val admin: Boolean = false,
    val features: List<String>? = null,
) {
    val isAdmin: Boolean get() = if (features != null) admin else role == "owner" || role == "admin"
    val isAgent: Boolean get() = kind == "agent"
}

/** The `agent` block on an agent's user object (CONTRACT §2, §10). */
@Serializable
data class AgentInfo(
    @SerialName("owner_id") val ownerId: String = "",
    val state: String = "idle",
    val line: String = "",
    @SerialName("chat_id") val chatId: String? = null,
    val disabled: Boolean = false,
) {
    val status: AgentStatus get() = AgentStatus(state, line, chatId)
}

@Serializable
data class AgentsEnvelope(val agents: List<User> = emptyList())

@Serializable
data class AuthResponse(val token: String = "", val user: User = User())

@Serializable
data class UserEnvelope(val user: User = User())

@Serializable
data class UsersEnvelope(val users: List<User> = emptyList())

@Serializable
data class MediaRef(
    val id: String = "",
    val filename: String = "",
    @SerialName("mime_type") val mimeType: String = "",
    val category: String = "file",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val width: Int? = null,
    val height: Int? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val url: String = "",
    @SerialName("download_url") val downloadUrl: String = "",
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class StickerRef(
    val id: String = "",
    @SerialName("pack_id") val packId: String = "",
    val label: String = "",
    val emoji: String = "",
    val url: String = "",
)

@Serializable
data class ReplyRef(
    val id: String = "",
    @SerialName("sender_name") val senderName: String = "",
    val kind: String = "text",
    val body: String = "",
)

@Serializable
data class Reaction(
    val emoji: String = "",
    @SerialName("user_ids") val userIds: List<String> = emptyList(),
)

@Serializable
data class Message(
    val id: String = "",
    @SerialName("chat_id") val chatId: String = "",
    @SerialName("sender_id") val senderId: String = "",
    @SerialName("sender_name") val senderName: String = "",
    @SerialName("sender_avatar_url") val senderAvatarUrl: String? = null,
    val kind: String = "text",
    val body: String = "",
    val media: MediaRef? = null,
    val sticker: StickerRef? = null,
    @SerialName("reply_to") val replyTo: ReplyRef? = null,
    val forwarded: Boolean = false,
    val reactions: List<Reaction> = emptyList(),
    val pinned: Boolean = false,
    val starred: Boolean = false,
    @SerialName("edited_at") val editedAt: String? = null,
    @SerialName("deleted_for_all") val deletedForAll: Boolean = false,
    val status: String = "sent",
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    val card: Card? = null,
    val note: Boolean = false,
    // Local-only state for optimistic sends (never serialised).
    @Transient val localState: LocalState = LocalState.None,
    @Transient val localUri: String? = null,
    @Transient val progress: Float = 0f,
    @Transient val retry: PendingSend? = null,
    /** Why the server won't take it, in its own words: sending it again wouldn't help. */
    @Transient val refusal: String? = null,
) {
    val isLocal: Boolean get() = localState != LocalState.None
}

enum class LocalState { None, Sending, Failed }

/** A message with buttons, sent by an agent (CONTRACT §4, §10). */
@Serializable
data class Card(
    val title: String = "",
    val text: String = "",
    val buttons: List<CardButton> = emptyList(),
    @SerialName("single_use") val singleUse: Boolean = false,
    val pressed: CardPress? = null,
) {
    /** A single-use card can't be pressed again once someone pressed it. */
    val locked: Boolean get() = singleUse && pressed != null
}

@Serializable
data class CardButton(
    val id: String = "",
    val label: String = "",
    val style: String = "plain",
)

@Serializable
data class CardPress(
    @SerialName("button_id") val buttonId: String = "",
    @SerialName("user_id") val userId: String = "",
    val at: String? = null,
)

/** What is needed to retry a failed optimistic send. */
data class PendingSend(
    val kind: String,
    val body: String,
    val replyToId: String?,
    val localUri: String? = null,
    val stickerId: String? = null,
    val mimeType: String? = null,
    val fileName: String? = null,
    val durationMs: Long? = null,
)

@Serializable
data class MessagesPage(
    val messages: List<Message> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class MessageEnvelope(val message: Message = Message())

@Serializable
data class ReactionsEnvelope(val reactions: List<Reaction> = emptyList())

@Serializable
data class Member(
    @SerialName("user_id") val userId: String = "",
    @SerialName("display_name") val displayName: String = "",
    val email: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    val role: String = "member",
    val online: Boolean = false,
    @SerialName("last_seen") val lastSeen: String? = null,
    val kind: String = "person",
) {
    val isAgent: Boolean get() = kind == "agent"
}

@Serializable
data class Chat(
    val id: String = "",
    val type: String = "direct",
    val name: String = "",
    val description: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    val pinned: Boolean = false,
    val muted: Boolean = false,
    val archived: Boolean = false,
    @SerialName("disappearing_seconds") val disappearingSeconds: Int = 0,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("last_message") val lastMessage: Message? = null,
    val members: List<Member> = emptyList(),
    @SerialName("updated_at") val updatedAt: String = "",
) {
    val isGroup: Boolean get() = type == "group"

    /** The other person in a direct chat. */
    fun peer(myId: String): Member? = if (isGroup) null else members.firstOrNull { it.userId != myId } ?: members.firstOrNull()
}

@Serializable
data class ChatsEnvelope(val chats: List<Chat> = emptyList())

@Serializable
data class ChatEnvelope(val chat: Chat = Chat())

@Serializable
data class CallInfo(
    val id: String = "",
    @SerialName("chat_id") val chatId: String = "",
    @SerialName("chat_name") val chatName: String = "",
    @SerialName("caller_id") val callerId: String = "",
    @SerialName("caller_name") val callerName: String = "",
    @SerialName("call_type") val callType: String = "voice",
    val status: String = "ringing",
    val participants: List<String> = emptyList(),
    @SerialName("started_at") val startedAt: String = "",
    @SerialName("answered_at") val answeredAt: String? = null,
    @SerialName("ended_at") val endedAt: String? = null,
    @SerialName("duration_seconds") val durationSeconds: Int = 0,
) {
    val isVideo: Boolean get() = callType == "video"
    val isTerminal: Boolean get() = status == "ended" || status == "declined" || status == "missed"
}

@Serializable
data class CallsEnvelope(val calls: List<CallInfo> = emptyList())

@Serializable
data class CallEnvelope(val call: CallInfo = CallInfo())

@Serializable
data class IceServer(
    val urls: JsonElement? = null,
    val username: String? = null,
    val credential: String? = null,
)

@Serializable
data class CallConfig(
    @SerialName("ice_servers") val iceServers: List<IceServer> = emptyList(),
)

@Serializable
data class StickerPack(
    val id: String = "",
    val name: String = "",
    @SerialName("built_in") val builtIn: Boolean = false,
    val stickers: List<StickerRef> = emptyList(),
)

@Serializable
data class PacksEnvelope(val packs: List<StickerPack> = emptyList())

@Serializable
data class PackEnvelope(val pack: StickerPack = StickerPack())

@Serializable
data class StickerEnvelope(val sticker: StickerRef = StickerRef())

@Serializable
data class MediaEnvelope(val media: MediaRef = MediaRef())

@Serializable
data class StorageByChat(
    @SerialName("chat_id") val chatId: String = "",
    @SerialName("chat_name") val chatName: String = "",
    @SerialName("total_bytes") val totalBytes: Long = 0,
    @SerialName("file_count") val fileCount: Int = 0,
)

@Serializable
data class Storage(
    @SerialName("total_bytes") val totalBytes: Long = 0,
    @SerialName("by_category") val byCategory: Map<String, Long> = emptyMap(),
    @SerialName("by_chat") val byChat: List<StorageByChat> = emptyList(),
    @SerialName("largest_files") val largestFiles: List<MediaRef> = emptyList(),
)

@Serializable
data class ApiKey(
    val id: String = "",
    val name: String = "",
    val prefix: String = "",
    val scope: String = "read",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
)

@Serializable
data class KeysEnvelope(val keys: List<ApiKey> = emptyList())

@Serializable
data class CreatedKey(
    val id: String = "",
    val key: String = "",
    val prefix: String = "",
    val scope: String = "read",
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class ActivityItem(
    val id: String = "",
    val actor: String = "",
    val via: String = "",
    val action: String = "",
    @SerialName("target_type") val targetType: String = "",
    @SerialName("target_id") val targetId: String = "",
    val summary: String = "",
    val undoable: Boolean = false,
    val undone: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class ActivityEnvelope(val items: List<ActivityItem> = emptyList())

@Serializable
data class Invite(
    val code: String = "",
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("max_uses") val maxUses: Int = 1,
    val uses: Int = 0,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class InvitesEnvelope(val invites: List<Invite> = emptyList())

@Serializable
data class SearchResult(
    val messages: List<Message> = emptyList(),
    val chats: List<Chat> = emptyList(),
    val files: List<MediaRef> = emptyList(),
)

@Serializable
data class Summary(
    val summary: String = "",
    val model: String = "",
    val available: Boolean = false,
)

@Serializable
data class OpenRegistration(@SerialName("open_registration") val openRegistration: Boolean = false)
