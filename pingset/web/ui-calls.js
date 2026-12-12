// Pingset Calls UI: History tab, Incoming Call ring banner, Active Call WebRTC overlay

import {
  api,
  escapeHtml,
  formatDuration,
  formatShortDate,
  icon,
  renderAvatar,
  showToast,
} from './api.js';
import { callManager } from './webrtc.js';

let incomingCall = null;
let ringAudioCtx = null;
let ringInterval = null;
let durationTimer = null;
let callStartedMs = 0;

function stopRingtone() {
  if (ringInterval) {
    clearInterval(ringInterval);
    ringInterval = null;
  }
  if (ringAudioCtx) {
    try {
      ringAudioCtx.close();
    } catch {
      // ignore
    }
    ringAudioCtx = null;
  }
}

function startRingtone(enabled) {
  stopRingtone();
  if (!enabled) return;
  try {
    const AudioCtx = window.AudioContext || window.webkitAudioContext;
    if (!AudioCtx) return;
    ringAudioCtx = new AudioCtx();
    const beep = () => {
      if (!ringAudioCtx) return;
      const osc = ringAudioCtx.createOscillator();
      const gain = ringAudioCtx.createGain();
      osc.type = 'sine';
      osc.frequency.value = 520;
      gain.gain.setValueAtTime(0.001, ringAudioCtx.currentTime);
      gain.gain.exponentialRampToValueAtTime(0.05, ringAudioCtx.currentTime + 0.05);
      gain.gain.exponentialRampToValueAtTime(0.001, ringAudioCtx.currentTime + 0.45);
      osc.connect(gain);
      gain.connect(ringAudioCtx.destination);
      osc.start();
      osc.stop(ringAudioCtx.currentTime + 0.46);
    };
    beep();
    ringInterval = setInterval(beep, 2200);
  } catch {
    // autoplay policy may block before interaction
  }
}

export async function initiateCall(chatId, callType, ctx) {
  if (callManager.activeCall) {
    showToast('You are already in an active call', 'warning');
    return;
  }
  try {
    const res = await api.startCall(chatId, callType);
    const call = res.call;
    if (!call) return;
    callStartedMs = Date.now();
    await callManager.startOrJoin(call, ctx.state.user.id, {
      withVideo: callType === 'video',
    });
    startDurationTimer();
    renderCallOverlay(ctx);
    ctx.refreshCalls();
  } catch (err) {
    showToast(err.message || 'Could not start call', 'error');
  }
}

export function showIncomingCall(call, ctx) {
  if (!call) return;
  // Ignore if we are the caller or already in this call
  if (ctx.state.user && call.caller_id === ctx.state.user.id) return;
  if (callManager.activeCall && callManager.activeCall.id === call.id) return;

  incomingCall = call;
  startRingtone(ctx.state.prefs && ctx.state.prefs.sounds !== false);
  renderIncomingBanner(ctx);
}

export function clearIncomingCall(callId = null) {
  if (callId && incomingCall && incomingCall.id !== callId) return;
  incomingCall = null;
  stopRingtone();
  const root = document.getElementById('call-ring-root');
  if (root) root.innerHTML = '';
}

