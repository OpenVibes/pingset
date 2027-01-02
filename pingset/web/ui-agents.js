// Agents tab and agent profile (the profile shape PingBuddy pushes, see CONTRACT §10).

import {
  agentBadge,
  agentStatusText,
  api,
  escapeHtml,
  formatShortDate,
  icon,
  linkify,
  renderAvatar,
  showToast,
} from './api.js';
import { messagePreview, resetChatUiState, setComposerDraft } from './ui-chat.js';
import { closeModal, mountModal } from './ui-modals.js';
import { setSettingsTab } from './ui-settings.js';

let openProfileId = null;

function statusOf(agent, ctx) {
  return ctx.state.agentStatus[agent.id] || agent.agent || null;
}

function stateDot(status) {
  const state = status && status.state ? status.state : 'off';
  return `<span class="agent-dot agent-dot-${escapeHtml(state)}"></span>`;
}

function directChatWith(agentId, ctx) {
  const myId = ctx.state.user?.id;
  return (ctx.state.chats || []).find(
    (c) => c.type === 'direct' && (c.members || []).some((m) => m.user_id === agentId && m.user_id !== myId)
  );
}

// Open (or make) my direct chat with the agent, the same way a contact opens one.
async function openAgentChat(agentId, ctx, draft = null) {
  try {
    let chat = directChatWith(agentId, ctx);
    if (!chat) {
      const res = await api.createDirectChat(agentId);
      chat = res.chat;
      ctx.upsertChat(chat);
    }
    resetChatUiState();
    if (draft !== null) setComposerDraft(chat.id, draft);
    ctx.selectChat(chat.id);
  } catch (err) {
    showToast(err.message, 'error');
  }
}

export async function loadAgents(ctx) {
  try {
    const res = await api.listAgents();
    ctx.state.agents = (res.agents || []).filter((a) => !a.agent?.disabled);
    if (ctx.state.view === 'agents') ctx.render();
  } catch {
    // the tab shows whatever loaded last
  }
}

export function renderAgentsView(container, ctx) {
  const agents = ctx.state.agents || [];
  const rows = agents
    .map((a) => {
      const status = statusOf(a, ctx);
      const chat = directChatWith(a.id, ctx);
      const last = chat && chat.last_message;
      return `
        <div class="list-card agent-row" data-open-agent="${escapeHtml(a.id)}" role="button" tabindex="0">
          <div class="list-card-left">
            ${renderAvatar(a.display_name, a.avatar_url, { size: 42 })}
            <div class="agent-row-text">
              <div class="list-card-title">${escapeHtml(a.display_name)}</div>
              ${a.about ? `<div class="list-card-sub">${escapeHtml(a.about)}</div>` : ''}
              <div class="agent-row-status">${stateDot(status)}<span>${escapeHtml(agentStatusText(status))}</span></div>
              ${
                last
                  ? `<div class="agent-row-last"><span>${escapeHtml(messagePreview(last))}</span><span class="agent-row-time">${formatShortDate(last.created_at)}</span></div>`
                  : ''
              }
            </div>
          </div>
          <div class="list-card-actions">
            <button class="icon-btn" data-agent-info="${escapeHtml(a.id)}" title="Agent profile">${icon('info', 16)}</button>
          </div>
        </div>`;
    })
    .join('');

  container.innerHTML = `
    <div class="page-panel">
      <div class="page-header">
        <div>
          <h1 class="page-title">Agents</h1>
          <p class="page-sub">Programs you can chat with on this server</p>
        </div>
      </div>
      <div class="stack-list">
        ${
          rows ||
          `<div class="empty-state">
            <div class="empty-icon">${icon('bot', 28)}</div>
            <div class="empty-title">No agents yet</div>
            ${
              ctx.may('agents')
                ? `<div class="empty-sub">Agents are made in Settings → Agents and run by a program such as PingBuddy.</div>
            <div class="empty-actions"><button class="btn" id="agents-open-settings">Open Settings → Agents</button></div>`
                : '<div class="empty-sub">Nobody here shares one with you.</div>'
            }
          </div>`
        }
      </div>
    </div>
  `;

  container.querySelectorAll('[data-open-agent]').forEach((row) => {
    const open = () => openAgentChat(row.dataset.openAgent, ctx);
    row.addEventListener('click', open);
    row.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter') open();
    });
  });
  container.querySelectorAll('[data-agent-info]').forEach((btn) => {
    btn.addEventListener('click', (ev) => {
      ev.stopPropagation();
      openAgentProfile(btn.dataset.agentInfo, ctx);
    });
  });
  container.querySelector('#agents-open-settings')?.addEventListener('click', () => {
    setSettingsTab('agents');
    ctx.state.view = 'settings';
    ctx.render();
  });
}

