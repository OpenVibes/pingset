// Pingset modals: Command Palette (⌘K), PDF Preview, Image Lightbox, Forward Picker, New Chat / Group, AI Summary

import {
  agentBadge,
  api,
  escapeHtml,
  formatBytes,
  formatShortDate,
  icon,
  mediaUrl,
  renderAvatar,
  showToast,
} from './api.js';

let modalCleanup = null;

function getModalRoot() {
  return document.getElementById('modal-root');
}

export function isModalOpen() {
  const root = getModalRoot();
  return Boolean(root && !root.classList.contains('hidden'));
}

export function closeModal() {
  const root = getModalRoot();
  if (!root) return;
  if (modalCleanup) {
    try {
      modalCleanup();
    } catch {
      // ignore
    }
    modalCleanup = null;
  }
  root.classList.add('hidden');
  root.innerHTML = '';
}

export function mountModal(html, { wide = false, full = false, onMount = null, onClose = null } = {}) {
  closeModal();
  const root = getModalRoot();
  if (!root) return;
  const cls = full ? 'modal-dialog modal-full' : wide ? 'modal-dialog modal-wide' : 'modal-dialog';
  root.innerHTML = `
    <div class="modal-backdrop" data-modal-close></div>
    <div class="${cls}" role="document">${html}</div>
  `;
  root.classList.remove('hidden');

  const onClick = (ev) => {
    if (ev.target.closest('[data-modal-close]')) {
      closeModal();
    }
  };
  root.addEventListener('click', onClick);
  modalCleanup = () => {
    root.removeEventListener('click', onClick);
    if (onClose) onClose();
  };
  if (onMount) onMount(root);
}

// --- Inline PDF Preview Modal ---
export function openPdfModal(mediaRef) {
  if (!mediaRef) return;
  const viewUrl = mediaUrl(mediaRef, { download: false });
  const dlUrl = mediaUrl(mediaRef, { download: true });
  const name = escapeHtml(mediaRef.filename || 'Document.pdf');
  const size = formatBytes(mediaRef.size_bytes);

  mountModal(
    `
      <div class="modal-header">
        <div class="modal-title-group">
          ${icon('file', 18)}
          <div>
            <div class="modal-title">${name}</div>
            <div class="modal-subtitle">PDF Document · ${size}</div>
          </div>
        </div>
        <div class="modal-actions">
          <a class="btn btn-sm" href="${escapeHtml(viewUrl)}" target="_blank" rel="noopener noreferrer">Open Tab</a>
          <a class="btn btn-sm btn-primary" href="${escapeHtml(dlUrl)}" download="${name}">
            ${icon('download', 14)} Download
          </a>
          <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
        </div>
      </div>
      <div class="pdf-viewer-body">
        <iframe src="${escapeHtml(viewUrl)}" title="${name}" class="pdf-iframe"></iframe>
      </div>
    `,
    { full: true }
  );
}

// --- Image Lightbox ---
export function openImageLightbox(mediaRef) {
  if (!mediaRef) return;
  const viewUrl = mediaUrl(mediaRef, { download: false });
  const dlUrl = mediaUrl(mediaRef, { download: true });
  const name = escapeHtml(mediaRef.filename || 'Image');
  const size = formatBytes(mediaRef.size_bytes);

  mountModal(
    `
      <div class="modal-header">
        <div class="modal-title-group">
          <div>
            <div class="modal-title">${name}</div>
            <div class="modal-subtitle">${size}</div>
          </div>
        </div>
        <div class="modal-actions">
          <a class="btn btn-sm btn-primary" href="${escapeHtml(dlUrl)}" download="${name}">
            ${icon('download', 14)} Download
          </a>
          <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
        </div>
      </div>
      <div class="lightbox-body">
        <img src="${escapeHtml(viewUrl)}" alt="${name}" class="lightbox-img">
      </div>
    `,
    { full: true }
  );
}

