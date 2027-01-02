package com.openvibes.pingset.data

import android.app.Application
import android.content.ContentResolver
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.openvibes.pingset.calls.CallHost
import com.openvibes.pingset.calls.CallManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.time.Instant
import java.util.UUID

enum class Phase { Booting, SignedOut, SignedIn }

data class Session(val baseUrl: String, val token: String)

/** [state] is null when the server couldn't say. */
data class ServerInfo(val baseUrl: String, val health: Health, val status: AuthStatus, val state: AuthState? = null)

/**
 * App-wide state holder. The UI collects its flows; the foreground service and the notifier
 * use the same instance so everything stays in one place.
 */
class PingsetStore(val app: Application) : CallHost {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val http = newHttpClient()
    val tokens = TokenStore(app)
    val prefsStore = PrefsStore(app)
    val ws = WsClient(http, scope)

    private val _phase = MutableStateFlow(Phase.Booting)
    val phase: StateFlow<Phase> = _phase
    private val _serverUrl = MutableStateFlow(tokens.serverUrl())
    val serverUrl: StateFlow<String?> = _serverUrl
    private val _me = MutableStateFlow<User?>(null)
    val me: StateFlow<User?> = _me
    private var token: String? = null
    private var askingRights = false

    /** False while an admin has chats and calls switched off for this person, or hasn't let them in yet. */
    val mayChat: Boolean get() = _me.value.may(Feature.CHAT)

    val chatState = MutableStateFlow(ChatState())
    private val _users = MutableStateFlow<List<User>>(emptyList())
    val users: StateFlow<List<User>> = _users
    private val _blocked = MutableStateFlow<List<User>>(emptyList())
    val blocked: StateFlow<List<User>> = _blocked
    private val _agents = MutableStateFlow<List<User>>(emptyList())
    val agents: StateFlow<List<User>> = _agents
    private val _calls = MutableStateFlow<List<CallInfo>>(emptyList())
    val calls: StateFlow<List<CallInfo>> = _calls
    private val _packs = MutableStateFlow<List<StickerPack>>(emptyList())
    val packs: StateFlow<List<StickerPack>> = _packs
    private val _pinned = MutableStateFlow<Map<String, List<Message>>>(emptyMap())
    val pinned: StateFlow<Map<String, List<Message>>> = _pinned
    private val _chatsLoading = MutableStateFlow(false)
    val chatsLoading: StateFlow<Boolean> = _chatsLoading
    private val _chatsError = MutableStateFlow<String?>(null)
    val chatsError: StateFlow<String?> = _chatsError
    private val _loadingChats = MutableStateFlow<Set<String>>(emptySet())
    val loadingChats: StateFlow<Set<String>> = _loadingChats
    private val _chatErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val chatErrors: StateFlow<Map<String, String>> = _chatErrors

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val toasts: SharedFlow<String> = _toasts
    fun toast(text: String) { _toasts.tryEmit(text) }

    /** Raw server events, for the notifier. Emitted after the state was updated. */
    private val _serverEvents = MutableSharedFlow<WsEvent>(extraBufferCapacity = 256)
    val serverEvents: SharedFlow<WsEvent> = _serverEvents

    private val _incoming = MutableStateFlow<CallInfo?>(null)
    val incomingCall: StateFlow<CallInfo?> = _incoming

    val inForeground = MutableStateFlow(false)
    private val _openChatId = MutableStateFlow<String?>(null)
    val openChatId: StateFlow<String?> = _openChatId

    val callManager = CallManager(app, scope, this)

    var api: Api? = null
        private set

    private val sendLocks = HashMap<String, Mutex>()
    private val myId: String get() = _me.value?.id.orEmpty()

    init {
        ws.onSignedOut = { scope.launch { handleUnauthorized() } }
        ws.onRefused = { scope.launch { checkRights() } }
        ws.onOpened = { reconnect -> if (reconnect) scope.launch { resync() } }
        scope.launch { ws.events.collect { onWsEvent(it) } }
        scope.launch {
            while (true) {
                delay(1000)
                chatState.update { expireTyping(it, System.currentTimeMillis()) }
            }
        }
        watchNetwork()
        boot()
    }