function renderIncomingBanner(ctx) {
  const root = document.getElementById('call-ring-root');
  if (!root) return;
  if (!incomingCall) {
    root.innerHTML = '';
    return;
  }
  const c = incomingCall;
  const isVideo = c.call_type === 'video';
  root.innerHTML = `
    <div class="call-ring-card">
      <div class="call-ring-info">
        ${renderAvatar(c.caller_name || c.chat_name || 'Caller', null, { size: 42 })}
        <div>
          <div class="call-ring-title">
            <span class="pulse-dot"></span>
            ${escapeHtml(c.caller_name || 'Incoming call')}
          </div>
          <div class="call-ring-sub">
            ${isVideo ? 'Video call' : 'Voice call'} · ${escapeHtml(c.chat_name || 'Direct')}
          </div>
        </div>
      </div>
      <div class="call-ring-actions">
        <button class="btn btn-sm btn-success" id="ring-accept-voice" title="Accept Voice">
          ${icon('phone', 14)} Voice
        </button>
        <button class="btn btn-sm btn-primary" id="ring-accept-video" title="Accept Video">
          ${icon('video', 14)} Video
        </button>
        <button class="btn btn-sm btn-danger" id="ring-decline" title="Decline">
          ${icon('phoneOff', 14)} Decline
        </button>
      </div>
    </div>
  `;

  const accept = async (withVideo) => {
    const target = incomingCall;
    clearIncomingCall(target.id);
    try {
      const res = await api.joinCall(target.id);
      const joined = res.call || target;
      callStartedMs = Date.now();
      await callManager.startOrJoin(joined, ctx.state.user.id, { withVideo });
      startDurationTimer();
      renderCallOverlay(ctx);
      ctx.refreshCalls();
    } catch (err) {
      showToast(err.message || 'Could not join call', 'error');
    }
  };

  root.querySelector('#ring-accept-voice')?.addEventListener('click', () => accept(false));
  root.querySelector('#ring-accept-video')?.addEventListener('click', () => accept(true));
  root.querySelector('#ring-decline')?.addEventListener('click', async () => {
    const target = incomingCall;
    clearIncomingCall(target.id);
    try {
      await api.declineCall(target.id);
      ctx.refreshCalls();
    } catch {
      // ignore
    }
  });
}

function startDurationTimer() {
  stopDurationTimer();
  durationTimer = setInterval(() => {
    const el = document.getElementById('call-duration-timer');
    if (el && callStartedMs) {
      el.textContent = formatDuration(Math.floor((Date.now() - callStartedMs) / 1000));
    }
  }, 1000);
}

function stopDurationTimer() {
  if (durationTimer) {
    clearInterval(durationTimer);
    durationTimer = null;
  }
}

function lookupUserName(userId, ctx) {
  if (ctx.state.user && ctx.state.user.id === userId) {
    return ctx.state.user.display_name || 'You';
  }
  const u = (ctx.state.users || []).find((x) => x.id === userId);
  if (u) return u.display_name || u.email;
  for (const ch of ctx.state.chats || []) {
    const m = (ch.members || []).find((x) => x.user_id === userId);
    if (m) return m.display_name || m.email;
  }
  return 'Participant';
}

