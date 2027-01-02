# Pingset Frozen API & Realtime Contract (`/api/v1`)

> **Brand:** Pingset · **Slogan:** Your private line, hosted at home.
> **Package ID:** `com.openvibes.pingset` · **Default Port:** `8850`
> **Token Prefixes:** `pss_` (web/mobile sessions, 30-day sliding) · `psk_` (API keys, full or read-only) · `psb_` (bot keys for agent accounts, §10)
> **Rule:** Never remove or rename fields; only add optional fields.

---

## 1. Authentication & Headers

- Bearer token in `Authorization: Bearer <token>` OR cookie `pingset_session=<token>`.
- The cookie alone may read. To write with it, a page also sends `X-Pingset: 1`. Requests with a Bearer token don't need that.
- WebSocket auth: `/api/v1/ws?token=<pss_token>`, or the cookie for a page from the same host. The server closes it with 4401 (signed out) or 4403 (rights changed): ask `GET /auth/me`, then connect again. The server never writes a token, a file's signature or a sign-on code into its log.
- Public endpoints (no auth): `GET /`, `GET /app/*`, `GET /api/v1/health`, `GET /api/v1/auth/status`, `GET /api/v1/auth/state`, `/api/v1/auth/sso/*`, `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/media/{media_id}` (requires valid HMAC `exp` + `sig`).

### Health & Auth Status
- `GET /api/v1/health` → `{ "status": "ok", "app": "pingset", "version": "0.1.1", "users": int, "registration_open": bool }`
- `GET /api/v1/auth/status` → `{ "has_users": bool, "registration_open": bool, "invite_required": bool }`

### Accounts (Email + Password, scrypt)
- `POST /api/v1/auth/register` `{ email, password, display_name, invite_code?, device? }` → `{ token, user }`
  - First registered user becomes `role: "owner"`. Later ones are `member`. While `registration_open` is false they need a valid `invite_code`.
- `POST /api/v1/auth/login` `{ email, password, device? }` → `{ token, user }`
- `POST /api/v1/auth/logout` → `{ ok: true }`
- `POST /api/v1/auth/logout-all` → `{ ok: true }` (revokes all sessions & API keys)
- `GET /api/v1/auth/me` → `{ user }`
- `PATCH /api/v1/auth/me` `{ display_name?, about?, status?, avatar_media_id?, settings? }` → `{ user }`
- `POST /api/v1/auth/password` `{ current_password, new_password }` → `{ ok: true, token }` (rotates media signing salt, invalidates old signed URLs & other sessions; no `current_password` when `has_password` is false)
- Password, `logout-all`, single sign-on, `/keys`, and making, re-keying or turning off agents need a signed-in session. A `psk_` key gets 403 there.

### Rights and people (kit 1, the same in every app of the family; additive, 0.4.0)
- `GET /api/v1/auth/state` says whether anybody has an account yet, whether sign-up is open, and `sso` (null without a provider).
- The person's own `user` also carries `name`, `admin`, `features` (ids), `sso` and `has_password`. `status` stays the line they show others; only for somebody an admin still has to let in it is `waiting`.
- `features`: `chat`, `people`, `groups`, `agents`, `summaries`. New accounts start with `chat`. What is switched off answers 403 for sessions, keys, agents and MCP tools alike.
- Without `people`: `GET /contacts` lists only who wrote, called or answered a call in a direct chat, plus agents they may use. `POST /chats/direct`, and writing or calling in a direct chat, answer 403 for anybody else. `email` is `""` on group members they can't find.
- **Single sign-on:** `GET /auth/sso/start` (browser) or `?app=<applicationId>&challenge=<S256>&state=…&device=…` (phone). `GET /auth/sso/callback` comes back from the provider; `POST /auth/sso/connect` joins an account that has the same email, with that account's password; `POST /auth/sso/finish {code, verifier, device}` gives the phone its `{token, user}`; `DELETE /auth/sso` disconnects.
- **Admins only:** `GET /users` with `X-Pingset: 1`, `PATCH` and `DELETE /users/{id}`, `POST /users/{id}/sign-out`, `POST /users/{id}/password` (a new password, shown once), `PUT /signup`.
- On the server: `pingset admin list|give|promote|demote|block|unblock|password|email|allow|sso`.

