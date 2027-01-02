// Pingset Chat UI: Sidebar, Conversation Pane, Media/PDF/Sticker/Voice Composer, Group Info Drawer

import {
  agentBadge,
  agentStatusText,
  api,
  detectFileCategory,
  escapeHtml,
  formatBytes,
  formatDateDivider,
  formatDuration,
  formatShortDate,
  formatTime,
  icon,
  linkify,
  mediaUrl,
  renderAvatar,
  showToast,
} from './api.js';
import { ws } from './ws.js';
import { initiateCall } from './ui-calls.js';
import {
  openForwardModal,
  openImageLightbox,
  openNewChatModal,
  openPdfModal,
  openSummaryModal,
} from './ui-modals.js';

const QUICK_REACTIONS = ['👍', '❤️', '😂', '😮', '😢', '🙏', '🔥'];

const localState = {
  filter: 'all', // all | unread | groups | archived
  sidebarSearch: '',
  infoDrawerOpen: false,
  chatSearchOpen: false,
  chatSearchQuery: '',
  chatFilterKind: '', // '' | 'pinned' | 'starred' | 'pdf'
  replyTo: null,
  editingMessage: null,
  drafts: {}, // chat id -> unsent composer text, so re-renders don't wipe what you typed
  stickerPickerOpen: false,
  activeStickerPackId: null,
  reactionPopoverMsgId: null,
  uploadProgress: null,
  // Voice recorder state
  recording: false,
  recordingSeconds: 0,
  mediaRecorder: null,
  recordChunks: [],
  recordTimer: null,
  recordStream: null,
  typingSentAt: 0,
  typingStopTimer: null,
};

function getPeerMember(chat, myUserId) {
  if (!chat || chat.type !== 'direct') return null;
  return (chat.members || []).find((m) => m.user_id !== myUserId) || null;
}

function isGroupAdmin(chat, myUserId) {
  if (!chat || chat.type !== 'group') return false;
  const me = (chat.members || []).find((m) => m.user_id === myUserId);
  return Boolean(me && (me.role === 'admin' || me.role === 'owner'));
}

function agentStatusFor(userId, ctx) {
  if (ctx.state.agentStatus[userId]) return ctx.state.agentStatus[userId];
  const user = (ctx.state.users || []).find((u) => u.id === userId);
  return user ? user.agent : null;
}

// Agents working in this chat right now (a DM agent's status without chat_id counts too).
function workingAgents(chat, peer, ctx) {
  return (chat.members || [])
    .filter((m) => m.kind === 'agent')
    .map((m) => ({ member: m, status: agentStatusFor(m.user_id, ctx) }))
    .filter(
      ({ member, status }) =>
        status &&
        status.state === 'working' &&
        (status.chat_id === chat.id || (!status.chat_id && peer && peer.user_id === member.user_id))
    );
}

// Header line for a chat with agents. Working agents get the strip below the header, so their
// line isn't repeated here; groups list only agents that need you in this chat.
function agentSubtitle(chat, peer, ctx, working) {
  if (peer) return working.length ? 'Working' : agentStatusText(agentStatusFor(peer.user_id, ctx));
  const busy = (chat.members || [])
    .filter((m) => m.kind === 'agent')
    .map((m) => ({ name: m.display_name, status: ctx.state.agentStatus[m.user_id] }))
    .filter((a) => a.status && a.status.chat_id === chat.id && a.status.state === 'needs_you');
  return busy.map((a) => `${a.name}: ${agentStatusText(a.status)}`).join(' · ');
}

function renderAgentStrip(chat, working) {
  return working
    .map(({ member, status }) => {
      const who = chat.type === 'group' ? `${member.display_name}: ` : '';
      return `
        <div class="agent-strip">
          <span class="agent-dot agent-dot-working"></span>
          <span class="agent-strip-line">${escapeHtml(who + (status.line || 'Working…'))}</span>
          <button class="btn btn-xs" data-agent-stop="${escapeHtml(member.user_id)}">Stop</button>
        </div>`;
    })
    .join('');
}

export function messagePreview(msg) {
  if (!msg) return 'No messages yet';
  if (msg.deleted_for_all) return 'Message deleted';
  if (msg.card) return msg.card.title || msg.card.text || 'Card';
  if (msg.kind === 'text') return msg.body || '';
  if (msg.kind === 'image') return msg.body ? `Photo: ${msg.body}` : 'Photo';
  if (msg.kind === 'video') return msg.body ? `Video: ${msg.body}` : 'Video';
  if (msg.kind === 'audio') return 'Voice note';
  if (msg.kind === 'pdf') return `PDF: ${msg.media?.filename || msg.body || 'Document'}`;
  if (msg.kind === 'file') return `File: ${msg.media?.filename || msg.body || 'Attachment'}`;
  if (msg.kind === 'sticker') return `Sticker${msg.sticker?.label ? `: ${msg.sticker.label}` : ''}`;
  if (msg.kind === 'call') return msg.body || 'Call';
  return msg.body || '';
}

function renderTicks(msg, isOwn) {
  if (!isOwn || msg.deleted_for_all) return '';
  if (msg.status === 'read') {
    return `<span class="msg-ticks ticks-read" title="Read">${icon('checks', 13)}</span>`;
  }
  if (msg.status === 'delivered') {
    return `<span class="msg-ticks" title="Delivered">${icon('checks', 13)}</span>`;
  }
  return `<span class="msg-ticks" title="Sent">${icon('check', 13)}</span>`;
}

const CARD_BUTTON_CLASS = { primary: 'btn-primary', danger: 'btn-danger', plain: '' };

function renderCard(msg, chat, myId) {
  const card = msg.card;
  const pressed = card.pressed || null;
  const locked = Boolean(card.single_use && pressed);
  const buttons = (card.buttons || [])
    .map((b) => {
      const isPressed = pressed && pressed.button_id === b.id;
      return `<button type="button" class="btn btn-xs ${CARD_BUTTON_CLASS[b.style] || ''} ${isPressed ? 'card-btn-pressed' : ''}" data-press-msg="${escapeHtml(msg.id)}" data-press-btn="${escapeHtml(b.id)}" ${locked ? 'disabled' : ''}>${isPressed ? icon('check', 12) : ''}${escapeHtml(b.label)}</button>`;
    })
    .join('');
  let pressedLine = '';
  if (pressed) {
    const who =
      pressed.user_id === myId
        ? 'You'
        : (chat.members || []).find((m) => m.user_id === pressed.user_id)?.display_name || 'Someone';
    const label = (card.buttons || []).find((b) => b.id === pressed.button_id)?.label || pressed.button_id;
    pressedLine = `<div class="msg-card-pressed">${escapeHtml(who)} chose ${escapeHtml(label)}</div>`;
  }
  return `
    <div class="msg-card">
      ${card.title ? `<div class="msg-card-title">${escapeHtml(card.title)}</div>` : ''}
      <div class="msg-card-text">${linkify(card.text || '')}</div>
      <div class="msg-card-buttons">${buttons}</div>
      ${pressedLine}
    </div>
  `;
}

