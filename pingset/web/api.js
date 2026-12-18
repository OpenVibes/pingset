// Pingset API client & shared utilities (Vanilla ES Module)

const TOKEN_KEY = 'pingset_token';
const PREFS_KEY = 'pingset_prefs';

export class ApiError extends Error {
  constructor(status, message, data = null) {
    super(message || `Request failed (${status})`);
    this.name = 'ApiError';
    this.status = status;
    this.data = data;
  }
}

export function getToken() {
  try {
    return localStorage.getItem(TOKEN_KEY) || '';
  } catch {
    return '';
  }
}

export function setToken(token) {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {
    // ignore storage errors
  }
}

export function clearToken() {
  setToken('');
}

export function loadLocalPrefs() {
  const defaults = {
    theme: 'dark',
    density: 'comfortable',
    font: 'md',
    notifications: false,
    sounds: true,
    read_receipts: true,
    last_seen: 'everyone',
  };
  try {
    const raw = localStorage.getItem(PREFS_KEY);
    return raw ? { ...defaults, ...JSON.parse(raw) } : defaults;
  } catch {
    return defaults;
  }
}

export function saveLocalPrefs(prefs) {
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify(prefs));
  } catch {
    // ignore
  }
}

function buildQuery(params = {}) {
  const qs = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      qs.set(k, String(v));
    }
  }
  const s = qs.toString();
  return s ? `?${s}` : '';
}

async function request(path, options = {}) {
  const token = getToken();
  const headers = new Headers(options.headers || {});
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }
  let body = options.body;
  if (body && !(body instanceof FormData) && typeof body === 'object') {
    headers.set('Content-Type', 'application/json');
    body = JSON.stringify(body);
  }

  const res = await fetch(path, {
    method: options.method || 'GET',
    headers,
    body,
    credentials: 'same-origin',
    signal: options.signal,
  });

  const text = await res.text();
  let data = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = { detail: text };
    }
  }

  if (!res.ok) {
    const msg =
      (data && (data.detail || data.message || data.error)) ||
      `HTTP ${res.status}`;
    if (res.status === 401 && token && !options.skipAuthEvent) {
      window.dispatchEvent(new CustomEvent('pingset:unauthorized'));
    }
    throw new ApiError(res.status, typeof msg === 'string' ? msg : JSON.stringify(msg), data);
  }
  return data;
}

