// Pingset Settings UI: Profile, Privacy, Appearance, Storage, Stickers, Admin, Agents, AI Access & MCP

import {
  agentStatusText,
  api,
  copyText,
  escapeHtml,
  formatBytes,
  formatShortDate,
  icon,
  mediaUrl,
  renderAvatar,
  showToast,
} from './api.js';
import { openImageLightbox, openPdfModal } from './ui-modals.js';
import { acc } from './signin.js';

const settingsState = {
  tab: 'profile',
  blocked: [],
  storage: null,
  keys: [],
  newKeySecret: null,
  activity: [],
  shared: null, // what accounts.js drew on the open tab; kept while the page around it is drawn again
  adminInvites: [],
  openRegistration: false,
  agents: [],
  people: [],
  newAgentKey: null, // { name, key } shown once after create or rotate
  newAgentAllow: new Set(),
  editingAgentId: null,
  editAllow: new Set(),
  loading: false,
};

const STORAGE_CATEGORIES = [
  { key: 'image', label: 'Images', color: '#14B8A6' },
  { key: 'video', label: 'Videos', color: '#38BDF8' },
  { key: 'pdf', label: 'PDFs', color: '#F59E0B' },
  { key: 'audio', label: 'Audio', color: '#22C55E' },
  { key: 'file', label: 'Files', color: '#94A3B8' },
  { key: 'sticker', label: 'Stickers', color: '#EC4899' },
];

const LOADED_TABS = ['privacy', 'storage', 'stickers', 'admin', 'agents', 'ai'];

export function setSettingsTab(tab) {
  settingsState.tab = tab;
  settingsState.shared = null;
}

/** Puts a part of accounts.js into `slot`, and fills it only when the tab was just opened. */
function mountShared(slot, fill) {
  if (!slot) return;
  if (!settingsState.shared) {
    const box = document.createElement('div');
    settingsState.shared = box;
    fill(box).catch((err) => {
      box.textContent = err.message;
    });
  }
  slot.append(settingsState.shared);
}

async function loadTabData(tab, ctx) {
  settingsState.loading = true;
  try {
    if (tab === 'privacy') {
      const res = await api.listBlocked();
      settingsState.blocked = res.users || [];
    } else if (tab === 'storage') {
      settingsState.storage = await api.getStorage();
    } else if (tab === 'stickers') {
      await ctx.loadStickerPacks();
    } else if (tab === 'admin') {
      const [iRes, hRes] = await Promise.all([api.adminListInvites(), api.health()]);
      settingsState.adminInvites = iRes.invites || [];
      settingsState.openRegistration = Boolean(hRes.registration_open);
    } else if (tab === 'agents') {
      const [aRes, uRes] = await Promise.all([api.listAgents(), api.listUsers()]);
      settingsState.agents = aRes.agents || [];
      settingsState.people = (uRes.users || []).filter((u) => u.kind !== 'agent');
    } else if (tab === 'ai') {
      const [kRes, aRes] = await Promise.all([api.listKeys(), api.listActivity()]);
      settingsState.keys = kRes.keys || [];
      settingsState.activity = aRes.items || [];
    }
  } catch (err) {
    showToast(err.message || 'Failed to load settings', 'error');
  } finally {
    settingsState.loading = false;
  }
}

function renderProfileTab(ctx) {
  const u = ctx.state.user || {};
  return `
    <div class="settings-section">
      <h2>Profile</h2>
      <div class="profile-avatar-row">
        ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 64 })}
        <div>
          <input type="file" id="avatar-file-input" class="hidden" accept="image/png,image/jpeg,image/webp">
          <button type="button" class="btn btn-sm" id="btn-upload-avatar">Upload Avatar</button>
          <div class="muted-text small-mt">PNG, JPG, or WebP. Stored locally on your server.</div>
        </div>
      </div>

      <div class="form-grid">
        <label class="field">
          <span>Display Name</span>
          <input type="text" class="input" id="prof-name" value="${escapeHtml(u.display_name || '')}" maxlength="80">
        </label>
        <label class="field">
          <span>Status</span>
          <select class="input" id="prof-status">
            ${['available', 'busy', 'away', 'dnd']
              .map(
                (st) =>
                  `<option value="${st}" ${(u.status || 'available') === st ? 'selected' : ''}>${st[0].toUpperCase() + st.slice(1)}</option>`
              )
              .join('')}
          </select>
        </label>
      </div>

      <label class="field field-mt">
        <span>About</span>
        <input type="text" class="input" id="prof-about" value="${escapeHtml(u.about || '')}" placeholder="A short line about you…" maxlength="160">
      </label>

      <div class="row-actions">
        <button type="button" class="btn btn-primary" id="btn-save-profile">Save Profile</button>
        <span class="muted-text">${escapeHtml(u.email || '')} · Role: ${escapeHtml(u.role || 'member')}</span>
      </div>
    </div>

    <div class="settings-section" id="sso-section">
      <h2>Single Sign-On</h2>
      <div id="sso-slot"></div>
    </div>

    <div class="settings-section">
      <h2>${u.has_password ? 'Change Password' : 'Set a Password'}</h2>
      <p class="muted-text">${
        u.has_password
          ? 'Your other devices are signed out, and links to files you copied stop working.'
          : 'You have none yet: you sign in with single sign-on. Set one to sign in with your email too.'
      }</p>
      <div class="form-grid">
        ${
          u.has_password
            ? `<label class="field">
          <span>Current Password</span>
          <input type="password" class="input" id="pw-current" autocomplete="current-password">
        </label>`
            : ''
        }
        <label class="field">
          <span>New Password (at least 10 characters)</span>
          <input type="password" class="input" id="pw-new" autocomplete="new-password" minlength="10">
        </label>
      </div>
      <div class="row-actions">
        <button type="button" class="btn" id="btn-change-pw">${u.has_password ? 'Update Password' : 'Set a Password'}</button>
      </div>
    </div>

    <div class="settings-section">
      <h2>Sessions</h2>
      <div class="row-actions">
        <button type="button" class="btn" id="btn-signout">${icon('logout', 15)} Sign Out</button>
        <button type="button" class="btn btn-danger" id="btn-signout-all">Sign Out Everywhere</button>
      </div>
    </div>
  `;
}

