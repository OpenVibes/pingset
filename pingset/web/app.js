// Pingset Web Application Bootstrap & State Coordinator

import {
  agentBadge,
  agentStatusText,
  api,
  clearToken,
  escapeHtml,
  formatShortDate,
  getToken,
  icon,
  loadLocalPrefs,
  renderAvatar,
  saveLocalPrefs,
  setToken,
  showToast,
} from './api.js';
import { ws } from './ws.js';
import { callManager } from './webrtc.js';
import { renderChatView, resetChatUiState } from './ui-chat.js';
import {
  clearIncomingCall,
  initiateCall,
  renderCallOverlay,
  renderCallsView,
  showIncomingCall,
} from './ui-calls.js';
import { renderSettingsView, setSettingsTab } from './ui-settings.js';
import { loadAgents, openAgentProfile, refreshAgentProfile, renderAgentsView } from './ui-agents.js';
import { closeModal, isModalOpen, openCommandPalette } from './ui-modals.js';

const state = {
  user: null,
  authStatus: { has_users: true, registration_open: false, invite_required: true },
  view: 'chats', // chats | calls | contacts | agents | storage | settings
  chats: [],
  activeChatId: null,
  messagesByChat: {},
  hasMoreByChat: {},
  users: [],
  agents: [], // from GET /agents
  calls: [],
  stickerPacks: [],
  typingByChat: {}, // chatId -> [displayName]
  agentStatus: {}, // agent user id -> latest agent.status event
  wsStatus: 'closed',
  accountMenuOpen: false,
  contactsSearch: '',
  prefs: loadLocalPrefs(),
};

const typingTimers = new Map();

function applyPrefsToDom(prefs) {
  const html = document.documentElement;
  html.setAttribute('data-theme', prefs.theme || 'dark');
  html.setAttribute('data-density', prefs.density || 'comfortable');
  html.setAttribute('data-font', prefs.font || 'md');
}

function updatePrefs(patch) {
  state.prefs = { ...state.prefs, ...patch };
  saveLocalPrefs(state.prefs);
  applyPrefsToDom(state.prefs);
  if (state.user) {
    api.updateMe({ settings: state.prefs }).catch(() => {});
  }
}

function totalUnreadCount() {
  return (state.chats || []).reduce((acc, c) => (c.archived ? acc : acc + (c.unread_count || 0)), 0);
}

// --- Data loading helpers ---

async function loadChats({ archived = false } = {}) {
  try {
    const res = await api.listChats(archived ? { archived: true } : {});
    const incoming = res.chats || [];
    if (archived) {
      const map = new Map(state.chats.map((c) => [c.id, c]));
      for (const c of incoming) map.set(c.id, c);
      state.chats = Array.from(map.values());
    } else {
      const archivedExisting = state.chats.filter((c) => c.archived);
      const map = new Map(archivedExisting.map((c) => [c.id, c]));
      for (const c of incoming) map.set(c.id, c);
      state.chats = Array.from(map.values());
    }
    render();
  } catch (err) {
    showToast(err.message || 'Could not load chats', 'error');
  }
}

async function loadUsers() {
  try {
    const res = await api.listUsers();
    state.users = res.users || [];
    if (state.view === 'contacts' || state.view === 'chats') render();
  } catch {
    // ignore
  }
}

async function refreshCalls() {
  try {
    const res = await api.listCalls();
    state.calls = res.calls || [];
    if (state.view === 'calls') render();
  } catch {
    // ignore
  }
}

async function loadStickerPacks() {
  try {
    const res = await api.listStickerPacks();
    state.stickerPacks = res.packs || [];
  } catch {
    state.stickerPacks = [];
  }
}