export const api = {
  // Health & Auth Status
  health: () => request('/api/v1/health', { skipAuthEvent: true }),
  authStatus: () => request('/api/v1/auth/status', { skipAuthEvent: true }),

  // Accounts
  register: (payload) =>
    request('/api/v1/auth/register', { method: 'POST', body: payload, skipAuthEvent: true }),
  login: (payload) =>
    request('/api/v1/auth/login', { method: 'POST', body: payload, skipAuthEvent: true }),
  logout: () => request('/api/v1/auth/logout', { method: 'POST' }),
  logoutAll: () => request('/api/v1/auth/logout-all', { method: 'POST' }),
  me: () => request('/api/v1/auth/me'),
  updateMe: (payload) => request('/api/v1/auth/me', { method: 'PATCH', body: payload }),
  changePassword: (current_password, new_password) =>
    request('/api/v1/auth/password', {
      method: 'POST',
      body: { current_password, new_password },
    }),

  // API Keys & Agent Audit
  listKeys: () => request('/api/v1/keys'),
  createKey: (name, scope = 'read') =>
    request('/api/v1/keys', { method: 'POST', body: { name, scope } }),
  deleteKey: (keyId) =>
    request(`/api/v1/keys/${encodeURIComponent(keyId)}`, { method: 'DELETE' }),
  listActivity: () => request('/api/v1/activity'),
  undoActivity: (activityId) =>
    request(`/api/v1/activity/${encodeURIComponent(activityId)}/undo`, { method: 'POST' }),

  // Agents
  listAgents: () => request('/api/v1/agents'),
  createAgent: (payload) => request('/api/v1/agents', { method: 'POST', body: payload }),
  updateAgent: (agentId, payload) =>
    request(`/api/v1/agents/${encodeURIComponent(agentId)}`, { method: 'PATCH', body: payload }),
  rotateAgentKey: (agentId) =>
    request(`/api/v1/agents/${encodeURIComponent(agentId)}/key`, { method: 'POST' }),
  disableAgent: (agentId) =>
    request(`/api/v1/agents/${encodeURIComponent(agentId)}`, { method: 'DELETE' }),
  agentProfile: (agentId) => request(`/api/v1/agents/${encodeURIComponent(agentId)}/profile`),
  agentAction: (agentId, action, { value, chat_id } = {}) =>
    request(`/api/v1/agents/${encodeURIComponent(agentId)}/action`, {
      method: 'POST',
      body: { action, value, chat_id },
    }),

  // Admin
  adminListUsers: () => request('/api/v1/admin/users'),
  adminListInvites: () => request('/api/v1/admin/invites'),
  adminCreateInvite: (payload = {}) =>
    request('/api/v1/admin/invites', { method: 'POST', body: payload }),
  adminDeleteInvite: (code) =>
    request(`/api/v1/admin/invites/${encodeURIComponent(code)}`, { method: 'DELETE' }),
  adminUpdateSettings: (payload) =>
    request('/api/v1/admin/settings', { method: 'PATCH', body: payload }),

  // Users & Contacts
  listUsers: (q = '') => request(`/api/v1/users${buildQuery({ q })}`),
  blockUser: (userId) =>
    request(`/api/v1/contacts/${encodeURIComponent(userId)}/block`, { method: 'POST' }),
  unblockUser: (userId) =>
    request(`/api/v1/contacts/${encodeURIComponent(userId)}/block`, { method: 'DELETE' }),
  listBlocked: () => request('/api/v1/contacts/blocked'),

  // Chats
  listChats: (params = {}) => request(`/api/v1/chats${buildQuery(params)}`),
  createDirectChat: (user_id) =>
    request('/api/v1/chats/direct', { method: 'POST', body: { user_id } }),
  createGroupChat: ({ name, description = '', member_ids = [] }) =>
    request('/api/v1/chats/group', {
      method: 'POST',
      body: { name, description, member_ids },
    }),
  getChat: (chatId) => request(`/api/v1/chats/${encodeURIComponent(chatId)}`),
  updateChat: (chatId, payload) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}`, { method: 'PATCH', body: payload }),
  updateChatPrefs: (chatId, prefs) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/prefs`, {
      method: 'PATCH',
      body: prefs,
    }),
  addChatMembers: (chatId, user_ids) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/members`, {
      method: 'POST',
      body: { user_ids },
    }),
  removeChatMember: (chatId, userId) =>
    request(
      `/api/v1/chats/${encodeURIComponent(chatId)}/members/${encodeURIComponent(userId)}`,
      { method: 'DELETE' }
    ),
  updateChatMemberRole: (chatId, userId, role) =>
    request(
      `/api/v1/chats/${encodeURIComponent(chatId)}/members/${encodeURIComponent(userId)}`,
      { method: 'PATCH', body: { role } }
    ),
  leaveChat: (chatId) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/leave`, { method: 'POST' }),
  clearChatMessages: (chatId) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/messages`, { method: 'DELETE' }),

  // Messages
  listMessages: (chatId, params = {}) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/messages${buildQuery(params)}`),
  sendMessage: (chatId, payload) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/messages`, {
      method: 'POST',
      body: payload,
    }),
  editMessage: (messageId, body) =>
    request(`/api/v1/messages/${encodeURIComponent(messageId)}`, {
      method: 'PATCH',
      body: { body },
    }),
  deleteMessage: (messageId, scope = 'me') =>
    request(
      `/api/v1/messages/${encodeURIComponent(messageId)}${buildQuery({ scope })}`,
      { method: 'DELETE' }
    ),
  toggleReaction: (messageId, emoji) =>
    request(`/api/v1/messages/${encodeURIComponent(messageId)}/reactions`, {
      method: 'POST',
      body: { emoji },
    }),
  pinMessage: (messageId, pinned) =>
    request(`/api/v1/messages/${encodeURIComponent(messageId)}/pin`, {
      method: 'POST',
      body: { pinned },
    }),
  starMessage: (messageId, starred) =>
    request(`/api/v1/messages/${encodeURIComponent(messageId)}/star`, {
      method: 'POST',
      body: { starred },
    }),
  pressButton: (messageId, button_id) =>
    request(`/api/v1/messages/${encodeURIComponent(messageId)}/press`, {
      method: 'POST',
      body: { button_id },
    }),
  markChatRead: (chatId, up_to_message_id = null) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/read`, {
      method: 'POST',
      body: up_to_message_id ? { up_to_message_id } : {},
    }),
  search: (params = {}) => request(`/api/v1/search${buildQuery(params)}`),
  summarizeChat: (chatId) =>
    request(`/api/v1/chats/${encodeURIComponent(chatId)}/summarize`, { method: 'POST' }),

  // Media & Storage
  uploadMedia: (file, { chatId = '', category = '', onProgress = null } = {}) =>
    new Promise((resolve, reject) => {
      const fd = new FormData();
      fd.append('file', file);
      if (chatId) fd.append('chat_id', chatId);
      if (category) fd.append('category', category);

      const xhr = new XMLHttpRequest();
      xhr.open('POST', '/api/v1/media');
      const token = getToken();
      if (token) xhr.setRequestHeader('Authorization', `Bearer ${token}`);

      if (onProgress && xhr.upload) {
        xhr.upload.onprogress = (ev) => {
          if (ev.lengthComputable) {
            onProgress(Math.round((ev.loaded / ev.total) * 100));
          }
        };
      }

      xhr.onload = () => {
        let data = null;
        try {
          data = xhr.responseText ? JSON.parse(xhr.responseText) : null;
        } catch {
          data = { detail: xhr.responseText };
        }
        if (xhr.status >= 200 && xhr.status < 300) {
          resolve(data);
        } else {
          reject(
            new ApiError(
              xhr.status,
              (data && (data.detail || data.message)) || `Upload failed (${xhr.status})`,
              data
            )
          );
        }
      };
      xhr.onerror = () => reject(new ApiError(0, 'Network error during upload'));
      xhr.send(fd);
    }),

  deleteMedia: (mediaId) =>
    request(`/api/v1/media/${encodeURIComponent(mediaId)}`, { method: 'DELETE' }),
  getStorage: () => request('/api/v1/storage'),

  // Stickers
  listStickerPacks: () => request('/api/v1/stickers/packs'),
  createStickerPack: (name) =>
    request('/api/v1/stickers/packs', { method: 'POST', body: { name } }),
  uploadSticker: (packId, file, label, emoji = '') => {
    const fd = new FormData();
    fd.append('file', file);
    fd.append('label', label);
    if (emoji) fd.append('emoji', emoji);
    return request(`/api/v1/stickers/packs/${encodeURIComponent(packId)}/items`, {
      method: 'POST',
      body: fd,
    });
  },
  deleteSticker: (stickerId) =>
    request(`/api/v1/stickers/items/${encodeURIComponent(stickerId)}`, {
      method: 'DELETE',
    }),

  // Calls
  listCalls: () => request('/api/v1/calls'),
  startCall: (chat_id, call_type = 'voice') =>
    request('/api/v1/calls', { method: 'POST', body: { chat_id, call_type } }),
  joinCall: (callId) =>
    request(`/api/v1/calls/${encodeURIComponent(callId)}/join`, { method: 'POST' }),
  declineCall: (callId) =>
    request(`/api/v1/calls/${encodeURIComponent(callId)}/decline`, { method: 'POST' }),
  endCall: (callId) =>
    request(`/api/v1/calls/${encodeURIComponent(callId)}/end`, { method: 'POST' }),
};