function renderPrivacyTab(ctx) {
  const prefs = ctx.state.prefs || {};
  const blocked = settingsState.blocked || [];
  return `
    <div class="settings-section">
      <h2>Privacy Controls</h2>
      <div class="toggle-row">
        <div>
          <div class="toggle-title">Read Receipts</div>
          <div class="muted-text">Let others see when you have read their messages.</div>
        </div>
        <input type="checkbox" class="switch" id="pref-read-receipts" ${prefs.read_receipts !== false ? 'checked' : ''}>
      </div>
      <div class="toggle-row">
        <div>
          <div class="toggle-title">Last Seen Visibility</div>
          <div class="muted-text">Control who sees your last active timestamp.</div>
        </div>
        <select class="input input-inline" id="pref-last-seen">
          <option value="everyone" ${(prefs.last_seen || 'everyone') === 'everyone' ? 'selected' : ''}>Everyone on server</option>
          <option value="nobody" ${prefs.last_seen === 'nobody' ? 'selected' : ''}>Nobody</option>
        </select>
      </div>
    </div>

    <div class="settings-section">
      <h2>Blocked Users (${blocked.length})</h2>
      ${
        blocked.length
          ? `<div class="stack-list">
              ${blocked
                .map(
                  (u) => `
                <div class="list-card">
                  <div class="list-card-left">
                    ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 34 })}
                    <div>
                      <div class="list-card-title">${escapeHtml(u.display_name || u.email)}</div>
                      <div class="list-card-sub">${escapeHtml(u.email || '')}</div>
                    </div>
                  </div>
                  <button class="btn btn-sm" data-unblock-uid="${escapeHtml(u.id)}">Unblock</button>
                </div>
              `
                )
                .join('')}
            </div>`
          : '<div class="empty-inline">No blocked contacts.</div>'
      }
    </div>
  `;
}

function renderAppearanceTab(ctx) {
  const prefs = ctx.state.prefs || {};
  return `
    <div class="settings-section">
      <h2>Notifications</h2>
      <div class="toggle-row">
        <div>
          <div class="toggle-title">Desktop Notifications</div>
          <div class="muted-text">Show browser alerts for incoming messages and calls.</div>
        </div>
        <input type="checkbox" class="switch" id="pref-notifications" ${prefs.notifications ? 'checked' : ''}>
      </div>
      <div class="toggle-row">
        <div>
          <div class="toggle-title">Sounds</div>
          <div class="muted-text">Play subtle sound for incoming calls and alerts.</div>
        </div>
        <input type="checkbox" class="switch" id="pref-sounds" ${prefs.sounds !== false ? 'checked' : ''}>
      </div>
    </div>

    <div class="settings-section">
      <h2>Appearance</h2>
      <div class="form-grid">
        <label class="field">
          <span>Theme</span>
          <select class="input" id="pref-theme">
            <option value="dark" ${(prefs.theme || 'dark') === 'dark' ? 'selected' : ''}>Dark (#0E1114)</option>
            <option value="midnight" ${prefs.theme === 'midnight' ? 'selected' : ''}>Midnight (#080A0D)</option>
            <option value="dim" ${prefs.theme === 'dim' ? 'selected' : ''}>Dim Slate (#141920)</option>
          </select>
        </label>
        <label class="field">
          <span>Density</span>
          <select class="input" id="pref-density">
            <option value="comfortable" ${(prefs.density || 'comfortable') === 'comfortable' ? 'selected' : ''}>Comfortable</option>
            <option value="compact" ${prefs.density === 'compact' ? 'selected' : ''}>Compact</option>
          </select>
        </label>
        <label class="field">
          <span>Font Size</span>
          <select class="input" id="pref-font">
            <option value="sm" ${prefs.font === 'sm' ? 'selected' : ''}>Small</option>
            <option value="md" ${(prefs.font || 'md') === 'md' ? 'selected' : ''}>Medium (Default)</option>
            <option value="lg" ${prefs.font === 'lg' ? 'selected' : ''}>Large</option>
          </select>
        </label>
      </div>
    </div>
  `;
}