// --- Profile ---

function when(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return String(iso);
  return d.toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

function memoryLines(memory) {
  return memory
    .split('\n')
    .filter((line) => /^\s*[-*]\s+/.test(line))
    .map((line) => line.replace(/^\s*[-*]\s+/, '').trim())
    .filter(Boolean);
}

function section(title, body) {
  return `<section class="agent-profile-section"><h3 class="agent-profile-heading">${title}</h3>${body}</section>`;
}

function renderPingBuddyProfile(p) {
  const parts = [];
  if (typeof p.instructions === 'string' && p.instructions.trim()) {
    parts.push(section('Instructions', `<div class="agent-profile-text">${linkify(p.instructions)}</div>`));
  }
  if (typeof p.memory === 'string') {
    const facts = memoryLines(p.memory);
    const body = facts.length
      ? `<ul class="agent-profile-list">${facts
          .map(
            (f) => `<li><span class="agent-profile-item-text">${escapeHtml(f)}</span>
              <button class="btn btn-xs" data-forget="${escapeHtml(f)}">Forget</button></li>`
          )
          .join('')}</ul>`
      : p.memory.trim()
      ? `<div class="agent-profile-text">${linkify(p.memory)}</div>`
      : '<div class="agent-profile-muted">Nothing remembered yet.</div>';
    parts.push(section('Memory', body));
  }
  if (Array.isArray(p.skills) && p.skills.length) {
    parts.push(
      section(
        'Skills',
        `<div class="agent-chips">${p.skills.map((s) => `<span class="badge badge-teal">${escapeHtml(s)}</span>`).join('')}</div>`
      )
    );
  }
  if (p.runs_on && typeof p.runs_on === 'object') {
    const rows = ['agent', 'model', 'effort', 'folder']
      .filter((k) => p.runs_on[k])
      .map((k) => `<dt>${k[0].toUpperCase() + k.slice(1)}</dt><dd>${escapeHtml(String(p.runs_on[k]))}</dd>`)
      .join('');
    if (rows) parts.push(section('Runs on', `<dl class="agent-kv">${rows}</dl>`));
  }
  if (Array.isArray(p.schedules) && p.schedules.length) {
    parts.push(
      section(
        'Schedules',
        `<ul class="agent-profile-list">${p.schedules
          .map(
            (s) => `<li><div class="agent-profile-item-text">
              <div>${escapeHtml(s.title || 'Schedule')}</div>
              <div class="agent-profile-muted">${escapeHtml(s.schedule_text || '')}${s.next_run_at ? ` · Next: ${escapeHtml(when(s.next_run_at))}` : ''}</div>
            </div></li>`
          )
          .join('')}</ul>`
      )
    );
  }
  if (Array.isArray(p.history) && p.history.length) {
    parts.push(
      section(
        'History',
        `<ul class="agent-profile-list">${p.history
          .map((h) => {
            const files = Array.isArray(h.files) ? h.files : [];
            return `<li><div class="agent-profile-item-text">
                <div>${escapeHtml(h.subject || h.commit || '')}</div>
                <div class="agent-profile-muted"><code>${escapeHtml(String(h.commit || '').slice(0, 7))}</code>${h.at ? ` · ${escapeHtml(when(h.at))}` : ''}${files.length ? ` · ${escapeHtml(files.join(', '))}` : ''}</div>
              </div>
              ${h.commit ? `<button class="btn btn-xs" data-undo="${escapeHtml(h.commit)}" data-subject="${escapeHtml(h.subject || h.commit)}">Undo</button>` : ''}
            </li>`;
          })
          .join('')}</ul>`
      )
    );
  }
  return parts.join('') || '<div class="agent-profile-muted">This agent hasn\'t shared a profile yet.</div>';
}

function renderPlainProfile(p) {
  const keys = Object.keys(p || {});
  if (!keys.length) return '<div class="agent-profile-muted">This agent hasn\'t shared a profile yet.</div>';
  const show = (v) =>
    typeof v === 'string'
      ? `<dd class="agent-kv-text">${escapeHtml(v)}</dd>`
      : `<dd class="agent-kv-code">${escapeHtml(JSON.stringify(v, null, 2))}</dd>`;
  return `<dl class="agent-kv">${keys.map((k) => `<dt>${escapeHtml(k)}</dt>${show(p[k])}`).join('')}</dl>`;
}

function profileHtml(agent, profile, status) {
  const p = profile && typeof profile === 'object' ? profile : {};
  const pingBuddy = typeof p.instructions === 'string' || typeof p.memory === 'string';
  const name = (pingBuddy && p.name) || agent.display_name || 'Agent';
  const sub = [pingBuddy && typeof p.role === 'string' ? p.role : '', agentStatusText(status)].filter(Boolean).join(' · ');
  return `
    <div class="modal-header">
      <div class="modal-title-group">
        ${renderAvatar(agent.display_name, agent.avatar_url, { size: 36 })}
        <div class="agent-profile-title">
          <div class="modal-title">${escapeHtml(name)}${agentBadge('agent')}</div>
          <div class="modal-subtitle agent-row-status">${stateDot(status)}<span>${escapeHtml(sub)}</span></div>
        </div>
      </div>
      <button class="icon-btn" data-modal-close title="Close">${icon('close', 18)}</button>
    </div>
    <div class="modal-body agent-profile">
      ${pingBuddy ? renderPingBuddyProfile(p) : renderPlainProfile(p)}
      ${pingBuddy && p.updated_at ? `<div class="agent-profile-muted agent-profile-updated">Updated ${escapeHtml(when(p.updated_at))}</div>` : ''}
    </div>
    <div class="modal-footer">
      <button class="btn" data-new-conversation>New conversation</button>
      ${pingBuddy ? '<button class="btn btn-primary" data-change-instructions>Change instructions</button>' : ''}
    </div>
  `;
}

function findAgent(agentId, ctx) {
  return (
    (ctx.state.agents || []).find((a) => a.id === agentId) ||
    (ctx.state.users || []).find((u) => u.id === agentId) || { id: agentId, display_name: 'Agent' }
  );
}

async function fetchProfileHtml(agentId, ctx) {
  const res = await api.agentProfile(agentId);
  const status = ctx.state.agentStatus[agentId] || res.status;
  return profileHtml(findAgent(agentId, ctx), res.profile, status);
}

async function runAction(agentId, action, value, ctx, done) {
  const chat = directChatWith(agentId, ctx);
  try {
    await api.agentAction(agentId, action, { value, chat_id: chat ? chat.id : undefined });
    showToast(done, 'success');
  } catch (err) {
    showToast(err.message, 'error');
  }
}

function bindProfile(dialog, agentId, ctx) {
  dialog.addEventListener('click', async (ev) => {
    const forget = ev.target.closest('[data-forget]');
    const undo = ev.target.closest('[data-undo]');
    if (forget) {
      forget.disabled = true;
      try {
        let chat = directChatWith(agentId, ctx);
        if (!chat) {
          chat = (await api.createDirectChat(agentId)).chat;
          ctx.upsertChat(chat);
        }
        const res = await api.sendMessage(chat.id, { kind: 'text', body: `Forget this: ${forget.dataset.forget}` });
        if (res.message) ctx.upsertMessage(res.message);
        showToast('Asked the agent to forget it', 'success');
      } catch (err) {
        forget.disabled = false;
        showToast(err.message, 'error');
      }
    } else if (undo) {
      if (!confirm(`Undo "${undo.dataset.subject}"?`)) return;
      await runAction(agentId, 'undo', undo.dataset.undo, ctx, 'Asked the agent to undo it');
    } else if (ev.target.closest('[data-new-conversation]')) {
      if (!confirm('Start a new conversation? The agent will stop using what was said so far.')) return;
      await runAction(agentId, 'new_conversation', undefined, ctx, 'Asked for a new conversation');
    } else if (ev.target.closest('[data-change-instructions]')) {
      closeModal();
      openAgentChat(agentId, ctx, 'Change your instructions: ');
    }
  });
}

export async function openAgentProfile(agentId, ctx) {
  let html;
  try {
    html = await fetchProfileHtml(agentId, ctx);
  } catch (err) {
    showToast(err.message, 'error');
    return;
  }
  mountModal(html, {
    wide: true,
    onMount: (root) => {
      openProfileId = agentId;
      bindProfile(root.querySelector('.modal-dialog'), agentId, ctx);
    },
    onClose: () => {
      openProfileId = null;
    },
  });
}

// Refetch the open profile in place (on agent.status or a new message from the agent).
export async function refreshAgentProfile(agentId, ctx) {
  if (openProfileId !== agentId) return;
  let html;
  try {
    html = await fetchProfileHtml(agentId, ctx);
  } catch {
    return;
  }
  const dialog = document.querySelector('#modal-root .modal-dialog');
  if (openProfileId !== agentId || !dialog) return;
  const scroll = dialog.querySelector('.modal-body')?.scrollTop || 0;
  dialog.innerHTML = html;
  const body = dialog.querySelector('.modal-body');
  if (body) body.scrollTop = scroll;
}