// --- Forward Message Picker ---
export function openForwardModal(message, chats, onSelectChat) {
  mountModal(
    `
      <div class="modal-header">
        <div class="modal-title">Forward Message</div>
        <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
      </div>
      <div class="modal-body">
        <input type="search" class="input" id="fwd-search" placeholder="Filter conversations…" autocomplete="off">
        <div class="picker-list" id="fwd-list"></div>
      </div>
    `,
    {
      onMount: (root) => {
        const input = root.querySelector('#fwd-search');
        const list = root.querySelector('#fwd-list');

        const render = (q = '') => {
          const term = q.trim().toLowerCase();
          const filtered = (chats || []).filter(
            (c) => !term || (c.name || '').toLowerCase().includes(term)
          );
          if (!filtered.length) {
            list.innerHTML = '<div class="empty-inline">No matching chats</div>';
            return;
          }
          list.innerHTML = filtered
            .map(
              (c) => `
              <button class="picker-row" data-chat-id="${escapeHtml(c.id)}">
                ${renderAvatar(c.name, c.avatar_url, { size: 34 })}
                <div class="picker-meta">
                  <div class="picker-name">${escapeHtml(c.name)}</div>
                  <div class="picker-sub">${c.type === 'group' ? `${(c.members || []).length} members` : 'Direct chat'}</div>
                </div>
                <span class="btn btn-xs">Forward</span>
              </button>
            `
            )
            .join('');
        };

        render();
        input.focus();
        input.addEventListener('input', () => render(input.value));
        list.addEventListener('click', async (ev) => {
          const row = ev.target.closest('[data-chat-id]');
          if (!row) return;
          const chatId = row.dataset.chatId;
          closeModal();
          await onSelectChat(chatId, message);
        });
      },
    }
  );
}