async function selectChat(chatId, { highlightMsgId = null } = {}) {
  state.view = 'chats';
  state.activeChatId = chatId;
  const chat = state.chats.find((c) => c.id === chatId);
  if (chat) chat.unread_count = 0;
  render({ scrollToBottom: true });

  try {
    const res = await api.listMessages(chatId, { limit: 50 });
    state.messagesByChat[chatId] = res.messages || [];
    state.hasMoreByChat[chatId] = Boolean(res.has_more);
    render({ scrollToBottom: !highlightMsgId });

    const msgs = state.messagesByChat[chatId];
    const lastMsg = msgs[msgs.length - 1];
    if (lastMsg && state.prefs.read_receipts !== false) {
      ws.sendRead(chatId, lastMsg.id);
      api.markChatRead(chatId, lastMsg.id).catch(() => {});
    }

    if (highlightMsgId) {
      const node = document.querySelector(`.msg-row[data-msg-id="${CSS.escape(highlightMsgId)}"]`);
      if (node) {
        node.scrollIntoView({ behavior: 'smooth', block: 'center' });
        node.classList.add('msg-highlight');
        setTimeout(() => node.classList.remove('msg-highlight'), 1600);
      }
    }
  } catch (err) {
    showToast(err.message || 'Could not load messages', 'error');
  }
}

async function loadOlderMessages(chatId) {
  const existing = state.messagesByChat[chatId] || [];
  if (!existing.length) return;
  const oldestId = existing[0].id;
  try {
    const res = await api.listMessages(chatId, { before_id: oldestId, limit: 50 });
    const older = res.messages || [];
    const seen = new Set(existing.map((m) => m.id));
    state.messagesByChat[chatId] = [...older.filter((m) => !seen.has(m.id)), ...existing];
    state.hasMoreByChat[chatId] = Boolean(res.has_more);
    render();
  } catch (err) {
    showToast(err.message, 'error');
  }
}

function upsertChat(chat) {
  if (!chat || !chat.id) return;
  const idx = state.chats.findIndex((c) => c.id === chat.id);
  if (idx >= 0) state.chats[idx] = { ...state.chats[idx], ...chat };
  else state.chats.unshift(chat);
  render();
}

function upsertMessage(msg, { scroll = false } = {}) {
  if (!msg || !msg.chat_id) return;
  const list = state.messagesByChat[msg.chat_id] || [];
  const idx = list.findIndex((m) => m.id === msg.id);
  const isNew = idx < 0;
  if (idx >= 0) list[idx] = { ...list[idx], ...msg };
  else list.push(msg);
  state.messagesByChat[msg.chat_id] = list;

  const chat = state.chats.find((c) => c.id === msg.chat_id);
  if (chat) {
    if (isNew) {
      chat.last_message = msg;
      chat.updated_at = msg.created_at || new Date().toISOString();
      if (msg.chat_id !== state.activeChatId && msg.sender_id !== state.user?.id) {
        chat.unread_count = (chat.unread_count || 0) + 1;
      }
    } else if (chat.last_message && chat.last_message.id === msg.id) {
      chat.last_message = { ...chat.last_message, ...msg };
    }
  } else if (isNew) {
    loadChats();
  }

  if (state.view === 'chats') {
    render({ scrollToBottom: scroll && msg.chat_id === state.activeChatId });
  } else {
    renderTopbar();
  }
}

function handleMessageDeleted(chatId, messageId, scope) {
  const list = state.messagesByChat[chatId];
  if (!list) return;
  if (scope === 'everyone') {
    const m = list.find((x) => x.id === messageId);
    if (m) {
      m.deleted_for_all = true;
      m.body = '';
      m.media = null;
      m.sticker = null;
    }
  } else {
    state.messagesByChat[chatId] = list.filter((x) => x.id !== messageId);
  }
  if (state.view === 'chats') render();
}

async function logout(everywhere = false) {
  try {
    if (everywhere) await api.logoutAll();
    else await api.logout();
  } catch {
    // ignore
  }
  ws.disconnect();
  callManager.cleanup();
  clearIncomingCall();
  clearToken();
  state.user = null;
  state.chats = [];
  state.activeChatId = null;
  state.messagesByChat = {};
  state.calls = [];
  state.accountMenuOpen = false;
  showAuthScreen();
}