function renderMessageContent(msg, chat, myId) {
  if (msg.deleted_for_all) {
    return `<div class="msg-deleted">This message was deleted</div>`;
  }

  let html = '';
  if (msg.forwarded) {
    html += `<div class="msg-forwarded">${icon('forward', 12)} Forwarded</div>`;
  }

  if (msg.reply_to) {
    const r = msg.reply_to;
    const preview = r.body || `[${r.kind || 'message'}]`;
    html += `
      <div class="msg-reply-quote" data-jump-msg="${escapeHtml(r.id || '')}">
        <div class="reply-author">${escapeHtml(r.sender_name || 'Member')}</div>
        <div class="reply-snippet">${escapeHtml(preview.slice(0, 110))}</div>
      </div>
    `;
  }

  const m = msg.media;
  if (msg.card) {
    html += renderCard(msg, chat, myId);
  } else if (msg.kind === 'sticker' && msg.sticker) {
    html += `
      <div class="msg-sticker">
        <img src="${escapeHtml(msg.sticker.url)}" alt="${escapeHtml(msg.sticker.label || 'Sticker')}" loading="lazy">
      </div>
    `;
  } else if (msg.kind === 'image' && m) {
    const url = mediaUrl(m);
    html += `
      <button type="button" class="msg-image-btn" data-open-image="${escapeHtml(msg.id)}">
        <img src="${escapeHtml(url)}" alt="${escapeHtml(m.filename || 'Photo')}" loading="lazy">
      </button>
    `;
    if (msg.body) html += `<div class="msg-text">${linkify(msg.body)}</div>`;
  } else if (msg.kind === 'video' && m) {
    const url = mediaUrl(m);
    html += `
      <div class="msg-video-wrap">
        <video src="${escapeHtml(url)}" controls preload="metadata"></video>
      </div>
    `;
    if (msg.body) html += `<div class="msg-text">${linkify(msg.body)}</div>`;
  } else if (msg.kind === 'audio' && m) {
    const url = mediaUrl(m);
    html += `
      <div class="msg-audio-card">
        <div class="msg-audio-meta">
          ${icon('mic', 14)}
          <span>${escapeHtml(m.filename || 'Voice note')}</span>
          ${m.duration_ms ? `<span class="muted-text">${formatDuration(m.duration_ms / 1000)}</span>` : ''}
        </div>
        <audio src="${escapeHtml(url)}" controls preload="metadata" class="msg-audio-el"></audio>
      </div>
    `;
  } else if (msg.kind === 'pdf' && m) {
    const dlUrl = mediaUrl(m, { download: true });
    html += `
      <div class="msg-file-card msg-pdf-card">
        <div class="file-badge file-badge-pdf">PDF</div>
        <div class="file-card-info">
          <div class="file-card-name">${escapeHtml(m.filename || 'Document.pdf')}</div>
          <div class="file-card-size">${formatBytes(m.size_bytes)}</div>
        </div>
        <div class="file-card-actions">
          <button type="button" class="btn btn-xs btn-primary" data-open-pdf="${escapeHtml(msg.id)}">Preview</button>
          <a class="icon-btn icon-btn-sm" href="${escapeHtml(dlUrl)}" download="${escapeHtml(m.filename || 'document.pdf')}" title="Download">${icon('download', 14)}</a>
        </div>
      </div>
    `;
    if (msg.body) html += `<div class="msg-text">${linkify(msg.body)}</div>`;
  } else if (msg.kind === 'file' && m) {
    const dlUrl = mediaUrl(m, { download: true });
    html += `
      <div class="msg-file-card">
        <div class="file-badge">${icon('file', 16)}</div>
        <div class="file-card-info">
          <div class="file-card-name">${escapeHtml(m.filename || 'Attachment')}</div>
          <div class="file-card-size">${formatBytes(m.size_bytes)}</div>
        </div>
        <a class="btn btn-xs" href="${escapeHtml(dlUrl)}" download="${escapeHtml(m.filename || 'file')}">
          ${icon('download', 13)} Save
        </a>
      </div>
    `;
    if (msg.body) html += `<div class="msg-text">${linkify(msg.body)}</div>`;
  } else {
    html += `<div class="msg-text">${linkify(msg.body || '')}</div>`;
  }

  return html;
}

function renderReactions(msg, myUserId) {
  const list = (msg.reactions || []).filter((r) => r.user_ids && r.user_ids.length > 0);
  if (!list.length) return '';
  return `
    <div class="msg-reactions">
      ${list
        .map((r) => {
          const mine = r.user_ids.includes(myUserId);
          return `<button type="button" class="reaction-pill ${mine ? 'mine' : ''}" data-react-msg="${escapeHtml(msg.id)}" data-react-emoji="${escapeHtml(r.emoji)}">${escapeHtml(r.emoji)} <span>${r.user_ids.length}</span></button>`;
        })
        .join('')}
    </div>
  `;
}

function renderSidebar(ctx) {
  const myId = ctx.state.user?.id;
  const term = localState.sidebarSearch.trim().toLowerCase();
  const chats = (ctx.state.chats || [])
    .filter((c) => {
      if (localState.filter === 'archived') return Boolean(c.archived);
      if (c.archived) return false;
      if (localState.filter === 'unread') return (c.unread_count || 0) > 0;
      if (localState.filter === 'groups') return c.type === 'group';
      return true;
    })
    .filter((c) => !term || (c.name || '').toLowerCase().includes(term))
    .sort((a, b) => {
      if (Boolean(a.pinned) !== Boolean(b.pinned)) return a.pinned ? -1 : 1;
      return new Date(b.updated_at || 0) - new Date(a.updated_at || 0);
    });

  return `
    <aside class="chat-sidebar">
      <div class="sidebar-top">
        <div class="sidebar-title-row">
          <h2>Chats</h2>
          <div class="sidebar-actions">
            <button class="icon-btn" id="btn-new-chat" title="New Direct Chat">${icon('plus', 17)}</button>
            ${ctx.may('groups') ? `<button class="icon-btn" id="btn-new-group" title="New Group">${icon('users', 16)}</button>` : ''}
          </div>
        </div>
        <div class="sidebar-search-wrap">
          ${icon('search', 14)}
          <input type="search" id="sidebar-search-input" class="sidebar-search" placeholder="Search chats…" value="${escapeHtml(localState.sidebarSearch)}" autocomplete="off">
        </div>
        <div class="filter-pills">
          ${['all', 'unread', 'groups', 'archived']
            .map(
              (f) =>
                `<button class="filter-pill ${localState.filter === f ? 'active' : ''}" data-chat-filter="${f}">${f[0].toUpperCase() + f.slice(1)}</button>`
            )
            .join('')}
        </div>
      </div>

      <div class="chat-list" id="chat-list">
        ${
          chats.length
            ? chats
                .map((c) => {
                  const active = c.id === ctx.state.activeChatId;
                  const peer = getPeerMember(c, myId);
                  const online = peer && peer.kind !== 'agent' ? Boolean(peer.online) : null;
                  const typingNames = ctx.state.typingByChat[c.id] || [];
                  const preview = typingNames.length
                    ? `<span class="typing-text">${escapeHtml(typingNames[0])} is typing…</span>`
                    : escapeHtml(messagePreview(c.last_message));
                  return `
                    <div class="chat-row ${active ? 'active' : ''}" data-select-chat="${escapeHtml(c.id)}" role="button" tabindex="0">
                      ${renderAvatar(c.name, c.avatar_url, { size: 42, online })}
                      <div class="chat-row-body">
                        <div class="chat-row-top">
                          <span class="chat-row-name">${escapeHtml(c.name)}${peer ? agentBadge(peer.kind) : ''}</span>
                          <span class="chat-row-time">${formatShortDate(c.last_message?.created_at || c.updated_at)}</span>
                        </div>
                        <div class="chat-row-bottom">
                          <span class="chat-row-preview">${preview}</span>
                          <span class="chat-row-badges">
                            ${c.pinned ? `<span class="mini-icon" title="Pinned">${icon('pin', 12)}</span>` : ''}
                            ${c.muted ? `<span class="mini-icon" title="Muted">${icon('mute', 12)}</span>` : ''}
                            ${c.unread_count > 0 ? `<span class="unread-badge">${c.unread_count > 99 ? '99+' : c.unread_count}</span>` : ''}
                          </span>
                        </div>
                      </div>
                    </div>
                  `;
                })
                .join('')
            : `<div class="empty-inline">
                ${
                  localState.filter === 'archived'
                    ? 'No archived chats'
                    : ctx.may('people')
                    ? 'No conversations yet. Click + to start one.'
                    : 'No conversations yet. They start when somebody here writes to you.'
                }
              </div>`
        }
      </div>
    </aside>
  `;
}