// --- New Direct Chat & New Group Modal ---
export function openNewChatModal({ mode = 'direct', groups = true, everybody = true, currentUserId, onCreated }) {
  let activeMode = mode;
  let allUsers = [];
  const selectedIds = new Set();

  mountModal(
    `
      <div class="modal-header">
        <div class="modal-tabs">
          <button class="tab-pill ${activeMode === 'direct' ? 'active' : ''}" data-mode="direct">New Chat</button>
          ${groups ? `<button class="tab-pill ${activeMode === 'group' ? 'active' : ''}" data-mode="group">New Group</button>` : ''}
        </div>
        <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
      </div>
      <div class="modal-body" id="new-chat-body">
        <div class="empty-inline">Loading people…</div>
      </div>
    `,
    {
      onMount: async (root) => {
        const body = root.querySelector('#new-chat-body');

        const renderBody = () => {
          root.querySelectorAll('[data-mode]').forEach((btn) => {
            btn.classList.toggle('active', btn.dataset.mode === activeMode);
          });

          if (activeMode === 'direct') {
            body.innerHTML = `
              <input type="search" class="input" id="nc-search" placeholder="Search people by name or email…" autocomplete="off">
              <div class="picker-list" id="nc-users"></div>
            `;
            const search = body.querySelector('#nc-search');
            const list = body.querySelector('#nc-users');
            const drawUsers = (q = '') => {
              const term = q.trim().toLowerCase();
              const rows = allUsers.filter(
                (u) =>
                  u.id !== currentUserId &&
                  !u.is_blocked &&
                  (!term ||
                    (u.display_name || '').toLowerCase().includes(term) ||
                    (u.email || '').toLowerCase().includes(term))
              );
              if (!rows.length) {
                list.innerHTML = `<div class="empty-inline">${everybody || term ? 'No people found' : 'Nobody yet. You can write to somebody here once they wrote to you.'}</div>`;
                return;
              }
              list.innerHTML = rows
                .map(
                  (u) => `
                  <button class="picker-row" data-user-id="${escapeHtml(u.id)}">
                    ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 36, online: u.online })}
                    <div class="picker-meta">
                      <div class="picker-name">${escapeHtml(u.display_name || u.email)}${agentBadge(u.kind)}</div>
                      <div class="picker-sub">${escapeHtml(u.email || u.about || '')}</div>
                    </div>
                    <span class="btn btn-xs">Message</span>
                  </button>
                `
                )
                .join('');
            };
            drawUsers();
            search.focus();
            search.addEventListener('input', () => drawUsers(search.value));
            list.addEventListener('click', async (ev) => {
              const row = ev.target.closest('[data-user-id]');
              if (!row) return;
              try {
                const res = await api.createDirectChat(row.dataset.userId);
                closeModal();
                if (onCreated && res.chat) onCreated(res.chat);
              } catch (err) {
                showToast(err.message, 'error');
              }
            });
          } else {
            body.innerHTML = `
              <div class="form-stack">
                <label class="field">
                  <span>Group name</span>
                  <input type="text" class="input" id="ng-name" placeholder="e.g. Family, Home Ops, Weekend Trip" maxlength="80">
                </label>
                <label class="field">
                  <span>Description (optional)</span>
                  <input type="text" class="input" id="ng-desc" placeholder="What is this group about?" maxlength="200">
                </label>
                <div class="field">
                  <span>Members (<span id="ng-count">${selectedIds.size}</span> selected)</span>
                  <input type="search" class="input" id="ng-search" placeholder="Filter people…" autocomplete="off">
                </div>
                <div class="picker-list picker-list-sm" id="ng-users"></div>
                <div class="modal-footer">
                  <button class="btn" data-modal-close>Cancel</button>
                  <button class="btn btn-primary" id="ng-create">Create Group</button>
                </div>
              </div>
            `;
            const nameInput = body.querySelector('#ng-name');
            const descInput = body.querySelector('#ng-desc');
            const search = body.querySelector('#ng-search');
            const list = body.querySelector('#ng-users');
            const countEl = body.querySelector('#ng-count');

            const drawUsers = (q = '') => {
              const term = q.trim().toLowerCase();
              const rows = allUsers.filter(
                (u) =>
                  u.id !== currentUserId &&
                  !u.is_blocked &&
                  (!term ||
                    (u.display_name || '').toLowerCase().includes(term) ||
                    (u.email || '').toLowerCase().includes(term))
              );
              if (!rows.length) {
                list.innerHTML = '<div class="empty-inline">No people available</div>';
                return;
              }
              list.innerHTML = rows
                .map((u) => {
                  const checked = selectedIds.has(u.id);
                  return `
                    <button type="button" class="picker-row ${checked ? 'selected' : ''}" data-toggle-uid="${escapeHtml(u.id)}">
                      ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 32, online: u.online })}
                      <div class="picker-meta">
                        <div class="picker-name">${escapeHtml(u.display_name || u.email)}${agentBadge(u.kind)}</div>
                        <div class="picker-sub">${escapeHtml(u.email || u.about || '')}</div>
                      </div>
                      <span class="check-box ${checked ? 'checked' : ''}">${checked ? icon('check', 13) : ''}</span>
                    </button>
                  `;
                })
                .join('');
            };
            drawUsers();
            nameInput.focus();
            search.addEventListener('input', () => drawUsers(search.value));
            list.addEventListener('click', (ev) => {
              const row = ev.target.closest('[data-toggle-uid]');
              if (!row) return;
              const uid = row.dataset.toggleUid;
              if (selectedIds.has(uid)) selectedIds.delete(uid);
              else selectedIds.add(uid);
              countEl.textContent = String(selectedIds.size);
              drawUsers(search.value);
            });
            body.querySelector('#ng-create').addEventListener('click', async () => {
              const name = nameInput.value.trim();
              if (!name) {
                showToast('Please enter a group name', 'warning');
                nameInput.focus();
                return;
              }
              try {
                const res = await api.createGroupChat({
                  name,
                  description: descInput.value.trim(),
                  member_ids: Array.from(selectedIds),
                });
                closeModal();
                if (onCreated && res.chat) onCreated(res.chat);
              } catch (err) {
                showToast(err.message, 'error');
              }
            });
          }
        };

        root.querySelectorAll('[data-mode]').forEach((btn) => {
          btn.addEventListener('click', () => {
            activeMode = btn.dataset.mode;
            renderBody();
          });
        });

        try {
          const res = await api.listUsers();
          allUsers = res.users || [];
          renderBody();
        } catch (err) {
          body.innerHTML = `<div class="empty-inline">Failed to load users: ${escapeHtml(err.message)}</div>`;
        }
      },
    }
  );
}