function renderStorageTab() {
  const st = settingsState.storage;
  if (!st) {
    return `<div class="settings-section"><div class="empty-inline">Loading storage statistics…</div></div>`;
  }
  const total = Math.max(0, Number(st.total_bytes) || 0);
  const byCat = st.by_category || {};
  const denom = total || 1;

  return `
    <div class="settings-section">
      <div class="section-header-row">
        <div>
          <h2>Storage Overview</h2>
          <p class="muted-text">Total media stored on your server: <strong>${formatBytes(total)}</strong></p>
        </div>
        <button class="btn btn-sm" id="btn-refresh-storage">Refresh</button>
      </div>

      <div class="storage-bar">
        ${STORAGE_CATEGORIES.map((c) => {
          const val = Number(byCat[c.key]) || 0;
          const pct = (val / denom) * 100;
          return pct > 0
            ? `<div class="storage-seg" style="width:${Math.max(1.5, pct)}%;background:${c.color}" title="${c.label}: ${formatBytes(val)}"></div>`
            : '';
        }).join('')}
      </div>

      <div class="storage-legend">
        ${STORAGE_CATEGORIES.map(
          (c) => `
          <div class="legend-item">
            <span class="legend-dot" style="background:${c.color}"></span>
            <span>${c.label}</span>
            <strong>${formatBytes(byCat[c.key] || 0)}</strong>
          </div>
        `
        ).join('')}
      </div>
    </div>

    <div class="settings-section">
      <h2>By Conversation</h2>
      ${
        (st.by_chat || []).length
          ? `<div class="stack-list">
              ${st.by_chat
                .map(
                  (row) => `
                <div class="list-card">
                  <div>
                    <div class="list-card-title">${escapeHtml(row.chat_name || row.chat_id || 'Unassigned')}</div>
                    <div class="list-card-sub">${row.file_count || 0} files</div>
                  </div>
                  <strong>${formatBytes(row.total_bytes)}</strong>
                </div>
              `
                )
                .join('')}
            </div>`
          : '<div class="empty-inline">No chat media yet.</div>'
      }
    </div>

    <div class="settings-section">
      <h2>Largest Files</h2>
      ${
        (st.largest_files || []).length
          ? `<div class="stack-list">
              ${st.largest_files
                .map(
                  (f, idx) => `
                <div class="list-card">
                  <div class="list-card-left">
                    <span class="badge">${escapeHtml((f.category || 'file').toUpperCase())}</span>
                    <div>
                      <div class="list-card-title">${escapeHtml(f.filename || f.id)}</div>
                      <div class="list-card-sub">${formatBytes(f.size_bytes)} · ${formatShortDate(f.created_at)}</div>
                    </div>
                  </div>
                  <div class="list-card-actions">
                    ${
                      f.category === 'pdf' || f.category === 'image'
                        ? `<button class="btn btn-xs" data-preview-storage-idx="${idx}">Preview</button>`
                        : `<a class="btn btn-xs" href="${escapeHtml(mediaUrl(f, { download: true }))}" download="${escapeHtml(f.filename || 'file')}">Download</a>`
                    }
                    <button class="btn btn-xs btn-danger" data-delete-media="${escapeHtml(f.id)}">Delete</button>
                  </div>
                </div>
              `
                )
                .join('')}
            </div>`
          : '<div class="empty-inline">No files uploaded yet.</div>'
      }
    </div>
  `;
}

function renderStickersTab(ctx) {
  const packs = ctx.state.stickerPacks || [];
  const customPacks = packs.filter((p) => !p.built_in);
  return `
    <div class="settings-section">
      <h2>Create Custom Sticker Pack</h2>
      <div class="inline-form">
        <input type="text" class="input" id="new-pack-name" placeholder="Pack name (e.g. Home Reactions)" maxlength="60">
        <button type="button" class="btn btn-primary" id="btn-create-pack">Create Pack</button>
      </div>
    </div>

    ${
      customPacks.length
        ? `
      <div class="settings-section">
        <h2>Upload Sticker</h2>
        <div class="form-grid">
          <label class="field">
            <span>Target Pack</span>
            <select class="input" id="st-pack-select">
              ${customPacks
                .map((p) => `<option value="${escapeHtml(p.id)}">${escapeHtml(p.name)}</option>`)
                .join('')}
            </select>
          </label>
          <label class="field">
            <span>Label</span>
            <input type="text" class="input" id="st-label" placeholder="e.g. Thumbs Up" maxlength="40">
          </label>
          <label class="field">
            <span>Emoji (optional)</span>
            <input type="text" class="input" id="st-emoji" placeholder="👍" maxlength="8">
          </label>
          <label class="field">
            <span>File (PNG, WebP, SVG)</span>
            <input type="file" class="input" id="st-file" accept="image/png,image/webp,image/svg+xml">
          </label>
        </div>
        <div class="row-actions">
          <button type="button" class="btn btn-primary" id="btn-upload-sticker">Upload Sticker</button>
        </div>
      </div>
    `
        : ''
    }

    <div class="settings-section">
      <h2>Sticker Packs (${packs.length})</h2>
      ${
        packs.length
          ? packs
              .map(
                (p) => `
              <div class="sticker-pack-card">
                <div class="section-header-row">
                  <div class="list-card-title">
                    ${escapeHtml(p.name)}
                    <span class="badge ${p.built_in ? '' : 'badge-teal'}">${p.built_in ? 'Built-in' : 'Custom'}</span>
                  </div>
                  <span class="muted-text">${(p.stickers || []).length} stickers</span>
                </div>
                <div class="sticker-manage-grid">
                  ${(p.stickers || [])
                    .map(
                      (s) => `
                    <div class="sticker-manage-tile">
                      <img src="${escapeHtml(s.url)}" alt="${escapeHtml(s.label || 'Sticker')}" loading="lazy">
                      <div class="sticker-manage-label">${escapeHtml(s.label || s.emoji || '')}</div>
                      ${
                        !p.built_in
                          ? `<button type="button" class="sticker-del-btn" data-del-sticker="${escapeHtml(s.id)}" title="Delete">${icon('close', 12)}</button>`
                          : ''
                      }
                    </div>
                  `
                    )
                    .join('')}
                </div>
              </div>
            `
              )
              .join('')
          : '<div class="empty-inline">No sticker packs found.</div>'
      }
    </div>
  `;
}

