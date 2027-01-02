package com.openvibes.pingset.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.Sink
import okio.buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(val status: Int, message: String) : Exception(message) {
    val isUnauthorized: Boolean get() = status == 401
    val isForbidden: Boolean get() = status == 403
}

fun newHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(120, TimeUnit.SECONDS)
    .retryOnConnectionFailure(true)
    .build()

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/** Pulls a readable message out of the server's `{"detail": …}` error bodies. */
fun errorMessage(status: Int, body: String): String {
    val fallback = when (status) {
        401 -> "Please sign in again"
        403 -> "Not allowed"
        404 -> "Not found"
        413 -> "That file is too large for this server"
        in 500..599 -> "The server had a problem ($status)"
        else -> "Request failed ($status)"
    }
    if (body.isBlank()) return fallback
    return try {
        val obj = PingsetJson.parseToJsonElement(body).jsonObject
        val detail = obj["detail"] ?: obj["message"] ?: obj["error"]
        when (detail) {
            is JsonPrimitive -> detail.contentOrNull ?: fallback
            is JsonArray -> detail.mapNotNull { (it as? JsonObject)?.get("msg")?.let { m -> (m as? JsonPrimitive)?.contentOrNull } }
                .joinToString("; ").ifBlank { fallback }
            else -> fallback
        }
    } catch (_: Exception) {
        fallback
    }
}

/** Wraps a body and reports bytes written, for upload progress. */
class ProgressBody(private val delegate: RequestBody, private val onProgress: (Float) -> Unit) : RequestBody() {
    override fun contentType() = delegate.contentType()
    override fun contentLength() = delegate.contentLength()
    override fun writeTo(sink: BufferedSink) {
        val total = contentLength().coerceAtLeast(1)
        var written = 0L
        val counting: Sink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                written += byteCount
                onProgress((written.toFloat() / total).coerceIn(0f, 1f))
            }
        }
        val buffered = counting.buffer()
        delegate.writeTo(buffered)
        buffered.flush()
    }
}

