// Pingset auto-reconnecting WebSocket client

import { getToken } from './api.js';

export class PingsetWS {
  constructor() {
    this.ws = null;
    this.listeners = new Map();
    this.shouldReconnect = false;
    this.reconnectAttempts = 0;
    this.reconnectTimer = null;
    this.heartbeatTimer = null;
    this.status = 'closed';
  }

  on(event, handler) {
    if (!this.listeners.has(event)) {
      this.listeners.set(event, new Set());
    }
    this.listeners.get(event).add(handler);
    return () => {
      const set = this.listeners.get(event);
      if (set) set.delete(handler);
    };
  }

  emit(event, payload) {
    const exact = this.listeners.get(event);
    if (exact) {
      for (const fn of exact) {
        try {
          fn(payload);
        } catch (err) {
          console.error('[PingsetWS] listener error', event, err);
        }
      }
    }
    const all = this.listeners.get('*');
    if (all && event !== 'status') {
      for (const fn of all) {
        try {
          fn(event, payload);
        } catch (err) {
          console.error('[PingsetWS] wildcard error', err);
        }
      }
    }
  }

  setStatus(next) {
    if (this.status === next) return;
    this.status = next;
    this.emit('status', next);
  }

  connect() {
    const token = getToken();
    if (!token) return;
    this.shouldReconnect = true;
    this._clearTimers();

    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }

    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = `${proto}//${window.location.host}/api/v1/ws?token=${encodeURIComponent(token)}`;
    this.setStatus('connecting');

    let socket;
    try {
      socket = new WebSocket(url);
    } catch (err) {
      console.error('[PingsetWS] failed to construct WebSocket', err);
      this._scheduleReconnect();
      return;
    }
    this.ws = socket;

    socket.onopen = () => {
      if (this.ws !== socket) return;
      this.reconnectAttempts = 0;
      this.setStatus('open');
      this._startHeartbeat();
    };

    socket.onmessage = (ev) => {
      if (this.ws !== socket) return;
      let msg;
      try {
        msg = JSON.parse(ev.data);
      } catch {
        return;
      }
      if (!msg || !msg.type) return;
      if (msg.type === 'pong') return;
      this.emit(msg.type, msg);
    };

    socket.onerror = () => {
      // onclose handles reconnect
    };

    socket.onclose = (ev) => {
      if (this.ws !== socket) return;
      this._stopHeartbeat();
      this.ws = null;
      this.setStatus('closed');
      // 4001/4003 indicate auth rejection; don't spin forever
      if (ev.code === 4001 || ev.code === 4003) {
        this.shouldReconnect = false;
        window.dispatchEvent(new CustomEvent('pingset:unauthorized'));
        return;
      }
      if (this.shouldReconnect) {
        this._scheduleReconnect();
      }
    };
  }

  disconnect() {
    this.shouldReconnect = false;
    this._clearTimers();
    if (this.ws) {
      try {
        this.ws.close(1000, 'client_disconnect');
      } catch {
        // ignore
      }
      this.ws = null;
    }
    this.setStatus('closed');
  }

  send(payload) {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false;
    try {
      this.ws.send(JSON.stringify(payload));
      return true;
    } catch {
      return false;
    }
  }

  sendTyping(chat_id, is_typing) {
    return this.send({ type: 'typing', chat_id, is_typing: Boolean(is_typing) });
  }

  sendRead(chat_id, message_id = null) {
    const payload = { type: 'read', chat_id };
    if (message_id) payload.message_id = message_id;
    return this.send(payload);
  }

  sendCallSignal(call_id, target_user_id, signal_type, payload) {
    return this.send({
      type: 'call.signal',
      call_id,
      target_user_id,
      signal_type,
      payload,
    });
  }

  _startHeartbeat() {
    this._stopHeartbeat();
    this.heartbeatTimer = setInterval(() => {
      this.send({ type: 'ping' });
    }, 25000);
  }

  _stopHeartbeat() {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
  }

  _scheduleReconnect() {
    if (!this.shouldReconnect) return;
    if (this.reconnectTimer) return;
    const delay = Math.min(20000, 1000 * Math.pow(1.8, this.reconnectAttempts));
    this.reconnectAttempts += 1;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      if (this.shouldReconnect && getToken()) {
        this.connect();
      }
    }, delay);
  }

  _clearTimers() {
    this._stopHeartbeat();
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
  }
}

export const ws = new PingsetWS();
