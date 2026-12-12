package com.openvibes.pingset.calls

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.openvibes.pingset.data.CallInfo
import com.openvibes.pingset.data.IceServer
import com.openvibes.pingset.service.CallService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What [CallManager] needs from the rest of the app. */
interface CallHost {
    val myUserId: String
    fun sendSignal(callId: String, target: String, type: String, payload: JsonElement): Boolean
    suspend fun iceServers(): List<IceServer>
    fun userName(userId: String): String
    fun userAvatar(userId: String): String?
}

data class CallPeer(
    val userId: String,
    val name: String,
    val avatarUrl: String?,
    val muted: Boolean = false,
    val videoEnabled: Boolean = false,
    val connection: String = "new",
    val video: VideoTrack? = null,
)

data class CallUiState(
    val call: CallInfo? = null,
    val demo: Boolean = false,
    val peers: List<CallPeer> = emptyList(),
    val muted: Boolean = false,
    val cameraEnabled: Boolean = false,
    val speakerOn: Boolean = false,
    val frontCamera: Boolean = true,
    val localVideo: VideoTrack? = null,
    val mediaError: String = "",
    val connectedAtMs: Long? = null,
) {
    val isVideo: Boolean get() = call?.isVideo == true
    val anyConnected: Boolean get() = peers.any { it.connection == "connected" }
}

/**
 * Mirrors `web/webrtc.js`: one peer connection per other participant, the joiner offers to
 * everyone already in the call, newcomers are offered to only when myId < theirId.
 * All mutations happen on the main scope; WebRTC callbacks hop onto it.
 */