function renderStickerPicker(ctx) {
  if (!localState.stickerPickerOpen) return '';
  const packs = ctx.state.stickerPacks || [];
  if (!packs.length) {
    return `
      <div class="sticker-popover">
        <div class="sticker-pop-header">
          <span>Stickers</span>
          <button type="button" class="icon-btn icon-btn-sm" id="close-stickers">${icon('close', 14)}</button>
        </div>
        <div class="empty-inline">No sticker packs available yet. Create one in Settings → Stickers.</div>
      </div>
    `;
  }
  const activePack =
    packs.find((p) => p.id === localState.activeStickerPackId) || packs[0];
  return `
    <div class="sticker-popover">
      <div class="sticker-pop-header">
        <div class="sticker-pack-tabs">
          ${packs
            .map(
              (p) =>
                `<button type="button" class="tab-pill ${p.id === activePack.id ? 'active' : ''}" data-sticker-pack="${escapeHtml(p.id)}">${escapeHtml(p.name)}</button>`
            )
            .join('')}
        </div>
        <button type="button" class="icon-btn icon-btn-sm" id="close-stickers">${icon('close', 14)}</button>
      </div>
      <div class="sticker-grid">
        ${
          (activePack.stickers || []).length
            ? activePack.stickers
                .map(
                  (st) => `
                  <button type="button" class="sticker-tile" data-send-sticker="${escapeHtml(st.id)}" title="${escapeHtml(st.label || st.emoji || 'Sticker')}">
                    <img src="${escapeHtml(st.url)}" alt="${escapeHtml(st.label || 'Sticker')}" loading="lazy">
                  </button>
                `
                )
                .join('')
            : '<div class="empty-inline">Pack is empty</div>'
        }
      </div>
    </div>
  `;
}

function renderInfoDrawer(chat, ctx) {
  if (!localState.infoDrawerOpen || !chat) return '';
  const myId = ctx.state.user?.id;
  const isGroup = chat.type === 'group';
  const admin = isGroupAdmin(chat, myId);
  const peer = getPeerMember(chat, myId);
  const members = chat.members || [];
  const memberIds = new Set(members.map((m) => m.user_id));
  const addableUsers = (ctx.state.users || []).filter(
    (u) => !memberIds.has(u.id) && !u.is_blocked
  );

  return `
    <aside class="info-drawer">
      <div class="drawer-header">
        <span>${isGroup ? 'Group Info' : 'Chat Info'}</span>
        <button class="icon-btn icon-btn-sm" id="close-info-drawer" title="Close">${icon('close', 16)}</button>
      </div>
      <div class="drawer-body">
        <div class="drawer-profile">
          ${renderAvatar(chat.name, chat.avatar_url, { size: 64, online: peer && peer.kind !== 'agent' ? Boolean(peer.online) : null })}
          <h3>${escapeHtml(chat.name)}</h3>
          ${chat.description ? `<p class="muted-text">${escapeHtml(chat.description)}</p>` : ''}
          ${peer ? `<p class="muted-text">${escapeHtml(peer.email || '')}</p>` : ''}
        </div>

        <div class="drawer-section">
          <div class="drawer-section-title">Quick Filters</div>
          <div class="drawer-chips">
            <button class="filter-pill ${localState.chatFilterKind === '' ? 'active' : ''}" data-msg-filter="">All</button>
            <button class="filter-pill ${localState.chatFilterKind === 'pinned' ? 'active' : ''}" data-msg-filter="pinned">Pinned</button>
            <button class="filter-pill ${localState.chatFilterKind === 'starred' ? 'active' : ''}" data-msg-filter="starred">Starred</button>
            <button class="filter-pill ${localState.chatFilterKind === 'pdf' ? 'active' : ''}" data-msg-filter="pdf">PDFs</button>
          </div>
        </div>

        <div class="drawer-section">
          <div class="drawer-section-title">Preferences</div>
          <div class="drawer-btn-grid">
            <button class="btn btn-sm" id="drawer-pin">${icon('pin', 14)} ${chat.pinned ? 'Unpin' : 'Pin'}</button>
            <button class="btn btn-sm" id="drawer-mute">${icon('mute', 14)} ${chat.muted ? 'Unmute' : 'Mute'}</button>
            <button class="btn btn-sm" id="drawer-archive">${icon('archive', 14)} ${chat.archived ? 'Unarchive' : 'Archive'}</button>
            <button class="btn btn-sm" id="drawer-clear">${icon('trash', 14)} Clear</button>
          </div>
          <label class="field field-mt">
            <span>Disappearing messages</span>
            <select class="input" id="drawer-disappear">
              <option value="0" ${!chat.disappearing_seconds ? 'selected' : ''}>Off</option>
              <option value="300" ${chat.disappearing_seconds === 300 ? 'selected' : ''}>5 minutes</option>
              <option value="3600" ${chat.disappearing_seconds === 3600 ? 'selected' : ''}>1 hour</option>
              <option value="86400" ${chat.disappearing_seconds === 86400 ? 'selected' : ''}>24 hours</option>
              <option value="604800" ${chat.disappearing_seconds === 604800 ? 'selected' : ''}>7 days</option>
            </select>
          </label>
        </div>

        ${
          isGroup && admin
            ? `
          <div class="drawer-section">
            <div class="drawer-section-title">Edit Group</div>
            <div class="form-stack">
              <input type="text" class="input" id="grp-edit-name" value="${escapeHtml(chat.name)}" placeholder="Group name">
              <input type="text" class="input" id="grp-edit-desc" value="${escapeHtml(chat.description || '')}" placeholder="Description">
              <button class="btn btn-sm btn-primary" id="grp-save-meta">Save Details</button>
            </div>
          </div>
        `
            : ''
        }

        ${
          isGroup
            ? `
          <div class="drawer-section">
            <div class="drawer-section-title">Members (${members.length})</div>
            <div class="member-list">
              ${members
                .map(
                  (m) => `
                <div class="member-row">
                  ${renderAvatar(m.display_name || m.email, m.avatar_url, { size: 30, online: Boolean(m.online) })}
                  <div class="member-meta">
                    <div class="member-name">${escapeHtml(m.display_name || m.email)} ${m.user_id === myId ? '(You)' : ''}${agentBadge(m.kind)}</div>
                    <div class="member-role">${m.role === 'admin' ? 'Admin' : 'Member'}</div>
                  </div>
                  ${
                    admin && m.user_id !== myId
                      ? `
                    <div class="member-actions">
                      <button class="btn btn-xs" data-toggle-role="${escapeHtml(m.user_id)}" data-next-role="${m.role === 'admin' ? 'member' : 'admin'}">
                        ${m.role === 'admin' ? 'Demote' : 'Make Admin'}
                      </button>
                      <button class="icon-btn icon-btn-sm text-danger" data-remove-member="${escapeHtml(m.user_id)}" title="Remove">${icon('close', 13)}</button>
                    </div>
                  `
                      : ''
                  }
                </div>
              `
                )
                .join('')}
            </div>

            ${
              admin && ctx.may('groups') && addableUsers.length
                ? `
              <div class="add-member-row">
                <select class="input" id="grp-add-member-select">
                  <option value="">Add member…</option>
                  ${addableUsers
                    .map(
                      (u) => `<option value="${escapeHtml(u.id)}">${escapeHtml(u.display_name || u.email)}</option>`
                    )
                    .join('')}
                </select>
                <button class="btn btn-sm btn-primary" id="grp-add-member-btn">Add</button>
              </div>
            `
                : ''
            }
          </div>
        `
            : ''
        }

        <div class="drawer-section">
          ${
            isGroup
              ? `<button class="btn btn-sm btn-danger btn-full" id="drawer-leave">Leave Group</button>`
              : peer
              ? `<button class="btn btn-sm btn-danger btn-full" id="drawer-block" data-peer-id="${escapeHtml(peer.user_id)}">Block Contact</button>`
              : ''
          }
        </div>
      </div>
    </aside>
  `;
}