const ctx = {
  state,
  render,
  renderTopbar,
  updatePrefs,
  loadChats,
  loadUsers,
  refreshCalls,
  loadStickerPacks,
  selectChat,
  loadOlderMessages,
  upsertChat,
  upsertMessage,
  handleMessageDeleted,
  logout,
  openAgentProfile: (agentId) => openAgentProfile(agentId, ctx),
};

// --- Topbar & Contacts view ---

function renderTopbar() {
  const topbar = document.getElementById('topbar');
  if (!topbar || !state.user) return;
  const unread = totalUnreadCount();
  const wsDotClass =
    state.wsStatus === 'open' ? 'ok' : state.wsStatus === 'connecting' ? 'warn' : 'err';
  const wsLabel =
    state.wsStatus === 'open'
      ? 'Connected'
      : state.wsStatus === 'connecting'
      ? 'Connecting…'
      : 'Disconnected';

  topbar.innerHTML = `
    <div class="topbar-left">
      <button class="brand-btn" id="nav-brand">
        <img src="/app/icon.svg" alt="Pingset" width="26" height="26">
        <span>Pingset</span>
      </button>
      <nav class="main-nav" aria-label="Primary navigation">
        <button class="nav-tab ${state.view === 'chats' ? 'active' : ''}" data-nav="chats">
          ${icon('chat', 15)} <span>Chats</span>
          ${unread > 0 ? `<span class="nav-badge">${unread > 99 ? '99+' : unread}</span>` : ''}
        </button>
        <button class="nav-tab ${state.view === 'calls' ? 'active' : ''}" data-nav="calls">
          ${icon('phone', 15)} <span>Calls</span>
        </button>
        <button class="nav-tab ${state.view === 'contacts' ? 'active' : ''}" data-nav="contacts">
          ${icon('users', 15)} <span>Contacts</span>
        </button>
        <button class="nav-tab ${state.view === 'agents' ? 'active' : ''}" data-nav="agents">
          ${icon('bot', 15)} <span>Agents</span>
        </button>
        <button class="nav-tab ${state.view === 'storage' ? 'active' : ''}" data-nav="storage">
          ${icon('database', 15)} <span>Storage</span>
        </button>
        <button class="nav-tab ${state.view === 'settings' ? 'active' : ''}" data-nav="settings">
          ${icon('settings', 15)} <span>Settings</span>
        </button>
      </nav>
    </div>

    <div class="topbar-right">
      <button class="cmd-trigger" id="btn-cmd-k" title="Global Search (⌘K)">
        ${icon('search', 14)}
        <span class="cmd-trigger-text">Search</span>
        <kbd class="kbd">⌘K</kbd>
      </button>
      <span class="conn-dot ${wsDotClass}" title="Realtime: ${wsLabel}"></span>
      <div class="account-menu-wrap">
        <button class="account-btn" id="btn-account-menu" title="${escapeHtml(state.user.display_name || state.user.email)}">
          ${renderAvatar(state.user.display_name || state.user.email, state.user.avatar_url, { size: 30 })}
        </button>
        ${
          state.accountMenuOpen
            ? `
          <div class="account-dropdown">
            <div class="account-dd-head">
              <div class="account-dd-name">${escapeHtml(state.user.display_name || 'User')}</div>
              <div class="account-dd-email">${escapeHtml(state.user.email || '')}</div>
            </div>
            <button class="account-dd-item" data-dd="profile">${icon('settings', 14)} Profile &amp; Settings</button>
            <button class="account-dd-item" data-dd="ai">${icon('sparkle', 14)} AI Access &amp; MCP</button>
            <button class="account-dd-item text-danger" data-dd="logout">${icon('logout', 14)} Sign Out</button>
          </div>
        `
            : ''
        }
      </div>
    </div>
  `;

  topbar.querySelector('#nav-brand')?.addEventListener('click', () => switchView('chats'));
  topbar.querySelectorAll('[data-nav]').forEach((btn) => {
    btn.addEventListener('click', () => switchView(btn.dataset.nav));
  });
  topbar.querySelector('#btn-cmd-k')?.addEventListener('click', openSearchPalette);
  topbar.querySelector('#btn-account-menu')?.addEventListener('click', (ev) => {
    ev.stopPropagation();
    state.accountMenuOpen = !state.accountMenuOpen;
    renderTopbar();
  });
  topbar.querySelectorAll('[data-dd]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const act = btn.dataset.dd;
      state.accountMenuOpen = false;
      if (act === 'profile') {
        setSettingsTab('profile');
        switchView('settings');
      } else if (act === 'ai') {
        setSettingsTab('ai');
        switchView('settings');
      } else if (act === 'logout') {
        logout(false);
      }
    });
  });
}

