# Pingset native apps (Android + iOS/iPad)

Two native clients that do what the web app (`pingset/web/`) does, against the frozen
contract in [`CONTRACT.md`](../CONTRACT.md). Neither app changes the server.

| | Android | iOS / iPadOS |
|---|---|---|
| Folder | `android/` | `ios/` |
| Stack | Kotlin + Jetpack Compose, minSdk 29, targetSdk 36 | SwiftUI, iOS 18+, universal iPhone + iPad |
| Id | `com.openvibes.pingset` | `com.openvibes.pingset` |
| Build | `android/build.sh test\|debug\|release` → `android/dist/Pingset-<ver>.apk` | `ios/build.sh sim\|device\|run [udid]` (xcodegen `project.yml`) |
| WebRTC | `io.getstream:stream-webrtc-android` | `WebRTC` xcframework (SPM `stasel/WebRTC`) |
| Version | 0.3.0 (versionCode 4) | 0.2.0 (build 2) |

The `mobile/` Flutter client is superseded by these two.

## Look

Same identity as the web app: calm, dark, flat, teal. No gradients, glows or glass.

| Token | Dark (default) | Midnight | Dim |
|---|---|---|---|
| bg | `#0E1114` | `#080A0D` | `#141920` |
| surface | `#15191F` | `#0F1318` | `#1B222C` |
| elevated | `#1C222B` | `#161B22` | `#232B37` |
| border | `#262E3A` | `#212832` | `#2E3846` |
| bubble own / border | `#112A2A` / `#1C4746` | `#0D2323` / `#173D3C` | `#153333` / `#215250` |
| bubble other | `#1C222B` | `#161B22` | `#232B37` |

Shared: text `#E6EDF3`, muted `#8B949E`, accent `#14B8A6` (pressed `#0D9488`, soft 14 %
alpha, ink on accent `#042420`), success `#22C55E`, danger `#EF4444`, warning `#F59E0B`.
Radii 6 / 9 / 12. System font. Theme (Dark/Midnight/Dim), density (comfortable/compact) and
text size (S/M/L) are picked in Settings and kept on the device.

Icon: `brand/icon.svg` (teal geometric P with a signal dot on `#0E1114`).

## Screens

Phone: bottom tabs **Chats · Calls · Agents · Contacts · Settings** (Agents since 0.2.0, CONTRACT §10: agent list with live status, agent chats with cards, notes and a Stop strip and no call buttons, agent profile with Forget, Undo, New conversation and Change instructions). iPad and wide Android
(≥ 840 dp): a list/detail split (chat list on the left, the open chat on the right).

1. **Server setup**: the user types the server address (never baked in); checks
   `GET /api/v1/health` (`app == "pingset"`) and `GET /api/v1/auth/status`.
2. **Sign in / Create account**: email + password; register asks for display name and,
   when `invite_required`, an invite code. First account = owner.