    private fun watchNetwork() {
        try {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch { ws.reconnectNow() }
                }
            })
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ session

    private fun boot() {
        val url = tokens.serverUrl()
        val t = tokens.load()
        if (url == null || t == null) {
            _phase.value = Phase.SignedOut
            return
        }
        token = t
        api = makeApi(url)
        _me.value = tokens.cachedMe(app)
        _phase.value = Phase.SignedIn
        if (mayChat) startSession()
        scope.launch { checkRights() }
    }

    private fun makeApi(baseUrl: String) =
        Api(baseUrl, http, { token }, { scope.launch { handleUnauthorized() } }, { scope.launch { checkRights() } })

    // ------------------------------------------------------------------ rights

    /** Asks the server what this person may use. Only its 401 signs out; without an answer everything stays as it is. */
    suspend fun checkRights() {
        if (askingRights) return
        askingRights = true
        try {
            askRights()
        } catch (_: ApiException) {
        } finally {
            askingRights = false
        }
    }

    /** The "Look again" button: says so when nothing is different. */
    suspend fun lookAgain() {
        try {
            askRights()
            if (_phase.value == Phase.SignedIn && !mayChat) toast("Nothing has changed yet.")
        } catch (e: ApiException) {
            if (!e.isUnauthorized) toast(e.message.orEmpty())
        }
    }

    private suspend fun askRights() {
        val a = api ?: return
        val fresh = a.me()
        if (api !== a || fresh.id.isEmpty()) return     // signed out meanwhile, or not an answer
        val before = _me.value
        _me.value = fresh
        tokens.cacheMe(app, fresh)
        when {
            sameRights(before, fresh) -> {}
            !mayChat -> pause()
            !before.may(Feature.CHAT) -> startSession()
            else -> {
                runCatching { _users.value = a.users() }
                refreshAgents()
            }
        }
    }

    /** Still signed in, but without chats: the live connection, a call and what was on the screen end quietly. */
    private fun pause() {
        ws.disconnect()
        callManager.cleanup()
        forgetChats()
    }

    private fun forgetChats() {
        _incoming.value = null
        chatState.value = ChatState()
        _users.value = emptyList()
        _agents.value = emptyList()
        _blocked.value = emptyList()
        _calls.value = emptyList()
        _pinned.value = emptyMap()
        _chatErrors.value = emptyMap()
        _chatsError.value = null
        _openChatId.value = null
    }

    fun apiFor(baseUrl: String) = Api(baseUrl, http, { null })

    suspend fun checkServer(input: String): ServerInfo {
        val url = normalizeServerUrl(input) ?: throw ApiException(0, "Type the address of your server, like 100.64.0.1:8850")
        return probeServer(http, url)
    }

    fun rememberServer(url: String) {
        tokens.saveServerUrl(url)
        _serverUrl.value = url
    }

    suspend fun signIn(server: String, email: String, password: String) {
        val a = apiFor(server)
        val r = a.login(email.trim(), password, device)
        completeSignIn(server, r)
        tokens.saveEmail(email.trim())
    }

    suspend fun register(server: String, email: String, password: String, name: String, invite: String?) {
        val r = apiFor(server).register(email.trim(), password, name.trim(), invite, device)
        completeSignIn(server, r)
        tokens.saveEmail(email.trim())
    }

    private val device get() = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

    private val _signingIn = MutableStateFlow(false)
    /** Back from the browser, fetching the session. */
    val signingIn: StateFlow<Boolean> = _signingIn
    val signInError = MutableStateFlow<String?>(null)

    /** Opens the browser; [backFromBrowser] goes on when the person returns. False when the phone has none. */
    fun single(server: String): Boolean {
        rememberServer(server)      // also when Android closes the app behind the browser
        return Sso.begin(app, server, device)
    }

    /** Runs in the store's own scope, so no screen that comes or goes can cut it off. */
    fun backFromBrowser(answer: Sso.Answer?) {
        if (_phase.value == Phase.SignedIn) return
        if (answer == null) {
            signInError.value = "That sign-in is no longer valid. Try again."
            return
        }
        signInError.value = null
        _signingIn.value = true
        scope.launch {
            try {
                val r = apiFor(answer.server).finish(answer.code, answer.verifier, device)
                completeSignIn(answer.server, r)
                tokens.saveEmail(r.user.email)
            } catch (e: ApiException) {
                signInError.value = e.message
            } finally {
                _signingIn.value = false
            }
        }
    }

    private fun completeSignIn(server: String, r: AuthResponse) {
        tokens.saveServerUrl(server)
        tokens.save(r.token)
        tokens.cacheMe(app, r.user)
        _serverUrl.value = server
        token = r.token
        api = makeApi(server)
        _me.value = r.user
        chatState.value = ChatState()
        signInError.value = null
        _phase.value = Phase.SignedIn
        if (mayChat) startSession()
    }

    fun lastEmail() = tokens.savedEmail().orEmpty()

    private fun startSession() {
        val url = tokens.serverUrl() ?: return
        val t = token ?: return
        ws.connect(url, t)
        scope.launch { refreshChats() }
        scope.launch { runCatching { _users.value = api!!.users() } }
        scope.launch { refreshCalls() }
        scope.launch { refreshAgents() }
        scope.launch { runCatching { _packs.value = api!!.stickerPacks() } }
    }

    private suspend fun resync() {
        checkRights()       // the reason for closing can get lost on the way
        if (!mayChat) return
        refreshChats()
        refreshCalls()
        // Status events were missed while offline: the fresh agent list is the truth now.
        if (refreshAgents()) chatState.update { it.copy(agentStatus = emptyMap()) }
        _openChatId.value?.let { refreshNewest(it) }
    }

    /** 401 anywhere: back to sign-in, server address kept. */
    suspend fun handleUnauthorized() {
        if (_phase.value != Phase.SignedIn) return
        clearSession()
        toast("You were signed out. Please sign in again.")
    }

    private fun clearSession() {
        ws.disconnect()
        callManager.cleanup()
        tokens.save(null)
        tokens.cacheMe(app, null)
        token = null
        api = null
        _me.value = null
        forgetChats()
        drafts.clear()
        _phase.value = Phase.SignedOut
    }

    suspend fun signOut(everywhere: Boolean) {
        runCatching { if (everywhere) api?.logoutAll() else api?.logout() }
        clearSession()
    }

    fun changeServer() {
        scope.launch { runCatching { api?.logout() } }
        clearSession()
        tokens.saveServerUrl(null)
        _serverUrl.value = null
    }

    suspend fun changePassword(current: String, new: String) {
        val t = api!!.changePassword(current, new)
        if (t.isNotEmpty()) {
            token = t
            tokens.save(t)
            val url = tokens.serverUrl()
            if (url != null) {
                ws.disconnect()
                ws.connect(url, t)
            }
        }
    }

    fun abs(url: String?): String? = resolveUrl(tokens.serverUrl().orEmpty(), url)

    // ------------------------------------------------------------------ events

    private fun ctx() = ReduceContext(myId, if (inForeground.value) _openChatId.value else null, System.currentTimeMillis())

    private fun onWsEvent(e: WsEvent) {
        if (e is WsEvent.Pong) return
        chatState.update { reduce(it, e, ctx()) }
        if (chatState.value.needsChatRefresh) {
            chatState.update { it.copy(needsChatRefresh = false) }
            scope.launch { refreshChats() }
        }
        when (e) {
            is WsEvent.MessageNew -> {
                val m = e.message
                if (m.chatId == _openChatId.value && inForeground.value && m.senderId != myId) markRead(m.chatId)
            }
            is WsEvent.MessageUpdate -> {
                if (e.message.chatId == _openChatId.value) scope.launch { refreshPinned(e.message.chatId) }
            }
            is WsEvent.Presence -> {
                _users.update { list -> list.map { if (it.id == e.userId) it.copy(online = e.online, lastSeen = e.lastSeen ?: it.lastSeen) else it } }
            }
            is WsEvent.CallRing -> offerIncoming(e.call)
            is WsEvent.CallUpdate -> onCallUpdate(e.call)
            is WsEvent.CallSignal -> callManager.handleSignal(e.callId, e.fromUserId, e.signalType, e.payload)
            else -> {}
        }
        _serverEvents.tryEmit(e)
    }

    // ------------------------------------------------------------------ chats

    suspend fun refreshChats() {
        val a = api ?: return
        _chatsLoading.value = true
        try {
            val fresh = a.chats(archived = false)
            chatState.update { s ->
                s.copy(chats = sortChats(fresh + s.chats.filter { it.archived && fresh.none { f -> f.id == it.id } }))
            }
            _chatsError.value = null
        } catch (e: ApiException) {
            _chatsError.value = e.message
        } finally {
            _chatsLoading.value = false
        }
    }

    suspend fun refreshArchived() {
        val a = api ?: return
        try {
            val fresh = a.chats(archived = true)
            chatState.update { s -> s.copy(chats = sortChats(s.chats.filter { !it.archived } + fresh)) }
        } catch (e: ApiException) {
            toast(e.message.orEmpty())
        }
    }

    fun chatById(id: String): Chat? = chatState.value.chats.firstOrNull { it.id == id }

    suspend fun fetchChat(id: String): Chat? {
        chatById(id)?.let { return it }
        return try {
            val c = api!!.chat(id)
            chatState.update { it.copy(chats = sortChats(it.chats.filter { x -> x.id != c.id } + c)) }
            c
        } catch (_: ApiException) {
            null
        }
    }

    fun putChat(c: Chat) = chatState.update { it.copy(chats = sortChats(it.chats.filter { x -> x.id != c.id } + c)) }

    suspend fun openDirect(userId: String): Chat? = try {
        api!!.createDirect(userId).also { putChat(it) }
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); null
    }

    suspend fun createGroup(name: String, description: String, members: List<String>): Chat? = try {
        api!!.createGroup(name.trim(), description.trim(), members).also { putChat(it) }
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); null
    }

    private fun patchChat(id: String, f: (Chat) -> Chat) =
        chatState.update { s -> s.copy(chats = sortChats(s.chats.map { if (it.id == id) f(it) else it })) }

    fun setChatPrefs(id: String, pinned: Boolean? = null, muted: Boolean? = null, archived: Boolean? = null, markUnread: Boolean? = null) {
        val old = chatById(id) ?: return
        patchChat(id) { c ->
            c.copy(
                pinned = pinned ?: c.pinned, muted = muted ?: c.muted, archived = archived ?: c.archived,
                unreadCount = if (markUnread == true && c.unreadCount == 0) 1 else c.unreadCount,
            )
        }
        scope.launch {
            try {
                api!!.chatPrefs(id, pinned, muted, archived, markUnread)
            } catch (e: ApiException) {
                patchChat(id) { old }
                toast(e.message.orEmpty())
            }
        }
    }

    fun clearChat(id: String) {
        scope.launch {
            try {
                api!!.clearChat(id)
                chatState.update { s ->
                    s.copy(messages = s.messages + (id to emptyList()), hasMore = s.hasMore + (id to false),
                        chats = s.chats.map { if (it.id == id) it.copy(lastMessage = null, unreadCount = 0) else it })
                }
            } catch (e: ApiException) {
                toast(e.message.orEmpty())
            }
        }
    }

    suspend fun leaveChat(id: String): Boolean = try {
        api!!.leaveChat(id)
        chatState.update { it.copy(chats = it.chats.filter { c -> c.id != id }) }
        true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    suspend fun updateChat(id: String, name: String? = null, description: String? = null, avatarMediaId: String? = null, disappearing: Int? = null): Boolean = try {
        putChat(api!!.updateChat(id, name, description, avatarMediaId, disappearing)); true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    suspend fun addMembers(id: String, userIds: List<String>) = runChat { putChat(api!!.addMembers(id, userIds)) }
    suspend fun removeMember(id: String, userId: String) = runChat { putChat(api!!.removeMember(id, userId)) }
    suspend fun setRole(id: String, userId: String, role: String) = runChat { putChat(api!!.setMemberRole(id, userId, role)) }

    private suspend fun runChat(block: suspend () -> Unit): Boolean = try {
        block(); true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    // ------------------------------------------------------------------ messages

    fun enterChat(chatId: String) {
        _openChatId.value = chatId
        scope.launch {
            fetchChat(chatId)
            if (chatState.value.messages[chatId] == null) loadInitial(chatId) else refreshNewest(chatId)
            refreshPinned(chatId)
            markRead(chatId)
        }
    }

    fun leaveChatScreen(chatId: String) {
        if (_openChatId.value == chatId) _openChatId.value = null
    }

    private fun setLoading(id: String, on: Boolean) = _loadingChats.update { if (on) it + id else it - id }

    suspend fun loadInitial(chatId: String) {
        setLoading(chatId, true)
        try {
            val page = api!!.messages(chatId, limit = PAGE_SIZE)
            chatState.update { s ->
                val locals = s.messages[chatId].orEmpty().filter { it.isLocal }
                s.copy(messages = s.messages + (chatId to (page.messages + locals)), hasMore = s.hasMore + (chatId to page.hasMore))
            }
            _chatErrors.update { it - chatId }
        } catch (e: ApiException) {
            _chatErrors.update { it + (chatId to e.message.orEmpty()) }
        } finally {
            setLoading(chatId, false)
        }
    }

    /** Re-fetches the newest page and merges it (also refreshes expired media URLs). */
    suspend fun refreshNewest(chatId: String) {
        try {
            val page = api!!.messages(chatId, limit = PAGE_SIZE)
            chatState.update { s ->
                val existing = s.messages[chatId]
                if (existing == null) {
                    s.copy(messages = s.messages + (chatId to page.messages), hasMore = s.hasMore + (chatId to page.hasMore))
                } else {
                    val remote = existing.filter { !it.isLocal }
                    val locals = existing.filter { it.isLocal }
                    val firstNew = page.messages.firstOrNull()?.createdAt
                    val lastOld = remote.lastOrNull()?.createdAt
                    val keepOld = if (firstNew == null) emptyList()
                    else if (lastOld != null && lastOld < firstNew && page.hasMore) emptyList()
                    else remote.filter { it.createdAt < firstNew }
                    val merged = keepOld + page.messages + locals
                    s.copy(
                        messages = s.messages + (chatId to merged),
                        hasMore = if (keepOld.isEmpty()) s.hasMore + (chatId to page.hasMore) else s.hasMore,
                    )
                }
            }
            _chatErrors.update { it - chatId }
        } catch (e: ApiException) {
            if (chatState.value.messages[chatId] == null) _chatErrors.update { it + (chatId to e.message.orEmpty()) }
        }
    }

    suspend fun loadOlder(chatId: String) {
        val s = chatState.value
        if (s.hasMore[chatId] != true || chatId in _loadingChats.value) return
        val first = s.messages[chatId]?.firstOrNull { !it.isLocal } ?: return
        setLoading(chatId, true)
        try {
            val page = api!!.messages(chatId, beforeId = first.id, limit = PAGE_SIZE)
            chatState.update { st ->
                val cur = st.messages[chatId].orEmpty()
                val known = cur.map { it.id }.toSet()
                st.copy(
                    messages = st.messages + (chatId to (page.messages.filter { it.id !in known } + cur)),
                    hasMore = st.hasMore + (chatId to page.hasMore),
                )
            }
        } catch (e: ApiException) {
            toast(e.message.orEmpty())
        } finally {
            setLoading(chatId, false)
        }
    }

    suspend fun refreshPinned(chatId: String) {
        try {
            val page = api!!.messages(chatId, pinned = true, limit = 20)
            _pinned.update { it + (chatId to page.messages.filter { m -> !m.deletedForAll }) }
        } catch (_: ApiException) {
        }
    }

    fun markRead(chatId: String) {
        val c = chatById(chatId)
        if (c != null && c.unreadCount == 0 && !(c.lastMessage != null && c.lastMessage.senderId != myId && c.lastMessage.status != "read")) {
            // nothing unread; still fine to skip the call
            return
        }
        patchChat(chatId) { it.copy(unreadCount = 0) }
        scope.launch {
            try {
                api?.markRead(chatId)
            } catch (_: ApiException) {
            }
        }
    }

    private fun lockFor(chatId: String) = synchronized(sendLocks) { sendLocks.getOrPut(chatId) { Mutex() } }

    private fun localMessage(chatId: String, kind: String, body: String, reply: Message?, pending: PendingSend, localUri: String? = null): Message {
        val me = _me.value
        return Message(
            id = "local_" + UUID.randomUUID().toString().replace("-", ""),
            chatId = chatId,
            senderId = me?.id.orEmpty(),
            senderName = me?.displayName.orEmpty(),
            kind = kind,
            body = body,
            replyTo = reply?.let { ReplyRef(it.id, it.senderName, it.kind, previewBodyForReply(it)) },
            createdAt = Instant.now().toString(),
            localState = LocalState.Sending,
            localUri = localUri,
            retry = pending,
        )
    }

    private fun previewBodyForReply(m: Message) = when (m.kind) {
        "text" -> m.body
        else -> m.body.ifBlank { previewText(m) }
    }

    private fun addLocal(m: Message) = chatState.update { s ->
        val cur = s.messages[m.chatId]
        if (cur == null) s else s.copy(messages = s.messages + (m.chatId to (cur + m)))
    }

    private fun patchLocal(chatId: String, id: String, f: (Message) -> Message) = chatState.update { s ->
        val cur = s.messages[chatId] ?: return@update s
        s.copy(messages = s.messages + (chatId to cur.map { if (it.id == id) f(it) else it }))
    }

    private fun removeLocal(chatId: String, id: String) = chatState.update { s ->
        val cur = s.messages[chatId] ?: return@update s
        s.copy(messages = s.messages + (chatId to cur.filter { it.id != id }))
    }

    private fun deliver(chatId: String, localId: String, real: Message) {
        chatState.update { s ->
            val cur = s.messages[chatId]
            val withoutLocal = cur?.filter { it.id != localId }
            val next = withoutLocal?.let { upsertMessage(it, real) }
            val st = if (next == null) s else s.copy(messages = s.messages + (chatId to next))
            reduce(st, WsEvent.MessageNew(real), ReduceContext(myId, chatId, System.currentTimeMillis()))
        }
    }

    suspend fun ensureLoaded(chatId: String) {
        if (chatState.value.messages[chatId] == null) loadInitial(chatId)
    }

    fun sendText(chatId: String, body: String, reply: Message?) {
        val text = body.trim()
        if (text.isEmpty()) return
        val pending = PendingSend("text", text, reply?.id)
        val local = localMessage(chatId, "text", text, reply, pending)
        scope.launch {
            ensureLoaded(chatId)
            addLocal(local)
            runSend(local)
        }
    }

    fun sendSticker(chatId: String, sticker: StickerRef, reply: Message?) {
        val pending = PendingSend("sticker", "", reply?.id, stickerId = sticker.id)
        val local = localMessage(chatId, "sticker", "", reply, pending).copy(sticker = sticker)
        scope.launch {
            ensureLoaded(chatId)
            addLocal(local)
            runSend(local)
        }
    }

    fun sendMedia(chatId: String, uri: Uri, caption: String, reply: Message?, forceKind: String? = null, durationMs: Long? = null) {
        val meta = queryMeta(app.contentResolver, uri)
        val kind = forceKind ?: categoryForMime(meta.mime, meta.name)
        val pending = PendingSend(kind, caption.trim(), reply?.id, localUri = uri.toString(), mimeType = meta.mime, fileName = meta.name, durationMs = durationMs)
        val local = localMessage(chatId, kind, caption.trim(), reply, pending, uri.toString()).copy(
            media = MediaRef(id = "", filename = meta.name, mimeType = meta.mime, category = kind, sizeBytes = meta.size, durationMs = durationMs),
        )
        scope.launch {
            ensureLoaded(chatId)
            addLocal(local)
            runSend(local)
        }
    }

    fun retrySend(m: Message) {
        if (m.retry == null) return
        patchLocal(m.chatId, m.id) { it.copy(localState = LocalState.Sending, progress = 0f) }
        scope.launch { runSend(m.copy(localState = LocalState.Sending)) }
    }

    fun discardLocal(m: Message) = removeLocal(m.chatId, m.id)

    /** A 403 is an answer, not bad luck: the server's sentence stays with the message and it isn't sent again. */
    private fun Message.failed(e: ApiException) =
        if (e.isForbidden) copy(localState = LocalState.Failed, retry = null, refusal = e.message) else copy(localState = LocalState.Failed)

    private suspend fun runSend(local: Message) {
        val p = local.retry ?: return
        val a = api ?: return
        lockFor(local.chatId).withLock {
            try {
                val real = when (p.kind) {
                    "text" -> a.sendMessage(local.chatId, kind = "text", body = p.body, replyToId = p.replyToId)
                    "sticker" -> a.sendMessage(local.chatId, kind = "sticker", stickerId = p.stickerId, replyToId = p.replyToId)
                    else -> {
                        val uri = Uri.parse(p.localUri)
                        val body = uriBody(app.contentResolver, uri, p.mimeType)
                        val media = a.upload(body, p.fileName ?: "file", local.chatId, p.kind) { prog ->
                            patchLocal(local.chatId, local.id) { it.copy(progress = prog) }
                        }
                        a.sendMessage(local.chatId, kind = p.kind, body = p.body.ifBlank { null }, mediaId = media.id, replyToId = p.replyToId)
                    }
                }
                deliver(local.chatId, local.id, real)
            } catch (e: ApiException) {
                patchLocal(local.chatId, local.id) { it.failed(e) }
                if (e.isUnauthorized.not()) toast(e.message.orEmpty())
            } catch (e: Exception) {
                patchLocal(local.chatId, local.id) { it.copy(localState = LocalState.Failed) }
                toast("Couldn't send: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun editMessage(m: Message, body: String) {
        val text = body.trim()
        if (text.isEmpty() || text == m.body) return
        val old = m
        replaceMessage(m.copy(body = text, editedAt = Instant.now().toString()))
        scope.launch {
            try {
                replaceMessage(api!!.editMessage(m.id, text))
            } catch (e: ApiException) {
                replaceMessage(old)
                toast(e.message.orEmpty())
            }
        }
    }

    fun replaceMessage(m: Message) {
        chatState.update { reduce(it, WsEvent.MessageUpdate(m), ctx()) }
        if (_pinned.value.containsKey(m.chatId)) {
            _pinned.update { map -> map + (m.chatId to map[m.chatId].orEmpty().let { l -> if (m.pinned) (if (l.any { it.id == m.id }) l.map { x -> if (x.id == m.id) m else x } else l + m) else l.filter { it.id != m.id } }) }
        }
    }

    fun deleteMessage(m: Message, everyone: Boolean) {
        if (m.isLocal) { removeLocal(m.chatId, m.id); return }
        val snapshot = chatState.value
        chatState.update { reduce(it, WsEvent.MessageDelete(m.chatId, m.id, if (everyone) "everyone" else "me"), ctx()) }
        scope.launch {
            try {
                api!!.deleteMessage(m.id, if (everyone) "everyone" else "me")
                refreshPinned(m.chatId)
            } catch (e: ApiException) {
                chatState.value = snapshot
                toast(e.message.orEmpty())
            }
        }
    }

    fun react(m: Message, emoji: String) {
        if (m.isLocal) return
        val mine = m.reactions.firstOrNull { it.emoji == emoji }?.userIds?.contains(myId) == true
        val optimistic = if (mine) {
            m.reactions.mapNotNull { r -> if (r.emoji == emoji) r.copy(userIds = r.userIds - myId).takeIf { it.userIds.isNotEmpty() } else r }
        } else if (m.reactions.any { it.emoji == emoji }) {
            m.reactions.map { if (it.emoji == emoji) it.copy(userIds = it.userIds + myId) else it }
        } else m.reactions + Reaction(emoji, listOf(myId))
        chatState.update { reduce(it, WsEvent.MessageReaction(m.chatId, m.id, optimistic), ctx()) }
        scope.launch {
            try {
                val server = api!!.react(m.id, emoji)
                chatState.update { reduce(it, WsEvent.MessageReaction(m.chatId, m.id, server), ctx()) }
            } catch (e: ApiException) {
                chatState.update { reduce(it, WsEvent.MessageReaction(m.chatId, m.id, m.reactions), ctx()) }
                toast(e.message.orEmpty())
            }
        }
    }

    fun setPinned(m: Message, pinned: Boolean) {
        if (m.isLocal) return
        replaceMessage(m.copy(pinned = pinned))
        scope.launch {
            try {
                api!!.pin(m.id, pinned)
                refreshPinned(m.chatId)
            } catch (e: ApiException) {
                replaceMessage(m)
                toast(e.message.orEmpty())
            }
        }
    }

    fun setStarred(m: Message, starred: Boolean) {
        if (m.isLocal) return
        replaceMessage(m.copy(starred = starred))
        scope.launch {
            try {
                api!!.star(m.id, starred)
            } catch (e: ApiException) {
                replaceMessage(m)
                toast(e.message.orEmpty())
            }
        }
    }

    fun forward(m: Message, chatIds: List<String>) {
        scope.launch {
            var ok = 0
            for (id in chatIds) {
                try {
                    val sent = api!!.sendMessage(id, forwardedFromId = m.id)
                    chatState.update { reduce(it, WsEvent.MessageNew(sent), ReduceContext(myId, id, System.currentTimeMillis())) }
                    ok++
                } catch (e: ApiException) {
                    toast(e.message.orEmpty())
                }
            }
            if (ok > 0) toast(if (ok == 1) "Forwarded" else "Forwarded to $ok chats")
        }
    }

    // typing: send true at most every 2.5 s while typing, false after 3 s of silence
    private var typingJob: Job? = null
    private var typingSentAt = 0L
    private var typingChat: String? = null

    fun onComposerChanged(chatId: String, text: String) {
        if (text.isBlank()) { stopTyping(chatId); return }
        val now = System.currentTimeMillis()
        if (typingChat != chatId || now - typingSentAt > 2500) {
            typingChat?.takeIf { it != chatId }?.let { ws.sendTyping(it, false) }
            ws.sendTyping(chatId, true)
            typingSentAt = now
            typingChat = chatId
        }
        typingJob?.cancel()
        typingJob = scope.launch {
            delay(3000)
            stopTyping(chatId)
        }
    }

    fun stopTyping(chatId: String) {
        typingJob?.cancel()
        if (typingChat == chatId) {
            ws.sendTyping(chatId, false)
            typingChat = null
        }
    }

    // ------------------------------------------------------------------ drafts

    // Unsent composer text per chat, so it survives leaving the chat (e.g. for the agent profile) and live updates.
    private val drafts = HashMap<String, String>()

    fun draft(chatId: String): String = drafts[chatId].orEmpty()

    fun setDraft(chatId: String, text: String) {
        if (text.isEmpty()) drafts.remove(chatId) else drafts[chatId] = text
    }

    /** Prefilled composer text (chat id, text); a chat screen that is already showing picks it up from here. */
    private val _prefills = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 4)
    val prefills: SharedFlow<Pair<String, String>> = _prefills

    fun prefillDraft(chatId: String, text: String) {
        setDraft(chatId, text)
        _prefills.tryEmit(chatId to text)
    }

    // ------------------------------------------------------------------ agents

    /** Loads `GET /agents`; false when it failed. */
    suspend fun refreshAgents(): Boolean = try {
        _agents.value = api!!.agents().filter { it.agent?.disabled != true }
        true
    } catch (_: ApiException) {
        false
    }

    fun directChatWith(userId: String): Chat? =
        chatState.value.chats.firstOrNull { !it.isGroup && it.members.any { m -> m.userId == userId } }

    /** My direct chat with an agent, made if needed (the same way a contact opens one). */
    suspend fun openAgentChat(agentId: String): Chat? = directChatWith(agentId) ?: openDirect(agentId)

    suspend fun agentProfile(agentId: String): ProfileEnvelope = api!!.agentProfile(agentId)

    /** CONTRACT §10 "Agent actions": stop, undo (value = commit) or new_conversation. Shows [done] when it worked. */
    suspend fun agentAction(agentId: String, action: String, done: String, value: String? = null, chatId: String? = directChatWith(agentId)?.id): Boolean = try {
        api!!.agentAction(agentId, action, value, chatId)
        toast(done)
        true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    fun pressButton(m: Message, buttonId: String) {
        scope.launch {
            try {
                replaceMessage(api!!.press(m.id, buttonId))
            } catch (e: ApiException) {
                toast(e.message.orEmpty())
            }
        }
    }

    // ------------------------------------------------------------------ contacts

    suspend fun refreshUsers(q: String = "") {
        try {
            val list = api!!.users(q)
            if (q.isEmpty()) _users.value = list
            _blocked.value = list.filter { it.isBlocked }.ifEmpty { _blocked.value.filter { b -> list.any { it.id == b.id && it.isBlocked } } }
        } catch (e: ApiException) {
            toast(e.message.orEmpty())
        }
    }

    suspend fun refreshBlocked() {
        try {
            _blocked.value = api!!.blocked()
        } catch (_: ApiException) {
        }
    }

    suspend fun block(userId: String, block: Boolean): Boolean = try {
        if (block) api!!.block(userId) else api!!.unblock(userId)
        _users.update { l -> l.map { if (it.id == userId) it.copy(isBlocked = block) else it } }
        refreshBlocked()
        true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    suspend fun updateProfile(name: String, about: String, status: String, avatarMediaId: String? = null): Boolean = try {
        val u = api!!.updateMe(name.trim(), about.trim(), status.trim(), avatarMediaId)
        _me.value = u
        tokens.cacheMe(app, u)
        true
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); false
    }

    suspend fun uploadAvatar(uri: Uri): String? = try {
        val meta = queryMeta(app.contentResolver, uri)
        api!!.upload(uriBody(app.contentResolver, uri, meta.mime), meta.name, null, "avatar").id
    } catch (e: ApiException) {
        toast(e.message.orEmpty()); null
    }

    suspend fun refreshStickers() {
        try {
            _packs.value = api!!.stickerPacks()
        } catch (_: ApiException) {
        }
    }

    // ------------------------------------------------------------------ downloads

    private val downloadLocks = HashMap<String, Mutex>()

    /** Downloads media into the cache folder (once) and returns the file. */
    suspend fun downloadMedia(media: MediaRef, chatId: String? = null): File {
        val safe = media.filename.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file" }
        val dir = File(app.cacheDir, "media/${media.id}")
        val dest = File(dir, safe)
        if (dest.exists() && dest.length() > 0) return dest
        val lock = synchronized(downloadLocks) { downloadLocks.getOrPut(media.id) { Mutex() } }
        return lock.withLock {
            if (dest.exists() && dest.length() > 0) return@withLock dest
            try {
                api!!.download(abs(media.downloadUrl.ifBlank { media.url })!!, dest)
            } catch (e: ApiException) {
                if (e.isForbidden && chatId != null) {
                    refreshNewest(chatId)
                    val fresh = chatState.value.messages[chatId]?.firstOrNull { it.media?.id == media.id }?.media
                    if (fresh != null) return@withLock api!!.download(abs(fresh.downloadUrl.ifBlank { fresh.url })!!, dest)
                }
                throw e
            }
        }
    }

    // ------------------------------------------------------------------ calls

    suspend fun refreshCalls() {
        try {
            _calls.value = api!!.calls()
        } catch (_: ApiException) {
        }
    }

    /** A ringing call from the live connection or the feed becomes the incoming call, unless I'm busy. */
    fun offerIncoming(call: CallInfo) {
        if (call.isTerminal || call.callerId == myId) return
        if (callManager.state.value.call != null) return
        _incoming.value = call
    }

    private fun onCallUpdate(call: CallInfo) {
        if (_incoming.value?.id == call.id && call.status != "ringing") _incoming.value = null
        if (_incoming.value?.id == call.id && call.participants.contains(myId)) _incoming.value = null
        scope.launch { callManager.handleCallUpdate(call) }
        if (call.isTerminal) scope.launch { refreshCalls() }
    }

    fun clearIncoming() { _incoming.value = null }

    suspend fun startCall(chat: Chat, video: Boolean): Boolean {
        if (callManager.state.value.call != null) return false
        return try {
            val call = api!!.startCall(chat.id, if (video) "video" else "voice")
            callManager.startOrJoin(call, video)
            true
        } catch (e: ApiException) {
            toast(e.message.orEmpty()); false
        }
    }

    /** Debug hook: shows the incoming-call screen with a made-up caller. */
    fun showDemoIncoming(video: Boolean = true) {
        _incoming.value = CallInfo(
            id = "demo", chatId = "demo", chatName = "Sara Okafor", callerId = "demo_a", callerName = "Sara Okafor",
            callType = if (video) "video" else "voice", status = "ringing", participants = listOf("demo_a"),
        )
    }

    // Accept, decline and hang-up close the screen whose coroutine scope called them, so the work runs in the
    // store's own scope; otherwise the request to the server is cancelled along with the screen.
    suspend fun acceptIncoming(call: CallInfo, video: Boolean): Boolean = scope.async {
        _incoming.value = null
        if (call.id == "demo") {
            callManager.startDemo(video)
            return@async true
        }
        try {
            val joined = api!!.joinCall(call.id)
            callManager.startOrJoin(joined, video)
            true
        } catch (e: ApiException) {
            toast(e.message.orEmpty()); false
        }
    }.await()

    suspend fun declineIncoming(call: CallInfo) {
        _incoming.value = null
        if (call.id == "demo") return
        scope.launch {
            runCatching { api?.declineCall(call.id) }
            refreshCalls()
        }.join()
    }

    suspend fun hangUp() {
        val id = callManager.state.value.call?.id
        callManager.cleanup()
        if (id == null || id == "demo") return
        scope.launch {
            runCatching { api?.endCall(id) }
            refreshCalls()
        }.join()
    }

    // CallHost
    override val myUserId: String get() = myId
    override fun sendSignal(callId: String, target: String, type: String, payload: JsonElement) =
        ws.sendCallSignal(callId, target, type, payload)

    override suspend fun iceServers(): List<IceServer> = try {
        api!!.callConfig().iceServers
    } catch (_: Exception) {
        emptyList()
    }

    override fun userName(userId: String): String =
        chatState.value.chats.flatMap { it.members }.firstOrNull { it.userId == userId }?.displayName
            ?: _users.value.firstOrNull { it.id == userId }?.displayName ?: "Participant"

    override fun userAvatar(userId: String): String? =
        abs(chatState.value.chats.flatMap { it.members }.firstOrNull { it.userId == userId }?.avatarUrl
            ?: _users.value.firstOrNull { it.id == userId }?.avatarUrl)

    companion object {
        const val PAGE_SIZE = 50
    }
}

// ---------------------------------------------------------------------- uri helpers

data class UriMeta(val name: String, val mime: String, val size: Long)

fun queryMeta(cr: ContentResolver, uri: Uri): UriMeta {
    var name = uri.lastPathSegment ?: "file"
    var size = -1L
    if (uri.scheme == "content") {
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { name = c.getString(it) ?: name }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { if (!c.isNull(it)) size = c.getLong(it) }
                }
            }
        } catch (_: Exception) {
        }
    } else if (uri.scheme == "file") {
        val f = File(uri.path.orEmpty())
        name = f.name
        size = f.length()
    }
    name = name.substringAfterLast('/')
    var mime = cr.getType(uri)
    if (mime.isNullOrBlank() || mime == "application/octet-stream") {
        val ext = MimeTypeMap.getFileExtensionFromUrl(name).ifBlank { name.substringAfterLast('.', "") }
        mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: mime ?: "application/octet-stream"
    }
    return UriMeta(name, mime, size)
}

/** Streams a content/file URI as a request body without loading it into memory. */
fun uriBody(cr: ContentResolver, uri: Uri, mime: String?): RequestBody {
    val size = queryMeta(cr, uri).size
    return object : RequestBody() {
        override fun contentType() = (mime ?: "application/octet-stream").toMediaTypeOrNull()
        override fun contentLength() = size
        override fun writeTo(sink: BufferedSink) {
            val input = cr.openInputStream(uri) ?: throw java.io.IOException("Can't read that file")
            input.source().use { sink.writeAll(it) }
        }
    }
}

/** Called from the Application's process lifecycle observer. */
fun PingsetStore.setForeground(foreground: Boolean) {
    inForeground.value = foreground
    if (phase.value != Phase.SignedIn) return
    val url = tokens.serverUrl()
    val t = tokens.load()
    if (foreground) {
        scope.launch { checkRights() }
        if (url != null && t != null && mayChat) {
            ws.connect(url, t)
            ws.reconnectNow()
        }
    } else if (!prefsStore.prefs.value.stayConnected && callManager.state.value.call == null) {
        ws.disconnect()
    }
}