function renderConversationPane(ctx) {
  const chat = (ctx.state.chats || []).find((c) => c.id === ctx.state.activeChatId);
  if (!chat) {
    return `
      <section class="chat-main chat-empty">
        <div class="empty-state">
          <img src="/app/icon.svg" alt="Pingset" class="empty-brand-icon">
          <div class="empty-title">Pingset</div>
          <div class="empty-sub">Your private line, hosted at home.${ctx.may('people') ? ' Select a conversation or start a new one.' : ''}</div>
          <div class="empty-actions">
            ${ctx.may('people') ? `<button class="btn btn-primary" id="empty-new-chat">${icon('plus', 15)} New Chat</button>` : ''}
            ${ctx.may('groups') ? `<button class="btn" id="empty-new-group">${icon('users', 15)} New Group</button>` : ''}
          </div>
        </div>
      </section>
    `;
  }

  const myId = ctx.state.user?.id;
  const peer = getPeerMember(chat, myId);
  const typingNames = ctx.state.typingByChat[chat.id] || [];
  const peerIsAgent = Boolean(peer && peer.kind === 'agent');
  const working = workingAgents(chat, peer, ctx);
  const agentLine =
    peerIsAgent || chat.type === 'group' ? agentSubtitle(chat, peerIsAgent ? peer : null, ctx, working) : '';
  let subtitle = '';
  if (typingNames.length) {
    subtitle = `${typingNames.join(', ')} typing…`;
  } else if (agentLine) {
    subtitle = agentLine;
  } else if (chat.type === 'group') {
    const onlineCount = (chat.members || []).filter((m) => m.online).length;
    subtitle = `${(chat.members || []).length} members${onlineCount ? ` · ${onlineCount} online` : ''}`;
  } else if (peer) {
    subtitle = peer.online
      ? 'Online'
      : peer.last_seen
      ? `Last seen ${formatShortDate(peer.last_seen)}`
      : 'Offline';
  }

  const allMsgs = ctx.state.messagesByChat[chat.id] || [];
  const pinnedMsgs = allMsgs.filter((m) => m.pinned && !m.deleted_for_all);
  const latestPinned = pinnedMsgs[pinnedMsgs.length - 1];

  const q = localState.chatSearchQuery.trim().toLowerCase();
  const visibleMsgs = allMsgs.filter((m) => {
    if (localState.chatFilterKind === 'pinned' && !m.pinned) return false;
    if (localState.chatFilterKind === 'starred' && !m.starred) return false;
    if (localState.chatFilterKind === 'pdf' && m.kind !== 'pdf') return false;
    if (q) {
      const hay = `${m.body || ''} ${m.media?.filename || ''} ${m.sender_name || ''}`.toLowerCase();
      if (!hay.includes(q)) return false;
    }
    return true;
  });

  let lastDateKey = '';
  const messagesHtml = visibleMsgs
    .map((m) => {
      const d = new Date(m.created_at || Date.now());
      const dateKey = `${d.getFullYear()}-${d.getMonth()}-${d.getDate()}`;
      let divider = '';
      if (dateKey !== lastDateKey) {
        lastDateKey = dateKey;
        divider = `<div class="date-divider"><span>${escapeHtml(formatDateDivider(m.created_at))}</span></div>`;
      }

      if (m.note && !m.deleted_for_all) {
        return `${divider}<div class="msg-note" data-msg-id="${escapeHtml(m.id)}"><span>${escapeHtml(m.body)}</span></div>`;
      }

      if (m.kind === 'system' || m.kind === 'call') {
        return `${divider}<div class="msg-system" data-msg-id="${escapeHtml(m.id)}"><span>${m.kind === 'call' ? icon('phone', 12) : ''} ${escapeHtml(m.body || 'Event')} · ${formatTime(m.created_at)}</span></div>`;
      }

      const isOwn = m.sender_id === myId;
      const isSticker = m.kind === 'sticker' && !m.deleted_for_all;
      const showReactPop = localState.reactionPopoverMsgId === m.id;

      return `
        ${divider}
        <div class="msg-row ${isOwn ? 'own' : 'other'}" data-msg-id="${escapeHtml(m.id)}">
          ${!isOwn && chat.type === 'group' ? renderAvatar(m.sender_name, m.sender_avatar_url, { size: 28, className: 'msg-avatar' }) : ''}
          <div class="msg-bubble-col">
            <div class="msg-bubble ${isOwn ? 'bubble-own' : 'bubble-other'} ${isSticker ? 'bubble-sticker' : ''}">
              ${!isOwn && chat.type === 'group' ? `<div class="msg-sender">${escapeHtml(m.sender_name || 'Member')}</div>` : ''}
              ${renderMessageContent(m, chat, myId)}
              <div class="msg-meta">
                ${m.pinned ? `<span class="msg-flag" title="Pinned">${icon('pin', 11)}</span>` : ''}
                ${m.starred ? `<span class="msg-flag text-warn" title="Starred">${icon('star', 11)}</span>` : ''}
                ${m.edited_at ? '<span class="msg-edited">edited</span>' : ''}
                <span class="msg-time">${formatTime(m.created_at)}</span>
                ${renderTicks(m, isOwn)}
              </div>

              ${
                !m.deleted_for_all
                  ? `
                <div class="msg-hover-bar">
                  <button type="button" class="hover-act" data-act="reply" data-msg-id="${escapeHtml(m.id)}" title="Reply">${icon('reply', 13)}</button>
                  <button type="button" class="hover-act" data-act="react-menu" data-msg-id="${escapeHtml(m.id)}" title="React">${icon('smile', 13)}</button>
                  ${isOwn && m.kind === 'text' ? `<button type="button" class="hover-act" data-act="edit" data-msg-id="${escapeHtml(m.id)}" title="Edit">${icon('edit', 13)}</button>` : ''}
                  <button type="button" class="hover-act" data-act="forward" data-msg-id="${escapeHtml(m.id)}" title="Forward">${icon('forward', 13)}</button>
                  <button type="button" class="hover-act" data-act="pin" data-msg-id="${escapeHtml(m.id)}" title="${m.pinned ? 'Unpin' : 'Pin'}">${icon('pin', 13)}</button>
                  <button type="button" class="hover-act" data-act="star" data-msg-id="${escapeHtml(m.id)}" title="${m.starred ? 'Unstar' : 'Star'}">${icon('star', 13)}</button>
                  <button type="button" class="hover-act text-danger" data-act="delete" data-msg-id="${escapeHtml(m.id)}" title="Delete">${icon('trash', 13)}</button>
                </div>
              `
                  : ''
              }

              ${
                showReactPop
                  ? `
                <div class="react-popover">
                  ${QUICK_REACTIONS.map(
                    (em) =>
                      `<button type="button" class="react-opt" data-react-msg="${escapeHtml(m.id)}" data-react-emoji="${em}">${em}</button>`
                  ).join('')}
                </div>
              `
                  : ''
              }
            </div>
            ${renderReactions(m, myId)}
          </div>
        </div>
      `;
    })
    .join('');

  const hasMore = Boolean(ctx.state.hasMoreByChat[chat.id]);

  return `
    <section class="chat-main" id="chat-drop-zone">
      <div class="drop-overlay hidden" id="drop-overlay">
        <div class="drop-overlay-box">
          ${icon('paperclip', 28)}
          <div>Drop photos, videos, PDFs, or files to send</div>
        </div>
      </div>

      <header class="chat-header">
        <div class="chat-header-left">
          <button class="icon-btn mobile-only" id="btn-mobile-back" title="Back">${icon('back', 18)}</button>
          ${renderAvatar(chat.name, chat.avatar_url, { size: 36, online: peer && peer.kind !== 'agent' ? Boolean(peer.online) : null })}
          <div class="chat-header-info" id="chat-header-title-btn">
            <div class="chat-header-name">${escapeHtml(chat.name)}${peer ? agentBadge(peer.kind) : ''}</div>
            <div class="chat-header-sub ${typingNames.length ? 'typing-text' : ''}">${escapeHtml(subtitle)}</div>
          </div>
        </div>
        <div class="chat-header-actions">
          <button class="icon-btn" id="btn-chat-search" title="Search in chat">${icon('search', 16)}</button>
          ${ctx.may('summaries') ? `<button class="icon-btn" id="btn-chat-summarize" title="AI Summarize">${icon('sparkle', 16)}</button>` : ''}
          ${
            peerIsAgent
              ? `<button class="icon-btn" id="btn-agent-profile" title="Agent profile">${icon('bot', 16)}</button>`
              : `<button class="icon-btn" id="btn-call-voice" title="Voice Call">${icon('phone', 16)}</button>
          <button class="icon-btn" id="btn-call-video" title="Video Call">${icon('video', 16)}</button>`
          }
          <button class="icon-btn ${localState.infoDrawerOpen ? 'active' : ''}" id="btn-chat-info" title="Chat Info">${icon('info', 16)}</button>
        </div>
      </header>

      ${renderAgentStrip(chat, working)}

      ${
        localState.chatSearchOpen || localState.chatFilterKind
          ? `
        <div class="chat-subbar">
          <input type="search" id="chat-search-input" class="input input-sm" placeholder="Filter messages in this chat…" value="${escapeHtml(localState.chatSearchQuery)}">
          ${localState.chatFilterKind ? `<span class="badge badge-teal">Filter: ${escapeHtml(localState.chatFilterKind)}</span>` : ''}
          <button class="btn btn-xs" id="btn-clear-chat-filter">Clear</button>
        </div>
      `
          : ''
      }

      ${
        latestPinned
          ? `
        <div class="pinned-banner" data-jump-msg="${escapeHtml(latestPinned.id)}">
          ${icon('pin', 13)}
          <span class="pinned-text"><strong>Pinned:</strong> ${escapeHtml(messagePreview(latestPinned).slice(0, 90))}</span>
          <button class="btn btn-xs" id="btn-show-pinned">View all (${pinnedMsgs.length})</button>
        </div>
      `
          : ''
      }

      <div class="message-list" id="message-list">
        ${hasMore ? `<div class="load-older-wrap"><button class="btn btn-xs" id="btn-load-older">Load older messages</button></div>` : ''}
        ${messagesHtml || `<div class="empty-inline">No messages yet. Say hello!</div>`}
      </div>

      ${
        localState.uploadProgress !== null
          ? `<div class="upload-bar"><div class="upload-bar-fill" style="width:${localState.uploadProgress}%"></div><span>Uploading… ${localState.uploadProgress}%</span></div>`
          : ''
      }

      ${
        localState.replyTo || localState.editingMessage
          ? `
        <div class="composer-context-bar">
          <div class="context-bar-text">
            <strong>${localState.editingMessage ? 'Editing message' : `Replying to ${escapeHtml(localState.replyTo.sender_name || 'Member')}`}</strong>
            <span>${escapeHtml(messagePreview(localState.editingMessage || localState.replyTo).slice(0, 100))}</span>
          </div>
          <button class="icon-btn icon-btn-sm" id="btn-cancel-context" title="Cancel">${icon('close', 14)}</button>
        </div>
      `
          : ''
      }

      <div class="composer-wrap">
        ${renderStickerPicker(ctx)}
        ${
          localState.recording
            ? `
          <div class="voice-recorder-bar">
            <span class="rec-dot"></span>
            <span class="rec-timer" id="rec-timer">${formatDuration(localState.recordingSeconds)}</span>
            <span class="muted-text">Recording voice note…</span>
            <div class="rec-actions">
              <button type="button" class="btn btn-sm" id="btn-rec-cancel">Cancel</button>
              <button type="button" class="btn btn-sm btn-primary" id="btn-rec-send">${icon('send', 14)} Send Voice</button>
            </div>
          </div>
        `
            : `
          <div class="composer">
            <input type="file" id="composer-file-input" class="hidden" multiple>
            <button type="button" class="icon-btn" id="btn-attach" title="Attach file, PDF, photo, or video">${icon('paperclip', 18)}</button>
            <button type="button" class="icon-btn ${localState.stickerPickerOpen ? 'active' : ''}" id="btn-stickers" title="Stickers">${icon('smile', 18)}</button>
            <textarea id="composer-input" class="composer-input" rows="1" placeholder="Message ${escapeHtml(chat.name)}…">${escapeHtml(localState.editingMessage ? localState.editingMessage.body || '' : localState.drafts[chat.id] || '')}</textarea>
            <button type="button" class="icon-btn" id="btn-voice-rec" title="Record voice note">${icon('mic', 18)}</button>
            <button type="button" class="btn btn-primary composer-send-btn" id="btn-send" title="Send">${icon('send', 16)}</button>
          </div>
        `
        }
      </div>
    </section>
    ${renderInfoDrawer(chat, ctx)}
  `;
}