3. **Chats**: search box, Archived toggle, rows with avatar (initials on a colour from the
   id when no `avatar_url`), name, last message preview (kind-aware: "📷 Photo", "🎤 Voice
   note", "📄 name.pdf", sticker emoji), time, unread badge, pinned/muted icons, online dot
   for direct chats. Swipe/long-press: pin, mute, archive, mark unread, clear. New direct
   chat (user picker from `GET /users?q=`) and New group (name, description, members).
4. **Chat room**: messages paged with `before_id` (50 a page, load older on scroll up),
   day separators, own bubbles on the right; sender name in groups; reply quote; forwarded
   tag; edited tag; reactions row; status ticks (sent/delivered/read) on own messages;
   pinned bar at the top. Header: avatar, name, "online"/"last seen …"/"typing…", voice
   call, video call, info. Long-press a message: reply, react (quick 6 + more), copy, edit
   (own text), forward (chat picker), pin, star, delete for me / for everyone (own).
   Composer: text, attach (photo/video from library, camera, any file/PDF), sticker
   picker (packs from `/stickers/packs`), hold-or-tap voice note recording (m4a/aac,
   uploaded as `category=audio`, then sent as `kind=audio`). Typing events while typing
   (debounced, `is_typing:false` after 3 s idle). Mark read on open and on new messages.
   Image/video full-screen viewer, audio player inline with duration, PDF opens in a
   viewer (Android: PdfRenderer; iOS: PDFKit), other files download/share.
   Chat info: members (roles; admins can add/remove/promote), disappearing timer
   (off/1 h/24 h/7 d/90 d), search in chat, starred, pinned, media/files, AI summary
   (`POST /summarize`, show "not available" when `available:false`), leave group,
   block (direct).
5. **Calls**: history (`GET /calls`) with type, direction, status, duration; tap to call
   back. **Incoming call** screen (from WS `call.ring`): accept voice/video, decline.
   **In-call** screen: remote video(s) full-bleed, local preview corner, participant tiles
   for groups, mute, camera on/off, switch camera, speaker, end. Timer once active.
6. **Contacts**: everyone from `GET /users` with online/last seen; tap → direct chat;
   blocked list with unblock.
7. **Settings**: Profile (name, about, status, avatar upload), Notifications & appearance
   (theme, density, text size, notification toggles), Privacy (blocked, change password,
   sign out, sign out everywhere), Storage & data (`GET /storage`: totals by category, by
   chat, largest files with delete), Stickers (packs, create pack, add PNG/WebP sticker,
   delete), AI access & MCP (keys list/create read|full/revoke, show the key once with a
   copy button, MCP URL `<server>/mcp`, activity log with undo), Admin (owner/admin only:
   users, invites create/list/revoke, open registration toggle), Server (address, version).

## Networking rules

- Base URL is what the user typed, normalised (`http://` added if missing, no trailing
  slash). All REST calls send `Authorization: Bearer <pss_ token>`.
- Token stored encrypted (Android Keystore AES-GCM / iOS Keychain). 401 anywhere → back to
  sign-in with the server kept.
- Plain HTTP must work (Tailscale addresses): Android `usesCleartextTraffic="true"`,
  iOS Info.plist `NSAppTransportSecurity` → only `NSAllowsArbitraryLoads = true`.
- Media `url` fields are signed, expiring, relative or absolute: resolve against the base
  URL; on 403 refetch the message/chat to get a fresh URL. Cache images by media id.
- WebSocket `ws(s)://<host>/api/v1/ws?token=<token>`: reconnect with backoff (1, 2, 4 …
  30 s), `{"type":"ping"}` every 25 s. Close codes 4401/4001/4003 = signed out. On
  reconnect, refetch chats and the open chat's newest page.
- Apply every server event from CONTRACT §8 to local state: message.new/update/delete,
  message.reaction, chat.read (ticks), chat.update, presence, typing (clear after 6 s),
  call.ring / call.update / call.signal.

## Calls must interoperate with the web client

Copy `pingset/web/webrtc.js` exactly:
- ICE servers from `GET /api/v1/calls/config` (`ice_servers`), else
  `stun:stun.l.google.com:19302`.
- Start: `POST /calls {chat_id, call_type}` → then act as joiner. Accept: `POST
  /calls/{id}/join`. Decline: `/decline`. Hang up: `/end`.
- Joiner creates one peer connection per other participant in `call.participants` and
  sends an **offer** to each. On `call.update`, for a new participant with no peer yet,
  offer only if `myUserId < theirUserId` (string compare). Remove peers that left. End
  everything when status is ended/declined/missed.
- Signals go over the WS: `{"type":"call.signal","call_id","target_user_id","signal_type",
  "payload"}`. Payloads: offer/answer = `{"type":"offer"|"answer","sdp":"…"}`;
  ice = `{"candidate":"…","sdpMid":"…","sdpMLineIndex":n}`; media_state =
  `{"muted":bool,"videoEnabled":bool}` (send after answering and on every toggle).
- Queue ICE candidates that arrive before the remote description.
- Offers always ask to receive audio and video (unified plan, transceivers), audio
  echo-cancel/noise-suppress on, video 1280×720 front camera when it's a video call.
- Android: foreground service of type `phoneCall|microphone|camera` while in a call;
  iOS: `AVAudioSession` `.playAndRecord` + `.voiceChat`, background mode `audio` and
  `voip` not needed (no PushKit). Proximity/speaker toggle on phones.

## Notifications

No push service (self-hosted, no Google/Apple relay).
- Android 0.3.0 reads the feed (`GET /api/v1/feed`, CONTRACT §11) the way Idlebeat does:
  - `FeedWorker` (WorkManager, periodic, 15 minutes, network required) reads the feed from
    the saved cursor while signed in. The cursor is set at sign-in, so old news isn't replayed.
  - "Stay connected" (foreground service, on by default) keeps the WebSocket open; while
    the socket is down it reads the feed every 15 seconds, and it catches up once after
    every reconnect (`watchFeed` in `data/Feed.kt`).
  - Feed events are turned into the same events the WebSocket sends and go through the
    same `Notifier` code. `SeenFilter` (saved across restarts) tracks message and call ids,
    so nothing shows twice; a live `needs_you` cancels the one matching feed event.
- Channels: `messages` (reply action, grouped per chat, muted chats silent); `calls`
  ("Calls", full-screen intent while ringing, Answer opens the call screen, Decline
  declines); group "Agents" with one channel per agent (`agent_<user_id>`, named after the
  agent, made as agents appear, never deleted by the app). An agent's messages use its
  channel; `needs_you` posts "<agent> needs you" with the status line and a Reply action.
  POST_NOTIFICATIONS asked on first run; on Android 14+ Settings → Notifications links to
  the full-screen permission when it's off.
- iOS: local notifications for messages and calls while the app is running or briefly
  in the background; say in Settings that iOS can't keep the connection open in the
  background without a push service.

## Test hooks (debug builds only)

Android `adb shell am start -n com.openvibes.pingset/.MainActivity --es test_server
http://10.0.2.2:8851 --es test_email … --es test_password … --es test_open <where>`;
iOS launch args `-TEST_SERVER … -TEST_EMAIL … -TEST_PASSWORD … -TEST_OPEN <where>`.
`<where>`: `chats`, `calls`, `contacts`, `settings`, `chat:<chat_id>`, `chat:first`,
`info:first`, `agents`, `agent:first`, `agent-profile:first`, `storage`, `stickers`, `ai`, `admin`, `profile`, `notifications` (Android),
`newgroup`, `call:demo` (in-call screen with fake participants, no real media), `incoming:demo`.
Also `test_theme` / `-TEST_THEME` = dark|midnight|dim.
Android `--es test_feed 1` runs the feed check once (through `FeedWorker`) and shows
"Feed checked: N new".

Demo data for screenshots: `scripts/demo-server.sh` runs a throwaway server with made-up
people and chats on `127.0.0.1:8851`. Never point a test build at the real server.