// Signed media URL helper
export function mediaUrl(ref, { download = false } = {}) {
  if (!ref) return '';
  if (download && ref.download_url) return ref.download_url;
  const base = ref.url || '';
  if (!base) return '';
  if (!download) return base;
  return base.includes('?') ? `${base}&download=1` : `${base}?download=1`;
}

export function detectFileCategory(file) {
  const mime = (file.type || '').toLowerCase();
  const name = (file.name || '').toLowerCase();
  if (mime === 'application/pdf' || name.endsWith('.pdf')) return 'pdf';
  if (mime.startsWith('image/')) return 'image';
  if (mime.startsWith('video/')) return 'video';
  if (mime.startsWith('audio/')) return 'audio';
  return 'file';
}

// --- Safe HTML & formatting helpers ---

const HTML_MAP = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;',
};

export function escapeHtml(str) {
  if (str === null || str === undefined) return '';
  return String(str).replace(/[&<>"']/g, (ch) => HTML_MAP[ch]);
}

export function linkify(text) {
  const safe = escapeHtml(text || '');
  return safe
    .replace(
      /(https?:\/\/[^\s<]+)/g,
      '<a href="$1" target="_blank" rel="noopener noreferrer" class="msg-link">$1</a>'
    )
    .replace(/\n/g, '<br>');
}

export function formatBytes(bytes) {
  const b = Number(bytes) || 0;
  if (b < 1024) return `${b} B`;
  const units = ['KB', 'MB', 'GB', 'TB'];
  let val = b / 1024;
  let idx = 0;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx++;
  }
  return `${val.toFixed(val >= 10 ? 1 : 2)} ${units[idx]}`;
}

export function formatTime(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  return d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

export function formatShortDate(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const now = new Date();
  const sameDay =
    d.getFullYear() === now.getFullYear() &&
    d.getMonth() === now.getMonth() &&
    d.getDate() === now.getDate();
  if (sameDay) return formatTime(iso);
  const diffDays = Math.floor((now - d) / 86400000);
  if (diffDays === 1) return 'Yesterday';
  if (diffDays < 7) return d.toLocaleDateString([], { weekday: 'short' });
  return d.toLocaleDateString([], { month: 'short', day: 'numeric' });
}

export function formatDateDivider(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const now = new Date();
  const key = (x) => `${x.getFullYear()}-${x.getMonth()}-${x.getDate()}`;
  if (key(d) === key(now)) return 'Today';
  const yesterday = new Date(now.getTime() - 86400000);
  if (key(d) === key(yesterday)) return 'Yesterday';
  return d.toLocaleDateString([], {
    weekday: 'short',
    month: 'short',
    day: 'numeric',
    year: d.getFullYear() !== now.getFullYear() ? 'numeric' : undefined,
  });
}

export function formatDuration(seconds) {
  const s = Math.max(0, Math.floor(Number(seconds) || 0));
  const hrs = Math.floor(s / 3600);
  const mins = Math.floor((s % 3600) / 60);
  const secs = s % 60;
  const pad = (n) => String(n).padStart(2, '0');
  return hrs > 0 ? `${hrs}:${pad(mins)}:${pad(secs)}` : `${mins}:${pad(secs)}`;
}

export function initials(name) {
  const parts = String(name || '?').trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return '?';
  if (parts.length === 1) return parts[0].slice(0, 2).toUpperCase();
  return (parts[0][0] + parts[parts.length - 1][0]).toUpperCase();
}

const AVATAR_PALETTE = [
  '#0F766E',
  '#1D4ED8',
  '#0369A1',
  '#047857',
  '#B45309',
  '#9A3412',
  '#4338CA',
  '#334155',
];

export function avatarColor(seed) {
  let hash = 0;
  const s = String(seed || 'pingset');
  for (let i = 0; i < s.length; i++) {
    hash = (hash * 31 + s.charCodeAt(i)) | 0;
  }
  return AVATAR_PALETTE[Math.abs(hash) % AVATAR_PALETTE.length];
}

export function renderAvatar(name, url, { size = 36, online = null, className = '' } = {}) {
  const safeName = escapeHtml(name || '?');
  const style = `width:${size}px;height:${size}px;font-size:${Math.max(11, Math.round(size * 0.36))}px;background:${avatarColor(name)}`;
  const inner = url
    ? `<img src="${escapeHtml(url)}" alt="${safeName}" loading="lazy">`
    : `<span>${escapeHtml(initials(name))}</span>`;
  const dot =
    online === true
      ? '<span class="presence-dot online" title="Online"></span>'
      : online === false
      ? '<span class="presence-dot offline" title="Offline"></span>'
      : '';
  return `<div class="avatar ${className}" style="${style}">${inner}${dot}</div>`;
}

export function agentBadge(kind) {
  return kind === 'agent' ? '<span class="badge badge-teal agent-badge">agent</span>' : '';
}

const AGENT_STATE_LABELS = { idle: 'Idle', working: 'Working', needs_you: 'Needs you', off: 'Off' };

export function agentStatusText(status) {
  if (!status) return 'Agent';
  const label = AGENT_STATE_LABELS[status.state] || 'Agent';
  return status.line ? `${label} · ${status.line}` : label;
}

export function showToast(message, type = 'info', durationMs = 3400) {
  const root = document.getElementById('toast-root');
  if (!root) return;
  const el = document.createElement('div');
  el.className = `toast toast-${type}`;
  el.textContent = message;
  root.appendChild(el);
  requestAnimationFrame(() => el.classList.add('visible'));
  setTimeout(() => {
    el.classList.remove('visible');
    setTimeout(() => el.remove(), 220);
  }, durationMs);
}

export async function copyText(text, label = 'Copied to clipboard') {
  try {
    await navigator.clipboard.writeText(text);
    showToast(label, 'success');
  } catch {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    document.execCommand('copy');
    ta.remove();
    showToast(label, 'success');
  }
}

// Inline SVG icon library (zero external dependencies)
const ICONS = {
  chat: '<path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>',
  phone: '<path d="M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6 19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7A2 2 0 0 1 22 16.92z"/>',
  phoneOff: '<path d="M10.68 13.31a16 16 0 0 0 3.41 2.6l1.27-1.27a2 2 0 0 1 2.11-.45 12.84 12.84 0 0 0 2.81.7 2 2 0 0 1 1.72 2v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.42 19.42 0 0 1-3.33-2.67m-2.67-3.34a19.79 19.79 0 0 1-3.07-8.63A2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72 12.84 12.84 0 0 0 .7 2.81 2 2 0 0 1-.45 2.11L8.09 9.91"/><line x1="23" y1="1" x2="1" y2="23"/>',
  video: '<polygon points="23 7 16 12 23 17 23 7"/><rect x="1" y="5" width="15" height="14" rx="2" ry="2"/>',
  videoOff: '<path d="M16 16v1a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2h2m5.66 0H14a2 2 0 0 1 2 2v3.34l1 1L23 7v10"/><line x1="1" y1="1" x2="23" y2="23"/>',
  mic: '<path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/><path d="M19 10v2a7 7 0 0 1-14 0v-2"/><line x1="12" y1="19" x2="12" y2="23"/><line x1="8" y1="23" x2="16" y2="23"/>',
  micOff: '<line x1="1" y1="1" x2="23" y2="23"/><path d="M9 9v3a3 3 0 0 0 5.12 2.12M15 9.34V4a3 3 0 0 0-5.94-.6"/><path d="M17 16.95A7 7 0 0 1 5 12v-2m14 0v2a7 7 0 0 1-.11 1.23"/><line x1="12" y1="19" x2="12" y2="23"/><line x1="8" y1="23" x2="16" y2="23"/>',
  screen: '<rect x="2" y="3" width="20" height="14" rx="2" ry="2"/><line x1="8" y1="21" x2="16" y2="21"/><line x1="12" y1="17" x2="12" y2="21"/>',
  users: '<path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 0 0-3-3.87"/><path d="M16 3.13a4 4 0 0 1 0 7.75"/>',
  database: '<ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M21 12c0 1.66-4 3-9 3s-9-1.34-9-3"/><path d="M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5"/>',
  settings: '<circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/>',
  search: '<circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/>',
  plus: '<line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>',
  paperclip: '<path d="M21.44 11.05l-9.19 9.19a6 6 0 0 1-8.49-8.49l9.19-9.19a4 4 0 0 1 5.66 5.66l-9.2 9.19a2 2 0 0 1-2.83-2.83l8.49-8.48"/>',
  smile: '<circle cx="12" cy="12" r="10"/><path d="M8 14s1.5 2 4 2 4-2 4-2"/><line x1="9" y1="9" x2="9.01" y2="9"/><line x1="15" y1="9" x2="15.01" y2="9"/>',
  send: '<line x1="22" y1="2" x2="11" y2="13"/><polygon points="22 2 15 22 11 13 2 9 22 2"/>',
  file: '<path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/>',
  download: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>',
  bot: '<rect x="3" y="8" width="18" height="12" rx="2"/><path d="M12 8V4"/><circle cx="12" cy="3" r="1"/><line x1="9" y1="13" x2="9" y2="15"/><line x1="15" y1="13" x2="15" y2="15"/>',
  info: '<circle cx="12" cy="12" r="10"/><line x1="12" y1="16" x2="12" y2="12"/><line x1="12" y1="8" x2="12.01" y2="8"/>',
  sparkle: '<path d="M12 2l2.4 7.2L22 12l-7.6 2.8L12 22l-2.4-7.2L2 12l7.6-2.8L12 2z"/>',
  pin: '<path d="M12 17v5"/><path d="M9 10.76a2 2 0 0 1-1.11 1.79l-1.78.9A2 2 0 0 0 5 15.24V17h14v-1.76a2 2 0 0 0-1.11-1.79l-1.78-.9A2 2 0 0 1 15 10.76V6h1a2 2 0 0 0 0-4H8a2 2 0 0 0 0 4h1v4.76z"/>',
  star: '<polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/>',
  reply: '<polyline points="9 17 4 12 9 7"/><path d="M20 18v-2a4 4 0 0 0-4-4H4"/>',
  forward: '<polyline points="15 17 20 12 15 7"/><path d="M4 18v-2a4 4 0 0 1 4-4h12"/>',
  edit: '<path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/><path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>',
  trash: '<polyline points="3 6 5 6 21 6"/><path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"/>',
  close: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
  back: '<polyline points="15 18 9 12 15 6"/>',
  check: '<polyline points="20 6 9 17 4 12"/>',
  checks: '<path d="M18 6L7 17l-5-5"/><path d="M22 10l-7.5 7.5L13 16"/>',
  mute: '<path d="M11 5L6 9H2v6h4l5 4V5z"/><line x1="23" y1="9" x2="17" y2="15"/><line x1="17" y1="9" x2="23" y2="15"/>',
  archive: '<polyline points="21 8 21 21 3 21 3 8"/><rect x="1" y="3" width="22" height="5"/><line x1="10" y1="12" x2="14" y2="12"/>',
  more: '<circle cx="12" cy="5" r="1.5"/><circle cx="12" cy="12" r="1.5"/><circle cx="12" cy="19" r="1.5"/>',
  copy: '<rect x="9" y="9" width="13" height="13" rx="2" ry="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
  logout: '<path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><polyline points="16 17 21 12 16 7"/><line x1="21" y1="12" x2="9" y2="12"/>',
};

export function icon(name, size = 16, className = '') {
  const path = ICONS[name] || '';
  return `<svg class="svg-icon ${className}" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${path}</svg>`;
}