function renderAdminTab() {
  const invites = settingsState.adminInvites || [];
  return `
    <div class="settings-section">
      <h2>Registration Policy</h2>
      <div class="toggle-row">
        <div>
          <div class="toggle-title">Open Registration</div>
          <div class="muted-text">Allow anyone with server access to register without an invite code.</div>
        </div>
        <input type="checkbox" class="switch" id="admin-open-reg" ${settingsState.openRegistration ? 'checked' : ''}>
      </div>
    </div>

    <div class="settings-section">
      <h2>Invite Codes</h2>
      <div class="form-grid">
        <label class="field">
          <span>Max Uses</span>
          <input type="number" class="input" id="inv-max-uses" value="5" min="1" max="500">
        </label>
        <label class="field">
          <span>Expires (Hours)</span>
          <input type="number" class="input" id="inv-expires-hrs" value="72" min="1" max="8760">
        </label>
      </div>
      <div class="row-actions">
        <button type="button" class="btn btn-primary" id="btn-create-invite">Generate Invite Code</button>
      </div>

      <div class="stack-list small-mt">
        ${
          invites.length
            ? invites
                .map(
                  (inv) => `
                <div class="list-card">
                  <div>
                    <div class="list-card-title mono">${escapeHtml(inv.code)}</div>
                    <div class="list-card-sub">
                      Uses: ${inv.uses ?? 0}/${inv.max_uses ?? '∞'} · Expires: ${inv.expires_at ? formatShortDate(inv.expires_at) : 'Never'}
                    </div>
                  </div>
                  <div class="list-card-actions">
                    <button class="btn btn-xs" data-copy-invite="${escapeHtml(inv.code)}">${icon('copy', 12)} Copy</button>
                    <button class="btn btn-xs btn-danger" data-revoke-invite="${escapeHtml(inv.code)}">Revoke</button>
                  </div>
                </div>
              `
                )
                .join('')
            : '<div class="empty-inline">No active invite codes.</div>'
        }
      </div>
    </div>
  `;
}

function renderAllowPicker(ctx, selected, scope) {
  const people = settingsState.people.filter((u) => u.id !== ctx.state.user?.id);
  if (!people.length) return '<div class="empty-inline">No other people on this server yet.</div>';
  return `
    <div class="picker-list picker-list-sm">
      ${people
        .map((u) => {
          const on = selected.has(u.id);
          return `
          <button type="button" class="picker-row ${on ? 'selected' : ''}" data-allow-scope="${scope}" data-allow-uid="${escapeHtml(u.id)}">
            ${renderAvatar(u.display_name || u.email, u.avatar_url, { size: 28 })}
            <div class="picker-meta">
              <div class="picker-name">${escapeHtml(u.display_name || u.email)}</div>
              <div class="picker-sub">${escapeHtml(u.email || '')}</div>
            </div>
            <span class="check-box ${on ? 'checked' : ''}">${on ? icon('check', 13) : ''}</span>
          </button>`;
        })
        .join('')}
    </div>
  `;
}

function renderAgentEdit(ctx, a) {
  return `
    <div class="settings-subcard">
      <div class="form-grid">
        <label class="field">
          <span>Name</span>
          <input type="text" class="input" id="agent-edit-name" value="${escapeHtml(a.display_name)}" maxlength="80">
        </label>
        <label class="field">
          <span>About</span>
          <input type="text" class="input" id="agent-edit-about" value="${escapeHtml(a.about || '')}" maxlength="300">
        </label>
      </div>
      <div class="field field-mt"><span>People who can use it (you always can)</span></div>
      ${renderAllowPicker(ctx, settingsState.editAllow, 'edit')}
      <div class="row-actions">
        <button type="button" class="btn btn-sm btn-primary" id="btn-save-agent" data-agent-id="${escapeHtml(a.id)}">Save</button>
        <button type="button" class="btn btn-sm" id="btn-cancel-agent-edit">Cancel</button>
      </div>
    </div>
  `;
}