async function uploadAndSendFile(file, chatId, ctx) {
  const category = detectFileCategory(file);
  localState.uploadProgress = 1;
  ctx.render();
  try {
    const uploaded = await api.uploadMedia(file, {
      chatId,
      category,
      onProgress: (pct) => {
        localState.uploadProgress = pct;
        const fill = document.querySelector('.upload-bar-fill');
        const label = document.querySelector('.upload-bar span');
        if (fill) fill.style.width = `${pct}%`;
        if (label) label.textContent = `Uploading… ${pct}%`;
      },
    });
    const media = uploaded.media;
    if (!media) throw new Error('Invalid upload response');
    const payload = {
      kind: category,
      media_id: media.id,
      body: '',
      reply_to_id: localState.replyTo ? localState.replyTo.id : undefined,
    };
    const res = await api.sendMessage(chatId, payload);
    localState.replyTo = null;
    if (res.message) ctx.upsertMessage(res.message);
  } catch (err) {
    showToast(err.message || 'Upload failed', 'error');
  } finally {
    localState.uploadProgress = null;
    ctx.render();
  }
}

async function startVoiceRecording(chatId, ctx) {
  if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia || typeof MediaRecorder === 'undefined') {
    showToast('Voice recording is not supported in this browser context (HTTPS/localhost required).', 'warning', 4500);
    return;
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    const mimeType = MediaRecorder.isTypeSupported('audio/webm;codecs=opus')
      ? 'audio/webm;codecs=opus'
      : MediaRecorder.isTypeSupported('audio/webm')
      ? 'audio/webm'
      : '';
    const recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream);
    localState.recordStream = stream;
    localState.mediaRecorder = recorder;
    localState.recordChunks = [];
    localState.recording = true;
    localState.recordingSeconds = 0;

    recorder.ondataavailable = (ev) => {
      if (ev.data && ev.data.size > 0) localState.recordChunks.push(ev.data);
    };
    recorder.start(250);

    localState.recordTimer = setInterval(() => {
      localState.recordingSeconds += 1;
      const el = document.getElementById('rec-timer');
      if (el) el.textContent = formatDuration(localState.recordingSeconds);
    }, 1000);
    ctx.render();
  } catch {
    showToast('Microphone permission denied', 'error');
  }
}

