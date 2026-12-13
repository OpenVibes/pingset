# Pingset Frozen API & Realtime Contract (`/api/v1`)

> **Brand:** Pingset · **Slogan:** Your private line, hosted at home.
> **Package ID:** `com.openvibes.pingset` · **Default Port:** `8850`
> **Token Prefixes:** `pss_` (web/mobile sessions, 30-day sliding) · `psk_` (API keys, full or read-only)
> **Rule:** Never remove or rename fields; only add optional fields.

---

## 1. Authentication & Headers

- Bearer token in `Authorization: Bearer <token>` OR cookie `pingset_session=<token>`.
- WebSocket auth: `/api/v1/ws?token=<pss_token>`.
- Public endpoints (no auth): `GET /`, `GET /app/*`, `GET /api/v1/health`, `GET /api/v1/auth/status`, `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/media/{media_id}` (requires valid HMAC `exp` + `sig`).

### Health & Auth Status
- `GET /api/v1/health` → `{ "status": "ok", "app": "pingset", "version": "0.1.1", "users": int, "registration_open": bool }`
- `GET /api/v1/auth/status` → `{ "has_users": bool, "registration_open": bool, "invite_required": bool }`

### Accounts (Email + Password only, scrypt)
- `POST /api/v1/auth/register` `{ email, password, display_name, invite_code? }` → `{ token, user }`
  - First registered user becomes `role: "owner"`. Subsequent registrations allowed if `PINGSET_OPEN_REGISTRATION=true` OR a valid `invite_code` is provided.
- `POST /api/v1/auth/login` `{ email, password }` → `{ token, user }`
- `POST /api/v1/auth/logout` → `{ ok: true }`
- `POST /api/v1/auth/logout-all` → `{ ok: true }` (revokes all sessions & API keys)
- `GET /api/v1/auth/me` → `{ user }`
- `PATCH /api/v1/auth/me` `{ display_name?, about?, status?, avatar_media_id?, settings? }` → `{ user }`
- `POST /api/v1/auth/password` `{ current_password, new_password }` → `{ ok: true, token }` (rotates media signing salt, invalidates old signed URLs & other sessions)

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

- `GET /api/v1/users` (query `q?`) → `{ users: [{ id, email, display_name, about, avatar_url, status, online, last_seen, is_blocked }] }`
- `POST /api/v1/contacts/{user_id}/block` → `{ ok: true }`
- `DELETE /api/v1/contacts/{user_id}/block` → `{ ok: true }`
- `GET /api/v1/contacts/blocked` → `{ users: [...] }`

---

## 3. Chats (1:1 & Groups)

- `GET /api/v1/chats` (query `archived?=false`, `q?`) → `{ chats: [ChatSummary] }`
  - `ChatSummary`: `{ id, type: "direct"|"group", name, description, avatar_url, pinned, muted, archived, disappearing_seconds, unread_count, last_message, members: [{ user_id, display_name, email, avatar_url, role, online, last_seen }], updated_at }`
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
- `POST /api/v1/chats/{chat_id}/messages` `{ kind?, body?, media_id?, sticker_id?, reply_to_id?, forwarded_from_id? }` → `{ message }`
- `PATCH /api/v1/messages/{message_id}` `{ body }` → `{ message }` (sender only)
- `DELETE /api/v1/messages/{message_id}` (query `scope=me|everyone`) → `{ ok: true }`
- `POST /api/v1/messages/{message_id}/reactions` `{ emoji }` → `{ reactions }` (toggles user's reaction)
- `POST /api/v1/messages/{message_id}/pin` `{ pinned: bool }` → `{ ok: true }`
- `POST /api/v1/messages/{message_id}/star` `{ starred: bool }` → `{ ok: true }`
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
- `POST /api/v1/calls` `{ chat_id, call_type: "voice"|"video" }` → `{ call }`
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