function renderAgentsTab(ctx) {
  const myId = ctx.state.user?.id;
  const mine = settingsState.agents.filter((a) => a.agent?.owner_id === myId);
  const shared = settingsState.agents.filter((a) => a.agent?.owner_id !== myId);
  const nameOf = (uid) => settingsState.people.find((u) => u.id === uid)?.display_name || 'someone';
  const botUrl = `${window.location.origin}/api/v1/bot`;
  const fresh = settingsState.newAgentKey;

  return `
    <div class="settings-section">
      <h2>Make an Agent</h2>
      <p class="muted-text">An agent is an account a program runs, like a bot. People you allow can chat with it.</p>
      ${
        fresh
          ? `
        <div class="secret-banner">
          <div>
            <strong>Copy the key for ${escapeHtml(fresh.name)} now — it will not be shown again:</strong>
            <div class="mono secret-code">${escapeHtml(fresh.key)}</div>
            <div class="muted-text small-mt">Your bot program sends <code>Authorization: Bearer ${escapeHtml(fresh.key.slice(0, 8))}…</code> to <code>${escapeHtml(botUrl)}</code> and long-polls <code>/updates?wait=30</code>.</div>
          </div>
          <button class="btn btn-sm btn-primary" id="btn-copy-agent-key">${icon('copy', 13)} Copy Key</button>
        </div>
      `
          : ''
      }
      <div class="form-grid">
        <label class="field">
          <span>Name</span>
          <input type="text" class="input" id="agent-new-name" placeholder="e.g. Trade Helper" maxlength="80">
        </label>
        <label class="field">
          <span>About (optional)</span>
          <input type="text" class="input" id="agent-new-about" placeholder="What it does" maxlength="300">
        </label>
      </div>
      <div class="field field-mt"><span>People who can use it (you always can)</span></div>
      ${renderAllowPicker(ctx, settingsState.newAgentAllow, 'new')}
      <div class="row-actions">
        <button type="button" class="btn btn-primary" id="btn-create-agent">Create Agent</button>
      </div>
    </div>

    <div class="settings-section">
      <h2>Your Agents (${mine.length})</h2>
      <div class="stack-list">
        ${
          mine.length
            ? mine
                .map((a) => {
                  const allowed = a.agent?.allow_user_ids || [];
                  return `
              <div class="list-card">
                <div class="list-card-left">
                  ${renderAvatar(a.display_name, a.avatar_url, { size: 34 })}
                  <div>
                    <div class="list-card-title">${escapeHtml(a.display_name)} <span class="badge badge-teal">agent</span></div>
                    <div class="list-card-sub">
                      ${escapeHtml(agentStatusText(a.agent))}
                      · ${allowed.length ? `Also used by ${escapeHtml(allowed.map(nameOf).join(', '))}` : 'Only you'}
                    </div>
                  </div>
                </div>
                <div class="list-card-actions">
                  <button class="btn btn-xs" data-edit-agent="${escapeHtml(a.id)}">${icon('edit', 12)} Edit</button>
                  <button class="btn btn-xs" data-rotate-agent="${escapeHtml(a.id)}">New Key</button>
                  <button class="btn btn-xs btn-danger" data-disable-agent="${escapeHtml(a.id)}">Turn Off</button>
                </div>
              </div>
              ${settingsState.editingAgentId === a.id ? renderAgentEdit(ctx, a) : ''}
            `;
                })
                .join('')
            : '<div class="empty-inline">You have no agents yet.</div>'
        }
      </div>
    </div>

    ${
      shared.length
        ? `
      <div class="settings-section">
        <h2>Shared With You (${shared.length})</h2>
        <div class="stack-list">
          ${shared
            .map(
              (a) => `
            <div class="list-card">
              <div class="list-card-left">
                ${renderAvatar(a.display_name, a.avatar_url, { size: 34 })}
                <div>
                  <div class="list-card-title">${escapeHtml(a.display_name)} <span class="badge badge-teal">agent</span></div>
                  <div class="list-card-sub">${escapeHtml(agentStatusText(a.agent))} · Owner: ${escapeHtml(nameOf(a.agent?.owner_id))}</div>
                </div>
              </div>
            </div>
          `
            )
            .join('')}
        </div>
      </div>
    `
        : ''
    }
  `;
}

function renderAiTab() {
  const keys = settingsState.keys || [];
  const activity = settingsState.activity || [];
  const mcpUrl = `${window.location.origin}/mcp`;
  const mcpSnippet = JSON.stringify(
    {
      mcpServers: {
        pingset: {
          url: mcpUrl,
          headers: {
            Authorization: 'Bearer psk_YOUR_API_KEY',
          },
        },
      },
    },
    null,
    2
  );

  return `
    <div class="settings-section">
      <h2>API Keys (<code>psk_</code>)</h2>
      <p class="muted-text">Create scoped keys for local scripts or MCP clients. Full-scope actions are logged and undoable.</p>

      ${
        settingsState.newKeySecret
          ? `
        <div class="secret-banner">
          <div>
            <strong>Copy your new API key now — it will not be shown again:</strong>
            <div class="mono secret-code">${escapeHtml(settingsState.newKeySecret)}</div>
          </div>
          <button class="btn btn-sm btn-primary" id="btn-copy-new-key">${icon('copy', 13)} Copy Key</button>
        </div>
      `
          : ''
      }

      <div class="inline-form">
        <input type="text" class="input" id="key-name" placeholder="Key name (e.g. Local Assistant)" maxlength="60">
        <select class="input input-inline" id="key-scope">
          <option value="read">Read Only</option>
          <option value="full">Full Access</option>
        </select>
        <button type="button" class="btn btn-primary" id="btn-create-key">Create Key</button>
      </div>

      <div class="stack-list small-mt">
        ${
          keys.length
            ? keys
                .map(
                  (k) => `
                <div class="list-card">
                  <div>
                    <div class="list-card-title">
                      ${escapeHtml(k.name)}
                      <span class="badge ${k.scope === 'full' ? 'badge-warn' : 'badge-teal'}">${escapeHtml(k.scope)}</span>
                    </div>
                    <div class="list-card-sub mono">
                      ${escapeHtml(k.prefix)}… · Created ${formatShortDate(k.created_at)}
                      ${k.last_used_at ? ` · Last used ${formatShortDate(k.last_used_at)}` : ''}
                    </div>
                  </div>
                  <button class="btn btn-xs btn-danger" data-revoke-key="${escapeHtml(k.id)}">Revoke</button>
                </div>
              `
                )
                .join('')
            : '<div class="empty-inline">No API keys created yet.</div>'
        }
      </div>
    </div>

    <div class="settings-section">
      <div class="section-header-row">
        <div>
          <h2>MCP Server Configuration</h2>
          <p class="muted-text">Streamable HTTP endpoint at <code>${escapeHtml(mcpUrl)}</code></p>
        </div>
        <button class="btn btn-sm" id="btn-copy-mcp">${icon('copy', 13)} Copy Config</button>
      </div>
      <pre class="code-block" id="mcp-config-pre">${escapeHtml(mcpSnippet)}</pre>
    </div>

    <div class="settings-section">
      <h2>Agent Activity Log</h2>
      ${
        activity.length
          ? `<div class="stack-list">
              ${activity
                .map(
                  (it) => `
                <div class="list-card">
                  <div>
                    <div class="list-card-title">
                      ${escapeHtml(it.summary || it.action)}
                      <span class="badge">${escapeHtml(it.via || 'api')}</span>
                      ${it.undone ? '<span class="badge badge-muted">Undone</span>' : ''}
                    </div>
                    <div class="list-card-sub">
                      Actor: ${escapeHtml(it.actor || 'agent')} · ${formatShortDate(it.created_at)}
                    </div>
                  </div>
                  ${
                    it.undoable && !it.undone
                      ? `<button class="btn btn-xs" data-undo-act="${escapeHtml(it.id)}">Undo</button>`
                      : ''
                  }
                </div>
              `
                )
                .join('')}
            </div>`
          : '<div class="empty-inline">No agent activity recorded yet.</div>'
      }
    </div>
  `;
}