export function renderCallOverlay(ctx) {
  const root = document.getElementById('call-overlay-root');
  if (!root) return;
  const snap = callManager.getSnapshot();
  if (!snap.activeCall) {
    stopDurationTimer();
    root.classList.add('hidden');
    root.innerHTML = '';
    return;
  }

  root.classList.remove('hidden');
  const call = snap.activeCall;
  const elapsed = callStartedMs ? Math.floor((Date.now() - callStartedMs) / 1000) : 0;
  const totalTiles = 1 + snap.peers.length;
  const gridClass =
    totalTiles === 1 ? 'tiles-1' : totalTiles === 2 ? 'tiles-2' : totalTiles <= 4 ? 'tiles-4' : 'tiles-many';

  const localHasVideo = snap.cameraEnabled || snap.screenSharing;
  const localName = (ctx.state.user && ctx.state.user.display_name) || 'You';

  const peerTilesHtml = snap.peers
    .map((p) => {
      const name = lookupUserName(p.userId, ctx);
      const hasVideo =
        p.videoEnabled && p.stream && p.stream.getVideoTracks().some((t) => t.readyState === 'live');
      return `
        <div class="call-tile" data-peer-tile="${escapeHtml(p.userId)}">
          ${
            hasVideo
              ? `<video class="call-video" data-peer-video="${escapeHtml(p.userId)}" autoplay playsinline></video>`
              : `<div class="call-avatar-stage">
                  ${renderAvatar(name, null, { size: 78 })}
                  <div class="call-tile-status">${escapeHtml(p.connectionState === 'connected' ? 'Connected' : 'Connecting…')}</div>
                </div>
                <audio data-peer-audio="${escapeHtml(p.userId)}" autoplay></audio>`
          }
          <div class="call-tile-label">
            <span>${escapeHtml(name)}</span>
            ${p.muted ? `<span class="tile-muted-badge">${icon('micOff', 12)}</span>` : ''}
          </div>
        </div>
      `;
    })
    .join('');

  root.innerHTML = `
    <div class="call-overlay">
      <div class="call-overlay-header">
        <div class="call-header-meta">
          <span class="badge badge-teal">${call.call_type === 'video' ? 'Video' : 'Voice'}</span>
          <span class="call-overlay-title">${escapeHtml(call.chat_name || 'Call')}</span>
          <span class="call-overlay-timer" id="call-duration-timer">${formatDuration(elapsed)}</span>
        </div>
        <div class="call-header-right">
          <span class="muted-text">${totalTiles} in call</span>
        </div>
      </div>

      ${snap.mediaError ? `<div class="call-error-banner">${escapeHtml(snap.mediaError)}</div>` : ''}

      <div class="call-grid ${gridClass}">
        <div class="call-tile call-tile-local">
          ${
            localHasVideo
              ? `<video class="call-video ${snap.screenSharing ? '' : 'mirrored'}" id="local-call-video" autoplay playsinline muted></video>`
              : `<div class="call-avatar-stage">
                  ${renderAvatar(localName, ctx.state.user?.avatar_url, { size: 78 })}
                  <div class="call-tile-status">${snap.peers.length ? 'Audio active' : 'Waiting for others…'}</div>
                </div>`
          }
          <div class="call-tile-label">
            <span>${escapeHtml(localName)} (You)</span>
            ${snap.muted ? `<span class="tile-muted-badge">${icon('micOff', 12)}</span>` : ''}
          </div>
        </div>
        ${peerTilesHtml}
      </div>

      <div class="call-controls">
        <button class="call-ctrl-btn ${snap.muted ? 'active-warn' : ''}" id="call-toggle-mute" title="${snap.muted ? 'Unmute' : 'Mute'}">
          ${icon(snap.muted ? 'micOff' : 'mic', 20)}
          <span>${snap.muted ? 'Unmute' : 'Mute'}</span>
        </button>
        <button class="call-ctrl-btn ${snap.cameraEnabled ? 'active-teal' : ''}" id="call-toggle-cam" title="Toggle Camera">
          ${icon(snap.cameraEnabled ? 'video' : 'videoOff', 20)}
          <span>${snap.cameraEnabled ? 'Cam On' : 'Cam Off'}</span>
        </button>
        <button class="call-ctrl-btn ${snap.screenSharing ? 'active-teal' : ''}" id="call-toggle-screen" title="Share Screen">
          ${icon('screen', 20)}
          <span>${snap.screenSharing ? 'Stop Share' : 'Share'}</span>
        </button>
        <button class="call-ctrl-btn call-hangup-btn" id="call-hangup" title="End Call">
          ${icon('phoneOff', 20)}
          <span>Hang Up</span>
        </button>
      </div>
    </div>
  `;

  // Attach MediaStreams to video/audio elements
  const localVideo = root.querySelector('#local-call-video');
  if (localVideo && snap.localStream) {
    localVideo.srcObject = snap.localStream;
  }
  for (const p of snap.peers) {
    const v = root.querySelector(`[data-peer-video="${CSS.escape(p.userId)}"]`);
    if (v && p.stream) v.srcObject = p.stream;
    const a = root.querySelector(`[data-peer-audio="${CSS.escape(p.userId)}"]`);
    if (a && p.stream) a.srcObject = p.stream;
  }

  root.querySelector('#call-toggle-mute')?.addEventListener('click', () => callManager.toggleMute());
  root.querySelector('#call-toggle-cam')?.addEventListener('click', () => callManager.toggleCamera());
  root.querySelector('#call-toggle-screen')?.addEventListener('click', () => callManager.toggleScreenShare());
  root.querySelector('#call-hangup')?.addEventListener('click', async () => {
    const id = call.id;
    callManager.cleanup();
    try {
      await api.endCall(id);
    } catch {
      // ignore
    }
    ctx.refreshCalls();
  });
}