class Api(
    val baseUrl: String,
    val client: OkHttpClient,
    private val tokenProvider: () -> String?,
    private val onUnauthorized: () -> Unit = {},
    private val onForbidden: () -> Unit = {},
) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun url(path: String, query: Map<String, String?> = emptyMap()) =
        (baseUrl + "/api/v1" + path).toHttpUrl().newBuilder().apply {
            query.forEach { (k, v) -> if (!v.isNullOrEmpty()) addQueryParameter(k, v) }
        }.build()

    private fun request(
        method: String,
        path: String,
        query: Map<String, String?> = emptyMap(),
        body: RequestBody? = null,
        auth: Boolean = true,
    ): Request {
        val b = Request.Builder().url(url(path, query))
        if (auth) tokenProvider()?.let { b.header("Authorization", "Bearer $it") }
        b.header("Accept", "application/json")
        val needsBody = method == "POST" || method == "PATCH" || method == "PUT"
        b.method(method, body ?: if (needsBody) ByteArray(0).toRequestBody(null) else null)
        return b.build()
    }

    // OkHttp's callback hands back the response headers only; the body is read here, so this must run off the main thread.
    private suspend fun execute(req: Request, auth: Boolean): String {
        val (code, ok, text) = withContext(Dispatchers.IO) {
            val resp = try {
                client.newCall(req).await()
            } catch (e: IOException) {
                throw ApiException(0, networkMessage(e))
            }
            resp.use {
                val body = try { it.body?.string().orEmpty() } catch (e: IOException) { throw ApiException(0, networkMessage(e)) }
                Triple(it.code, it.isSuccessful, body)
            }
        }
        if (!ok) {
            if (code == 401 && auth && tokenProvider() != null) onUnauthorized()
            if (code == 403 && auth) onForbidden()
            throw ApiException(code, errorMessage(code, text))
        }
        return text
    }

    private fun networkMessage(e: IOException): String = when (e) {
        is java.net.UnknownHostException -> "Can't find that server. Check the address."
        is java.net.SocketTimeoutException -> "The server took too long to answer."
        is java.net.ConnectException -> "Can't reach the server. Is it running?"
        else -> e.message?.takeIf { it.isNotBlank() }?.let { "Network problem: $it" } ?: "Network problem"
    }

    private suspend fun <T> call(
        ser: KSerializer<T>,
        method: String,
        path: String,
        query: Map<String, String?> = emptyMap(),
        json: JsonElement? = null,
        auth: Boolean = true,
    ): T {
        val body = json?.let { PingsetJson.encodeToString(JsonElement.serializer(), it).toRequestBody(jsonType) }
        val text = execute(request(method, path, query, body, auth), auth)
        return try {
            PingsetJson.decodeFromString(ser, text.ifBlank { "{}" })
        } catch (e: Exception) {
            throw ApiException(0, "Unexpected answer from the server")
        }
    }

    private suspend fun ok(method: String, path: String, query: Map<String, String?> = emptyMap(), json: JsonElement? = null) {
        val body = json?.let { PingsetJson.encodeToString(JsonElement.serializer(), it).toRequestBody(jsonType) }
        execute(request(method, path, query, body), true)
    }

    // ------------------------------------------------------------ health & auth

    suspend fun health() = call(Health.serializer(), "GET", "/health", auth = false)
    suspend fun authStatus() = call(AuthStatus.serializer(), "GET", "/auth/status", auth = false)

    suspend fun authState() = call(AuthState.serializer(), "GET", "/auth/state", auth = false)

    suspend fun login(email: String, password: String, device: String) = call(
        AuthResponse.serializer(), "POST", "/auth/login",
        json = buildJsonObject { put("email", email); put("password", password); put("device", device) }, auth = false,
    )

    suspend fun register(email: String, password: String, displayName: String, inviteCode: String?, device: String) = call(
        AuthResponse.serializer(), "POST", "/auth/register",
        json = buildJsonObject {
            put("email", email); put("password", password); put("display_name", displayName); put("device", device)
            if (!inviteCode.isNullOrBlank()) put("invite_code", inviteCode.trim())
        }, auth = false,
    )

    /** The session after single sign-on in the browser (see [Sso]). */
    suspend fun finish(code: String, verifier: String, device: String) = call(
        AuthResponse.serializer(), "POST", "/auth/sso/finish",
        json = buildJsonObject { put("code", code); put("verifier", verifier); put("device", device) }, auth = false,
    )

    suspend fun logout() = ok("POST", "/auth/logout")
    suspend fun logoutAll() = ok("POST", "/auth/logout-all")
    suspend fun me() = call(UserEnvelope.serializer(), "GET", "/auth/me").user

    suspend fun updateMe(displayName: String? = null, about: String? = null, status: String? = null, avatarMediaId: String? = null) =
        call(
            UserEnvelope.serializer(), "PATCH", "/auth/me",
            json = buildJsonObject {
                displayName?.let { put("display_name", it) }
                about?.let { put("about", it) }
                status?.let { put("status", it) }
                avatarMediaId?.let { put("avatar_media_id", it) }
            },
        ).user

    /** Returns the new session token (the old ones are invalidated). */
    suspend fun changePassword(current: String, new: String): String {
        val r = call(
            kotlinx.serialization.json.JsonObject.serializer(), "POST", "/auth/password",
            json = buildJsonObject { put("current_password", current); put("new_password", new) },
        )
        return (r["token"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    // ------------------------------------------------------------ keys, activity, admin

    suspend fun keys() = call(KeysEnvelope.serializer(), "GET", "/keys").keys
    suspend fun createKey(name: String, scope: String) = call(
        CreatedKey.serializer(), "POST", "/keys", json = buildJsonObject { put("name", name); put("scope", scope) },
    )

    suspend fun deleteKey(id: String) = ok("DELETE", "/keys/${enc(id)}")
    suspend fun activity() = call(ActivityEnvelope.serializer(), "GET", "/activity").items
    suspend fun undoActivity(id: String) = ok("POST", "/activity/${enc(id)}/undo")

    suspend fun adminUsers() = call(UsersEnvelope.serializer(), "GET", "/admin/users").users
    suspend fun adminInvites() = call(InvitesEnvelope.serializer(), "GET", "/admin/invites").invites
    suspend fun adminCreateInvite(maxUses: Int, expiresHours: Int?) = call(
        Invite.serializer(), "POST", "/admin/invites",
        json = buildJsonObject { put("max_uses", maxUses); if (expiresHours != null) put("expires_hours", expiresHours) },
    )

    suspend fun adminDeleteInvite(code: String) = ok("DELETE", "/admin/invites/${enc(code)}")
    suspend fun adminSetOpenRegistration(open: Boolean) = call(
        OpenRegistration.serializer(), "PATCH", "/admin/settings", json = buildJsonObject { put("open_registration", open) },
    ).openRegistration

    // ------------------------------------------------------------ users & contacts

    suspend fun users(q: String = "") = call(UsersEnvelope.serializer(), "GET", "/users", mapOf("q" to q)).users
    suspend fun blocked() = call(UsersEnvelope.serializer(), "GET", "/contacts/blocked").users
    suspend fun block(userId: String) = ok("POST", "/contacts/${enc(userId)}/block")
    suspend fun unblock(userId: String) = ok("DELETE", "/contacts/${enc(userId)}/block")

    // ------------------------------------------------------------ agents

    suspend fun agents() = call(AgentsEnvelope.serializer(), "GET", "/agents").agents
    suspend fun agentProfile(agentId: String) = call(ProfileEnvelope.serializer(), "GET", "/agents/${enc(agentId)}/profile")
    suspend fun agentAction(agentId: String, action: String, value: String?, chatId: String?) = ok(
        "POST", "/agents/${enc(agentId)}/action",
        json = buildJsonObject {
            put("action", action)
            value?.let { put("value", it) }
            chatId?.let { put("chat_id", it) }
        },
    )

    // ------------------------------------------------------------ chats

    suspend fun chats(archived: Boolean = false, q: String = "") =
        call(ChatsEnvelope.serializer(), "GET", "/chats", mapOf("archived" to archived.toString(), "q" to q)).chats

    suspend fun chat(id: String) = call(ChatEnvelope.serializer(), "GET", "/chats/${enc(id)}").chat
    suspend fun createDirect(userId: String) = call(
        ChatEnvelope.serializer(), "POST", "/chats/direct", json = buildJsonObject { put("user_id", userId) },
    ).chat

    suspend fun createGroup(name: String, description: String, memberIds: List<String>) = call(
        ChatEnvelope.serializer(), "POST", "/chats/group",
        json = buildJsonObject {
            put("name", name); put("description", description)
            put("member_ids", JsonArray(memberIds.map { JsonPrimitive(it) }))
        },
    ).chat

    suspend fun updateChat(id: String, name: String? = null, description: String? = null, avatarMediaId: String? = null, disappearingSeconds: Int? = null) =
        call(
            ChatEnvelope.serializer(), "PATCH", "/chats/${enc(id)}",
            json = buildJsonObject {
                name?.let { put("name", it) }
                description?.let { put("description", it) }
                avatarMediaId?.let { put("avatar_media_id", it) }
                disappearingSeconds?.let { put("disappearing_seconds", it) }
            },
        ).chat

    suspend fun chatPrefs(id: String, pinned: Boolean? = null, muted: Boolean? = null, archived: Boolean? = null, markUnread: Boolean? = null) =
        ok(
            "PATCH", "/chats/${enc(id)}/prefs",
            json = buildJsonObject {
                pinned?.let { put("pinned", it) }
                muted?.let { put("muted", it) }
                archived?.let { put("archived", it) }
                markUnread?.let { put("mark_unread", it) }
            },
        )

    suspend fun addMembers(chatId: String, userIds: List<String>) = call(
        ChatEnvelope.serializer(), "POST", "/chats/${enc(chatId)}/members",
        json = buildJsonObject { put("user_ids", JsonArray(userIds.map { JsonPrimitive(it) })) },
    ).chat

    suspend fun removeMember(chatId: String, userId: String) =
        call(ChatEnvelope.serializer(), "DELETE", "/chats/${enc(chatId)}/members/${enc(userId)}").chat

    suspend fun setMemberRole(chatId: String, userId: String, role: String) = call(
        ChatEnvelope.serializer(), "PATCH", "/chats/${enc(chatId)}/members/${enc(userId)}",
        json = buildJsonObject { put("role", role) },
    ).chat

    suspend fun leaveChat(id: String) = ok("POST", "/chats/${enc(id)}/leave")
    suspend fun clearChat(id: String) = ok("DELETE", "/chats/${enc(id)}/messages")

    // ------------------------------------------------------------ messages

    suspend fun messages(
        chatId: String,
        beforeId: String? = null,
        limit: Int = 50,
        q: String? = null,
        starred: Boolean = false,
        pinned: Boolean = false,
        kind: String? = null,
    ) = call(
        MessagesPage.serializer(), "GET", "/chats/${enc(chatId)}/messages",
        mapOf(
            "before_id" to beforeId, "limit" to limit.toString(), "q" to q,
            "starred" to if (starred) "true" else null, "pinned" to if (pinned) "true" else null, "kind" to kind,
        ),
    )

    suspend fun sendMessage(
        chatId: String,
        kind: String? = null,
        body: String? = null,
        mediaId: String? = null,
        stickerId: String? = null,
        replyToId: String? = null,
        forwardedFromId: String? = null,
    ) = call(
        MessageEnvelope.serializer(), "POST", "/chats/${enc(chatId)}/messages",
        json = buildJsonObject {
            kind?.let { put("kind", it) }
            body?.let { put("body", it) }
            mediaId?.let { put("media_id", it) }
            stickerId?.let { put("sticker_id", it) }
            replyToId?.let { put("reply_to_id", it) }
            forwardedFromId?.let { put("forwarded_from_id", it) }
        },
    ).message

    suspend fun editMessage(id: String, body: String) = call(
        MessageEnvelope.serializer(), "PATCH", "/messages/${enc(id)}", json = buildJsonObject { put("body", body) },
    ).message

    suspend fun deleteMessage(id: String, scope: String) = ok("DELETE", "/messages/${enc(id)}", mapOf("scope" to scope))

    suspend fun react(id: String, emoji: String) = call(
        ReactionsEnvelope.serializer(), "POST", "/messages/${enc(id)}/reactions", json = buildJsonObject { put("emoji", emoji) },
    ).reactions

    suspend fun pin(id: String, pinned: Boolean) =
        ok("POST", "/messages/${enc(id)}/pin", json = buildJsonObject { put("pinned", pinned) })

    suspend fun star(id: String, starred: Boolean) =
        ok("POST", "/messages/${enc(id)}/star", json = buildJsonObject { put("starred", starred) })

    suspend fun press(messageId: String, buttonId: String) = call(
        MessageEnvelope.serializer(), "POST", "/messages/${enc(messageId)}/press", json = buildJsonObject { put("button_id", buttonId) },
    ).message

    suspend fun markRead(chatId: String, upTo: String? = null) = ok(
        "POST", "/chats/${enc(chatId)}/read", json = buildJsonObject { upTo?.let { put("up_to_message_id", it) } },
    )

    suspend fun search(q: String, kind: String? = null, chatId: String? = null) =
        call(SearchResult.serializer(), "GET", "/search", mapOf("q" to q, "kind" to kind, "chat_id" to chatId))

    suspend fun summarize(chatId: String) = call(Summary.serializer(), "POST", "/chats/${enc(chatId)}/summarize")

    // ------------------------------------------------------------ media & storage

    /** [file] is streamed as-is; progress goes 0..1. */
    suspend fun upload(
        body: RequestBody,
        filename: String,
        chatId: String?,
        category: String?,
        onProgress: (Float) -> Unit = {},
    ): MediaRef {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            if (!chatId.isNullOrBlank()) addFormDataPart("chat_id", chatId)
            if (!category.isNullOrBlank()) addFormDataPart("category", category)
            addFormDataPart("file", filename, ProgressBody(body, onProgress))
        }.build()
        val text = execute(request("POST", "/media", body = mp), true)
        return PingsetJson.decodeFromString(MediaEnvelope.serializer(), text).media
    }

    suspend fun deleteMedia(id: String) = ok("DELETE", "/media/${enc(id)}")
    suspend fun storage() = call(Storage.serializer(), "GET", "/storage")

    // ------------------------------------------------------------ stickers

    suspend fun stickerPacks() = call(PacksEnvelope.serializer(), "GET", "/stickers/packs").packs
    suspend fun createPack(name: String) = call(
        PackEnvelope.serializer(), "POST", "/stickers/packs", json = buildJsonObject { put("name", name) },
    ).pack

    suspend fun uploadSticker(packId: String, body: RequestBody, filename: String, label: String, emoji: String): StickerRef {
        val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("label", label)
            .apply { if (emoji.isNotBlank()) addFormDataPart("emoji", emoji) }
            .addFormDataPart("file", filename, body)
            .build()
        val text = execute(request("POST", "/stickers/packs/${enc(packId)}/items", body = mp), true)
        return PingsetJson.decodeFromString(StickerEnvelope.serializer(), text).sticker
    }

    suspend fun deleteSticker(id: String) = ok("DELETE", "/stickers/items/${enc(id)}")

    // ------------------------------------------------------------ calls

    suspend fun calls() = call(CallsEnvelope.serializer(), "GET", "/calls").calls
    suspend fun callConfig() = call(CallConfig.serializer(), "GET", "/calls/config")
    suspend fun startCall(chatId: String, type: String) = call(
        CallEnvelope.serializer(), "POST", "/calls",
        json = buildJsonObject { put("chat_id", chatId); put("call_type", type) },
    ).call

    suspend fun joinCall(id: String) = call(CallEnvelope.serializer(), "POST", "/calls/${enc(id)}/join").call
    suspend fun declineCall(id: String) = call(CallEnvelope.serializer(), "POST", "/calls/${enc(id)}/decline").call
    suspend fun endCall(id: String) = call(CallEnvelope.serializer(), "POST", "/calls/${enc(id)}/end").call

    // ------------------------------------------------------------ feed (CONTRACT §11)

    suspend fun feed(since: Long?) = call(FeedPage.serializer(), "GET", "/feed", mapOf("since" to since?.toString()))

    // ------------------------------------------------------------ downloads

    /** Downloads a (signed) media URL to [dest]; returns [dest]. */
    suspend fun download(absoluteUrl: String, dest: File): File = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(absoluteUrl).build()
        val resp = try {
            client.newCall(req).await()
        } catch (e: IOException) {
            throw ApiException(0, networkMessage(e))
        }
        resp.use {
            if (!it.isSuccessful) throw ApiException(it.code, errorMessage(it.code, ""))
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".part")
            it.body!!.byteStream().use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
        }
        dest
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun abs(url: String?): String? = resolveUrl(baseUrl, url)
}

/** Probes a server address before sign-in (no token). */
suspend fun probeServer(client: OkHttpClient, baseUrl: String): ServerInfo {
    val api = Api(baseUrl, client, { null })
    val h = api.health()
    if (h.app != "pingset") throw ApiException(0, "That doesn't look like a Pingset server.")
    val status = api.authStatus()
    val state = try {
        api.authState()
    } catch (e: ApiException) {
        if (e.status == 404) AuthState() else null      // a server from before it, or no clear answer
    }
    return ServerInfo(baseUrl, h, status, state)
}
