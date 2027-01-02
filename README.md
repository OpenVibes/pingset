<p align="center"><img src="brand/icon.svg" width="96" alt="Pingset icon"></p>

<h1 align="center">Pingset</h1>

<p align="center"><b>Your private line, hosted at home.</b></p>

<p align="center">Self-hosted messaging, WebRTC voice and video calls, files, custom stickers, and local AI/MCP in one Docker container.<br>
No cloud, no telemetry, no open ports.</p>

<p align="center">
  <a href="https://pingset.servewell.site/"><b>Website</b></a> ·
  <a href="https://github.com/OpenVibes/pingset/releases/latest">Download</a> ·
  <a href="#quick-start">Quick start</a> ·
  <a href="#features">Features</a> ·
  <a href="#clients">Clients</a> ·
  <a href="#settings">Settings</a> ·
  <a href="#security-and-privacy">Security &amp; privacy</a> ·
  <a href="#development">Development</a>
</p>

<p align="center"><a href="https://github.com/OpenVibes/pingset/releases/latest/download/Pingset_demo.mp4">Watch the 62-second launch film (MP4)</a></p>

<p align="center">
  <img src="docs/shots/ipad-chat.png" width="720" alt="Pingset on iPad in split view showing the chat list on the left and the Weekend trip group chat on the right with a pinned message, a shared PDF, emoji reactions, and a cabin photo">
</p>

Messaging and calls do not need a third-party server in the middle. You run one small FastAPI and SQLite container on your own machine, connect over your LAN or private VPN (such as Tailscale or WireGuard), and keep every message, voice note, PDF, sticker pack, and call signal on a disk you control. Part of the OpenVibes Server Kit.

## Features

**Chats**

- **Direct and group conversations.** One-to-one threads and multi-member groups with admin and member roles, live online presence, typing indicators, and read receipts (each of presence, typing, and read receipts can be turned off in settings).
- **Full message controls.** Threaded replies, emoji reactions, edits, forwarding, pinning, starring, delete for me or everyone, and per-chat disappearing message timers (off, 1 h, 24 h, 7 d, or 90 d).
- **Fast triage and search.** Pin, mute, archive, mark unread, clear chat history, block contacts, and run full-text search across messages, chats, and shared files.

**Voice and video calls**

- **1:1 and group WebRTC calls.** Peer-to-peer voice and video calls with real-time offer, answer, ICE, and media-state signaling over `/api/v1/ws`, interoperating across web, Mac, Android, iPhone, and iPad.
- **Call controls and history.** Ringing alerts, accept voice or video, decline, mute, camera toggle, camera switch, speaker toggle, participant tiles for groups, and a searchable call log.

**Files, PDFs, and storage**

- **Photos, videos, voice notes, and documents.** Drag-and-drop or attach files up to `PINGSET_MAX_UPLOAD_MB` (default `100` MB) with inline image/video previews, audio playback, and built-in PDF viewing.
- **Signed, expiring media links.** Every upload streams through an HMAC-signed URL with safe `Content-Type` / `Content-Disposition` headers and SVG script/external-link sanitization.
- **Storage manager.** Inspect total disk usage on your server broken down by category (photos, videos, voice notes, PDFs, files, stickers), by chat, and by largest files with one-tap delete.

**Stickers**

- **Built-in and custom packs.** Ships with built-in packs (`Everyday` and `Signals`) on first launch; create your own packs and upload PNG, WebP, or sanitized SVG stickers with labels and emoji tags.

**Local AI and MCP**

- **Optional local thread summaries.** Point `PINGSET_OLLAMA_URL` at a local Ollama instance (`http://127.0.0.1:11434`) to summarize busy chats on demand without sending messages off your machine.
- **Built-in MCP server at `/mcp`.** Streamable HTTP endpoint authenticated with scoped `psk_` API keys (`read` or `full`). Exposes 9 tools (`list_chats`, `read_messages`, `search_messages`, `send_message`, `list_contacts`, `list_calls`, `get_storage_stats`, `get_activity_log`, `undo_agent_action`).
- **Undoable agent audit log.** Every agent action is recorded with actor and source under **Settings → AI access & MCP** and can be undone in one click.