// --- Calls History View ---
export function renderCallsView(container, ctx) {
  const calls = ctx.state.calls || [];
  const meId = ctx.state.user?.id;

  container.innerHTML = `
    <div class="page-panel">
      <div class="page-header">
        <div>
          <h1 class="page-title">Calls</h1>
          <p class="page-sub">Recent voice and video calls across your private line</p>
        </div>
        <button class="btn btn-sm" id="calls-refresh-btn">Refresh</button>
      </div>
      <div class="calls-list">
        ${
          calls.length
            ? calls
                .map((c) => {
                  const isOutgoing = c.caller_id === meId;
                  const isMissed = c.status === 'missed' || c.status === 'declined';
                  const dirLabel = isMissed
                    ? c.status === 'declined'
                      ? 'Declined'
                      : 'Missed'
                    : isOutgoing
                    ? 'Outgoing'
                    : 'Incoming';
                  const statusClass = isMissed ? 'text-danger' : c.status === 'active' ? 'text-success' : 'muted-text';
                  return `
                    <div class="list-card call-history-row">
                      <div class="list-card-left">
                        ${renderAvatar(c.chat_name || c.caller_name || 'Call', null, { size: 40 })}
                        <div>
                          <div class="list-card-title">
                            ${escapeHtml(c.chat_name || c.caller_name || 'Conversation')}
                            <span class="badge ${c.call_type === 'video' ? 'badge-teal' : ''}">${c.call_type === 'video' ? 'Video' : 'Voice'}</span>
                          </div>
                          <div class="list-card-sub ${statusClass}">
                            ${dirLabel} · ${formatShortDate(c.started_at)}
                            ${c.duration_seconds ? ` · ${formatDuration(c.duration_seconds)}` : ''}
                          </div>
                        </div>
                      </div>
                      <div class="list-card-actions">
                        ${
                          c.status === 'active' || c.status === 'ringing'
                            ? `<button class="btn btn-sm btn-success" data-rejoin-call="${escapeHtml(c.id)}" data-call-type="${escapeHtml(c.call_type)}">Join</button>`
                            : ''
                        }
                        <button class="icon-btn" data-redial-chat="${escapeHtml(c.chat_id)}" data-redial-type="voice" title="Voice call">${icon('phone', 16)}</button>
                        <button class="icon-btn" data-redial-chat="${escapeHtml(c.chat_id)}" data-redial-type="video" title="Video call">${icon('video', 16)}</button>
                      </div>
                    </div>
                  `;
                })
                .join('')
            : `<div class="empty-state">
                <div class="empty-icon">${icon('phone', 28)}</div>
                <div class="empty-title">No calls yet</div>
                <div class="empty-sub">Start a voice or video call from any chat or contact.</div>
              </div>`
        }
      </div>
    </div>
  `;

  container.querySelector('#calls-refresh-btn')?.addEventListener('click', () => ctx.refreshCalls());

  container.querySelectorAll('[data-redial-chat]').forEach((btn) => {
    btn.addEventListener('click', () => {
      initiateCall(btn.dataset.redialChat, btn.dataset.redialType, ctx);
    });
  });

  container.querySelectorAll('[data-rejoin-call]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const id = btn.dataset.rejoinCall;
      const isVid = btn.dataset.callType === 'video';
      try {
        const res = await api.joinCall(id);
        if (res.call) {
          callStartedMs = Date.now();
          await callManager.startOrJoin(res.call, ctx.state.user.id, { withVideo: isVid });
          startDurationTimer();
          renderCallOverlay(ctx);
        }
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
}