### API Keys & Agent Audit (Settings → AI Access)
- `GET /api/v1/keys` → `{ keys: [{ id, name, prefix, scope, created_at, last_used_at }] }`
- `POST /api/v1/keys` `{ name, scope: "read"|"full" }` → `{ id, key, prefix, scope, created_at }`
- `DELETE /api/v1/keys/{key_id}` → `{ ok: true }`
- `GET /api/v1/activity` → `{ items: [{ id, actor, via, action, target_type, target_id, summary, undoable, undone, created_at }] }`
- `POST /api/v1/activity/{id}/undo` → `{ ok: true }`

### Admin (Owner/Admin only)
- `GET /api/v1/admin/users` → `{ users: [...] }`
- `POST /api/v1/admin/invites` `{ max_uses?, expires_hours? }` → `{ code, max_uses, expires_at }`
- `GET /api/v1/admin/invites` → `{ invites: [...] }`
- `DELETE /api/v1/admin/invites/{code}` → `{ ok: true }`
- `PATCH /api/v1/admin/settings` `{ open_registration?: bool }` → `{ open_registration }`

---

## 2. Users & Contacts

- `GET /api/v1/contacts` (query `q?`), and for older apps `GET /api/v1/users` without `X-Pingset` → `{ users: [{ id, email, display_name, about, avatar_url, status, online, last_seen, is_blocked }] }`
- `POST /api/v1/contacts/{user_id}/block` → `{ ok: true }`
- `DELETE /api/v1/contacts/{user_id}/block` → `{ ok: true }`
- `GET /api/v1/contacts/blocked` → `{ users: [...] }`
- Optional on every user object: `kind: "person"|"agent"`; for agents also `agent: { owner_id, state, line, chat_id, updated_at }` (the owner and the bot itself also get `allow_user_ids` and `disabled`). Agents have `email: ""`. The list has an agent only to its owner and the people it allows.

---

## 3. Chats (1:1 & Groups)

- `GET /api/v1/chats` (query `archived?=false`, `q?`) → `{ chats: [ChatSummary] }`
  - `ChatSummary`: `{ id, type: "direct"|"group", name, description, avatar_url, pinned, muted, archived, disappearing_seconds, unread_count, last_message, members: [{ user_id, display_name, email, avatar_url, role, online, last_seen }], updated_at }`
  - Optional on each member: `kind: "person"|"agent"`.
  - `POST /chats/direct` with an agent you are not allowed to use → 403. Only an agent's owner can put it in a group (`POST /chats/group`, `POST /chats/{id}/members`), otherwise 403.
- `POST /api/v1/chats/direct` `{ user_id }` → `{ chat }` (idempotent)
- `POST /api/v1/chats/group` `{ name, description?, member_ids: [str] }` → `{ chat }`
- `GET /api/v1/chats/{chat_id}` → `{ chat }`
- `PATCH /api/v1/chats/{chat_id}` `{ name?, description?, avatar_media_id?, disappearing_seconds? }` → `{ chat }` (group admin or direct participant for disappearing timer)
- `PATCH /api/v1/chats/{chat_id}/prefs` `{ pinned?, muted?, archived?, mark_unread? }` → `{ ok: true }`
- `POST /api/v1/chats/{chat_id}/members` `{ user_ids: [str] }` → `{ chat }`
- `DELETE /api/v1/chats/{chat_id}/members/{user_id}` → `{ chat }`
- `PATCH /api/v1/chats/{chat_id}/members/{user_id}` `{ role: "admin"|"member" }` → `{ chat }`
- `POST /api/v1/chats/{chat_id}/leave` → `{ ok: true }`
- `DELETE /api/v1/chats/{chat_id}/messages` → `{ ok: true }` (clear chat history for current user)