export async function renderSettingsView(container, ctx, { initialTab = null } = {}) {
  if (initialTab) settingsState.tab = initialTab;
  const isAdmin = Boolean(ctx.state.user?.admin);

  const tabs = [
    { id: 'profile', label: 'Profile & Account' },
    { id: 'privacy', label: 'Privacy' },
    { id: 'appearance', label: 'Notifications & Appearance' },
    { id: 'storage', label: 'Storage & Data' },
    { id: 'stickers', label: 'Stickers' },
    ...(isAdmin ? [{ id: 'people', label: 'People' }, { id: 'admin', label: 'Admin' }] : []),
    ...(ctx.may('agents') ? [{ id: 'agents', label: 'Agents' }, { id: 'ai', label: 'AI Access & MCP' }] : []),
  ];
  if (!tabs.some((t) => t.id === settingsState.tab)) setSettingsTab('profile');

  const draw = () => {
    let panel = '';
    if (settingsState.tab === 'profile') panel = renderProfileTab(ctx);
    else if (settingsState.tab === 'privacy') panel = renderPrivacyTab(ctx);
    else if (settingsState.tab === 'appearance') panel = renderAppearanceTab(ctx);
    else if (settingsState.tab === 'storage') panel = renderStorageTab();
    else if (settingsState.tab === 'stickers') panel = renderStickersTab(ctx);
    else if (settingsState.tab === 'people') panel = '<div class="settings-section"><h2>People</h2><div id="people-slot"></div></div>';
    else if (settingsState.tab === 'admin') panel = renderAdminTab();
    else if (settingsState.tab === 'agents') panel = renderAgentsTab(ctx);
    else if (settingsState.tab === 'ai') panel = renderAiTab();

    container.innerHTML = `
      <div class="settings-layout">
        <nav class="settings-nav" aria-label="Settings sections">
          <h2>Settings</h2>
          ${tabs
            .map(
              (t) =>
                `<button class="settings-nav-item ${settingsState.tab === t.id ? 'active' : ''}" data-stab="${t.id}">${escapeHtml(t.label)}</button>`
            )
            .join('')}
        </nav>
        <div class="settings-content">
          ${panel}
        </div>
      </div>
    `;
    if (ctx.state.view === 'settings') ctx.setHash(`#/settings/${settingsState.tab}`);
    bindSettingsEvents(container, ctx, draw);
  };

  draw();
  if (LOADED_TABS.includes(settingsState.tab)) {
    await loadTabData(settingsState.tab, ctx);
    if (ctx.state.view === 'settings' || ctx.state.view === 'storage') {
      draw();
    }
  }
}