function renderContactsView(container) {
  const myId = state.user?.id;
  const term = state.contactsSearch.trim().toLowerCase();
  const list = (state.users || []).filter(
    (u) =>
      u.id !== myId &&
      (!term ||
        (u.display_name || '').toLowerCase().includes(term) ||
        (u.email || '').toLowerCase().includes(term))
  );

  container.innerHTML = `
    <div class="page-panel">
      <div class="page-header">
        <div>
          <h1 class="page-title">Contacts</h1>
          <p class="page-sub">People registered on your Pingset server</p>
        </div>
        <div class="page-header-right">
          <input type="search" id="contacts-search" class="input input-sm" placeholder="Search contacts…" value="${escapeHtml(state.contactsSearch)}" autocomplete="off">
        </div>
      </div>

      <div class="stack-list">
        ${
          list.length
            ? list
                .map(
                  (u) => `
                <div class="list-card">
                  <div class="list-card-left">
                    ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 42, online: u.kind === 'agent' ? null : Boolean(u.online) })}
                    <div>
                      <div class="list-card-title">
                        ${escapeHtml(u.display_name || u.email)}
                        ${agentBadge(u.kind)}
                        ${u.is_blocked ? '<span class="badge badge-danger">Blocked</span>' : ''}
                      </div>
                      <div class="list-card-sub">
                        ${
                          u.kind === 'agent'
                            ? escapeHtml(agentStatusText(state.agentStatus[u.id] || u.agent))
                            : `${escapeHtml(u.about || u.email || '')}
                        ${!u.online && u.last_seen ? ` · Last seen ${formatShortDate(u.last_seen)}` : u.online ? ' · Online' : ''}`
                        }
                      </div>
                    </div>
                  </div>
                  <div class="list-card-actions">
                    <button class="btn btn-sm btn-primary" data-msg-uid="${escapeHtml(u.id)}">${icon('chat', 14)} Message</button>
                    ${
                      u.kind === 'agent'
                        ? ''
                        : `<button class="icon-btn" data-call-uid="${escapeHtml(u.id)}" data-call-type="voice" title="Voice Call">${icon('phone', 16)}</button>
                    <button class="icon-btn" data-call-uid="${escapeHtml(u.id)}" data-call-type="video" title="Video Call">${icon('video', 16)}</button>`
                    }
                    <button class="btn btn-xs ${u.is_blocked ? '' : 'btn-danger'}" data-toggle-block="${escapeHtml(u.id)}" data-blocked="${u.is_blocked ? '1' : '0'}">
                      ${u.is_blocked ? 'Unblock' : 'Block'}
                    </button>
                  </div>
                </div>
              `
                )
                .join('')
            : `<div class="empty-state">
                <div class="empty-icon">${icon('users', 28)}</div>
                <div class="empty-title">No contacts found</div>
                <div class="empty-sub">Invite family or teammates from Settings → Admin.</div>
              </div>`
        }
      </div>
    </div>
  `;

  const searchEl = container.querySelector('#contacts-search');
  searchEl?.addEventListener('input', () => {
    state.contactsSearch = searchEl.value;
    renderContactsView(container);
    const next = document.getElementById('contacts-search');
    if (next) {
      next.focus();
      next.setSelectionRange(next.value.length, next.value.length);
    }
  });

  container.querySelectorAll('[data-msg-uid]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        const res = await api.createDirectChat(btn.dataset.msgUid);
        if (res.chat) {
          upsertChat(res.chat);
          resetChatUiState();
          selectChat(res.chat.id);
        }
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  container.querySelectorAll('[data-call-uid]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        const res = await api.createDirectChat(btn.dataset.callUid);
        if (res.chat) {
          upsertChat(res.chat);
          initiateCall(res.chat.id, btn.dataset.callType, ctx);
        }
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  container.querySelectorAll('[data-toggle-block]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const uid = btn.dataset.toggleBlock;
      const isBlocked = btn.dataset.blocked === '1';
      try {
        if (isBlocked) await api.unblockUser(uid);
        else await api.blockUser(uid);
        showToast(isBlocked ? 'Contact unblocked' : 'Contact blocked', 'info');
        await loadUsers();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
}

function switchView(nextView) {
  state.view = nextView;
  state.accountMenuOpen = false;
  if (nextView === 'calls') refreshCalls();
  if (nextView === 'contacts') loadUsers();
  if (nextView === 'agents') loadAgents(ctx);
  if (nextView === 'storage') setSettingsTab('storage');
  render();
}

function render(opts = {}) {
  if (!state.user) return;
  renderTopbar();
  const workspace = document.getElementById('workspace');
  if (!workspace) return;

  if (state.view === 'chats') {
    renderChatView(workspace, ctx, opts);
  } else if (state.view === 'calls') {
    renderCallsView(workspace, ctx);
  } else if (state.view === 'contacts') {
    renderContactsView(workspace);
  } else if (state.view === 'agents') {
    renderAgentsView(workspace, ctx);
  } else if (state.view === 'storage') {
    renderSettingsView(workspace, ctx, { initialTab: 'storage' });
  } else if (state.view === 'settings') {
    renderSettingsView(workspace, ctx);
  }
}

function openSearchPalette() {
  if (!state.user) return;
  openCommandPalette({
    chats: state.chats,
    onJumpChat: (chatId, msgId = null) => {
      resetChatUiState();
      selectChat(chatId, { highlightMsgId: msgId });
    },
    onJumpView: (view) => switchView(view),
  });
}

// --- Auth Screen ---

async function showAuthScreen() {
  const authRoot = document.getElementById('auth-root');
  const appRoot = document.getElementById('app-root');
  appRoot.classList.add('hidden');
  authRoot.classList.remove('hidden');

  try {
    state.authStatus = await api.authStatus();
  } catch {
    state.authStatus = { has_users: true, registration_open: false, invite_required: true };
  }

  let mode = state.authStatus.has_users ? 'login' : 'register';

  const drawAuth = (errorMsg = '') => {
    const firstSetup = !state.authStatus.has_users;
    const needInvite = state.authStatus.has_users && state.authStatus.invite_required && !state.authStatus.registration_open;

    authRoot.innerHTML = `
      <div class="auth-card">
        <div class="auth-brand">
          <img src="/app/icon.svg" alt="Pingset" width="44" height="44">
          <div>
            <h1>Pingset</h1>
            <p>Your private line, hosted at home.</p>
          </div>
        </div>

        ${
          firstSetup
            ? `<div class="notice-box">First-time setup: create the server owner account.</div>`
            : `
          <div class="auth-tabs">
            <button type="button" class="auth-tab ${mode === 'login' ? 'active' : ''}" data-auth-mode="login">Sign In</button>
            <button type="button" class="auth-tab ${mode === 'register' ? 'active' : ''}" data-auth-mode="register">Create Account</button>
          </div>
        `
        }

        ${errorMsg ? `<div class="auth-error">${escapeHtml(errorMsg)}</div>` : ''}

        <form id="auth-form" class="form-stack">
          ${
            mode === 'register'
              ? `
            <label class="field">
              <span>Display Name</span>
              <input type="text" class="input" id="auth-name" placeholder="Alex Rivera" required autocomplete="name">
            </label>
          `
              : ''
          }
          <label class="field">
            <span>Email</span>
            <input type="email" class="input" id="auth-email" placeholder="you@example.com" required autocomplete="email">
          </label>
          <label class="field">
            <span>Password</span>
            <input type="password" class="input" id="auth-password" placeholder="••••••••" required minlength="8" autocomplete="${mode === 'login' ? 'current-password' : 'new-password'}">
          </label>
          ${
            mode === 'register' && needInvite
              ? `
            <label class="field">
              <span>Invite Code</span>
              <input type="text" class="input mono" id="auth-invite" placeholder="Enter invite code from server owner" required autocomplete="off">
            </label>
          `
              : mode === 'register' && !firstSetup
              ? `
            <label class="field">
              <span>Invite Code (optional)</span>
              <input type="text" class="input mono" id="auth-invite" placeholder="Optional" autocomplete="off">
            </label>
          `
              : ''
          }
          <button type="submit" class="btn btn-primary btn-full auth-submit">
            ${mode === 'login' ? 'Sign In' : firstSetup ? 'Create Owner Account' : 'Create Account'}
          </button>
        </form>

        <div class="auth-footer">
          <a href="/">Server Status</a>
          <span>·</span>
          <a href="/api/docs">API Docs</a>
        </div>
      </div>
    `;

    authRoot.querySelectorAll('[data-auth-mode]').forEach((btn) => {
      btn.addEventListener('click', () => {
        mode = btn.dataset.authMode;
        drawAuth();
      });
    });

    authRoot.querySelector('#auth-form')?.addEventListener('submit', async (ev) => {
      ev.preventDefault();
      const email = authRoot.querySelector('#auth-email')?.value.trim();
      const password = authRoot.querySelector('#auth-password')?.value || '';
      const display_name = authRoot.querySelector('#auth-name')?.value.trim();
      const invite_code = authRoot.querySelector('#auth-invite')?.value.trim();

      try {
        const res =
          mode === 'login'
            ? await api.login({ email, password })
            : await api.register({
                email,
                password,
                display_name,
                ...(invite_code ? { invite_code } : {}),
              });
        if (!res.token || !res.user) throw new Error('Invalid auth response');
        setToken(res.token);
        await bootAuthenticated(res.user);
      } catch (err) {
        drawAuth(err.message || 'Authentication failed');
      }
    });
  };

  drawAuth();
}

// --- Realtime WebSocket Wiring ---

function bindWebSocketEvents() {
  ws.on('status', (st) => {
    state.wsStatus = st;
    renderTopbar();
  });

  ws.on('presence', ({ user_id, online, last_seen }) => {
    for (const u of state.users) {
      if (u.id === user_id) {
        u.online = Boolean(online);
        if (last_seen) u.last_seen = last_seen;
      }
    }
    for (const c of state.chats) {
      for (const m of c.members || []) {
        if (m.user_id === user_id) {
          m.online = Boolean(online);
          if (last_seen) m.last_seen = last_seen;
        }
      }
    }
    if (state.view === 'chats' || state.view === 'contacts') render();
  });

  ws.on('typing', ({ chat_id, user_id, display_name, is_typing }) => {
    if (!chat_id || user_id === state.user?.id) return;
    const key = `${chat_id}:${user_id}`;
    clearTimeout(typingTimers.get(key));

    const current = new Set(state.typingByChat[chat_id] || []);
    const label = display_name || 'Someone';
    if (is_typing) {
      current.add(label);
      typingTimers.set(
        key,
        setTimeout(() => {
          const s = new Set(state.typingByChat[chat_id] || []);
          s.delete(label);
          state.typingByChat[chat_id] = Array.from(s);
          if (state.view === 'chats') render();
        }, 4200)
      );
    } else {
      current.delete(label);
    }
    state.typingByChat[chat_id] = Array.from(current);
    if (state.view === 'chats') render();
  });

  ws.on('message.new', ({ message }) => {
    if (!message) return;
    upsertMessage(message, { scroll: true });
    if (state.view === 'agents') render();
    refreshAgentProfile(message.sender_id, ctx); // no-op unless that agent's profile is open
    if (message.sender_id !== state.user?.id) {
      if (message.chat_id === state.activeChatId && document.visibilityState === 'visible') {
        if (state.prefs.read_receipts !== false) {
          ws.sendRead(message.chat_id, message.id);
        }
      } else if (
        state.prefs.notifications &&
        'Notification' in window &&
        Notification.permission === 'granted' &&
        document.visibilityState !== 'visible'
      ) {
        new Notification(message.sender_name || 'New message on Pingset', {
          body: message.body || `Sent a ${message.kind}`,
          icon: '/app/icon.svg',
        });
      }
    }
  });

  ws.on('message.update', ({ message }) => {
    if (message) upsertMessage(message);
  });

  ws.on('message.delete', ({ chat_id, message_id, scope }) => {
    handleMessageDeleted(chat_id, message_id, scope);
  });

  ws.on('message.reaction', ({ chat_id, message_id, reactions }) => {
    const list = state.messagesByChat[chat_id];
    if (!list) return;
    const msg = list.find((m) => m.id === message_id);
    if (msg) {
      msg.reactions = reactions || [];
      if (state.view === 'chats' && state.activeChatId === chat_id) render();
    }
  });

  ws.on('chat.read', ({ chat_id, user_id, up_to_message_id }) => {
    if (user_id === state.user?.id) return;
    const list = state.messagesByChat[chat_id];
    if (!list) return;
    let reached = !up_to_message_id;
    for (let i = list.length - 1; i >= 0; i--) {
      if (list[i].id === up_to_message_id) reached = true;
      if (reached && list[i].sender_id === state.user?.id) {
        list[i].status = 'read';
      }
    }
    if (state.view === 'chats' && state.activeChatId === chat_id) render();
  });

  ws.on('agent.status', (event) => {
    if (!event.user_id) return;
    state.agentStatus[event.user_id] = event;
    if (['chats', 'contacts', 'agents'].includes(state.view)) render();
    refreshAgentProfile(event.user_id, ctx);
  });

  ws.on('chat.update', ({ chat }) => {
    if (chat) upsertChat(chat);
  });

  ws.on('call.ring', ({ call }) => {
    if (call) showIncomingCall(call, ctx);
  });

  ws.on('call.update', ({ call }) => {
    if (!call) return;
    if (call.status !== 'ringing') clearIncomingCall(call.id);
    callManager.handleCallUpdate(call);
    if (state.view === 'calls') refreshCalls();
  });

  ws.on('call.signal', (payload) => {
    callManager.handleSignal(payload);
  });

  callManager.onChange(() => renderCallOverlay(ctx));
}

async function bootAuthenticated(user) {
  state.user = user;
  if (user.settings && typeof user.settings === 'object') {
    state.prefs = { ...state.prefs, ...user.settings };
    saveLocalPrefs(state.prefs);
    applyPrefsToDom(state.prefs);
  }

  document.getElementById('auth-root').classList.add('hidden');
  document.getElementById('app-root').classList.remove('hidden');

  render();
  ws.connect();
  await Promise.all([loadChats(), loadUsers(), loadAgents(ctx), loadStickerPacks(), refreshCalls()]);
  if (!state.activeChatId && state.chats.length > 0 && window.innerWidth > 768) {
    const first = state.chats.find((c) => !c.archived) || state.chats[0];
    if (first) selectChat(first.id);
  }
}

// --- Global Listeners & Test Mode Hook ---

function bindGlobalEvents() {
  document.addEventListener('click', (ev) => {
    if (state.accountMenuOpen && !ev.target.closest('.account-menu-wrap')) {
      state.accountMenuOpen = false;
      renderTopbar();
    }
  });

  document.addEventListener('keydown', (ev) => {
    if ((ev.metaKey || ev.ctrlKey) && ev.key.toLowerCase() === 'k') {
      ev.preventDefault();
      if (isModalOpen()) closeModal();
      else openSearchPalette();
    } else if (ev.key === 'Escape') {
      if (isModalOpen()) {
        closeModal();
      } else if (state.accountMenuOpen) {
        state.accountMenuOpen = false;
        renderTopbar();
      }
    }
  });

  window.addEventListener('pingset:unauthorized', () => {
    if (state.user) {
      showToast('Session expired — please sign in again', 'warning');
      logout(false);
    }
  });
}

function setupTestModeIfRequested() {
  const params = new URLSearchParams(window.location.search);
  if (params.get('test_mode') !== '1') return false;

  window.__PINGSET_TEST__ = {
    getState: () => state,
    switchView: (v) => switchView(v),
    setSettingsTab: (t) => {
      setSettingsTab(t);
      switchView('settings');
    },
    openCommandPalette: () => openSearchPalette(),
    mountMockWorkspace: () => {
      state.user = {
        id: 'u_owner',
        email: 'you@example.com',
        display_name: 'Alex Rivera',
        role: 'owner',
        about: 'Hosted at home',
        status: 'available',
      };
      state.users = [
        state.user,
        { id: 'u_2', email: 'sam@example.com', display_name: 'Sam Patel', online: true, about: 'Available' },
        { id: 'u_3', email: 'jordan@example.com', display_name: 'Jordan Lee', online: false, about: 'Away' },
      ];
      state.chats = [
        {
          id: 'c_1',
          type: 'direct',
          name: 'Sam Patel',
          pinned: true,
          muted: false,
          archived: false,
          unread_count: 1,
          updated_at: new Date().toISOString(),
          members: [
            { user_id: 'u_owner', display_name: 'Alex Rivera', role: 'member', online: true },
            { user_id: 'u_2', display_name: 'Sam Patel', role: 'member', online: true },
          ],
          last_message: { id: 'm_2', kind: 'text', body: 'Ready for the quick call?', created_at: new Date().toISOString() },
        },
        {
          id: 'c_2',
          type: 'group',
          name: 'Home Ops',
          description: 'Server & household notes',
          pinned: false,
          muted: false,
          archived: false,
          unread_count: 0,
          updated_at: new Date(Date.now() - 3600000).toISOString(),
          members: [
            { user_id: 'u_owner', display_name: 'Alex Rivera', role: 'admin', online: true },
            { user_id: 'u_2', display_name: 'Sam Patel', role: 'member', online: true },
            { user_id: 'u_3', display_name: 'Jordan Lee', role: 'member', online: false },
          ],
          last_message: { id: 'm_3', kind: 'pdf', body: '', media: { filename: 'network-plan.pdf' }, created_at: new Date(Date.now() - 3600000).toISOString() },
        },
      ];
      state.activeChatId = 'c_1';
      state.messagesByChat = {
        c_1: [
          {
            id: 'm_1',
            chat_id: 'c_1',
            sender_id: 'u_owner',
            sender_name: 'Alex Rivera',
            kind: 'text',
            body: 'Pingset is up and running on port 8850.',
            status: 'read',
            reactions: [{ emoji: '👍', user_ids: ['u_2'] }],
            created_at: new Date(Date.now() - 120000).toISOString(),
          },
          {
            id: 'm_2',
            chat_id: 'c_1',
            sender_id: 'u_2',
            sender_name: 'Sam Patel',
            kind: 'text',
            body: 'Ready for the quick call?',
            status: 'delivered',
            reactions: [],
            created_at: new Date().toISOString(),
          },
        ],
      };
      state.wsStatus = 'open';
      document.getElementById('auth-root').classList.add('hidden');
      document.getElementById('app-root').classList.remove('hidden');
      render({ scrollToBottom: true });
      return { ok: true, view: state.view };
    },
  };
  return true;
}

// --- Entrypoint ---

async function init() {
  applyPrefsToDom(state.prefs);
  bindWebSocketEvents();
  bindGlobalEvents();
  const isTest = setupTestModeIfRequested();

  const token = getToken();
  if (token) {
    try {
      const res = await api.me();
      if (res && res.user) {
        await bootAuthenticated(res.user);
        return;
      }
    } catch {
      clearToken();
    }
  }

  if (isTest && new URLSearchParams(window.location.search).get('mock') === '1') {
    window.__PINGSET_TEST__.mountMockWorkspace();
    return;
  }

  await showAuthScreen();
}

init();