// --- Command Palette (⌘K) ---
export function openCommandPalette({ chats = [], onJumpChat, onJumpView }) {
  let debounceTimer = null;
  let activeIdx = 0;
  let items = [];

  mountModal(
    `
      <div class="cmd-palette">
        <div class="cmd-input-row">
          ${icon('search', 17)}
          <input type="search" id="cmd-input" class="cmd-input" placeholder="Search chats, messages, files, or jump to a section…" autocomplete="off">
          <kbd class="kbd">ESC</kbd>
        </div>
        <div class="cmd-results" id="cmd-results"></div>
      </div>
    `,
    {
      wide: true,
      onMount: (root) => {
        const input = root.querySelector('#cmd-input');
        const resultsEl = root.querySelector('#cmd-results');

        const renderItems = () => {
          if (!items.length) {
            resultsEl.innerHTML = '<div class="empty-inline">No matching results</div>';
            return;
          }
          let html = '';
          let lastGroup = '';
          items.forEach((it, idx) => {
            if (it.group !== lastGroup) {
              lastGroup = it.group;
              html += `<div class="cmd-group-label">${escapeHtml(it.group)}</div>`;
            }
            html += `
              <button class="cmd-row ${idx === activeIdx ? 'active' : ''}" data-cmd-idx="${idx}">
                <span class="cmd-row-icon">${icon(it.icon || 'chat', 15)}</span>
                <span class="cmd-row-main">
                  <span class="cmd-row-title">${escapeHtml(it.title)}</span>
                  ${it.sub ? `<span class="cmd-row-sub">${escapeHtml(it.sub)}</span>` : ''}
                </span>
                ${it.meta ? `<span class="cmd-row-meta">${escapeHtml(it.meta)}</span>` : ''}
              </button>
            `;
          });
          resultsEl.innerHTML = html;
        };

        const runDefault = (q = '') => {
          const term = q.trim().toLowerCase();
          const quick = [
            { group: 'Quick Jump', title: 'Chats', sub: 'Conversations', icon: 'chat', run: () => onJumpView('chats') },
            { group: 'Quick Jump', title: 'Calls History', sub: 'Voice & video calls', icon: 'phone', run: () => onJumpView('calls') },
            { group: 'Quick Jump', title: 'Contacts', sub: 'People on this server', icon: 'users', run: () => onJumpView('contacts') },
            { group: 'Quick Jump', title: 'Storage & Data', sub: 'Media breakdown & cleanup', icon: 'database', run: () => onJumpView('storage') },
            { group: 'Quick Jump', title: 'Settings', sub: 'Profile, privacy, stickers', icon: 'settings', run: () => onJumpView('settings') },
          ].filter((x) => !term || x.title.toLowerCase().includes(term) || x.sub.toLowerCase().includes(term));

          const localChats = (chats || [])
            .filter((c) => !term || (c.name || '').toLowerCase().includes(term))
            .slice(0, 6)
            .map((c) => ({
              group: 'Chats',
              title: c.name,
              sub: c.last_message ? c.last_message.body || `[${c.last_message.kind}]` : 'Open conversation',
              meta: c.updated_at ? formatShortDate(c.updated_at) : '',
              icon: c.type === 'group' ? 'users' : 'chat',
              run: () => onJumpChat(c.id),
            }));

          items = [...localChats, ...quick];
          activeIdx = 0;
          renderItems();
        };

        const runRemoteSearch = async (q) => {
          try {
            const res = await api.search({ q });
            const next = [];
            for (const c of (res.chats || []).slice(0, 5)) {
              next.push({
                group: 'Chats',
                title: c.name,
                sub: c.type === 'group' ? 'Group chat' : 'Direct chat',
                icon: c.type === 'group' ? 'users' : 'chat',
                run: () => onJumpChat(c.id),
              });
            }
            for (const m of (res.messages || []).slice(0, 8)) {
              next.push({
                group: 'Messages',
                title: m.body || `[${m.kind}]`,
                sub: `${m.sender_name || 'Member'}`,
                meta: formatShortDate(m.created_at),
                icon: 'chat',
                run: () => onJumpChat(m.chat_id, m.id),
              });
            }
            for (const f of (res.files || []).slice(0, 6)) {
              next.push({
                group: 'Files',
                title: f.filename || 'File',
                sub: `${(f.category || 'file').toUpperCase()} · ${formatBytes(f.size_bytes)}`,
                icon: 'file',
                run: () => {
                  if (f.category === 'pdf') openPdfModal(f);
                  else if (f.category === 'image') openImageLightbox(f);
                  else window.open(mediaUrl(f, { download: true }), '_blank', 'noopener');
                },
              });
            }
            items = next;
            activeIdx = 0;
            renderItems();
          } catch (err) {
            resultsEl.innerHTML = `<div class="empty-inline">Search error: ${escapeHtml(err.message)}</div>`;
          }
        };

        const executeItem = (idx) => {
          const it = items[idx];
          if (!it) return;
          closeModal();
          it.run();
        };

        runDefault();
        input.focus();

        input.addEventListener('input', () => {
          const q = input.value.trim();
          clearTimeout(debounceTimer);
          if (!q) {
            runDefault('');
            return;
          }
          runDefault(q);
          debounceTimer = setTimeout(() => runRemoteSearch(q), 220);
        });

        input.addEventListener('keydown', (ev) => {
          if (ev.key === 'ArrowDown') {
            ev.preventDefault();
            if (items.length) {
              activeIdx = (activeIdx + 1) % items.length;
              renderItems();
            }
          } else if (ev.key === 'ArrowUp') {
            ev.preventDefault();
            if (items.length) {
              activeIdx = (activeIdx - 1 + items.length) % items.length;
              renderItems();
            }
          } else if (ev.key === 'Enter') {
            ev.preventDefault();
            executeItem(activeIdx);
          }
        });

        resultsEl.addEventListener('click', (ev) => {
          const row = ev.target.closest('[data-cmd-idx]');
          if (!row) return;
          executeItem(Number(row.dataset.cmdIdx));
        });
      },
      onClose: () => {
        clearTimeout(debounceTimer);
      },
    }
  );
}

// --- AI Summarize Modal ---
export function openSummaryModal(chatName, data) {
  const available = Boolean(data && data.available);
  const summary = (data && data.summary) || '';
  const model = (data && data.model) || 'local model';

  mountModal(
    `
      <div class="modal-header">
        <div class="modal-title-group">
          ${icon('sparkle', 17)}
          <div>
            <div class="modal-title">Chat Summary · ${escapeHtml(chatName)}</div>
            <div class="modal-subtitle">${available ? `Generated locally via ${escapeHtml(model)}` : 'Local summarization unavailable'}</div>
          </div>
        </div>
        <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
      </div>
      <div class="modal-body">
        ${
          available
            ? `<div class="summary-box">${escapeHtml(summary).replace(/\n/g, '<br>')}</div>`
            : `<div class="notice-box">
                ${escapeHtml(summary || 'Connect a local Ollama instance on your Pingset server to enable private on-premise chat summaries.')}
               </div>`
        }
      </div>
      <div class="modal-footer">
        <button class="btn btn-primary" data-modal-close>Done</button>
      </div>
    `
  );
}