class CallManager(
    private val app: Application,
    private val scope: CoroutineScope,
    private val host: CallHost,
) {
    private val _state = MutableStateFlow(CallUiState())
    val state: StateFlow<CallUiState> = _state

    val eglBase: EglBase by lazy { EglBase.create() }

    private var factory: PeerConnectionFactory? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var capturer: CameraVideoCapturer? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var iceServers: List<PeerConnection.IceServer> = emptyList()

    private class Peer(val userId: String, val pc: PeerConnection) {
        val pendingIce = mutableListOf<IceCandidate>()
        var muted = false
        var videoEnabled = false
        var remoteVideo: VideoTrack? = null
        var videoSender: RtpSender? = null
        var deferredOffer: String? = null
        var connection = "new"
    }

    private val peers = LinkedHashMap<String, Peer>()
    private var audioManager: AudioManager? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var proximityLock: PowerManager.WakeLock? = null
    private var tickJob: Job? = null

    // ------------------------------------------------------------ public API

    suspend fun startOrJoin(call: CallInfo, withVideo: Boolean) {
        cleanup(stopService = false)
        _state.value = CallUiState(call = call, speakerOn = withVideo)
        CallService.start(app, withVideo)
        ensureFactory()
        iceServers = toRtcServers(host.iceServers())
        acquireLocalMedia(withVideo)
        applyAudioRoute()
        emit()
        for (peerId in initialPeers(call, host.myUserId)) connectPeer(peerId, createOffer = true)
        emit()
    }

    suspend fun handleCallUpdate(call: CallInfo) {
        val cur = _state.value.call ?: return
        if (cur.id != call.id) return
        _state.update { it.copy(call = call) }
        if (_state.value.demo) return
        if (isCallOver(call.status)) {
            cleanup()
            return
        }
        val plan = planPeers(call, host.myUserId, peers.keys.toSet())
        plan.remove.forEach { removePeer(it) }
        plan.offerTo.forEach { connectPeer(it, createOffer = true) }
        emit()
    }

    fun handleSignal(callId: String, from: String, type: String, payload: JsonElement?) {
        scope.launch { processSignal(callId, from, type, payload) }
    }

    fun toggleMute() {
        val t = audioTrack ?: return
        val muted = !_state.value.muted
        t.setEnabled(!muted)
        _state.update { it.copy(muted = muted) }
        sendMediaState(null)
        updateProximity()
    }

    /** The caller must hold CAMERA permission before turning the camera on. */
    fun toggleCamera() {
        if (_state.value.demo) {
            _state.update { it.copy(cameraEnabled = !it.cameraEnabled) }
            return
        }
        if (_state.value.cameraEnabled) {
            videoTrack?.setEnabled(false)
            runCatching { capturer?.stopCapture() }
            _state.update { it.copy(cameraEnabled = false, localVideo = null) }
        } else {
            if (videoTrack == null && !startCamera()) {
                _state.update { it.copy(mediaError = "Could not enable camera") }
                return
            }
            if (videoTrack != null && capturer != null) {
                runCatching { capturer?.startCapture(1280, 720, 30) }
                videoTrack?.setEnabled(true)
            }
            peers.values.forEach { p -> p.videoSender?.setTrack(videoTrack, false) }
            _state.update { it.copy(cameraEnabled = true, localVideo = videoTrack) }
        }
        sendMediaState(null)
        applyAudioRoute()
    }

    fun switchCamera() {
        if (_state.value.demo) return
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                _state.update { it.copy(frontCamera = isFrontCamera) }
            }

            override fun onCameraSwitchError(errorDescription: String?) {}
        })
    }

    fun toggleSpeaker() {
        _state.update { it.copy(speakerOn = !it.speakerOn) }
        applyAudioRoute()
    }

    /** Debug only: an in-call screen with fake participants and no media. */
    fun startDemo(video: Boolean) {
        cleanup(stopService = false)
        val call = CallInfo(
            id = "demo", chatId = "demo", chatName = "Weekend trip", callerId = "demo_a", callerName = "Sara Okafor",
            callType = if (video) "video" else "voice", status = "active", participants = listOf("me", "demo_a", "demo_b"),
        )
        _state.value = CallUiState(
            call = call, demo = true, speakerOn = video, cameraEnabled = video,
            peers = listOf(
                CallPeer("demo_a", "Sara Okafor", null, videoEnabled = video, connection = "connected"),
                CallPeer("demo_b", "Leo Park", null, muted = true, connection = "connected"),
            ),
            connectedAtMs = System.currentTimeMillis() - 83_000,
        )
    }

    fun cleanup(stopService: Boolean = true) {
        tickJob?.cancel()
        peers.keys.toList().forEach { removePeer(it) }
        runCatching { capturer?.stopCapture() }
        runCatching { capturer?.dispose() }
        capturer = null
        runCatching { surfaceHelper?.dispose() }
        surfaceHelper = null
        runCatching { videoTrack?.dispose() }
        videoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        releaseAudio()
        _state.value = CallUiState()
        if (stopService) CallService.stop(app)
    }

    // ------------------------------------------------------------ setup

    private fun ensureFactory() {
        if (factory != null) return
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app).createInitializationOptions())
        val adm = JavaAudioDeviceModule.builder(app)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    private fun toRtcServers(list: List<IceServer>): List<PeerConnection.IceServer> {
        val mapped = list.mapNotNull { s ->
            val urls: List<String> = when (val u = s.urls) {
                is JsonPrimitive -> listOfNotNull(u.content.takeIf { it.isNotBlank() })
                is JsonArray -> u.mapNotNull { (it as? JsonPrimitive)?.content }
                else -> emptyList()
            }
            if (urls.isEmpty()) null
            else PeerConnection.IceServer.builder(urls).apply {
                s.username?.let { setUsername(it) }
                s.credential?.let { setPassword(it) }
            }.createIceServer()
        }
        return mapped.ifEmpty { listOf(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()) }
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    private fun acquireLocalMedia(wantVideo: Boolean) {
        val f = factory!!
        var error = ""
        var muted = false
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            val c = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            }
            audioSource = f.createAudioSource(c)
            audioTrack = f.createAudioTrack("audio0", audioSource)
        } else {
            error = "Microphone permission denied — joined in listen-only mode."
            muted = true
        }
        var camera = false
        if (wantVideo) {
            if (hasPermission(Manifest.permission.CAMERA) && startCamera()) {
                camera = true
            } else {
                error = if (error.isEmpty()) "Camera unavailable — joined with audio only." else error
            }
        }
        _state.update { it.copy(mediaError = error, muted = muted, cameraEnabled = camera, localVideo = if (camera) videoTrack else null) }
    }

    private fun startCamera(): Boolean {
        val f = factory ?: return false
        if (!hasPermission(Manifest.permission.CAMERA)) return false
        return try {
            val enumerator = Camera2Enumerator(app)
            val name = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) } ?: enumerator.deviceNames.firstOrNull() ?: return false
            val cap = enumerator.createCapturer(name, null) ?: return false
            val helper = SurfaceTextureHelper.create("pingset-capture", eglBase.eglBaseContext)
            val source = f.createVideoSource(false)
            cap.initialize(helper, app, source.capturerObserver)
            cap.startCapture(1280, 720, 30)
            capturer = cap
            surfaceHelper = helper
            videoSource = source
            videoTrack = f.createVideoTrack("video0", source)
            _state.update { it.copy(frontCamera = enumerator.isFrontFacing(name)) }
            true
        } catch (_: Exception) {
            false
        }
    }

    // ------------------------------------------------------------ peers

    private fun createPeer(userId: String): Peer? {
        val f = factory ?: return null
        val call = _state.value.call ?: return null
        val cfg = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        lateinit var peer: Peer
        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) {
                host.sendSignal(call.id, userId, "ice", icePayload(c.sdp, c.sdpMid, c.sdpMLineIndex))
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                scope.launch {
                    if (track is VideoTrack) {
                        peer.remoteVideo = track
                        peer.videoEnabled = true
                    }
                    emit()
                }
            }

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {}

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                scope.launch {
                    peer.connection = when (newState) {
                        PeerConnection.PeerConnectionState.CONNECTED -> "connected"
                        PeerConnection.PeerConnectionState.CONNECTING -> "connecting"
                        PeerConnection.PeerConnectionState.DISCONNECTED -> "disconnected"
                        PeerConnection.PeerConnectionState.FAILED -> "failed"
                        PeerConnection.PeerConnectionState.CLOSED -> "closed"
                        else -> "new"
                    }
                    if (newState == PeerConnection.PeerConnectionState.CONNECTED && _state.value.connectedAtMs == null) {
                        _state.update { it.copy(connectedAtMs = System.currentTimeMillis()) }
                    }
                    emit()
                }
            }

            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(s: org.webrtc.MediaStream?) {}
            override fun onDataChannel(d: org.webrtc.DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        }
        val pc = f.createPeerConnection(cfg, observer) ?: return null
        peer = Peer(userId, pc)
        val streamIds = listOf("pingset-local")
        audioTrack?.let { pc.addTrack(it, streamIds) }
        // Always a send/recv video transceiver so the camera can be switched on later without renegotiation.
        val tr = pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV, streamIds),
        )
        peer.videoSender = tr.sender
        if (_state.value.cameraEnabled) videoTrack?.let { tr.sender.setTrack(it, false) }
        peers[userId] = peer
        return peer
    }

    private suspend fun connectPeer(userId: String, createOffer: Boolean) {
        val peer = peers[userId] ?: createPeer(userId) ?: return
        if (!createOffer) return
        val call = _state.value.call ?: return
        try {
            val c = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
            }
            val offer = peer.pc.createOfferSuspend(c)
            peer.pc.setLocalSuspend(offer)
            host.sendSignal(call.id, userId, "offer", sdpPayload("offer", offer.description))
        } catch (_: Exception) {
            // the other side will retry via its own offer
        }
    }

    private suspend fun processSignal(callId: String, from: String, type: String, payload: JsonElement?) {
        val call = _state.value.call ?: return
        if (call.id != callId || from.isEmpty() || from == host.myUserId || _state.value.demo) return

        if (type == "media_state") {
            val peer = peers[from] ?: return
            val o = payload as? JsonObject ?: return
            (o["muted"] as? JsonPrimitive)?.booleanOrNull?.let { peer.muted = it }
            (o["videoEnabled"] as? JsonPrimitive)?.booleanOrNull?.let { peer.videoEnabled = it }
            emit()
            return
        }

        val peer = peers[from] ?: createPeer(from) ?: return
        try {
            when (type) {
                "offer" -> {
                    val sdp = parseSdp(payload) ?: return
                    if (peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                        // Both sides offered at once. The smaller id keeps its offer; the other yields (after a short grace
                        // period, because a web client always accepts the incoming offer on its own).
                        if (keepsOfferInGlare(host.myUserId, from)) return
                        peer.deferredOffer = sdp
                        scope.launch {
                            delay(1500)
                            val deferred = peer.deferredOffer
                            if (deferred != null && peers[from] === peer && peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                                peer.deferredOffer = null
                                peer.pc.setLocalSuspend(SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                                acceptOffer(peer, call.id, deferred)
                            }
                        }
                        return
                    }
                    acceptOffer(peer, call.id, sdp)
                }
                "answer" -> {
                    val sdp = parseSdp(payload) ?: return
                    if (peer.pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                        peer.deferredOffer = null
                        peer.pc.setRemoteSuspend(SessionDescription(SessionDescription.Type.ANSWER, sdp))
                        flushIce(peer)
                        sendMediaState(from)
                    }
                }
                "ice" -> {
                    val ice = parseIcePayload(payload) ?: return
                    val cand = IceCandidate(ice.sdpMid, ice.sdpMLineIndex, ice.candidate)
                    if (peer.pc.remoteDescription != null) peer.pc.addIceCandidate(cand) else peer.pendingIce.add(cand)
                }
            }
        } catch (_: Exception) {
            // a stale or malformed signal must not kill the call
        }
        emit()
    }

    private suspend fun acceptOffer(peer: Peer, callId: String, sdp: String) {
        peer.pc.setRemoteSuspend(SessionDescription(SessionDescription.Type.OFFER, sdp))
        flushIce(peer)
        val answer = peer.pc.createAnswerSuspend(MediaConstraints())
        peer.pc.setLocalSuspend(answer)
        host.sendSignal(callId, peer.userId, "answer", sdpPayload("answer", answer.description))
        sendMediaState(peer.userId)
    }

    private fun flushIce(peer: Peer) {
        while (peer.pendingIce.isNotEmpty()) {
            runCatching { peer.pc.addIceCandidate(peer.pendingIce.removeAt(0)) }
        }
    }

    private fun removePeer(userId: String) {
        val peer = peers.remove(userId) ?: return
        runCatching { peer.pc.close() }
        runCatching { peer.pc.dispose() }
    }

    private fun sendMediaState(target: String?) {
        val call = _state.value.call ?: return
        if (_state.value.demo) return
        val payload = mediaStatePayload(_state.value.muted, _state.value.cameraEnabled)
        if (target != null) host.sendSignal(call.id, target, "media_state", payload)
        else peers.keys.forEach { host.sendSignal(call.id, it, "media_state", payload) }
    }

    private fun emit() {
        if (_state.value.demo) return
        _state.update { s ->
            s.copy(
                peers = peers.values.map { p ->
                    CallPeer(p.userId, host.userName(p.userId), host.userAvatar(p.userId), p.muted, p.videoEnabled && p.remoteVideo != null, p.connection, p.remoteVideo)
                },
            )
        }
    }

    // ------------------------------------------------------------ audio routing

    @Suppress("DEPRECATION")
    private fun applyAudioRoute() {
        val am = audioManager ?: (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).also {
            audioManager = it
            previousAudioMode = it.mode
        }
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = _state.value.speakerOn
        updateProximity()
    }

    private fun updateProximity() {
        val s = _state.value
        val want = s.call != null && !s.speakerOn && !s.cameraEnabled && !s.isVideo
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (want && pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            if (proximityLock == null) proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "pingset:proximity")
            if (proximityLock?.isHeld == false) proximityLock?.acquire(4 * 60 * 60 * 1000L)
        } else if (proximityLock?.isHeld == true) {
            proximityLock?.release()
        }
    }

    @Suppress("DEPRECATION")
    private fun releaseAudio() {
        if (proximityLock?.isHeld == true) proximityLock?.release()
        audioManager?.let {
            it.isSpeakerphoneOn = false
            it.mode = previousAudioMode
        }
        audioManager = null
    }
}

