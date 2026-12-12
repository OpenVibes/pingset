import AVFoundation
import AudioToolbox
import Foundation
import UIKit
import WebRTC

/// One remote participant.
@Observable @MainActor
final class Peer: Identifiable {
    let id: String
    var name: String
    @ObservationIgnored var pc: RTCPeerConnection?
    @ObservationIgnored var delegate: PeerDelegate?
    @ObservationIgnored var pendingIce: [RTCIceCandidate] = []
    var video: RTCVideoTrack?
    var muted = false
    var videoEnabled = false
    var state = "connecting"

    init(id: String, name: String) { self.id = id; self.name = name }
}

/// Forwards WebRTC callbacks (on WebRTC's own thread) to the main actor.
final class PeerDelegate: NSObject, RTCPeerConnectionDelegate {
    let userId: String
    weak var manager: CallManager?
    init(userId: String, manager: CallManager) { self.userId = userId; self.manager = manager }

    func peerConnection(_ pc: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {
        let u = userId
        Task { @MainActor in self.manager?.sendIce(candidate, to: u) }
    }
    func peerConnection(_ pc: RTCPeerConnection, didChange newState: RTCPeerConnectionState) {
        let u = userId
        Task { @MainActor in self.manager?.stateChanged(u, newState) }
    }
    func peerConnection(_ pc: RTCPeerConnection, didStartReceivingOn transceiver: RTCRtpTransceiver) {
        let u = userId
        let track = transceiver.receiver.track as? RTCVideoTrack
        Task { @MainActor in if let track { self.manager?.remoteVideo(u, track) } }
    }
    func peerConnection(_ pc: RTCPeerConnection, didAdd rtpReceiver: RTCRtpReceiver, streams: [RTCMediaStream]) {
        let u = userId
        let track = rtpReceiver.track as? RTCVideoTrack
        Task { @MainActor in if let track { self.manager?.remoteVideo(u, track) } }
    }
    func peerConnection(_ pc: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    func peerConnection(_ pc: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ pc: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ pc: RTCPeerConnection) {}
    func peerConnection(_ pc: RTCPeerConnection, didChange newState: RTCIceConnectionState) {}
    func peerConnection(_ pc: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
    func peerConnection(_ pc: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    func peerConnection(_ pc: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) {}
}

/// WebRTC voice and video calls, signalled over the Pingset WebSocket exactly like `pingset/web/webrtc.js`,
/// so a call between this app, the Android app and a browser just works.
@Observable @MainActor
final class CallManager {
    @ObservationIgnored unowned let store: Store

    var active: Call?
    var incoming: Call?
    var peers: [Peer] = []
    var localVideo: RTCVideoTrack?
    var muted = false
    var cameraOn = false
    var frontCamera = true
    var speaker = false
    var connectedAt: Date?
    var mediaNote: String?
    var minimized = false
    /// Test hook: an in-call screen with made-up participants and no media.
    var demo = false

    @ObservationIgnored private var factory: RTCPeerConnectionFactory?
    @ObservationIgnored private var audioTrack: RTCAudioTrack?
    @ObservationIgnored private var videoSource: RTCVideoSource?
    @ObservationIgnored private var capturer: RTCCameraVideoCapturer?
    @ObservationIgnored private var iceServers: [RTCIceServer] = []
    @ObservationIgnored private var ringer: Task<Void, Never>?

    init(store: Store) { self.store = store }

    var inCall: Bool { active != nil }
    var title: String { active.map { store.chat($0.chatId).map(store.title) ?? $0.chatName } ?? "" }

    // MARK: Public actions

    func start(chat: Chat, video: Bool) async {
        guard active == nil else { store.show("You're already in a call"); return }
        guard await permissions(video: video) else { return }
        do {
            let r: CallEnv = try await store.api.call("POST", "/calls", body: ["chat_id": chat.id, "call_type": video ? "video" : "voice"])
            store.upsertCall(r.call)
            await begin(r.call, video: video)
        } catch { store.flash(error) }
    }

    func accept(video: Bool) async {
        guard let call = incoming else { return }
        stopRinging()
        incoming = nil
        guard await permissions(video: video) else { await decline(call); return }
        do {
            let r: CallEnv = try await store.api.call("POST", "/calls/\(call.id)/join")
            store.upsertCall(r.call)
            await begin(r.call, video: video)
        } catch { store.flash(error) }
    }

    func decline(_ call: Call? = nil) async {
        guard let call = call ?? incoming else { return }
        stopRinging()
        incoming = nil
        _ = try? await store.api.call("POST", "/calls/\(call.id)/decline", as: CallEnv.self)
    }

    func hangUp(notify: Bool = true) {
        let call = active
        cleanup()
        if notify, let call, !demo { Task { _ = try? await store.api.call("POST", "/calls/\(call.id)/end", as: CallEnv.self) } }
        demo = false
    }

    func toggleMute() {
        muted.toggle()
        audioTrack?.isEnabled = !muted
        sendMediaState()
    }

    func toggleCamera() {
        if demo { cameraOn.toggle(); return }
        if let localVideo {
            cameraOn.toggle()
            localVideo.isEnabled = cameraOn
            if cameraOn { startCapture() } else { capturer?.stopCapture() }
            sendMediaState()
            return
        }
        Task {
            guard await AVCaptureDevice.requestAccess(for: .video) else { store.show("Allow the camera for Pingset in Settings"); return }
            makeVideoTrack()
            guard let localVideo else { return }
            cameraOn = true
            for p in peers {
                guard let pc = p.pc else { continue }
                if let t = pc.transceivers.first(where: { $0.mediaType == .video }) {
                    t.sender.track = localVideo
                    t.sender.streamIds = ["pingset"]
                    var err: NSError?
                    t.setDirection(.sendRecv, error: &err)
                } else {
                    pc.add(localVideo, streamIds: ["pingset"])
                }
                offer(p)
            }
            sendMediaState()
        }
    }

    func flipCamera() {
        frontCamera.toggle()
        if cameraOn { startCapture() }
    }

    func toggleSpeaker() {
        speaker.toggle()
        configureAudio()
    }

    // MARK: Socket events (from Store.apply)

    func ring(_ call: Call) {
        guard call.callerId != store.myId, call.status == "ringing" else { return }
        if active != nil || incoming != nil { return }   // busy: the caller sees it ring out
        incoming = call
        store.notifyCall(call)
        startRinging()
    }

    func update(_ call: Call) {
        if incoming?.id == call.id, call.status != "ringing" {
            stopRinging()
            incoming = nil
        }
        guard let a = active, a.id == call.id, !demo else { return }
        active = call
        if call.isOver { cleanup(); return }
        let others = Set(call.participants.filter { $0 != store.myId })
        for p in peers where !others.contains(p.id) { removePeer(p.id) }
        for uid in others where !peers.contains(where: { $0.id == uid }) && Fmt.shouldOffer(me: store.myId, them: uid) {
            offer(makePeer(uid))
        }
    }

    func signal(_ e: [String: Any]) {
        guard let a = active, (e["call_id"] as? String) == a.id, let from = e["from_user_id"] as? String, from != store.myId,
              let kind = e["signal_type"] as? String else { return }
        let payload = e["payload"] as? [String: Any] ?? [:]
        if kind == "media_state" {
            guard let p = peers.first(where: { $0.id == from }) else { return }
            if let m = payload["muted"] as? Bool { p.muted = m }
            if let v = payload["videoEnabled"] as? Bool { p.videoEnabled = v }
            return
        }
        let peer = peers.first(where: { $0.id == from }) ?? makePeer(from)
        guard let pc = peer.pc else { return }
        switch kind {
        case "offer":
            guard let sdp = payload["sdp"] as? String else { return }
            let accept = { [weak self] in
                pc.setRemoteDescription(RTCSessionDescription(type: .offer, sdp: sdp)) { err in
                    Task { @MainActor in
                        guard let self, err == nil else { return }
                        self.flushIce(peer)
                        pc.answer(for: Self.constraints) { answer, _ in
                            guard let answer else { return }
                            pc.setLocalDescription(answer) { _ in
                                Task { @MainActor in
                                    self.send(peer.id, "answer", ["type": "answer", "sdp": answer.sdp])
                                    self.sendMediaState(to: peer.id)
                                }
                            }
                        }
                    }
                }
            }
            if pc.signalingState == .haveLocalOffer {
                // Glare: the lower id keeps its own offer (the other side answers it); the higher id rolls back.
                if Fmt.shouldOffer(me: store.myId, them: from) { return }
                pc.setLocalDescription(RTCSessionDescription(type: .rollback, sdp: "")) { _ in Task { @MainActor in accept() } }
            } else {
                accept()
            }
        case "answer":
            guard let sdp = payload["sdp"] as? String, pc.signalingState == .haveLocalOffer else { return }
            pc.setRemoteDescription(RTCSessionDescription(type: .answer, sdp: sdp)) { [weak self] err in
                Task { @MainActor in
                    guard let self, err == nil else { return }
                    self.flushIce(peer)
                    self.sendMediaState(to: peer.id)
                }
            }
        case "ice":
            guard let c = payload["candidate"] as? String, !c.isEmpty else { return }
            let idx = (payload["sdpMLineIndex"] as? NSNumber)?.int32Value ?? 0
            let cand = RTCIceCandidate(sdp: c, sdpMLineIndex: idx, sdpMid: payload["sdpMid"] as? String)
            if pc.remoteDescription != nil { pc.add(cand) { _ in } } else { peer.pendingIce.append(cand) }
        default: break
        }
    }

    // MARK: Callbacks from PeerDelegate

    func sendIce(_ c: RTCIceCandidate, to user: String) {
        send(user, "ice", ["candidate": c.sdp, "sdpMid": c.sdpMid ?? "0", "sdpMLineIndex": Int(c.sdpMLineIndex)])
    }

    func stateChanged(_ user: String, _ s: RTCPeerConnectionState) {
        guard let p = peers.first(where: { $0.id == user }) else { return }
        switch s {
        case .connected: p.state = "connected"; if connectedAt == nil { connectedAt = .now }
        case .failed: p.state = "failed"
        case .disconnected: p.state = "reconnecting"
        case .closed: p.state = "closed"
        default: p.state = "connecting"
        }
    }

    func remoteVideo(_ user: String, _ track: RTCVideoTrack) {
        peers.first(where: { $0.id == user })?.video = track
    }

    // MARK: Test hook

    func showDemo(incoming asIncoming: Bool) {
        let chat = store.chats.first { !$0.isGroup } ?? store.chats.first
        let call = try! JSONDecoder.pingset.decode(Call.self, from: JSONSerialization.data(withJSONObject: [
            "id": "cal_demo", "chat_id": chat?.id ?? "", "chat_name": chat.map(store.title) ?? "Leo Park",
            "caller_id": chat?.other(store.myId)?.userId ?? "usr_demo", "caller_name": chat.map(store.title) ?? "Leo Park",
            "call_type": "video", "status": asIncoming ? "ringing" : "active", "participants": [],
        ]))
        demo = true
        if asIncoming { incoming = call; return }
        active = call
        connectedAt = .now.addingTimeInterval(-83)
        let p = Peer(id: call.callerId, name: call.callerName)
        p.state = "connected"; p.videoEnabled = false
        peers = [p]
    }

    // MARK: Internals

    private static let constraints = RTCMediaConstraints(
        mandatoryConstraints: ["OfferToReceiveAudio": "true", "OfferToReceiveVideo": "true"], optionalConstraints: nil)

    private func begin(_ call: Call, video: Bool) async {
        cleanup()
        active = call
        minimized = false
        mediaNote = nil
        setupFactory()
        await loadIce()
        configureAudio(activate: true)
        let src = factory!.audioSource(with: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil))
        audioTrack = factory!.audioTrack(with: src, trackId: "audio-\(UUID().uuidString.prefix(8))")
        if video && AVCaptureDevice.authorizationStatus(for: .video) == .authorized { makeVideoTrack(); cameraOn = localVideo != nil }
        speaker = video
        configureAudio()
        for uid in call.participants where uid != store.myId { offer(makePeer(uid)) }
        UIApplication.shared.isIdleTimerDisabled = true
    }

    private func setupFactory() {
        guard factory == nil else { return }
        RTCInitializeSSL()
        factory = RTCPeerConnectionFactory(encoderFactory: RTCDefaultVideoEncoderFactory(), decoderFactory: RTCDefaultVideoDecoderFactory())
    }

    private func loadIce() async {
        var list: [RTCIceServer] = []
        if let r = try? await store.api.call("GET", "/calls/config", as: IceEnv.self), let s = r.iceServers {
            list = s.map { RTCIceServer(urlStrings: $0.urls.list, username: $0.username, credential: $0.credential) }
        }
        iceServers = list.isEmpty ? [RTCIceServer(urlStrings: ["stun:stun.l.google.com:19302"])] : list
    }

    private func makeVideoTrack() {
        guard let factory, localVideo == nil, !RTCCameraVideoCapturer.captureDevices().isEmpty else {
            if localVideo == nil { mediaNote = "No camera available — joined with audio only." }
            return
        }
        let source = factory.videoSource()
        videoSource = source
        capturer = RTCCameraVideoCapturer(delegate: source)
        localVideo = factory.videoTrack(with: source, trackId: "video-\(UUID().uuidString.prefix(8))")
        startCapture()
    }

    private func startCapture() {
        guard let capturer else { return }
        let devices = RTCCameraVideoCapturer.captureDevices()
        guard let device = devices.first(where: { $0.position == (frontCamera ? .front : .back) }) ?? devices.first else { return }
        let formats = RTCCameraVideoCapturer.supportedFormats(for: device)
        let format = formats.min { a, b in
            let da = CMVideoFormatDescriptionGetDimensions(a.formatDescription), db = CMVideoFormatDescriptionGetDimensions(b.formatDescription)
            return abs(Int(da.width) - 1280) + abs(Int(da.height) - 720) < abs(Int(db.width) - 1280) + abs(Int(db.height) - 720)
        }
        guard let format else { return }
        let maxFps = format.videoSupportedFrameRateRanges.map(\.maxFrameRate).max() ?? 30
        capturer.startCapture(with: device, format: format, fps: Int(min(30, maxFps)))
    }

    private func makePeer(_ uid: String) -> Peer {
        if let p = peers.first(where: { $0.id == uid }) { return p }
        let name = store.user(uid)?.displayName ?? store.chat(active?.chatId)?.members.first { $0.userId == uid }?.displayName ?? "Someone"
        let peer = Peer(id: uid, name: name)
        let config = RTCConfiguration()
        config.iceServers = iceServers
        config.sdpSemantics = .unifiedPlan
        config.continualGatheringPolicy = .gatherContinually
        let delegate = PeerDelegate(userId: uid, manager: self)
        peer.delegate = delegate
        if let factory, let pc = factory.peerConnection(with: config, constraints: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: ["DtlsSrtpKeyAgreement": "true"]), delegate: delegate) {
            peer.pc = pc
            if let audioTrack { pc.add(audioTrack, streamIds: ["pingset"]) }
            if let localVideo {
                pc.add(localVideo, streamIds: ["pingset"])
            } else {
                let i = RTCRtpTransceiverInit(); i.direction = .recvOnly
                pc.addTransceiver(of: .video, init: i)
            }
        }
        peers.append(peer)
        return peer
    }

    private func offer(_ peer: Peer) {
        guard let pc = peer.pc else { return }
        pc.offer(for: Self.constraints) { [weak self] sdp, _ in
            guard let sdp else { return }
            pc.setLocalDescription(sdp) { err in
                Task { @MainActor in
                    guard let self, err == nil else { return }
                    self.send(peer.id, "offer", ["type": "offer", "sdp": sdp.sdp])
                }
            }
        }
    }

    private func flushIce(_ peer: Peer) {
        let list = peer.pendingIce
        peer.pendingIce = []
        for c in list { peer.pc?.add(c) { _ in } }
    }

    private func send(_ target: String, _ kind: String, _ payload: [String: Any]) {
        guard let a = active else { return }
        store.socket.send(["type": "call.signal", "call_id": a.id, "target_user_id": target, "signal_type": kind, "payload": payload])
    }

    private func sendMediaState(to user: String? = nil) {
        let payload: [String: Any] = ["muted": muted, "videoEnabled": cameraOn]
        for p in peers where user == nil || p.id == user { send(p.id, "media_state", payload) }
    }

    private func removePeer(_ uid: String) {
        guard let p = peers.first(where: { $0.id == uid }) else { return }
        p.pc?.close()
        p.pc = nil
        peers.removeAll { $0.id == uid }
    }

    private func cleanup() {
        for p in peers { p.pc?.close(); p.pc = nil }
        peers = []
        capturer?.stopCapture()
        capturer = nil
        videoSource = nil
        localVideo = nil
        audioTrack = nil
        active = nil
        connectedAt = nil
        muted = false; cameraOn = false; speaker = false; minimized = false
        if !demo { configureAudio(activate: false) }
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func configureAudio(activate: Bool? = nil) {
        let s = RTCAudioSession.sharedInstance()
        s.lockForConfiguration()
        defer { s.unlockForConfiguration() }
        try? s.setCategory(.playAndRecord, with: [.allowBluetooth, .allowBluetoothA2DP])
        try? s.setMode(cameraOn ? .videoChat : .voiceChat)
        if let activate { try? s.setActive(activate) }
        try? s.overrideOutputAudioPort(speaker ? .speaker : .none)
    }

    private func permissions(video: Bool) async -> Bool {
        let mic = await AVCaptureDevice.requestAccess(for: .audio)
        if !mic { store.show("Allow the microphone for Pingset in Settings to make calls"); return false }
        if video, !(await AVCaptureDevice.requestAccess(for: .video)) { mediaNote = "Camera not allowed — joined with audio only." }
        return true
    }

    private func startRinging() {
        ringer?.cancel()
        ringer = Task {
            while !Task.isCancelled {
                AudioServicesPlayAlertSound(1151)
                try? await Task.sleep(for: .seconds(2.5))
            }
        }
        // Stop ringing after 45 s; the caller's side marks it missed.
        Task { try? await Task.sleep(for: .seconds(45)); if incoming != nil { stopRinging() } }
    }

    private func stopRinging() { ringer?.cancel(); ringer = nil }
}