function bindSettingsEvents(container, ctx, draw) {
  container.querySelectorAll('[data-stab]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      setSettingsTab(btn.dataset.stab);
      settingsState.newKeySecret = null;
      settingsState.newAgentKey = null;
      settingsState.editingAgentId = null;
      draw();
      if (LOADED_TABS.includes(settingsState.tab)) {
        await loadTabData(settingsState.tab, ctx);
        draw();
      }
    });
  });

  // The parts every app of the family shares
  mountShared(container.querySelector('#people-slot'), (box) => acc.people(box, ctx.state.user));
  const showSso = () =>      // nothing in it when this server has no single sign-on
    container.querySelector('#sso-section')?.classList.toggle('hidden', !settingsState.shared?.hasChildNodes());
  mountShared(container.querySelector('#sso-slot'), (box) =>
    acc
      .signOn(box, ctx.state.user, {
        back: '/app/#/settings/profile',
        changed: async () => {
          ctx.state.user = (await api.me()).user;
          settingsState.shared = null;
          draw();
        },
      })
      .then(showSso)
  );
  showSso();

  // Profile tab
  const avatarInput = container.querySelector('#avatar-file-input');
  container.querySelector('#btn-upload-avatar')?.addEventListener('click', () => avatarInput?.click());
  avatarInput?.addEventListener('change', async () => {
    const file = avatarInput.files?.[0];
    if (!file) return;
    try {
      const up = await api.uploadMedia(file, { category: 'avatar' });
      const res = await api.updateMe({ avatar_media_id: up.media.id });
      if (res.user) ctx.state.user = res.user;
      showToast('Avatar updated', 'success');
      ctx.render();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });

  container.querySelector('#btn-save-profile')?.addEventListener('click', async () => {
    const display_name = container.querySelector('#prof-name')?.value.trim();
    const about = container.querySelector('#prof-about')?.value.trim();
    const status = container.querySelector('#prof-status')?.value;
    try {
      const res = await api.updateMe({ display_name, about, status });
      if (res.user) ctx.state.user = res.user;
      showToast('Profile saved', 'success');
      ctx.render();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });

  container.querySelector('#btn-change-pw')?.addEventListener('click', async () => {
    const cur = container.querySelector('#pw-current')?.value || '';
    const next = container.querySelector('#pw-new')?.value || '';
    if (next.length < 10) {
      showToast('New password must be at least 10 characters', 'warning');
      return;
    }
    try {
      await api.changePassword(cur, next);
      ctx.state.user = (await api.me()).user;
      showToast('Saved. Your other devices were signed out.', 'success');
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });

  container.querySelector('#btn-signout')?.addEventListener('click', () => ctx.logout(false));
  container.querySelector('#btn-signout-all')?.addEventListener('click', () => {
    if (confirm('Sign out of all devices and revoke all API keys?')) {
      ctx.logout(true);
    }
  });

  // Privacy tab
  container.querySelector('#pref-read-receipts')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ read_receipts: ev.target.checked });
  });
  container.querySelector('#pref-last-seen')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ last_seen: ev.target.value });
  });
  container.querySelectorAll('[data-unblock-uid]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        await api.unblockUser(btn.dataset.unblockUid);
        settingsState.blocked = settingsState.blocked.filter((u) => u.id !== btn.dataset.unblockUid);
        showToast('User unblocked', 'success');
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Appearance & Notifications tab
  container.querySelector('#pref-notifications')?.addEventListener('change', async (ev) => {
    const checked = ev.target.checked;
    if (checked && 'Notification' in window && Notification.permission === 'default') {
      const perm = await Notification.requestPermission();
      if (perm !== 'granted') {
        ev.target.checked = false;
        showToast('Browser notifications were not granted', 'warning');
        return;
      }
    }
    ctx.updatePrefs({ notifications: checked });
  });
  container.querySelector('#pref-sounds')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ sounds: ev.target.checked });
  });
  container.querySelector('#pref-theme')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ theme: ev.target.value });
  });
  container.querySelector('#pref-density')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ density: ev.target.value });
  });
  container.querySelector('#pref-font')?.addEventListener('change', (ev) => {
    ctx.updatePrefs({ font: ev.target.value });
  });

  // Storage tab
  container.querySelector('#btn-refresh-storage')?.addEventListener('click', async () => {
    await loadTabData('storage', ctx);
    draw();
  });
  container.querySelectorAll('[data-preview-storage-idx]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const f = settingsState.storage?.largest_files?.[Number(btn.dataset.previewStorageIdx)];
      if (!f) return;
      if (f.category === 'pdf') openPdfModal(f);
      else if (f.category === 'image') openImageLightbox(f);
    });
  });
  container.querySelectorAll('[data-delete-media]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      if (!confirm('Permanently delete this file from server storage?')) return;
      try {
        await api.deleteMedia(btn.dataset.deleteMedia);
        showToast('File deleted', 'success');
        await loadTabData('storage', ctx);
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Stickers tab
  container.querySelector('#btn-create-pack')?.addEventListener('click', async () => {
    const name = container.querySelector('#new-pack-name')?.value.trim();
    if (!name) return;
    try {
      await api.createStickerPack(name);
      showToast('Sticker pack created', 'success');
      await ctx.loadStickerPacks();
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#btn-upload-sticker')?.addEventListener('click', async () => {
    const packId = container.querySelector('#st-pack-select')?.value;
    const label = container.querySelector('#st-label')?.value.trim() || 'Sticker';
    const emoji = container.querySelector('#st-emoji')?.value.trim() || '';
    const file = container.querySelector('#st-file')?.files?.[0];
    if (!packId || !file) {
      showToast('Choose a pack and sticker image file', 'warning');
      return;
    }
    try {
      await api.uploadSticker(packId, file, label, emoji);
      showToast('Sticker added', 'success');
      await ctx.loadStickerPacks();
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelectorAll('[data-del-sticker]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        await api.deleteSticker(btn.dataset.delSticker);
        showToast('Sticker deleted', 'info');
        await ctx.loadStickerPacks();
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Admin tab
  container.querySelector('#admin-open-reg')?.addEventListener('change', async (ev) => {
    try {
      const res = await api.adminUpdateSettings({ open_registration: ev.target.checked });
      settingsState.openRegistration = Boolean(res.open_registration);
      showToast(
        settingsState.openRegistration ? 'Open registration enabled' : 'Invite-only registration enabled',
        'success'
      );
    } catch (err) {
      ev.target.checked = !ev.target.checked;
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#btn-create-invite')?.addEventListener('click', async () => {
    const max_uses = Number(container.querySelector('#inv-max-uses')?.value) || 5;
    const expires_hours = Number(container.querySelector('#inv-expires-hrs')?.value) || 72;
    try {
      const inv = await api.adminCreateInvite({ max_uses, expires_hours });
      await loadTabData('admin', ctx);
      if (inv.code) await copyText(inv.code, `Invite ${inv.code} copied`);
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelectorAll('[data-copy-invite]').forEach((btn) => {
    btn.addEventListener('click', () => copyText(btn.dataset.copyInvite, 'Invite code copied'));
  });
  container.querySelectorAll('[data-revoke-invite]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        await api.adminDeleteInvite(btn.dataset.revokeInvite);
        await loadTabData('admin', ctx);
        showToast('Invite revoked', 'info');
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // Agents tab
  container.querySelectorAll('[data-allow-uid]').forEach((row) => {
    // Toggle in place so text typed in the form is kept.
    row.addEventListener('click', () => {
      const set = row.dataset.allowScope === 'edit' ? settingsState.editAllow : settingsState.newAgentAllow;
      const uid = row.dataset.allowUid;
      const on = !set.has(uid);
      if (on) set.add(uid);
      else set.delete(uid);
      row.classList.toggle('selected', on);
      const box = row.querySelector('.check-box');
      box.classList.toggle('checked', on);
      box.innerHTML = on ? icon('check', 13) : '';
    });
  });
  container.querySelector('#btn-create-agent')?.addEventListener('click', async () => {
    const display_name = container.querySelector('#agent-new-name')?.value.trim();
    const about = container.querySelector('#agent-new-about')?.value.trim() || '';
    if (!display_name) {
      showToast('Enter a name for the agent', 'warning');
      return;
    }
    try {
      const res = await api.createAgent({ display_name, about, allow_user_ids: [...settingsState.newAgentAllow] });
      settingsState.newAgentKey = { name: display_name, key: res.key };
      settingsState.newAgentAllow = new Set();
      await loadTabData('agents', ctx);
      draw();
      ctx.loadUsers();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#btn-copy-agent-key')?.addEventListener('click', () => {
    if (settingsState.newAgentKey) copyText(settingsState.newAgentKey.key, 'Agent key copied');
  });
  container.querySelectorAll('[data-edit-agent]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const a = settingsState.agents.find((x) => x.id === btn.dataset.editAgent);
      if (!a) return;
      const closing = settingsState.editingAgentId === a.id;
      settingsState.editingAgentId = closing ? null : a.id;
      settingsState.editAllow = new Set(a.agent?.allow_user_ids || []);
      draw();
    });
  });
  container.querySelector('#btn-cancel-agent-edit')?.addEventListener('click', () => {
    settingsState.editingAgentId = null;
    draw();
  });
  container.querySelector('#btn-save-agent')?.addEventListener('click', async (ev) => {
    const agentId = ev.currentTarget.dataset.agentId;
    const display_name = container.querySelector('#agent-edit-name')?.value.trim();
    const about = container.querySelector('#agent-edit-about')?.value.trim() || '';
    if (!display_name) {
      showToast('Enter a name for the agent', 'warning');
      return;
    }
    try {
      await api.updateAgent(agentId, { display_name, about, allow_user_ids: [...settingsState.editAllow] });
      settingsState.editingAgentId = null;
      showToast('Agent saved', 'success');
      await loadTabData('agents', ctx);
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelectorAll('[data-rotate-agent]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const a = settingsState.agents.find((x) => x.id === btn.dataset.rotateAgent);
      if (!a || !confirm(`Make a new key for ${a.display_name}? The old key stops working.`)) return;
      try {
        const res = await api.rotateAgentKey(a.id);
        settingsState.newAgentKey = { name: a.display_name, key: res.key };
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
  container.querySelectorAll('[data-disable-agent]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      const a = settingsState.agents.find((x) => x.id === btn.dataset.disableAgent);
      if (!a || !confirm(`Turn off ${a.display_name}? Its key stops working; its chats stay readable.`)) return;
      try {
        await api.disableAgent(a.id);
        showToast('Agent turned off', 'info');
        await loadTabData('agents', ctx);
        draw();
        ctx.loadUsers();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });

  // AI Access & MCP tab
  container.querySelector('#btn-create-key')?.addEventListener('click', async () => {
    const name = container.querySelector('#key-name')?.value.trim();
    const scope = container.querySelector('#key-scope')?.value || 'read';
    if (!name) {
      showToast('Enter a key name', 'warning');
      return;
    }
    try {
      const res = await api.createKey(name, scope);
      settingsState.newKeySecret = res.key || null;
      await loadTabData('ai', ctx);
      draw();
    } catch (err) {
      showToast(err.message, 'error');
    }
  });
  container.querySelector('#btn-copy-new-key')?.addEventListener('click', () => {
    if (settingsState.newKeySecret) copyText(settingsState.newKeySecret, 'API key copied');
  });
  container.querySelectorAll('[data-revoke-key]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      if (!confirm('Revoke this API key?')) return;
      try {
        await api.deleteKey(btn.dataset.revokeKey);
        await loadTabData('ai', ctx);
        showToast('API key revoked', 'info');
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
  container.querySelector('#btn-copy-mcp')?.addEventListener('click', () => {
    const pre = container.querySelector('#mcp-config-pre');
    if (pre) copyText(pre.textContent, 'MCP config copied');
  });
  container.querySelectorAll('[data-undo-act]').forEach((btn) => {
    btn.addEventListener('click', async () => {
      try {
        await api.undoActivity(btn.dataset.undoAct);
        showToast('Agent action undone', 'success');
        await loadTabData('ai', ctx);
        draw();
      } catch (err) {
        showToast(err.message, 'error');
      }
    });
  });
}
