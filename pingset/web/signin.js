// The door: the shared accounts module in Pingset's own card, with its invite codes.

import { request } from './api.js';
import { accounts } from './accounts.js';

const call = (method, path, body) => request(`/api/v1${path}`, { method, body, skipAuthEvent: true });

export const acc = accounts({ app: 'Pingset', removes: 'its files, stickers, agents and keys', call });

function card() {
  const root = document.getElementById('auth-root');
  document.getElementById('app-root').classList.add('hidden');
  root.classList.remove('hidden');
  root.innerHTML = `
    <div class="auth-card">
      <div class="auth-brand">
        <img src="/app/icon.svg" alt="" width="44" height="44">
        <div>
          <h1>Pingset</h1>
          <p>Your private line, hosted at home.</p>
        </div>
      </div>
      <div id="auth-box"></div>
      <div class="auth-footer">
        <a href="/">Server Status</a>
        <span>·</span>
        <a href="/api/docs">API Docs</a>
      </div>
    </div>
  `;
  return root.querySelector('#auth-box');
}

/** `done()` runs once the person has a session. */
export async function signIn(done) {
  const box = card();
  let closed = false;
  let approval = false;
  // Somebody with an invite code gets in while sign-up is closed, so Create account stays on the page and asks for one.
  const door = accounts({
    app: 'Pingset',
    call: async (method, path, body) => {
      const got = await call(method, path, body);
      if (path !== '/auth/state') return got;
      closed = !got.needs_owner && got.registration_open === false;
      approval = !got.needs_owner && Boolean(got.approval);
      return { ...got, registration_open: true };
    },
  });
  await door.signIn(box, {
    done,
    more: (making) => {
      if (!making || !(closed || approval)) return null;
      const label = document.createElement('label');
      const input = document.createElement('input');
      Object.assign(input, { name: 'invite', autocomplete: 'off', required: closed, maxLength: 80 });
      label.append(closed ? 'Invite code, from an admin of this server' : 'Invite code, if you have one', input);
      return { nodes: label, values: () => (input.value.trim() ? { invite_code: input.value.trim() } : {}) };
    },
  });
}

export function noAccess(me, signOut) {
  acc.noAccess(card(), me, signOut);
}
