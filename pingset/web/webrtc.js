// Pingset WebRTC manager for 1:1 and multi-party voice & video calls

import { showToast } from './api.js';
import { ws } from './ws.js';

const ICE_CONFIG = {
  iceServers: [{ urls: 'stun:stun.l.google.com:19302' }],
};

export class CallManager {
  constructor() {
    this.activeCall = null;
    this.currentUserId = null;
    this.localStream = null;
    this.screenStream = null;
    this.cameraTrack = null;
    this.peers = new Map(); // userId -> { pc, stream, pendingIce: [], muted, videoEnabled }
    this.muted = false;
    this.cameraEnabled = false;
    this.screenSharing = false;
    this.mediaError = '';
    this.listeners = new Set();
  }

  onChange(fn) {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  _emit() {
    const snap = this.getSnapshot();
    for (const fn of this.listeners) {
      try {
        fn(snap);
      } catch (err) {
        console.error('[CallManager] listener error', err);
      }
    }
  }

  getSnapshot() {
    return {
      activeCall: this.activeCall,
      localStream: this.screenStream || this.localStream,
      muted: this.muted,
      cameraEnabled: this.cameraEnabled,
      screenSharing: this.screenSharing,
      mediaError: this.mediaError,
      peers: Array.from(this.peers.entries()).map(([userId, p]) => ({
        userId,
        stream: p.stream,
        muted: p.muted,
        videoEnabled: p.videoEnabled,
        connectionState: p.pc ? p.pc.connectionState : 'new',
      })),
    };
  }

  async _acquireLocalMedia(wantVideo) {
    this.mediaError = '';
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      this.mediaError =
        'Microphone/camera access requires HTTPS or localhost. Connected in listen-only mode.';
      showToast(this.mediaError, 'warning', 5000);
      this.localStream = new MediaStream();
      this.cameraEnabled = false;
      this.muted = true;
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
        },
        video: wantVideo
          ? { width: { ideal: 1280 }, height: { ideal: 720 }, facingMode: 'user' }
          : false,
      });
      this.localStream = stream;
      this.cameraTrack = stream.getVideoTracks()[0] || null;
      this.cameraEnabled = Boolean(this.cameraTrack && this.cameraTrack.enabled);
      this.muted = false;
    } catch (err) {
      // Fallback to audio-only if video failed
      if (wantVideo) {
        try {
          const audioOnly = await navigator.mediaDevices.getUserMedia({ audio: true, video: false });
          this.localStream = audioOnly;
          this.cameraTrack = null;
          this.cameraEnabled = false;
          this.muted = false;
          this.mediaError = 'Camera unavailable — joined with audio only.';
          showToast(this.mediaError, 'warning', 4000);
          return;
        } catch {
          // fall through to listen-only
        }
      }
      this.mediaError =
        err && err.name === 'NotAllowedError'
          ? 'Microphone/camera permission denied — joined in listen-only mode.'
          : 'No microphone or camera detected — joined in listen-only mode.';
      showToast(this.mediaError, 'warning', 4500);
      this.localStream = new MediaStream();
      this.cameraEnabled = false;
      this.muted = true;
    }
  }

  async startOrJoin(call, currentUserId, { withVideo = false } = {}) {
    this.cleanup(false);
    this.activeCall = call;
    this.currentUserId = currentUserId;
    await this._acquireLocalMedia(withVideo);
    this._emit();

    // Connect to existing participants (other than self)
    const participants = Array.isArray(call.participants) ? call.participants : [];
    for (const peerId of participants) {
      if (peerId && peerId !== currentUserId) {
        await this._connectPeer(peerId, true);
      }
    }
    this._emit();
  }

  async handleCallUpdate(call) {
    if (!this.activeCall || this.activeCall.id !== call.id) return;
    this.activeCall = call;
    if (call.status === 'ended' || call.status === 'declined' || call.status === 'missed') {
      this.cleanup();
      return;
    }

    const participants = new Set(
      (call.participants || []).filter((uid) => uid && uid !== this.currentUserId)
    );
    // Remove departed peers
    for (const [uid] of this.peers) {
      if (!participants.has(uid)) {
        this._removePeer(uid);
      }
    }
    // Initiate connections for newly joined peers using deterministic tie-break
    for (const uid of participants) {
      if (!this.peers.has(uid) && String(this.currentUserId) < String(uid)) {
        await this._connectPeer(uid, true);
      }
    }
    this._emit();
  }

  async handleSignal({ call_id, from_user_id, signal_type, payload }) {
    if (!this.activeCall || this.activeCall.id !== call_id) return;
    if (!from_user_id || from_user_id === this.currentUserId) return;

    if (signal_type === 'media_state') {
      const peer = this.peers.get(from_user_id);
      if (peer && payload) {
        if (typeof payload.muted === 'boolean') peer.muted = payload.muted;
        if (typeof payload.videoEnabled === 'boolean') peer.videoEnabled = payload.videoEnabled;
        this._emit();
      }
      return;
    }

    let peer = this.peers.get(from_user_id);
    if (!peer) {
      peer = this._createPeer(from_user_id);
    }

    try {
      if (signal_type === 'offer' && payload) {
        await peer.pc.setRemoteDescription(new RTCSessionDescription(payload));
        await this._flushPendingIce(peer);
        const answer = await peer.pc.createAnswer();
        await peer.pc.setLocalDescription(answer);
        ws.sendCallSignal(call_id, from_user_id, 'answer', peer.pc.localDescription);
        this._sendMediaState(from_user_id);
      } else if (signal_type === 'answer' && payload) {
        if (peer.pc.signalingState === 'have-local-offer') {
          await peer.pc.setRemoteDescription(new RTCSessionDescription(payload));
          await this._flushPendingIce(peer);
          this._sendMediaState(from_user_id);
        }
      } else if (signal_type === 'ice' && payload) {
        if (peer.pc.remoteDescription && peer.pc.remoteDescription.type) {
          await peer.pc.addIceCandidate(new RTCIceCandidate(payload));
        } else {
          peer.pendingIce.push(payload);
        }
      }
    } catch (err) {
      console.error('[CallManager] signal error', signal_type, err);
    }
    this._emit();
  }

  _createPeer(userId) {
    if (typeof RTCPeerConnection === 'undefined') {
      return { pc: null, stream: new MediaStream(), pendingIce: [], muted: false, videoEnabled: false };
    }
    const pc = new RTCPeerConnection(ICE_CONFIG);
    const remoteStream = new MediaStream();
    const peer = {
      pc,
      stream: remoteStream,
      pendingIce: [],
      muted: false,
      videoEnabled: false,
    };
    this.peers.set(userId, peer);

    const activeLocal = this.screenStream || this.localStream;
    if (activeLocal) {
      for (const track of activeLocal.getTracks()) {
        pc.addTrack(track, activeLocal);
      }
    }

    pc.ontrack = (ev) => {
      if (ev.streams && ev.streams[0]) {
        for (const t of ev.streams[0].getTracks()) {
          if (!remoteStream.getTracks().some((x) => x.id === t.id)) {
            remoteStream.addTrack(t);
          }
        }
      } else if (ev.track) {
        remoteStream.addTrack(ev.track);
      }
      peer.videoEnabled = remoteStream.getVideoTracks().some((t) => t.readyState === 'live');
      this._emit();
    };

    pc.onicecandidate = (ev) => {
      if (ev.candidate && this.activeCall) {
        ws.sendCallSignal(this.activeCall.id, userId, 'ice', ev.candidate);
      }
    };

    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'failed' || pc.connectionState === 'closed') {
        this._emit();
      } else {
        this._emit();
      }
    };

    return peer;
  }

  async _connectPeer(userId, createOffer) {
    let peer = this.peers.get(userId);
    if (!peer) {
      peer = this._createPeer(userId);
    }
    if (!peer.pc || !createOffer) return;
    try {
      const offer = await peer.pc.createOffer({
        offerToReceiveAudio: true,
        offerToReceiveVideo: true,
      });
      await peer.pc.setLocalDescription(offer);
      ws.sendCallSignal(this.activeCall.id, userId, 'offer', peer.pc.localDescription);
    } catch (err) {
      console.error('[CallManager] createOffer error', err);
    }
  }

  async _flushPendingIce(peer) {
    while (peer.pendingIce.length) {
      const cand = peer.pendingIce.shift();
      try {
        await peer.pc.addIceCandidate(new RTCIceCandidate(cand));
      } catch {
        // ignore stale ICE candidate
      }
    }
  }

  _removePeer(userId) {
    const peer = this.peers.get(userId);
    if (!peer) return;
    if (peer.pc) {
      try {
        peer.pc.close();
      } catch {
        // ignore
      }
    }
    this.peers.delete(userId);
  }

  _sendMediaState(targetUserId = null) {
    if (!this.activeCall) return;
    const payload = { muted: this.muted, videoEnabled: this.cameraEnabled || this.screenSharing };
    if (targetUserId) {
      ws.sendCallSignal(this.activeCall.id, targetUserId, 'media_state', payload);
    } else {
      for (const uid of this.peers.keys()) {
        ws.sendCallSignal(this.activeCall.id, uid, 'media_state', payload);
      }
    }
  }

  toggleMute() {
    if (!this.localStream) return;
    const audioTracks = this.localStream.getAudioTracks();
    if (!audioTracks.length) {
      showToast('No microphone track available', 'warning');
      return;
    }
    this.muted = !this.muted;
    for (const t of audioTracks) {
      t.enabled = !this.muted;
    }
    this._sendMediaState();
    this._emit();
  }

  async toggleCamera() {
    if (!this.localStream) return;
    if (this.screenSharing) {
      await this.toggleScreenShare();
    }
    const existing = this.localStream.getVideoTracks()[0];
    if (existing) {
      existing.enabled = !existing.enabled;
      this.cameraEnabled = existing.enabled;
      this._sendMediaState();
      this._emit();
      return;
    }
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia) {
      showToast('Camera unavailable in this browser context', 'warning');
      return;
    }
    try {
      const vidStream = await navigator.mediaDevices.getUserMedia({
        video: { width: { ideal: 1280 }, height: { ideal: 720 }, facingMode: 'user' },
      });
      const vTrack = vidStream.getVideoTracks()[0];
      if (!vTrack) return;
      this.localStream.addTrack(vTrack);
      this.cameraTrack = vTrack;
      this.cameraEnabled = true;
      await this._replaceVideoTrackForPeers(vTrack);
      this._sendMediaState();
      this._emit();
    } catch {
      showToast('Could not enable camera', 'error');
    }
  }

  async toggleScreenShare() {
    if (this.screenSharing) {
      if (this.screenStream) {
        this.screenStream.getTracks().forEach((t) => t.stop());
        this.screenStream = null;
      }
      this.screenSharing = false;
      const fallbackTrack = this.cameraTrack && this.cameraEnabled ? this.cameraTrack : null;
      await this._replaceVideoTrackForPeers(fallbackTrack);
      this._sendMediaState();
      this._emit();
      return;
    }

    if (!navigator.mediaDevices || !navigator.mediaDevices.getDisplayMedia) {
      showToast('Screen sharing is not supported in this browser', 'warning');
      return;
    }
    try {
      const display = await navigator.mediaDevices.getDisplayMedia({ video: true, audio: false });
      const screenTrack = display.getVideoTracks()[0];
      if (!screenTrack) return;
      this.screenStream = display;
      this.screenSharing = true;
      screenTrack.onended = () => {
        if (this.screenSharing) {
          this.toggleScreenShare();
        }
      };
      await this._replaceVideoTrackForPeers(screenTrack);
      this._sendMediaState();
      this._emit();
    } catch {
      // user cancelled picker
    }
  }

  async _replaceVideoTrackForPeers(newTrack) {
    for (const [uid, peer] of this.peers) {
      if (!peer.pc) continue;
      const sender = peer.pc.getSenders().find((s) => s.track && s.track.kind === 'video');
      if (sender) {
        await sender.replaceTrack(newTrack);
      } else if (newTrack) {
        peer.pc.addTrack(newTrack, this.screenStream || this.localStream);
        await this._connectPeer(uid, true);
      }
    }
  }

  cleanup(emit = true) {
    for (const [uid] of this.peers) {
      this._removePeer(uid);
    }
    if (this.localStream) {
      this.localStream.getTracks().forEach((t) => t.stop());
      this.localStream = null;
    }
    if (this.screenStream) {
      this.screenStream.getTracks().forEach((t) => t.stop());
      this.screenStream = null;
    }
    this.cameraTrack = null;
    this.activeCall = null;
    this.muted = false;
    this.cameraEnabled = false;
    this.screenSharing = false;
    this.mediaError = '';
    if (emit) this._emit();
  }
}

export const callManager = new CallManager();