**Accounts and administration**

- **Owner, admin, and member roles.** The first account registered on a fresh server owns it. Everybody after that is an ordinary member, and the owner says under **Settings → People** what each of them may use (see [Accounts](#accounts)).
- **Invite codes.** Close registration under **Settings → Admin** and hand out single-use, multi-use, or expiring invite codes instead.
- **Session and key revocation.** Sign out everywhere (`POST /api/v1/auth/logout-all`) or change your password to invalidate all active sessions, API keys, and previously signed media links.

<table>
  <tr>
    <td align="center" width="50%">
      <img src="docs/shots/android-call.png" width="260" alt="Group WebRTC call on Android showing participant tiles for Sara Okafor and Leo Park with mute, camera, flip, speaker, and hang-up controls"><br>
      <sub>Group WebRTC call on Android</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/shots/android-stickers.png" width="260" alt="Built-in Everyday and Signals sticker packs on Android with a button to create a new pack"><br>
      <sub>Built-in and custom sticker packs</sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <img src="docs/shots/android-storage.png" width="260" alt="Storage and data breakdown on Android showing usage by file category, by chat, and largest files"><br>
      <sub>Per-chat storage and file manager</sub>
    </td>
    <td align="center" width="50%">
      <img src="docs/shots/iphone-ai.png" width="260" alt="AI access and MCP settings on iPhone for creating read-only or full API keys and reviewing agent activity"><br>
      <sub>AI access, scoped MCP keys, and audit log</sub>
    </td>
  </tr>
</table>

<sub>Screenshots show a throwaway demo server (`scripts/demo-server.sh`) with made-up people and chats.</sub>

## Quick start

You need Docker with Compose v2.

1. Clone the repository:

```bash
git clone https://github.com/OpenVibes/pingset.git
```

2. Enter the server directory and copy the example config:

```bash
cd pingset/server && cp .env.example .env
```

3. Build and start the container:

```bash
docker compose up -d --build
```

4. Open `http://<server>:8850` (for example `http://100.64.0.1:8850` or `http://my-server:8850`) in your browser. The first account you create is the admin. Family and teammates create their own on the same page; they start with chats and calls only, and you switch on the rest under **Settings → People**.

If you prefer to start from a standalone `compose.yml`, the server container uses host networking (so it can reach local Ollama on `127.0.0.1:11434`) and a named volume for `/data`:

```yaml
name: pingset
services:
  api:
    build:
      context: .
      dockerfile: server/Dockerfile
    image: pingset-api
    restart: unless-stopped
    network_mode: host
    env_file:
      - path: server/.env
        required: false
    volumes:
      - data:/data
volumes:
  data:
```

## Clients

Every client talks to the same frozen `/api/v1` contract ([`CONTRACT.md`](CONTRACT.md)) and asks for your server address on first launch — no host is baked into any build.

| Platform | How to get it | Details |
|---|---|---|
| **Web** | Built into the server (`http://<server>:8850/app/`) | Vanilla ES modules with no build step; full chat, WebRTC calls, files, stickers, storage manager, MCP keys, and admin UI |
| **Android** | [Download `Pingset-android.apk`](https://github.com/OpenVibes/pingset/releases/latest/download/Pingset-android.apk) | Native Kotlin + Jetpack Compose (`com.openvibes.pingset`, Android 10+ / minSdk 29). Notifies messages, calls and agents without any outside push service (see below) |
| **macOS** | [Download `Pingset-mac.dmg`](https://github.com/OpenVibes/pingset/releases/latest/download/Pingset-mac.dmg) | Native SwiftUI `WKWebView` shell for Apple Silicon and Intel (macOS 14+) with camera/mic call permissions and native file panels. Ad-hoc signed: **right-click → Open** on first launch |
| **iPhone & iPad** | Build from source with Xcode (`ios/build.sh`) | Native SwiftUI universal app (`com.openvibes.pingset`, iOS 18+): bottom tabs on iPhone, split view on iPad. No App Store build yet. Uses local notifications while active or briefly in the background (no push relay) |

### Notifications on Android

Pingset uses no outside push service (no Google, no relay). The app reads the server's feed (`GET /api/v1/feed`, [CONTRACT §11](CONTRACT.md)) and shows what it finds:

- **Always:** a background check every 15 minutes (Android WorkManager, needs a network). With the app closed, a message, call or agent question shows up within 15 minutes.
- **Stay connected on** (Settings → Notifications, on by default): instant. A quiet foreground notification keeps the connection to your server open. While the connection is down, the app reads the feed every 15 seconds, and it catches up once after every reconnect.

Muted chats stay silent. Calls ring on the **Calls** channel with a full-screen alert. Each agent gets its own channel under **Agents** in Android's notification settings, so you can mute one agent or make it silent; "<agent> needs you" arrives there with the agent's question and a Reply button. A message is never shown twice, even if both the connection and the feed delivered it.

## Settings

Edit `server/.env` (from [`server/.env.example`](server/.env.example)) and restart with `docker compose up -d`.

| Variable | Default | What it does |
|---|---|---|
| `PINGSET_BIND` | `0.0.0.0` | Interface the server binds to inside the container |
| `PINGSET_PORT` | `8850` | HTTP, WebSocket (`/api/v1/ws`), and MCP (`/mcp`) port |
| `PINGSET_DATA` | `/data` | Directory for `pingset.db`, `secret.key`, uploaded media, and stickers |
| `PINGSET_REGISTRATION` | `open` | `closed` lets nobody in without an invite code, whatever the switch in the app says |
| `PINGSET_OPEN_REGISTRATION` | `true` | The older setting: `false` starts with registration closed, until an admin opens it under Settings → Admin |
| `SSO_URL` | *(unset)* | The address of an OpenID Connect server. Shows the button "Continue with single sign-on" |
| `SSO_CLIENT_ID`, `SSO_CLIENT_SECRET`, `SSO_NAME` | `pingset`, none, `single sign-on` | For another OpenID Connect server: the client you made there, and the name on the button |
| `PINGSET_MAX_UPLOAD_MB` | `100` | Maximum single upload size in megabytes |
| `PINGSET_OLLAMA_URL` | *(unset)* | Optional local Ollama base URL (for example `http://127.0.0.1:11434`) for chat summaries |
| `PINGSET_OLLAMA_MODEL` | `qwen2.5:7b` | Ollama model name used when `PINGSET_OLLAMA_URL` is set |
| `PINGSET_ICE_SERVERS` | `stun:stun.l.google.com:19302` | Optional JSON array or comma-separated list of STUN/TURN ICE servers for WebRTC |
| `PINGSET_TZ` | `UTC` | Time zone for time words (`today`, `yesterday`) and `changes` timestamps |
| `NOTIFY_URL` | *(unset)* | Optional alert receiver base URL (`{NOTIFY_URL}/api/v1/alerts`); off when unset |
| `NOTIFY_KEY` | *(unset)* | Bearer key (`post` scope) for `NOTIFY_URL` |

## Accounts

- The first account is the admin. Sign in and Create account both stay on the front page, and a new account never gets admin rights by itself.
- Under **Settings → People** the admin says what each person may use, makes somebody an admin, gives out a new password, or switches an account off. The server refuses what is switched off, in the apps and for that person's keys and agents.

| Right | What it allows | New people |
|---|---|---|
| Chats and calls | Messages, files and calls with people who wrote to them first, or whom they may find | yes |
| Find people | See everybody here and start a chat with anybody | no |
| Groups | Make groups and invite people they know | no |
| Agent keys | Make agents and give programs a key to their own chats | no |
| Chat summaries | Use the AI model this server is connected to | no |

- Somebody without **Find people** sees only those who wrote to them or called them, and the agents shared with them. Groups they were invited to work as usual.
- **Invite codes** let people in while registration is closed, and past waiting when an admin lets people in first. They give no extra rights.
- **Single sign-on** works with any OpenID Connect server. People are recognised by that server's own id for them, never by their email alone: if an account with the same email is already here, its password is asked once to connect the two. Passwords keep working beside it. The address to write down there is `http://<server>:8850/api/v1/auth/sso/callback`.

The same from the server:

```bash
docker compose -f server/docker-compose.yml exec api pingset admin list
docker compose -f server/docker-compose.yml exec api pingset admin give mira@example.com      # this account owns the server now
docker compose -f server/docker-compose.yml exec api pingset admin password mira@example.com  # a new password, shown once
```

### Times, changes and alerts

Every list and search endpoint (REST and MCP) accepts optional `from`, `to`, and `by` (`created` or `updated`), and `GET /api/v1/changes` (plus the MCP `changes` tool) reports what happened to chats, members, calls, and agents — see [`docs/CHANGES.md`](docs/CHANGES.md). Messages are never recorded in `changes` or alerts, each person only sees chats from when they joined until they left, and `GET /api/v1/feed` stays unchanged for PingBuddy and the phone apps. With `NOTIFY_URL` and `NOTIFY_KEY` set, Pingset sends `info` alerts (only for the server owner's visible events) for `pingset.chat.{created,updated}`, `pingset.member.{added,removed,left,updated}`, `pingset.call.{started,answered,ended,declined,missed}`, and `pingset.agent.{created,updated,key_rotated,disabled}` — never for messages.

## How it works

```mermaid
flowchart LR
  subgraph Clients["Clients (Private Network)"]
    Web["Web App (/app/)"]
    Mac["macOS App"]
    Android["Android App"]
    iOS["iPhone & iPad App"]
    Agent["AI Agent (MCP)"]
  end

  subgraph Server["Pingset Server (:8850)"]
    API["FastAPI REST API<br/>/api/v1/*"]
    WS["WebSocket Hub<br/>/api/v1/ws"]
    MCP["Streamable HTTP MCP<br/>/mcp"]
    DB[("SQLite<br/>pingset.db")]
    Disk[("Local Disk<br/>media & stickers")]
  end

  Ollama["Local Ollama<br/>127.0.0.1:11434"]

  Web & Mac & Android & iOS -->|HTTP + pss_ token| API
  Web & Mac & Android & iOS -->|Realtime + WebRTC signaling| WS
  Web <-.->|Peer-to-peer WebRTC| Android
  Agent -->|Bearer psk_ key| MCP
  API & WS & MCP --> DB
  API --> Disk
  API -.->|Optional summarize| Ollama
```

1. **One server process.** FastAPI serves the landing page (`/`), the web app (`/app/`), health (`/api/v1/health`), REST endpoints (`/api/v1/*`), the WebSocket hub (`/api/v1/ws`), and Streamable HTTP MCP (`/mcp`) on port `8850`.
2. **State on disk.** Messages, accounts, call records, invite codes, and audit logs live in a single SQLite database (`pingset.db`); uploaded files and stickers live alongside it under `PINGSET_DATA`.
3. **Peer-to-peer calls.** Call state and SDP/ICE messages relay over `/api/v1/ws`; audio and video flow directly between participants over WebRTC.
4. **Optional local AI.** Chat summarization is disabled unless you set `PINGSET_OLLAMA_URL`. MCP agents authenticate with `psk_` keys and every write is logged so you can undo it.

## Security and privacy

- **Plain HTTP on a private network.** Pingset serves plain HTTP on port `8850` and is meant to run behind a private network such as **Tailscale** or **WireGuard**, not exposed to the open internet. Firewall port `8850` to your tailnet or LAN. If you need HTTPS (note that browsers require HTTPS or `localhost` for WebRTC camera and microphone access), put it behind `tailscale serve` or a TLS reverse proxy.
- **Password and token hashing.** Passwords are hashed with `scrypt`. Session tokens (`pss_`, 30-day sliding) and API keys (`psk_`, `read` or `full` scope) are stored only as SHA-256 hashes and shown once at creation.
- **Signed expiring media.** Uploaded files and attachments are served via HMAC-signed URLs with an expiration timestamp. Changing your password rotates the signing salt and immediately invalidates old media links and other sessions.
- **Upload checks.** Filenames are sanitized, uploads are capped at `PINGSET_MAX_UPLOAD_MB`, and SVG uploads are scrubbed of scripts and external links.
- **No cloud middlemen.** There is no telemetry, no analytics, and no Google or Apple push relay. The only default external address is a public STUN server (`stun:stun.l.google.com:19302`) for WebRTC NAT traversal, which you can override via `PINGSET_ICE_SERVERS`.

## Development

The web app (`pingset/web/`) and landing site (`site/`) are plain HTML, CSS, and ES modules with no build step.

### Server tests and local run

```bash
python3 -m venv .venv
```

```bash
.venv/bin/pip install -e ".[dev]"
```

```bash
.venv/bin/pytest -q
```

Run a throwaway demo server seeded with made-up people and chats on `127.0.0.1:8851` (sign in with `maya@example.com` / `demo-pass-123`; temp data is deleted on exit):

```bash
scripts/demo-server.sh
```

Or run the server locally against a custom data directory:

```bash
PINGSET_DATA=/tmp/pingset-data .venv/bin/pingset serve --port 8850
```

### Native clients

**Android** (JDK 21, Android SDK platform 36):

```bash
android/build.sh test
```

```bash
android/build.sh debug
```

```bash
android/build.sh release
```

Put your own signing key in `android/keystore/` before running `release` (never committed).

**iPhone & iPad** (macOS with Xcode and [xcodegen](https://github.com/yonaskolb/XcodeGen); put your Apple team ID in `ios/.team` or `PINGSET_TEAM`):

```bash
ios/build.sh test
```

```bash
ios/build.sh sim
```

```bash
ios/build.sh run
```

**macOS** (macOS 14+ with Xcode Swift toolchain):

```bash
./macos/build.sh
```

Outputs `macos/dist/Pingset.app` and `macos/dist/Pingset-mac.dmg`.

### Project layout

```text
pingset/
├── pingset/          # FastAPI server, SQLite store, WebSocket hub, MCP server, web app (/app/)
├── tests/            # Server API, auth, media, WebSocket, and MCP tests
├── server/           # Dockerfile, docker-compose.yml, .env.example
├── android/          # Native Kotlin + Jetpack Compose client (minSdk 29)
├── ios/              # Native SwiftUI universal iPhone + iPad client (iOS 18+)
├── macos/            # Native SwiftUI WKWebView Mac client (macOS 14+)
├── scripts/          # Throwaway demo server and seed script (demo-server.sh)
├── site/             # Static GitHub Pages landing site (no build step)
├── brand/            # Source SVG icon (brand/icon.svg)
├── docs/             # Native client spec (NATIVE-APPS.md) and README screenshots
└── CONTRACT.md       # Frozen /api/v1 REST, WebSocket, and MCP contract
```

Further documentation:

- [`CONTRACT.md`](CONTRACT.md) — frozen `/api/v1` REST, WebSocket, and MCP contract.
- [`docs/CHANGES.md`](docs/CHANGES.md) — shared time ranges, `changes`, 30-day tombstones, and alerts contract.
- [`docs/NATIVE-APPS.md`](docs/NATIVE-APPS.md) — native Android and iOS/iPad architecture, WebRTC interop rules, and debug test hooks.

## License

MIT — see [`LICENSE`](LICENSE).

Tailscale, WireGuard, Docker, Ollama, Android, Apple, iPhone, iPad, and macOS are trademarks of their respective owners. Pingset is an independent open-source project and is not affiliated with them.