function stopVoiceRecording(send, chatId, ctx) {
  if (localState.recordTimer) {
    clearInterval(localState.recordTimer);
    localState.recordTimer = null;
  }
  const recorder = localState.mediaRecorder;
  const stream = localState.recordStream;
  localState.recording = false;
  localState.mediaRecorder = null;
  localState.recordStream = null;

  if (!recorder) {
    ctx.render();
    return;
  }

  recorder.onstop = async () => {
    if (stream) stream.getTracks().forEach((t) => t.stop());
    if (send && localState.recordChunks.length) {
      const mime = recorder.mimeType || 'audio/webm';
      const ext = mime.includes('mp4') ? 'm4a' : 'webm';
      const blob = new Blob(localState.recordChunks, { type: mime });
      const file = new File([blob], `voice-note-${Date.now()}.${ext}`, { type: mime });
      await uploadAndSendFile(file, chatId, ctx);
    }
    localState.recordChunks = [];
  };

  try {
    if (recorder.state !== 'inactive') recorder.stop();
  } catch {
    if (stream) stream.getTracks().forEach((t) => t.stop());
  }
  ctx.render();
}

export function resetChatUiState() {
  localState.replyTo = null;
  localState.editingMessage = null;
  localState.stickerPickerOpen = false;
  localState.reactionPopoverMsgId = null;
  localState.chatSearchOpen = false;
  localState.chatSearchQuery = '';
  localState.chatFilterKind = '';
}

export function renderChatView(container, ctx, { scrollToBottom = false } = {}) {
  const prevList = container.querySelector('#message-list');
  const prevScrollTop = prevList ? prevList.scrollTop : 0;
  const wasNearBottom = prevList
    ? prevList.scrollHeight - prevList.scrollTop - prevList.clientHeight < 120
    : true;

  const prevInput = container.querySelector('#composer-input');
  const composerFocused = Boolean(prevInput && document.activeElement === prevInput);
  const caret = prevInput ? prevInput.selectionStart : 0;

  const hasActive = Boolean(ctx.state.activeChatId);
  container.innerHTML = `
    <div class="chat-shell ${hasActive ? 'mobile-chat-open' : ''} ${localState.infoDrawerOpen ? 'drawer-open' : ''}">
      ${renderSidebar(ctx)}
      ${renderConversationPane(ctx)}
    </div>
  `;

  const msgList = container.querySelector('#message-list');
  if (msgList) {
    if (scrollToBottom || wasNearBottom) {
      msgList.scrollTop = msgList.scrollHeight;
    } else {
      msgList.scrollTop = prevScrollTop;
    }
  }

  const input = container.querySelector('#composer-input');
  if (input && composerFocused) {
    input.focus();
    input.setSelectionRange(caret, caret);
  }

  bindChatEvents(container, ctx);
}

// Put text in a chat's composer (used by the agent profile) and focus it once the chat is shown.
export function setComposerDraft(chatId, text) {
  localState.editingMessage = null;
  localState.drafts[chatId] = text;
  requestAnimationFrame(() => {
    const input = document.getElementById('composer-input');
    if (!input) return;
    input.value = text;
    input.focus();
    input.setSelectionRange(text.length, text.length);
  });
}