// ---------------------------------------------------------------- SDP helpers

private suspend fun PeerConnection.createOfferSuspend(c: MediaConstraints): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createOffer(object : SimpleSdp() {
            override fun onCreateSuccess(d: SessionDescription) = cont.resume(d)
            override fun onCreateFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "offer failed"))
        }, c)
    }

private suspend fun PeerConnection.createAnswerSuspend(c: MediaConstraints): SessionDescription =
    suspendCancellableCoroutine { cont ->
        createAnswer(object : SimpleSdp() {
            override fun onCreateSuccess(d: SessionDescription) = cont.resume(d)
            override fun onCreateFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "answer failed"))
        }, c)
    }

private suspend fun PeerConnection.setLocalSuspend(d: SessionDescription) = suspendCancellableCoroutine { cont ->
    setLocalDescription(object : SimpleSdp() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "setLocalDescription failed"))
    }, d)
}

private suspend fun PeerConnection.setRemoteSuspend(d: SessionDescription) = suspendCancellableCoroutine { cont ->
    setRemoteDescription(object : SimpleSdp() {
        override fun onSetSuccess() = cont.resume(Unit)
        override fun onSetFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "setRemoteDescription failed"))
    }, d)
}

private open class SimpleSdp : SdpObserver {
    override fun onCreateSuccess(d: SessionDescription) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(e: String?) {}
    override fun onSetFailure(e: String?) {}
}