---

## 4. Messages

- `GET /api/v1/chats/{chat_id}/messages` (query `before_id?`, `limit?=50`, `q?`, `starred?=false`, `pinned?=false`, `kind?`) → `{ messages: [Message], has_more: bool }`
  - `Message`: `{ id, chat_id, sender_id, sender_name, sender_avatar_url, kind: "text"|"image"|"video"|"audio"|"pdf"|"file"|"sticker"|"call"|"system", body, media?: MediaRef, sticker?: StickerRef, reply_to?: { id, sender_name, kind, body }, forwarded: bool, reactions: [{ emoji, user_ids: [str] }], pinned: bool, starred: bool, edited_at?, deleted_for_all: bool, status: "sent"|"delivered"|"read", expires_at?, created_at }`
  - Optional on `Message`: `card: { title, text, buttons: [{ id, label, style }], single_use, pressed?: { button_id, user_id, at } } | null` and `note: bool`. Card and note messages keep `kind: "text"`; for cards `body` is a plain-text fallback (title, text and the buttons as `[Allow] [Don't]`), so apps that ignore `card` show it as text. A note is a small grey info line from an agent.
- `POST /api/v1/chats/{chat_id}/messages` `{ kind?, body?, media_id?, sticker_id?, reply_to_id?, forwarded_from_id? }` → `{ message }`
- `PATCH /api/v1/messages/{message_id}` `{ body }` → `{ message }` (sender only)
- `DELETE /api/v1/messages/{message_id}` (query `scope=me|everyone`) → `{ ok: true }`
- `POST /api/v1/messages/{message_id}/reactions` `{ emoji }` → `{ reactions }` (toggles user's reaction)
- `POST /api/v1/messages/{message_id}/pin` `{ pinned: bool }` → `{ ok: true }`
- `POST /api/v1/messages/{message_id}/star` `{ starred: bool }` → `{ ok: true }`
- `POST /api/v1/messages/{message_id}/press` `{ button_id }` → `{ message }` (press a card button; chat members the agent allows; unknown button 400; second press on a `single_use` card 409). Sends `message.update` to the chat and a `press` update to the bot.
- `POST /api/v1/chats/{chat_id}/read` `{ up_to_message_id? }` → `{ ok: true }`
- `GET /api/v1/search` (query `q`, `kind?`, `chat_id?`) → `{ messages: [Message], chats: [ChatSummary], files: [MediaRef] }`
- `POST /api/v1/chats/{chat_id}/summarize` → `{ summary, model, available: bool }` (optional local Ollama)

---

## 5. Media, PDFs, Voice Notes & Storage Manager

- `POST /api/v1/media` (multipart `file`, optional `chat_id`, `category?: "image"|"video"|"audio"|"pdf"|"file"|"avatar"|"sticker"`) → `{ media: MediaRef }`
  - `MediaRef`: `{ id, filename, mime_type, category, size_bytes, width?, height?, duration_ms?, url, download_url, created_at }`
  - Enforces size cap (`PINGSET_MAX_UPLOAD_MB`, default `100` MB), safe filenames, SVG script/external-link sanitization.
- `GET /api/v1/media/{media_id}` (query `exp`, `sig`, `download?=0`) → streams file with safe `Content-Type` and `Content-Disposition`.
- `DELETE /api/v1/media/{media_id}` → `{ ok: true }` (owner or admin)
- `GET /api/v1/storage` → `{ total_bytes, by_category: { image, video, audio, pdf, file, sticker }, by_chat: [{ chat_id, chat_name, total_bytes, file_count }], largest_files: [MediaRef] }`

---

## 6. Stickers

- `GET /api/v1/stickers/packs` → `{ packs: [{ id, name, built_in, stickers: [{ id, pack_id, label, emoji, url }] }] }`
- `POST /api/v1/stickers/packs` `{ name }` → `{ pack }`
- `POST /api/v1/stickers/packs/{pack_id}/items` (multipart `file`, `label`, `emoji?`) → `{ sticker }`
- `DELETE /api/v1/stickers/items/{sticker_id}` → `{ ok: true }`

---

## 7. Calls (Voice & Video via WebRTC)

- `GET /api/v1/calls` → `{ calls: [{ id, chat_id, chat_name, caller_id, caller_name, call_type: "voice"|"video", status: "ringing"|"active"|"ended"|"missed"|"declined", participants: [str], started_at, answered_at?, ended_at?, duration_seconds }] }`
- `POST /api/v1/calls` `{ chat_id, call_type: "voice"|"video" }` → `{ call }` (400 in a direct chat with an agent: agents can't take calls)
- `POST /api/v1/calls/{call_id}/join` → `{ call }`
- `POST /api/v1/calls/{call_id}/decline` → `{ call }`
- `POST /api/v1/calls/{call_id}/end` → `{ call }`

---

## 8. WebSocket Protocol (`/api/v1/ws?token=<pss_token>`)

### Client → Server
- `{ type: "ping" }`
- `{ type: "typing", chat_id, is_typing: bool }`
- `{ type: "read", chat_id, message_id? }`
- `{ type: "call.signal", call_id, target_user_id, signal_type: "offer"|"answer"|"ice"|"media_state", payload: {...} }`

### Server → Client
- `{ type: "pong" }`
- `{ type: "presence", user_id, online: bool, last_seen }`
- `{ type: "typing", chat_id, user_id, display_name, is_typing: bool }`
- `{ type: "message.new", message }`
- `{ type: "message.update", message }`
- `{ type: "message.delete", chat_id, message_id, scope }`
- `{ type: "message.reaction", chat_id, message_id, reactions }`
- `{ type: "chat.read", chat_id, user_id, up_to_message_id }`
- `{ type: "chat.update", chat }`
- `{ type: "call.ring", call }`
- `{ type: "call.update", call }`
- `{ type: "call.signal", call_id, from_user_id, signal_type, payload }`
- `{ type: "agent.status", user_id, state: "idle"|"working"|"needs_you"|"off", line, chat_id, at }` (an agent's live status; clients that don't know it ignore it)

---

## 9. MCP Server (`/mcp`, Streamable HTTP, `mcp<2`)

Authenticated via `Authorization: Bearer psk_...`.
Tools:
- `list_chats(archived=False)`
- `read_messages(chat_id, limit=30)`
- `search_messages(query, kind=None)`
- `send_message(chat_id, body, reply_to_id=None)` (logged + undoable)
- `list_contacts()`
- `list_calls(limit=20)`
- `get_storage_stats()`
- `get_activity_log(limit=20)`
- `undo_agent_action(activity_id)`

---

## 10. Agents & Bot API

Agents are accounts a program runs (like Telegram bots). An agent has no password and no sessions, never logs in, and can't take calls. Every agent has an owner (the person who made it) and an allow-list of people who may use it; the owner is always allowed.

### Agents (people, session or `psk_` auth)
- `GET /api/v1/agents` → `{ agents: [User] }` (agents I own plus agents that allow me; disabled ones are left out)
- `POST /api/v1/agents` `{ display_name, about?, avatar_media_id?, allow_user_ids? }` → `{ agent: User, key }` (`key` starts with `psb_`, is shown only here and stored hashed; at most 20 active agents per account, then 400)
- `PATCH /api/v1/agents/{agent_id}` `{ display_name?, about?, avatar_media_id?, allow_user_ids? }` → `{ agent }` (owner only, 403 for others)
- `POST /api/v1/agents/{agent_id}/key` → `{ key }` (owner only; the old key stops working)
- `DELETE /api/v1/agents/{agent_id}` → `{ ok: true }` (owner only; disables the agent: key revoked, pending updates dropped, gone from lists; its chats stay readable)
- `GET /api/v1/agents/{agent_id}/profile` → `{ profile, status: { state, line, chat_id, updated_at } }` (owner and allowed people; others 403)
- Create, update, key rotation and disable are written to the activity log (`action`: `create_agent`, `update_agent`, `rotate_agent_key`, `disable_agent`; `target_type: "agent"`).

### Bot API (`Authorization: Bearer psb_…` only)
A `psb_` key works only on `/api/v1/bot/*`; every other `/api/v1` route answers 403 to it. Sessions and `psk_` keys get 403 on bot routes. An unknown or revoked `psb_` key gets 401.
- `GET /api/v1/bot/me` → `{ agent: User }`
- `GET /api/v1/bot/updates` (query `since?` = cursor from the last call, `wait?=0..30` seconds) → `{ updates: [Update], cursor }`
  - Long-poll: returns as soon as there is an update, or empty after `wait` seconds. Pass the returned `cursor` as `since` next time. Without `since` you get every update still kept. Updates are kept 7 days; an old cursor just gets what is left. The cursor is an opaque string; a malformed one is 400. At most 100 updates per call.
  - `Update`: `{ id, type, at, … }` with
    - `type: "message"` + `{ chat_id, message: Message }`: a new message in a chat the bot is in, from a person it allows. In groups only when the text @-mentions the agent's display name (case-insensitive). Messages from people not on the allow-list are never delivered and don't count as unread for the agent.
    - `type: "press"` + `{ message_id, button_id, user_id, chat_id }`: a person pressed a button on one of its cards.
    - `type: "chat"` + `{ chat: ChatSummary }`: the agent was added to a chat.
- `GET /api/v1/bot/chats/{chat_id}/messages` (query `limit?=50`, `before_id?`) → `{ messages, has_more }` (only chats it is in; messages from people it doesn't allow are left out)
- `POST /api/v1/bot/messages` `{ chat_id, body?, media_id?, reply_to_id?, card?, note? }` → `{ message }`
  - `card = { title?, text, buttons: [{ id, label, style?: "primary"|"danger"|"plain" }] (1–4, unique ids), single_use?: bool (default false) }`; `body` is replaced by the plain-text fallback. A card can't carry media or be a note.
  - `note: true` marks a small grey info line (needs `body`).
- `PATCH /api/v1/bot/messages/{message_id}` `{ body?, card? }` → `{ message }` (its own messages only; a card message is changed by sending `card`, which keeps any `pressed`). For streaming a reply as it is written: the server sends `message.update` at most twice a second per message and always sends the last version. Bot edits leave `edited_at` unset, so streamed replies are not marked "edited".
- `POST /api/v1/bot/media` (multipart, same fields and rules as `POST /media`) → `{ media }`
- `POST /api/v1/bot/status` `{ state: "idle"|"working"|"needs_you"|"off", line? (≤120), chat_id? }` → `{ ok: true, status }`; sends `agent.status` to the members of `chat_id`, or of every chat the agent is in when `chat_id` is left out.
- `PUT /api/v1/bot/profile` `{ profile: object }` → `{ profile }` (≤ 64 KB as JSON, else 413; the bot decides the shape: instructions, memory, skills, schedules…)
- Rate limit: 60 sends and edits a minute per bot, then 429 with `Retry-After`.

### Agent actions (additive, Pingset Agents step 3)
- `POST /api/v1/agents/{agent_id}/action` `{ action: "stop"|"undo"|"new_conversation", value?: str (≤ 200), chat_id?: str }` → `{ ok: true }` (people only: the owner and allowed people; others 403; a disabled agent 404). `chat_id`, when given, must be a chat the caller and the agent are both in (else 400). Delivered to the bot as an update `type: "action"` + `{ action, value, user_id, chat_id }`. Rate limit 30 a minute per person.
- **Profile shape used by PingBuddy** (clients render it when `profile.instructions` or `profile.memory` is a string; any other shape is shown as a plain key/value list): `{ name, role, instructions (Markdown), memory (Markdown, one fact per "- " line), skills: [str], runs_on: { agent, model, effort, folder }, schedules: [{ title, schedule_text, next_run_at }], history: [{ commit, subject, at, files: [str] }], updated_at }`.
- Clients: a chat whose other member is an agent offers no call buttons (calls to agents are refused with 400 anyway).

## 11. Feed and background notifications (additive, Pingset Agents step 5)

Phones need to hear about messages, calls and agents while the app is closed and the WebSocket is down. It works the
way Idlebeat does: the app reads a feed from this server, every 15 minutes in the background, and every 15 seconds
while **Stay connected** is on and its WebSocket is down. No outside push service is used.

**Feed.** `GET /api/v1/feed?since=<seq>` (session or `psk_`) → `{ seq, events: [ { seq, at, type, chat_id, message?, call?, agent? } ], more }`, oldest first, at most 200 per call (`more: true` when there are more).
- `type: "message"`: a new message in one of the caller's chats, not sent by the caller (`message` = the full message object). Messages in chats the caller muted are left out.
- `type: "call"`: a call ringing for the caller (`call` object); only while it rings.
- `type: "agent"`: an agent the caller may talk to changed to `needs_you` (`agent: { user_id, state, line, chat_id }`). Only `needs_you` is in the feed (`working`/`idle` are not worth waking a phone).
- Per user, the last 500 events are kept in the database (so they survive restarts); `seq` only grows. `since` missing or 0 → `{ seq, events: [] }` (just the cursor).

**Android (0.3.0):**
- A WorkManager periodic job every 15 minutes (network required) reads the feed from the saved cursor and notifies what the live connection didn't already show.
- **Stay connected** (the existing foreground service) works like Idlebeat's Live watch: it keeps the WebSocket open; whenever the socket is down it reads the feed every 15 seconds until the socket is back, and after every reconnect it catches up from the feed once. The switch's text says so ("Instant notifications while this is on; otherwise every 15 minutes").
- Notification channels: the existing message channel; **Calls** (high, full-screen intent while ringing, Answer opens the call screen, Decline declines); an **Agents** channel group with one channel per agent ("Trader", "Server Fixer"; created as agents appear, never deleted automatically, so each can be muted or made silent in Android settings). An agent's messages notify on its own channel; `needs_you` notifies as "<agent> needs you" with its status line, high importance. Inline Reply works on agent notifications like on chats.
- No duplicate: a message already shown from the WebSocket isn't shown again from the feed (track by message id).
- Debug hooks: `--es test_open notifications` (the settings screen), `--es test_feed 1` (runs the feed check once).
- iOS: unchanged in this step; the iPad shows everything when opened.

## 12. Times, changes and alerts (additive, 0.3.1)

See [`docs/CHANGES.md`](docs/CHANGES.md) for the full contract.

- **Times & ranges:** `created_at` and `updated_at` are included on chats, messages, calls, users, and agents. Optional `from`, `to`, and `by` (`created` or `updated`, default `created`) work on REST list/search routes (`/chats`, `/chats/{id}/messages`, `/search`, `/calls`, `/users`, `/agents`, `/activity`, `/keys`, `/admin/users`, `/admin/invites`, `/contacts/blocked`, `/bot/chats/{id}/messages`) and MCP tools (`list_chats`, `read_messages`, `search_messages`, `list_contacts`, `list_calls`, `get_activity_log`). Invalid time words or `by` return HTTP 400.
- **Changes:** `GET /api/v1/changes` (session or `psk_`; `psb_` gets 403) and MCP `changes(from?, to?, kinds?, actor?, limit?, cursor?)` return `{ changes, next_cursor }` newest first for chats, members, calls, and agents. Messages are never logged (not even a preview). A person only sees chat/member/call rows for chats they are in, from join to leave ("a chat they left ends there"), and only their own agents' management rows. `member.removed`, `member.left`, and `agent.disabled` stay as tombstones for 30 days.
- **Feed & alerts:** `GET /api/v1/feed` is unchanged. When `NOTIFY_URL` and `NOTIFY_KEY` are set, `info` alerts are queued transactionally in `notify_outbox` for owner-visible `changes` only (never for messages). Both `/mcp` and `/mcp/` are served directly without a redirect.