function bindChatEvents(container, ctx) {
  const chat = (ctx.state.chats || []).find((c) => c.id === ctx.state.activeChatId);
  const myId = ctx.state.user?.id;

  // Sidebar filters & search
  container.querySelectorAll('[data-chat-filter]').forEach((btn) => {
    btn.addEventListener('click', () => {
      localState.filter = btn.dataset.chatFilter;
      if (localState.filter === 'archived') {
        ctx.loadChats({ archived: true });
      } else {
        ctx.render();
      }
    });
  });

  const sbSearch = container.querySelector('#sidebar-search-input');
  if (sbSearch) {
    sbSearch.addEventListener('input', () => {
      localState.sidebarSearch = sbSearch.value;
      ctx.render();
      const next = document.getElementById('sidebar-search-input');
      if (next) {
        next.focus();
        next.setSelectionRange(next.value.length, next.value.length);
      }
    });
  }

  // New chat / group buttons
  const openNC = (mode) =>
    openNewChatModal({
      mode,
      groups: ctx.may('groups'),
      everybody: ctx.may('people'),
      currentUserId: myId,
      onCreated: (newChat) => {
        ctx.upsertChat(newChat);
        ctx.selectChat(newChat.id);
      },
    });
  container.querySelector('#btn-new-chat')?.addEventListener('click', () => openNC('direct'));
  container.querySelector('#btn-new-group')?.addEventListener('click', () => openNC('group'));
  container.querySelector('#empty-new-chat')?.addEventListener('click', () => openNC('direct'));
  container.querySelector('#empty-new-group')?.addEventListener('click', () => openNC('group'));

  // Select chat
  container.querySelectorAll('[data-select-chat]').forEach((row) => {
    row.addEventListener('click', () => {
      resetChatUiState();
      ctx.selectChat(row.dataset.selectChat);
    });
  });

  if (!chat) return;

  // Header actions
  container.querySelector('#btn-mobile-back')?.addEventListener('click', () => {
    ctx.state.activeChatId = null;
    localState.infoDrawerOpen = false;
    ctx.render();
  });

  container.querySelector('#btn-chat-info')?.addEventListener('click', () => {
    localState.infoDrawerOpen = !localState.infoDrawerOpen;
    ctx.render();
  });
  container.querySelector('#btn-agent-profile')?.addEventListener('click', () => {
    const peer = getPeerMember(chat, myId);
    if (peer) ctx.openAgentProfile(peer.user_id);
  });
  container.querySelectorAll('[data-agent-stop]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      try {
        await api.agentAction(btn.dataset.agentStop, 'stop', { chat_id: chat.id });
        showToast('Asked the agent to stop', 'success');
      } catch (err) {
        btn.disabled = false;
        showToast(err.message, 'error');
      }
    });
  });
  container.querySelector('#chat-header-title-btn')?.addEventListener('click', () => {
    localState.infoDrawerOpen = !localState.infoDrawerOpen;
    ctx.render();
  });
  container.querySelector('#close-info-drawer')?.addEventListener('click', () => {
    localState.infoDrawerOpen = false;
    ctx.render();
  });

  container.querySelector('#btn-chat-search')?.addEventListener('click', () => {
    localState.chatSearchOpen = !localState.chatSearchOpen;
    if (!localState.chatSearchOpen) localState.chatSearchQuery = '';
    ctx.render();
    document.getElementById('chat-search-input')?.focus();
  });

  container.querySelector('#chat-search-input')?.addEventListener('input', (ev) => {
    localState.chatSearchQuery = ev.target.value;
    ctx.render();
    const el = document.getElementById('chat-search-input');
    if (el) {
      el.focus();
      el.setSelectionRange(el.value.length, el.value.length);
    }
  });

  container.querySelector('#btn-clear-chat-filter')?.addEventListener('click', () => {
    localState.chatSearchOpen = false;
    localState.chatSearchQuery = '';
    localState.chatFilterKind = '';
    ctx.render();
  });

  container.querySelector('#btn-show-pinned')?.addEventListener('click', () => {
    localState.chatFilterKind = localState.chatFilterKind === 'pinned' ? '' : 'pinned';
    ctx.render();
  });

  container.querySelector('#btn-chat-summarize')?.addEventListener('click', async () => {
    showToast('Summarizing conversation…', 'info', 2000);
    try {
      const data = await api.summarizeChat(chat.id);
      openSummaryModal(chat.name, data);
    } catch (err) {
      openSummaryModal(chat.name, { available: false, summary: err.message });
    }
  });

  container.querySelector('#btn-call-voice')?.addEventListener('click', () => initiateCall(chat.id, 'voice', ctx));
  container.querySelector('#btn-call-video')?.addEventListener('click', () => initiateCall(chat.id, 'video', ctx));

  // Load older messages
  container.querySelector('#btn-load-older')?.addEventListener('click', () => ctx.loadOlderMessages(chat.id));

  // Media preview clicks (PDF & Lightbox)
  const chatMsgs = ctx.state.messagesByChat[chat.id] || [];
  const msgById = new Map(chatMsgs.map((m) => [m.id, m]));

  container.querySelectorAll('[data-open-pdf]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const m = msgById.get(btn.dataset.openPdf);
      if (m && m.media) openPdfModal(m.media);
    });
  });

  container.querySelectorAll('[data-open-image]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const m = msgById.get(btn.dataset.openImage);
      if (m && m.media) openImageLightbox(m.media);
    });
  });

  // Jump to replied / pinned message
  container.querySelectorAll('[data-jump-msg]').forEach((el) => {
    el.addEventListener('click', (ev) => {
      if (ev.target.closest('button')) return;
      const targetId = el.dataset.jumpMsg;
      const node = container.querySelector(`.msg-row[data-msg-id="${CSS.escape(targetId)}"]`);
      if (node) {
        node.scrollIntoView({ behavior: 'smooth', block: 'center' });
        node.classList.add('msg-highlight');
        setTimeout(() => node.classList.remove('msg-highlight'), 1400);
      }
    });
  });

  // Message hover actions
  container.querySelectorAll('[data-act]').forEach((btn) => {
    btn.addEventListener('click', async (ev) => {
      ev.stopPropagation();
      const act = btn.dataset.act;
      const msg = msgById.get(btn.dataset.msgId);
      if (!msg) return;

      if (act === 'reply') {
        localState.editingMessage = null;
        localState.replyTo = msg;
        localState.reactionPopoverMsgId = null;
        ctx.render();
        document.getElementById('composer-input')?.focus();
      } else if (act === 'edit') {
        localState.replyTo = null;
        localState.editingMessage = msg;
        localState.reactionPopoverMsgId = null;
        ctx.render();
        const inp = document.getElementById('composer-input');
        if (inp) {
          inp.focus();
          inp.setSelectionRange(inp.value.length, inp.value.length);
        }
      } else if (act === 'react-menu') {
        localState.reactionPopoverMsgId = localState.reactionPopoverMsgId === msg.id ? null : msg.id;
        ctx.render();
      } else if (act === 'forward') {
        openForwardModal(msg, ctx.state.chats, async (targetChatId, srcMsg) => {
          try {
            const res = await api.sendMessage(targetChatId, {
              kind: srcMsg.kind,
              body: srcMsg.body,
              media_id: srcMsg.media?.id,
              sticker_id: srcMsg.sticker?.id,
              forwarded_from_id: srcMsg.id,
            });
            if (res.message) ctx.upsertMessage(res.message);
            showToast('Message forwarded', 'success');
          } catch (err) {
            showToast(err.message, 'error');
          }
        });
      } else if (act === 'pin') {
        try {
          await api.pinMessage(msg.id, !msg.pinned);
          msg.pinned = !msg.pinned;
          ctx.render();
        } catch (err) {
          showToast(err.message, 'error');
        }
      } else if (act === 'star') {
        try {
          await api.starMessage(msg.id, !msg.starred);
          msg.starred = !msg.starred;
          ctx.render();
        } catch (err) {
          showToast(err.message, 'error');
        }
      } else if (act === 'delete') {
        const isOwn = msg.sender_id === myId;
        const scope = isOwn && confirm('Delete for everyone? Click Cancel to delete only for yourself.')
          ? 'everyone'
          : 'me';
        try {
          await api.deleteMessage(msg.id, scope);
          ctx.handleMessageDeleted(chat.id, msg.id, scope);
        } catch (err) {
          showToast(err.message, 'error');
        }
      }
    });
  });

  // Reaction pills & quick react buttons
  container.querySelectorAll('[data-react-msg]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const msgId = btn.dataset.reactMsg;
      const emoji = btn.dataset.reactEmoji;
      localState.reactionPopoverMsgId = null;
      try {
        const res = await api.toggleReaction(msgId, emoji);
        const target = msgById.get(msgId);
        if (target && res.reactions) {
          target.reactions = res.reactions;
        }
        ctx.render();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Card buttons
  container.querySelectorAll('[data-press-msg]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      try {
        const res = await api.pressButton(btn.dataset.pressMsg, btn.dataset.pressBtn);
        if (res.message) ctx.upsertMessage(res.message);
      } catch (err) {
        btn.disabled = false;
        showToast(err.status === 409 ? 'This card was already answered' : err.message, 'error');
      }
    });
  });

  // Composer context cancel
  container.querySelector('#btn-cancel-context')?.addEventListener('click', () => {
    localState.replyTo = null;
    localState.editingMessage = null;
    ctx.render();
  });

  // Composer send
  const textarea = container.querySelector('#composer-input');
  const sendText = async () => {
    if (!textarea) return;
    const text = textarea.value.trim();
    if (!text) return;
    textarea.value = '';
    delete localState.drafts[chat.id];
    ws.sendTyping(chat.id, false);

    if (localState.editingMessage) {
      const targetId = localState.editingMessage.id;
      localState.editingMessage = null;
      try {
        const res = await api.editMessage(targetId, text);
        if (res.message) ctx.upsertMessage(res.message);
      } catch (err) {
        showToast(err.message, 'error');
      }
      ctx.render();
      return;
    }

    const replyId = localState.replyTo ? localState.replyTo.id : undefined;
    localState.replyTo = null;
    try {
      const res = await api.sendMessage(chat.id, {
        kind: 'text',
        body: text,
        reply_to_id: replyId,
      });
      if (res.message) ctx.upsertMessage(res.message, { scroll: true });
    } catch (err) {
      showToast(err.message, 'error');
    }
  };

  if (textarea) {
    textarea.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter' && !ev.shiftKey) {
        ev.preventDefault();
        sendText();
      }
    });
    textarea.addEventListener('input', () => {
      if (!localState.editingMessage) localState.drafts[chat.id] = textarea.value;
      textarea.style.height = 'auto';
      textarea.style.height = `${Math.min(140, textarea.scrollHeight)}px`;
      const now = Date.now();
      if (now - localState.typingSentAt > 2500) {
        localState.typingSentAt = now;
        ws.sendTyping(chat.id, true);
      }
      clearTimeout(localState.typingStopTimer);
      localState.typingStopTimer = setTimeout(() => ws.sendTyping(chat.id, false), 3000);
    });
  }

  container.querySelector('#btn-send')?.addEventListener('click', sendText);

  // File attach & drag-drop
  const fileInput = container.querySelector('#composer-file-input');
  container.querySelector('#btn-attach')?.addEventListener('click', () => fileInput?.click());
  fileInput?.addEventListener('change', async () => {
    const files = Array.from(fileInput.files || []);
    fileInput.value = '';
    for (const f of files) {
      await uploadAndSendFile(f, chat.id, ctx);
    }
  });

  const dropZone = container.querySelector('#chat-drop-zone');
  const dropOverlay = container.querySelector('#drop-overlay');
  if (dropZone && dropOverlay) {
    let dragDepth = 0;
    dropZone.addEventListener('dragenter', (ev) => {
      ev.preventDefault();
      dragDepth += 1;
      dropOverlay.classList.remove('hidden');
    });
    dropZone.addEventListener('dragover', (ev) => ev.preventDefault());
    dropZone.addEventListener('dragleave', () => {
      dragDepth = Math.max(0, dragDepth - 1);
      if (dragDepth === 0) dropOverlay.classList.add('hidden');
    });
    dropZone.addEventListener('drop', async (ev) => {
      ev.preventDefault();
      dragDepth = 0;
      dropOverlay.classList.add('hidden');
      const files = Array.from(ev.dataTransfer?.files || []);
      for (const f of files) {
        await uploadAndSendFile(f, chat.id, ctx);
      }
    });
  }

  // Sticker picker
  container.querySelector('#btn-stickers')?.addEventListener('click', async () => {
    localState.stickerPickerOpen = !localState.stickerPickerOpen;
    if (localState.stickerPickerOpen && !(ctx.state.stickerPacks || []).length) {
      await ctx.loadStickerPacks();
    }
    ctx.render();
  });
  container.querySelector('#close-stickers')?.addEventListener('click', () => {
    localState.stickerPickerOpen = false;
    ctx.render();
  });
  container.querySelectorAll('[data-sticker-pack]').forEach((btn) => {
    btn.addEventListener('click', () => {
      localState.activeStickerPackId = btn.dataset.stickerPack;
      ctx.render();
    });
  });
  container.querySelectorAll('[data-send-sticker]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const stickerId = btn.dataset.sendSticker;
      localState.stickerPickerOpen = false;
      try {
        const res = await api.sendMessage(chat.id, {
          kind: 'sticker',
          sticker_id: stickerId,
          reply_to_id: localState.replyTo ? localState.replyTo.id : undefined,
        });
        localState.replyTo = null;
        if (res.message) ctx.upsertMessage(res.message, { scroll: true });
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Voice recorder
  container.querySelector('#btn-voice-rec')?.addEventListener('click', () => startVoiceRecording(chat.id, ctx));
  container.querySelector('#btn-rec-cancel')?.addEventListener('click', () => stopVoiceRecording(false, chat.id, ctx));
  container.querySelector('#btn-rec-send')?.addEventListener('click', () => stopVoiceRecording(true, chat.id, ctx));

  // Info drawer bindings
  container.querySelectorAll('[data-msg-filter]').forEach((btn) => {
    btn.addEventListener('click', () => {
      localState.chatFilterKind = btn.dataset.msgFilter;
      ctx.render();
    });
  });

  container.querySelector('#drawer-pin')?.addEventListener('click', async () => {
    await api.updateChatPrefs(chat.id, { pinned: !chat.pinned });
    chat.pinned = !chat.pinned;
    ctx.render();
  });
  container.querySelector('#drawer-mute')?.addEventListener('click', async () => {
    await api.updateChatPrefs(chat.id, { muted: !chat.muted });
    chat.muted = !chat.muted;
    ctx.render();
  });
  container.querySelector('#drawer-archive')?.addEventListener('click', async () => {
    await api.updateChatPrefs(chat.id, { archived: !chat.archived });
    chat.archived = !chat.archived;
    showToast(chat.archived ? 'Chat archived' : 'Chat unarchived', 'info');
    ctx.render();
  });
  container.querySelector('#drawer-clear')?.addEventListener('click', async () => {
    if (!confirm('Clear all messages in this chat for your account?')) return;
    await api.clearChatMessages(chat.id);
    ctx.state.messagesByChat[chat.id] = [];
    showToast('Chat history cleared', 'info');
    ctx.render();
  });
  container.querySelector('#drawer-disappear')?.addEventListener('change', async (ev) => {
    const secs = Number(ev.target.value) || 0;
    try {
      const res = await api.updateChat(chat.id, { disappearing_seconds: secs });
      if (res.chat) ctx.upsertChat(res.chat);
      showToast('Disappearing timer updated', 'success');
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#grp-save-meta')?.addEventListener('click', async () => {
    const name = container.querySelector('#grp-edit-name')?.value.trim();
    const description = container.querySelector('#grp-edit-desc')?.value.trim();
    if (!name) return;
    try {
      const res = await api.updateChat(chat.id, { name, description });
      if (res.chat) ctx.upsertChat(res.chat);
      showToast('Group updated', 'success');
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#grp-add-member-btn')?.addEventListener('click', async () => {
    const sel = container.querySelector('#grp-add-member-select');
    if (!sel || !sel.value) return;
    try {
      const res = await api.addChatMembers(chat.id, [sel.value]);
      if (res.chat) ctx.upsertChat(res.chat);
      showToast('Member added', 'success');
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelectorAll('[data-toggle-role]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        const res = await api.updateChatMemberRole(chat.id, btn.dataset.toggleRole, btn.dataset.nextRole);
        if (res.chat) ctx.upsertChat(res.chat);
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
  container.querySelectorAll('[data-remove-member]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        const res = await api.removeChatMember(chat.id, btn.dataset.removeMember);
        if (res.chat) ctx.upsertChat(res.chat);
        showToast('Member removed', 'info');
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
  container.querySelector('#drawer-leave')?.addEventListener('click', async () => {
    if (!confirm('Leave this group?')) return;
    try {
      await api.leaveChat(chat.id);
      ctx.state.chats = ctx.state.chats.filter((c) => c.id !== chat.id);
      ctx.state.activeChatId = null;
      localState.infoDrawerOpen = false;
      ctx.render();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#drawer-block')?.addEventListener('click', async (ev) => {
    const uid = ev.currentTarget.dataset.peerId;
    if (!uid || !confirm('Block this contact?')) return;
    try {
      await api.blockUser(uid);
      showToast('Contact blocked', 'info');
      ctx.loadUsers();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
}
