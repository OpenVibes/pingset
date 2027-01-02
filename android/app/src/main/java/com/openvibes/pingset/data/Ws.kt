package com.openvibes.pingset.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class WsStatus { Closed, Connecting, Open }

/** Seconds to wait before reconnect attempt number [attempt] (0-based): 1, 2, 4, 8, 16, 30, 30… */
fun backoffSeconds(attempt: Int): Int = minOf(30, 1 shl attempt.coerceIn(0, 5))

/** Close codes the server uses for "your session is no good" (CONTRACT §8 and the web client). */
fun isSignedOutCode(code: Int) = code == 4401 || code == 4001 || code == 4003

/** The server took the connection away because of this person's rights, not because of the session. */
fun isRefusedCode(code: Int) = code == 4403

/**
 * The close code for an upgrade the server answered with plain HTTP. 403 means "not allowed now" and, since a refused
 * upgrade has no other number, sometimes a dead session too: `/auth/me` tells which.
 */
fun rejectedUpgradeCode(http: Int?) = when (http) {
    401 -> 4401
    403 -> 4403
    else -> -1
}

/**
 * Auto-reconnecting WebSocket. Emits parsed [WsEvent]s; calls [onSignedOut] on auth rejection, [onRefused] when rights
 * changed or are missing (it goes on trying, with the usual waits, until [disconnect]) and
 * [onReconnected] each time a connection (after the first) opens so callers can resync.
 */
class WsClient(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
) {
    private val _status = MutableStateFlow(WsStatus.Closed)
    val status: StateFlow<WsStatus> = _status

    private val _events = MutableSharedFlow<WsEvent>(extraBufferCapacity = 512)
    val events: SharedFlow<WsEvent> = _events

    var onSignedOut: () -> Unit = {}
    var onRefused: () -> Unit = {}
    var onOpened: (isReconnect: Boolean) -> Unit = {}

    private var socket: WebSocket? = null
    private var baseUrl: String = ""
    private var token: String = ""
    private var wanted = false
    private var attempts = 0
    private var everOpened = false
    private var reconnectJob: Job? = null
    private var pingJob: Job? = null
    private var generation = 0

    @Synchronized
    fun connect(baseUrl: String, token: String) {
        // Closed but wanted: the next attempt is already waiting its turn (reconnectNow skips the wait).
        if (wanted && this.baseUrl == baseUrl && this.token == token) return
        this.baseUrl = baseUrl
        this.token = token
        wanted = true
        everOpened = false
        open()
    }

    @Synchronized
    fun disconnect() {
        wanted = false
        reconnectJob?.cancel()
        pingJob?.cancel()
        generation++
        socket?.close(1000, "client_disconnect")
        socket = null
        _status.value = WsStatus.Closed
    }

    /** Called when the network comes back: skip the backoff wait. */
    @Synchronized
    fun reconnectNow() {
        if (!wanted || _status.value == WsStatus.Open || _status.value == WsStatus.Connecting) return
        reconnectJob?.cancel()
        attempts = 0
        open()
    }

    @Synchronized
    private fun open() {
        val gen = ++generation
        socket?.cancel()
        _status.value = WsStatus.Connecting
        val req = try {
            Request.Builder().url(wsUrl(baseUrl, token).replaceFirst("ws", "http")).build()
        } catch (_: Exception) {
            _status.value = WsStatus.Closed
            return
        }
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (gen != generation) return
                attempts = 0
                _status.value = WsStatus.Open
                val reconnect = everOpened
                everOpened = true
                startPing(gen)
                onOpened(reconnect)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (gen != generation) return
                parseWsEvent(text)?.let { _events.tryEmit(it) }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (gen != generation) return
                handleClosed(code)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (gen != generation) return
                handleClosed(rejectedUpgradeCode(response?.code))
            }
        })
    }

    private fun startPing(gen: Int) {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (gen == generation) {
                delay(25_000)
                send(buildJsonObject { put("type", "ping") })
            }
        }
    }

    @Synchronized
    private fun handleClosed(code: Int) {
        pingJob?.cancel()
        socket = null
        _status.value = WsStatus.Closed
        if (isSignedOutCode(code)) {
            wanted = false
            onSignedOut()
            return
        }
        if (!wanted) return
        if (isRefusedCode(code)) onRefused()
        val wait = backoffSeconds(attempts++)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(wait * 1000L)
            synchronized(this@WsClient) { if (wanted && _status.value == WsStatus.Closed) open() }
        }
    }

    fun send(obj: JsonObject): Boolean = socket?.send(PingsetJson.encodeToString(JsonObject.serializer(), obj)) ?: false

    fun sendTyping(chatId: String, typing: Boolean) = send(buildJsonObject {
        put("type", "typing"); put("chat_id", chatId); put("is_typing", typing)
    })

    fun sendRead(chatId: String, messageId: String? = null) = send(buildJsonObject {
        put("type", "read"); put("chat_id", chatId); messageId?.let { put("message_id", it) }
    })

    fun sendCallSignal(callId: String, targetUserId: String, signalType: String, payload: JsonElement) = send(buildJsonObject {
        put("type", "call.signal"); put("call_id", callId); put("target_user_id", targetUserId)
        put("signal_type", signalType); put("payload", payload)
    })
}
