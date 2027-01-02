"""FastAPI application factory, REST API, WebSocket hub, and MCP mount for Pingset."""

from __future__ import annotations

import asyncio
import json
import mimetypes
from collections.abc import Callable
from contextlib import asynccontextmanager
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

import httpx
from fastapi import (
    Depends,
    FastAPI,
    File,
    Form,
    HTTPException,
    Query,
    Request,
    Response,
    UploadFile,
    WebSocket,
    WebSocketDisconnect,
)
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from pydantic import BaseModel, Field
from starlette.routing import Route

from pingset import __version__, access, people_routes, timewords
from pingset.accounts_here import HEADER, Accounts, Front, PingsetPeople, Reach, errors
from pingset.agents import AgentStore, card_fallback, mentions
from pingset.auth import (
    API_KEY_PREFIX,
    BOT_KEY_PREFIX,
    SESSION_PREFIX,
    generate_api_key,
    generate_invite_code,
    generate_session_token,
    hash_token,
    is_expired_iso,
    session_expiry_iso,
    sign_media_url,
    verify_media_signature,
)
from pingset.changes import BadCursor, Changes
from pingset.config import Settings, load_settings
from pingset.db import Actor, Database, iso_within, new_id, ts_to_utc_iso, utc_now, utc_now_iso
from pingset.bot_api import register_agent_routes
from pingset.bot_hub import EditCoalescer, RateLimiter, UpdateQueue
from pingset.feed import FeedStore
from pingset.gate import Gate
from pingset.mcp_server import build_mcp_server
from pingset.feed_api import register_feed_routes
from pingset.media import (
    MediaValidationError,
    resolve_media_path,
    store_media_bytes,
)
from pingset.notify import Notifier
from pingset.sso import Hooks, Look, Sso
from pingset.stickers import (
    create_sticker_pack,
    list_sticker_packs,
    seed_builtin_stickers,
    serialize_sticker,
)
from pingset.ws import ConnectionManager

SESSION_COOKIE_NAME = "pingset_session"
WEB_DIR = Path(__file__).resolve().parent / "web"


# ---------------------------------------------------------------------------
# Request Schemas
# ---------------------------------------------------------------------------


class RegisterRequest(BaseModel):
    email: str = Field(..., min_length=3, max_length=254)
    password: str = Field(..., min_length=6, max_length=256)
    display_name: str | None = Field(default=None, min_length=1, max_length=80)
    name: str = Field(default="", max_length=80)  # what the shared sign-in form calls it
    invite_code: str | None = None
    device: str = ""


class LoginRequest(BaseModel):
    email: str
    password: str
    device: str = ""


class UpdateProfileRequest(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=80)
    about: str | None = Field(default=None, max_length=300)
    status: str | None = Field(default=None, max_length=60)
    avatar_media_id: str | None = None
    settings: dict[str, Any] | None = None


class ChangePasswordRequest(BaseModel):
    current_password: str = ""  # may be left out while the account has none
    new_password: str = Field(..., min_length=6, max_length=256)


class CreateApiKeyRequest(BaseModel):
    name: str = Field(..., min_length=1, max_length=80)
    scope: str = Field(default="read", pattern="^(read|full)$")


class CreateInviteRequest(BaseModel):
    max_uses: int = Field(default=1, ge=1, le=1000)
    expires_hours: int | None = Field(default=None, ge=1, le=8760)


class AdminSettingsRequest(BaseModel):
    open_registration: bool | None = None


class DirectChatRequest(BaseModel):
    user_id: str


class GroupChatRequest(BaseModel):
    name: str = Field(..., min_length=1, max_length=100)
    description: str = Field(default="", max_length=500)
    member_ids: list[str] = Field(default_factory=list)


class UpdateChatRequest(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=100)
    description: str | None = Field(default=None, max_length=500)
    avatar_media_id: str | None = None
    disappearing_seconds: int | None = Field(default=None, ge=0, le=31536000)


class ChatPrefsRequest(BaseModel):
    pinned: bool | None = None
    muted: bool | None = None
    archived: bool | None = None
    mark_unread: bool | None = None


class AddMembersRequest(BaseModel):
    user_ids: list[str] = Field(..., min_length=1)


class UpdateMemberRoleRequest(BaseModel):
    role: str = Field(..., pattern="^(admin|member)$")


class SendMessageRequest(BaseModel):
    kind: str | None = None
    body: str = Field(default="", max_length=16000)
    media_id: str | None = None
    sticker_id: str | None = None
    reply_to_id: str | None = None
    forwarded_from_id: str | None = None


class EditMessageRequest(BaseModel):
    body: str = Field(..., min_length=1, max_length=16000)


class ReactionRequest(BaseModel):
    emoji: str = Field(..., min_length=1, max_length=32)


class PinMessageRequest(BaseModel):
    pinned: bool


class StarMessageRequest(BaseModel):
    starred: bool


class ReadChatRequest(BaseModel):
    up_to_message_id: str | None = None


class CreateStickerPackRequest(BaseModel):
    name: str = Field(..., min_length=1, max_length=80)


class CreateCallRequest(BaseModel):
    chat_id: str
    call_type: str = Field(default="voice", pattern="^(voice|video)$")


# ---------------------------------------------------------------------------
# Auth Principal
# ---------------------------------------------------------------------------


@dataclass(slots=True)
class AuthPrincipal:
    user: dict[str, Any]
    auth_type: str  # "session" | "api_key"
    session_id: str | None = None
    api_key_id: str | None = None
    api_key_name: str | None = None
    scope: str = "full"  # "read" | "full"


# ---------------------------------------------------------------------------
# Core Service Layer (shared by REST, WS, and MCP)
# ---------------------------------------------------------------------------


class PingsetService:
    """Core domain service shared across REST endpoints, WebSocket hub, and MCP tools."""

    def __init__(self, settings: Settings, db: Database, ws: ConnectionManager) -> None:
        self.settings = settings
        self.db = db
        self.ws = ws
        self.tz = timewords.zone(settings.tz)
        self.agents = AgentStore(db)
        self.people = PingsetPeople(db, settings.media_dir)
        self.people.on_change = self.rights_changed
        self.people.leaving = self.hang_up
        self.accounts = Accounts(db, self.people, self.agents, self.registration_open)
        self.reach = Reach(db, self.people, self.agents)
        self.loop: asyncio.AbstractEventLoop | None = None
        self.updates = UpdateQueue(db)
        self.bot_sends = RateLimiter(limit=60, window=60.0)
        self.edits = EditCoalescer(interval=0.5)
        self.feed = FeedStore(db)
        self.notifier = Notifier(
            app="pingset",
            db_path=settings.db_path,
            url=settings.notify_url,
            key=settings.notify_key,
            tz=settings.tz,
        )
        self.changes = Changes(db=db, tz=settings.tz, notifier=self.notifier)

    # -- Auth & Tokens --

    def registration_open(self) -> bool:
        return self.settings.registration != "closed" and self.db.get_open_registration(self.settings.open_registration)

    def user_out(self, user_id: str) -> dict[str, Any]:
        """A person's own account: what it always had, and what they may do here.

        `status` is the line they show others, as the installed apps read it. Only for somebody who still waits for an
        admin does it say so instead: nobody sees them yet.
        """
        row = self.db.get_user_by_id(user_id)
        out = self.serialize_user(row, viewer_media_salt=row["media_salt"], viewer_id=user_id, include_settings=True)
        facts = self.people.facts(dict(row))
        status = facts.pop("status")
        return out | {"name": row["display_name"]} | facts | ({} if status == "active" else {"status": status})

    # -- When somebody's rights change --

    def rights_changed(self, user_id: str) -> None:
        """Their live connection ends in gate.py; this ends their calls when they may not chat any more."""
        if not self.reach.can(user_id, "chat"):
            self.hang_up(user_id)

    def hang_up(self, user_id: str) -> None:
        """Takes somebody out of every open call, also one that still rings at them, and tells the others, whose apps then
        drop the connection to them.

        Sound and pictures go from device to device, so without this a call would outlive the account.
        """
        told: list[tuple[str, dict[str, Any]]] = []
        with self.db.tx():
            rows = self.db.fetchall(
                "SELECT c.*, h.type AS chat_type FROM calls c JOIN chats h ON h.id = c.chat_id WHERE c.status IN ('ringing', 'active') "
                "AND (EXISTS (SELECT 1 FROM json_each(c.participants_json) WHERE value = ?) "
                "OR (h.type = 'direct' AND EXISTS (SELECT 1 FROM chat_members m WHERE m.chat_id = h.id AND m.user_id = ?)))",
                (user_id, user_id),
            )
            for c in rows:
                left = [p for p in json.loads(c["participants_json"]) if p != user_id]
                if c["chat_type"] == "group" and left:
                    self.db.execute("UPDATE calls SET participants_json = ? WHERE id = ?", (json.dumps(left), c["id"]))
                else:
                    now_ts = utc_now().timestamp()
                    status = "ended" if c["answered_at"] else "missed"
                    self.db.execute("UPDATE calls SET status = ?, ended_at = ? WHERE id = ?", (status, ts_to_utc_iso(now_ts), c["id"]))
                    self.changes.record(
                        f"call.{status}",
                        object=f"call:{c['id']}",
                        title=self.changes.chat_title(c["chat_id"]),
                        summary=f"{status.capitalize()} {c['call_type']} call",
                        chat_id=c["chat_id"],
                        fetch={"tool": "list_calls", "args": {}},
                        at=now_ts,
                    )
                updated = self.db.fetchone("SELECT * FROM calls WHERE id = ?", (c["id"],))
                for mid in self.get_chat_member_ids(c["chat_id"]):
                    if self.ws.is_online(mid):
                        told.append((mid, {"type": "call.update", "call": self.serialize_call(updated, mid)}))
        if told and self.loop is not None and self.loop.is_running():
            asyncio.run_coroutine_threadsafe(self._tell(told), self.loop)

    async def _tell(self, told: list[tuple[str, dict[str, Any]]]) -> None:
        for user_id, event in told:
            await self.ws.send_to_user(user_id, event)

    def create_session(self, user_id: str, device: str = "") -> str:
        token = generate_session_token()
        now = utc_now_iso()
        self.db.execute(
            """
            INSERT INTO sessions(id, user_id, token_hash, prefix, expires_at, created_at, last_used_at, device)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                new_id("ses_"),
                user_id,
                hash_token(token),
                SESSION_PREFIX,
                session_expiry_iso(),
                now,
                now,
                device.strip()[:200],
            ),
        )
        return token

    def authenticate_session(self, token: str) -> AuthPrincipal | None:
        if not token or not token.startswith(SESSION_PREFIX):
            return None
        row = self.db.fetchone(
            "SELECT * FROM sessions WHERE token_hash = ?",
            (hash_token(token),),
        )
        if not row:
            return None
        if is_expired_iso(row["expires_at"]):
            self.db.execute("DELETE FROM sessions WHERE id = ?", (row["id"],))
            return None
        user_row = self.db.get_user_by_id(row["user_id"])
        if not user_row or self.people.blocked(dict(user_row)):
            return None
        self.accounts.seen(user_row["id"])
        now = utc_now_iso()
        self.db.execute(
            "UPDATE sessions SET expires_at = ?, last_used_at = ? WHERE id = ?",
            (session_expiry_iso(), now, row["id"]),
        )
        return AuthPrincipal(
            user=dict(user_row),
            auth_type="session",
            session_id=row["id"],
            scope="full",
        )

    def authenticate_api_key(self, token: str) -> dict[str, Any] | None:
        if not token or not token.startswith(API_KEY_PREFIX):
            return None
        row = self.db.fetchone(
            "SELECT * FROM api_keys WHERE token_hash = ? AND revoked_at IS NULL",
            (hash_token(token),),
        )
        if not row:
            return None
        user_row = self.db.get_user_by_id(row["user_id"])
        if not user_row or self.people.blocked(dict(user_row)):
            return None
        self.db.execute(
            "UPDATE api_keys SET last_used_at = ? WHERE id = ?",
            (utc_now_iso(), row["id"]),
        )
        info = dict(row)
        info["user"] = dict(user_row)
        return info

    def authenticate_token(self, token: str) -> AuthPrincipal | None:
        if not token:
            return None
        if token.startswith(SESSION_PREFIX):
            return self.authenticate_session(token)
        if token.startswith(API_KEY_PREFIX):
            key_info = self.authenticate_api_key(token)
            if not key_info:
                return None
            return AuthPrincipal(
                user=key_info["user"],
                auth_type="api_key",
                api_key_id=key_info["id"],
                api_key_name=key_info["name"],
                scope=key_info["scope"],
            )
        return None

    # -- Serialization Helpers --

    def _avatar_url(
        self,
        avatar_media_id: str | None,
        *,
        viewer_media_salt: str,
        viewer_id: str,
    ) -> str | None:
        if not avatar_media_id:
            return None
        return sign_media_url(
            avatar_media_id,
            self.settings.secret_key,
            viewer_media_salt,
            uid=viewer_id,
        )

    def serialize_user(
        self,
        user_row: Any,
        *,
        viewer_media_salt: str,
        viewer_id: str,
        include_settings: bool = False,
        is_blocked: bool | None = None,
        knows: Callable[[str], bool] | None = None,
    ) -> dict[str, Any]:
        """`knows` says whose email address the viewer may see; lists ask `reach.knows` once and pass it on."""
        uid = user_row["id"]
        kind = user_row["kind"]
        if knows is None:
            knows = self.reach.knows(viewer_id) if uid != viewer_id else lambda _other: True
        data: dict[str, Any] = {
            "id": uid,
            "email": user_row["email"] if kind == "person" and knows(uid) else "",
            "display_name": user_row["display_name"],
            "role": user_row["role"],
            "about": user_row["about"] or "",
            "status": user_row["status"] or "available",
            "avatar_url": self._avatar_url(
                user_row["avatar_media_id"],
                viewer_media_salt=viewer_media_salt,
                viewer_id=viewer_id,
            ),
            "online": self.ws.is_online(uid),
            "last_seen": user_row["last_seen"],
            "created_at": user_row["created_at"],
            "kind": kind,
        }
        updated_at = user_row["updated_at"] or user_row["created_at"]
        if kind == "agent":
            agent_row = self.agents.get(uid)
            if agent_row is not None:
                data["agent"] = self.agents.public(agent_row, viewer_id)
                if agent_row["updated_at"] and (not updated_at or agent_row["updated_at"] > updated_at):
                    updated_at = agent_row["updated_at"]
        data["updated_at"] = updated_at
        if include_settings:
            try:
                data["settings"] = json.loads(user_row["settings_json"] or "{}")
            except json.JSONDecodeError:
                data["settings"] = {}
        if is_blocked is not None:
            data["is_blocked"] = is_blocked
        return data

    def serialize_media(
        self,
        media_row: Any,
        *,
        viewer_media_salt: str,
        viewer_id: str,
    ) -> dict[str, Any]:
        mid = media_row["id"]
        return {
            "id": mid,
            "filename": media_row["filename"],
            "mime_type": media_row["mime_type"],
            "category": media_row["category"],
            "size_bytes": int(media_row["size_bytes"]),
            "width": media_row["width"],
            "height": media_row["height"],
            "duration_ms": media_row["duration_ms"],
            "url": sign_media_url(
                mid,
                self.settings.secret_key,
                viewer_media_salt,
                uid=viewer_id,
                download=False,
            ),
            "download_url": sign_media_url(
                mid,
                self.settings.secret_key,
                viewer_media_salt,
                uid=viewer_id,
                download=True,
            ),
            "created_at": media_row["created_at"],
        }

    def get_chat_member_ids(self, chat_id: str) -> list[str]:
        rows = self.db.fetchall(
            "SELECT user_id FROM chat_members WHERE chat_id = ?",
            (chat_id,),
        )
        return [r["user_id"] for r in rows]

    def require_chat_member(self, chat_id: str, user_id: str) -> dict[str, Any]:
        row = self.db.fetchone(
            "SELECT * FROM chat_members WHERE chat_id = ? AND user_id = ?",
            (chat_id, user_id),
        )
        if not row:
            raise HTTPException(status_code=404, detail="Chat not found")
        return dict(row)

    def _is_blocked_between(self, user_a: str, user_b: str) -> bool:
        row = self.db.fetchone(
            """
            SELECT 1 FROM blocks
            WHERE (blocker_id = ? AND blocked_id = ?)
               OR (blocker_id = ? AND blocked_id = ?)
            LIMIT 1
            """,
            (user_a, user_b, user_b, user_a),
        )
        return row is not None

    def list_users(
        self,
        viewer_id: str,
        q: str | None = None,
        *,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
        everybody: bool = False,
    ) -> list[dict[str, Any]]:
        """Whom the viewer may find; with `everybody` (for admins) also who waits or is switched off."""
        r_clauses, r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="created_at",
            updated="COALESCE(updated_at, created_at)",
        )
        viewer = self.db.get_user_by_id(viewer_id)
        if not viewer:
            return []
        blocked_rows = self.db.fetchall(
            "SELECT blocked_id FROM blocks WHERE blocker_id = ?",
            (viewer_id,),
        )
        blocked_ids = {r["blocked_id"] for r in blocked_rows}

        clauses: list[str] = list(r_clauses)
        params: list[Any] = list(r_params)
        if q and q.strip():
            like = f"%{q.strip()}%"
            clauses.append("(display_name LIKE ? COLLATE NOCASE OR email LIKE ? COLLATE NOCASE)")
            params.extend([like, like])

        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        rows = self.db.fetchall(
            f"SELECT * FROM users {where_sql} ORDER BY display_name COLLATE NOCASE ASC",
            tuple(params),
        )
        agent_ids = self.agents.visible_ids(viewer_id)
        findable, knows = self.reach.findable(viewer_id), self.reach.knows(viewer_id)
        return [
            self.serialize_user(
                r,
                viewer_media_salt=viewer["media_salt"],
                viewer_id=viewer_id,
                is_blocked=r["id"] in blocked_ids,
                knows=knows,
            )
            for r in rows
            if (r["id"] in agent_ids if r["kind"] == "agent" else everybody or findable(r["id"]))
        ]

    def serialize_message(self, msg_row: Any, viewer_id: str) -> dict[str, Any]:
        viewer = self.db.get_user_by_id(viewer_id)
        viewer_salt = viewer["media_salt"] if viewer else ""

        sender_name = "System"
        sender_avatar_url = None
        if msg_row["sender_id"]:
            sender = self.db.get_user_by_id(msg_row["sender_id"])
            if sender:
                sender_name = sender["display_name"]
                sender_avatar_url = self._avatar_url(
                    sender["avatar_media_id"],
                    viewer_media_salt=viewer_salt,
                    viewer_id=viewer_id,
                )

        deleted_for_all = bool(msg_row["deleted_for_all"])
        media_ref = None
        sticker_ref = None
        body = "" if deleted_for_all else (msg_row["body"] or "")

        if not deleted_for_all and msg_row["media_id"]:
            mrow = self.db.fetchone("SELECT * FROM media WHERE id = ?", (msg_row["media_id"],))
            if mrow:
                media_ref = self.serialize_media(
                    mrow,
                    viewer_media_salt=viewer_salt,
                    viewer_id=viewer_id,
                )

        if not deleted_for_all and msg_row["sticker_id"]:
            srow = self.db.fetchone("SELECT * FROM stickers WHERE id = ?", (msg_row["sticker_id"],))
            if srow:
                sticker_ref = serialize_sticker(
                    srow,
                    secret_key=self.settings.secret_key,
                    viewer_media_salt=viewer_salt,
                    viewer_id=viewer_id,
                )

        reply_to = None
        if msg_row["reply_to_id"]:
            rrow = self.db.fetchone("SELECT * FROM messages WHERE id = ?", (msg_row["reply_to_id"],))
            if rrow:
                r_sender = self.db.get_user_by_id(rrow["sender_id"]) if rrow["sender_id"] else None
                reply_to = {
                    "id": rrow["id"],
                    "sender_name": r_sender["display_name"] if r_sender else "System",
                    "kind": rrow["kind"],
                    "body": "" if rrow["deleted_for_all"] else (rrow["body"] or ""),
                }

        rx_rows = self.db.fetchall(
            "SELECT emoji, user_id FROM message_reactions WHERE message_id = ? ORDER BY created_at ASC",
            (msg_row["id"],),
        )
        rx_map: dict[str, list[str]] = {}
        for rx in rx_rows:
            rx_map.setdefault(rx["emoji"], []).append(rx["user_id"])
        reactions = [{"emoji": emoji, "user_ids": uids} for emoji, uids in rx_map.items()]

        star_row = self.db.fetchone(
            "SELECT 1 FROM message_stars WHERE message_id = ? AND user_id = ?",
            (msg_row["id"], viewer_id),
        )

        # Compute delivery/read status
        status = "sent"
        other_members = self.db.fetchall(
            "SELECT user_id, last_read_message_id FROM chat_members WHERE chat_id = ? AND user_id != ?",
            (msg_row["chat_id"], msg_row["sender_id"] or ""),
        )
        if other_members:
            any_read = False
            any_online = False
            for om in other_members:
                if self.ws.is_online(om["user_id"]):
                    any_online = True
                if om["last_read_message_id"]:
                    lr = self.db.fetchone(
                        "SELECT created_at FROM messages WHERE id = ?",
                        (om["last_read_message_id"],),
                    )
                    if lr and lr["created_at"] >= msg_row["created_at"]:
                        any_read = True
                        break
            if any_read:
                status = "read"
            elif any_online:
                status = "delivered"

        return {
            "id": msg_row["id"],
            "chat_id": msg_row["chat_id"],
            "sender_id": msg_row["sender_id"],
            "sender_name": sender_name,
            "sender_avatar_url": sender_avatar_url,
            "kind": msg_row["kind"],
            "body": body,
            "media": media_ref,
            "sticker": sticker_ref,
            "reply_to": reply_to,
            "forwarded": bool(msg_row["forwarded"]),
            "reactions": reactions,
            "pinned": bool(msg_row["pinned"]),
            "starred": star_row is not None,
            "edited_at": msg_row["edited_at"],
            "deleted_for_all": deleted_for_all,
            "status": status,
            "expires_at": msg_row["expires_at"],
            "created_at": msg_row["created_at"],
            "updated_at": msg_row["edited_at"] or msg_row["created_at"],
            "card": json.loads(msg_row["card_json"]) if msg_row["card_json"] and not deleted_for_all else None,
            "note": bool(msg_row["note"]),
        }

    def serialize_chat(self, chat_id: str, viewer_id: str) -> dict[str, Any]:
        chat_row = self.db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if not chat_row:
            raise HTTPException(status_code=404, detail="Chat not found")
        membership = self.require_chat_member(chat_id, viewer_id)
        viewer = self.db.get_user_by_id(viewer_id)
        viewer_salt = viewer["media_salt"] if viewer else ""

        member_rows = self.db.fetchall(
            """
            SELECT cm.user_id, cm.role, u.display_name, u.email, u.avatar_media_id, u.last_seen, u.kind
            FROM chat_members cm
            JOIN users u ON u.id = cm.user_id
            WHERE cm.chat_id = ?
            ORDER BY cm.joined_at ASC
            """,
            (chat_id,),
        )
        knows = self.reach.knows(viewer_id)
        members = [
            {
                "user_id": m["user_id"],
                "display_name": m["display_name"],
                "email": m["email"] if m["kind"] == "person" and knows(m["user_id"]) else "",
                "avatar_url": self._avatar_url(
                    m["avatar_media_id"],
                    viewer_media_salt=viewer_salt,
                    viewer_id=viewer_id,
                ),
                "role": m["role"],
                "online": self.ws.is_online(m["user_id"]),
                "last_seen": m["last_seen"],
                "kind": m["kind"],
            }
            for m in member_rows
        ]

        chat_name = chat_row["name"] or ""
        avatar_url = self._avatar_url(
            chat_row["avatar_media_id"],
            viewer_media_salt=viewer_salt,
            viewer_id=viewer_id,
        )
        if chat_row["type"] == "direct":
            other = next((m for m in members if m["user_id"] != viewer_id), None)
            if other:
                if not chat_name:
                    chat_name = other["display_name"]
                if not avatar_url:
                    avatar_url = other["avatar_url"]
            elif not chat_name and members:
                chat_name = members[0]["display_name"]

        now_iso = utc_now_iso()
        cleared_before = membership.get("cleared_before") or ""

        # Last visible message
        last_msg_row = self.db.fetchone(
            """
            SELECT m.* FROM messages m
            WHERE m.chat_id = ?
              AND (m.expires_at IS NULL OR m.expires_at > ?)
              AND (? = '' OR m.created_at > ?)
              AND NOT EXISTS (
                  SELECT 1 FROM message_deletions md
                  WHERE md.message_id = m.id AND md.user_id = ?
              )
            ORDER BY m.created_at DESC, m.rowid DESC
            LIMIT 1
            """,
            (chat_id, now_iso, cleared_before, cleared_before, viewer_id),
        )
        last_message = self.serialize_message(last_msg_row, viewer_id) if last_msg_row else None

        # Unread count
        last_read_ts = ""
        if membership.get("last_read_message_id"):
            lr = self.db.fetchone(
                "SELECT created_at FROM messages WHERE id = ?",
                (membership["last_read_message_id"],),
            )
            if lr:
                last_read_ts = lr["created_at"]
        cutoff = max(cleared_before, last_read_ts)

        # For an agent only messages from people it serves count as unread.
        agent_row = self.agents.get(viewer_id)
        senders = json.dumps(sorted(self.agents.allowed_ids(agent_row))) if agent_row else ""
        unread_row = self.db.fetchone(
            """
            SELECT COUNT(*) AS cnt FROM messages m
            WHERE m.chat_id = ?
              AND m.sender_id != ?
              AND m.deleted_for_all = 0
              AND (m.expires_at IS NULL OR m.expires_at > ?)
              AND (? = '' OR m.created_at > ?)
              AND (? = '' OR m.sender_id IN (SELECT value FROM json_each(?)))
              AND NOT EXISTS (
                  SELECT 1 FROM message_deletions md
                  WHERE md.message_id = m.id AND md.user_id = ?
              )
            """,
            (chat_id, viewer_id, now_iso, cutoff, cutoff, senders, senders or "[]", viewer_id),
        )
        unread_count = int(unread_row["cnt"]) if unread_row else 0
        if membership.get("mark_unread") and unread_count == 0:
            unread_count = 1

        return {
            "id": chat_row["id"],
            "type": chat_row["type"],
            "name": chat_name,
            "description": chat_row["description"] or "",
            "avatar_url": avatar_url,
            "pinned": bool(membership["pinned"]),
            "muted": bool(membership["muted"]),
            "archived": bool(membership["archived"]),
            "disappearing_seconds": int(chat_row["disappearing_seconds"] or 0),
            "unread_count": unread_count,
            "last_message": last_message,
            "members": members,
            "created_at": chat_row["created_at"],
            "updated_at": chat_row["updated_at"],
        }

    def list_chats(
        self,
        viewer_id: str,
        *,
        archived: bool = False,
        q: str | None = None,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
    ) -> list[dict[str, Any]]:
        r_clauses, r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="c.created_at",
            updated="c.updated_at",
        )
        clauses = ["cm.user_id = ?", "cm.archived = ?"] + r_clauses
        params: list[Any] = [viewer_id, 1 if archived else 0, *r_params]
        rows = self.db.fetchall(
            f"""
            SELECT c.id FROM chats c
            JOIN chat_members cm ON cm.chat_id = c.id
            WHERE {' AND '.join(clauses)}
            ORDER BY cm.pinned DESC, c.updated_at DESC
            """,
            tuple(params),
        )
        chats = [self.serialize_chat(r["id"], viewer_id) for r in rows]
        if q and q.strip():
            needle = q.strip().lower()
            chats = [
                c
                for c in chats
                if needle in c["name"].lower()
                or needle in c["description"].lower()
                or any(needle in m["display_name"].lower() or needle in m["email"].lower() for m in c["members"])
            ]
        return chats

    def list_messages(
        self,
        viewer_id: str,
        chat_id: str,
        *,
        before_id: str | None = None,
        limit: int = 50,
        q: str | None = None,
        starred: bool = False,
        pinned: bool = False,
        kind: str | None = None,
        sender_ids: set[str] | None = None,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
    ) -> tuple[list[dict[str, Any]], bool]:
        r_clauses, r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="m.created_at",
            updated="COALESCE(m.edited_at, m.created_at)",
        )
        membership = self.require_chat_member(chat_id, viewer_id)
        now_iso = utc_now_iso()
        cleared_before = membership.get("cleared_before") or ""
        clamped = max(1, min(100, int(limit)))

        clauses = [
            "m.chat_id = ?",
            "(m.expires_at IS NULL OR m.expires_at > ?)",
            "NOT EXISTS (SELECT 1 FROM message_deletions md WHERE md.message_id = m.id AND md.user_id = ?)",
            *r_clauses,
        ]
        params: list[Any] = [chat_id, now_iso, viewer_id, *r_params]

        if cleared_before:
            clauses.append("m.created_at > ?")
            params.append(cleared_before)

        if before_id:
            brow = self.db.fetchone("SELECT created_at, rowid FROM messages WHERE id = ?", (before_id,))
            if brow:
                clauses.append("(m.created_at < ? OR (m.created_at = ? AND m.rowid < ?))")
                params.extend([brow["created_at"], brow["created_at"], brow["rowid"]])

        if q and q.strip():
            clauses.append("m.body LIKE ? COLLATE NOCASE AND m.deleted_for_all = 0")
            params.append(f"%{q.strip()}%")

        if starred:
            clauses.append(
                "EXISTS (SELECT 1 FROM message_stars ms WHERE ms.message_id = m.id AND ms.user_id = ?)"
            )
            params.append(viewer_id)

        if pinned:
            clauses.append("m.pinned = 1")

        if kind:
            clauses.append("m.kind = ?")
            params.append(kind)

        if sender_ids is not None:
            clauses.append("(m.sender_id IS NULL OR m.sender_id IN (SELECT value FROM json_each(?)))")
            params.append(json.dumps(sorted(sender_ids)))

        sql = f"""
            SELECT m.* FROM messages m
            WHERE {' AND '.join(clauses)}
            ORDER BY m.created_at DESC, m.rowid DESC
            LIMIT ?
        """
        params.append(clamped + 1)
        rows = self.db.fetchall(sql, tuple(params))
        has_more = len(rows) > clamped
        rows = rows[:clamped]
        rows.reverse()  # chronological order
        return [self.serialize_message(r, viewer_id) for r in rows], has_more

    async def send_message(
        self,
        *,
        user_id: str,
        chat_id: str,
        kind: str | None = None,
        body: str = "",
        media_id: str | None = None,
        sticker_id: str | None = None,
        reply_to_id: str | None = None,
        forwarded_from_id: str | None = None,
        via: str = "web",
        actor: str | None = None,
        card: dict[str, Any] | None = None,
        note: bool = False,
    ) -> dict[str, Any]:
        self.require_chat_member(chat_id, user_id)
        chat_row = self.db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if not chat_row:
            raise HTTPException(status_code=404, detail="Chat not found")

        member_ids = self.get_chat_member_ids(chat_id)
        if chat_row["type"] == "direct":
            for mid in member_ids:
                if mid != user_id and self._is_blocked_between(user_id, mid):
                    raise HTTPException(status_code=403, detail="Cannot message a blocked user")
        self.reach.need_write(user_id, chat_id)

        forwarded = 0
        if forwarded_from_id:
            src = self.db.fetchone("SELECT * FROM messages WHERE id = ?", (forwarded_from_id,))
            if not src or src["deleted_for_all"]:
                raise HTTPException(status_code=404, detail="Source message not found")
            self.require_chat_member(src["chat_id"], user_id)
            forwarded = 1
            if not body:
                body = src["body"] or ""
            if not media_id:
                media_id = src["media_id"]
            if not sticker_id:
                sticker_id = src["sticker_id"]
            if not kind:
                kind = src["kind"]

        resolved_kind = kind
        if sticker_id:
            if not self.reach.has_sticker(user_id, sticker_id):
                raise HTTPException(status_code=404, detail="Sticker not found")
            resolved_kind = "sticker"
        elif media_id:
            mrow = self.db.fetchone("SELECT * FROM media WHERE id = ?", (media_id,))
            if not mrow or not self.reach.has_media(user_id, media_id):
                raise HTTPException(status_code=404, detail="Media not found")
            if not resolved_kind:
                cat = mrow["category"]
                resolved_kind = cat if cat in {"image", "video", "audio", "pdf", "file", "sticker"} else "file"
        else:
            resolved_kind = resolved_kind or "text"

        if card is not None:
            resolved_kind = "text"
            body = card_fallback(card)
        if resolved_kind == "text" and not body.strip():
            raise HTTPException(status_code=400, detail="Message body cannot be empty")

        if reply_to_id:
            rrow = self.db.fetchone(
                "SELECT id FROM messages WHERE id = ? AND chat_id = ?",
                (reply_to_id, chat_id),
            )
            if not rrow:
                raise HTTPException(status_code=404, detail="Reply target not found in chat")

        now = utc_now()
        now_iso = now.strftime("%Y-%m-%dT%H:%M:%S.%fZ")
        expires_at = None
        disappearing = int(chat_row["disappearing_seconds"] or 0)
        if disappearing > 0:
            expires_at = (now + timedelta(seconds=disappearing)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")

        msg_id = new_id("msg_")
        with self.db.connect() as conn:
            conn.execute(
                """
                INSERT INTO messages(
                    id, chat_id, sender_id, kind, body, media_id, sticker_id,
                    reply_to_id, forwarded, pinned, edited_at, deleted_for_all, expires_at, created_at,
                    card_json, note
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, NULL, 0, ?, ?, ?, ?)
                """,
                (
                    msg_id,
                    chat_id,
                    user_id,
                    resolved_kind,
                    body,
                    media_id,
                    sticker_id,
                    reply_to_id,
                    forwarded,
                    expires_at,
                    now_iso,
                    json.dumps(card) if card is not None else None,
                    1 if note else 0,
                ),
            )
            conn.execute("UPDATE chats SET updated_at = ? WHERE id = ?", (now_iso, chat_id))
            conn.execute(
                "UPDATE chat_members SET mark_unread = 0, last_read_message_id = ? WHERE chat_id = ? AND user_id = ?",
                (msg_id, chat_id, user_id),
            )

        if via in {"mcp", "api_key"}:
            preview = body[:80] if body else f"[{resolved_kind}]"
            try:
                chat_label = self.serialize_chat(chat_id, user_id)["name"] or chat_id
            except HTTPException:
                chat_label = chat_id
            self.db.log_activity(
                user_id=user_id,
                actor=actor or via,
                via=via,
                action="send_message",
                target_type="message",
                target_id=msg_id,
                summary=f"Sent message in {chat_label}: {preview}",
                undo_payload={"message_id": msg_id, "chat_id": chat_id},
                undoable=True,
            )

        msg_row = self.db.fetchone("SELECT * FROM messages WHERE id = ?", (msg_id,))
        sender_serialized = self.serialize_message(msg_row, user_id)

        # Broadcast personalized message.new to each connected chat member
        for member_id in member_ids:
            if self.ws.is_online(member_id):
                member_msg = (
                    sender_serialized
                    if member_id == user_id
                    else self.serialize_message(msg_row, member_id)
                )
                await self.ws.send_to_user(member_id, {"type": "message.new", "message": member_msg})

        self.deliver_to_agents(msg_row, chat_row["type"])
        self.feed.on_message(msg_row)
        return sender_serialized

    # -- Agents --

    def deliver_to_agents(self, msg_row: Any, chat_type: str) -> None:
        """Queue a `message` update for each agent in the chat that should see this message."""
        sender_id = msg_row["sender_id"]
        for agent in self.agents.in_chat(msg_row["chat_id"]):
            if agent["user_id"] == sender_id or sender_id not in self.agents.allowed_ids(agent):
                continue
            if not self.reach.can(agent["user_id"], "chat"):  # its owner may not use agents any more
                continue
            if chat_type == "group" and not mentions(msg_row["body"], agent["display_name"]):
                continue
            self.updates.push(
                agent["user_id"],
                "message",
                {"chat_id": msg_row["chat_id"], "message": self.serialize_message(msg_row, agent["user_id"])},
            )

    def announce_chat_to_agents(self, chat_id: str, user_ids: set[str]) -> None:
        """Queue a `chat` update for each agent among `user_ids` that was just added to the chat."""
        for uid in user_ids:
            if self.agents.active(uid) is not None:
                self.updates.push(uid, "chat", {"chat": self.serialize_chat(chat_id, uid)})

    def check_agents_addable(self, user_ids: set[str], adder_id: str) -> None:
        for uid in user_ids:
            agent = self.agents.get(uid)
            if agent is None:
                continue
            if agent["disabled_at"]:
                raise HTTPException(status_code=404, detail="Agent not found")
            if agent["owner_id"] != adder_id:
                raise HTTPException(status_code=403, detail="Only the agent's owner can add it to a group")

    async def broadcast_message_update(self, message_id: str) -> None:
        row = self.db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if row is None:
            return
        for mid in self.get_chat_member_ids(row["chat_id"]):
            if self.ws.is_online(mid):
                await self.ws.send_to_user(
                    mid, {"type": "message.update", "message": self.serialize_message(row, mid)}
                )

    def save_upload(
        self,
        *,
        uploader_id: str,
        raw: bytes,
        filename: str | None,
        content_type: str | None,
        chat_id: str | None,
        category: str | None,
        duration_ms: int | None,
    ) -> dict[str, Any]:
        if chat_id:
            self.require_chat_member(chat_id, uploader_id)
        try:
            stored = store_media_bytes(
                data=raw,
                filename=filename,
                declared_content_type=content_type,
                requested_category=category,
                media_dir=self.settings.media_dir,
                max_upload_bytes=self.settings.max_upload_bytes,
                duration_ms=duration_ms,
            )
        except MediaValidationError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

        self.db.execute(
            """
            INSERT INTO media(
                id, uploader_id, chat_id, filename, stored_name, mime_type,
                category, size_bytes, width, height, duration_ms, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                stored.media_id,
                uploader_id,
                chat_id,
                stored.filename,
                stored.stored_name,
                stored.mime_type,
                stored.category,
                stored.size_bytes,
                stored.width,
                stored.height,
                stored.duration_ms,
                utc_now_iso(),
            ),
        )
        mrow = self.db.fetchone("SELECT * FROM media WHERE id = ?", (stored.media_id,))
        uploader = self.db.get_user_by_id(uploader_id)
        return self.serialize_media(mrow, viewer_media_salt=uploader["media_salt"], viewer_id=uploader_id)

    def search(
        self,
        viewer_id: str,
        *,
        query: str,
        kind: str | None = None,
        chat_id: str | None = None,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
    ) -> dict[str, Any]:
        msg_r_clauses, msg_r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="m.created_at",
            updated="COALESCE(m.edited_at, m.created_at)",
        )
        file_r_clauses, file_r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="med.created_at",
            updated="med.created_at",
        )
        q = query.strip()
        if not q:
            return {"messages": [], "chats": [], "files": []}

        viewer = self.db.get_user_by_id(viewer_id)
        viewer_salt = viewer["media_salt"] if viewer else ""
        now_iso = utc_now_iso()
        like = f"%{q}%"

        clauses = [
            "cm.user_id = ?",
            "m.deleted_for_all = 0",
            "(m.expires_at IS NULL OR m.expires_at > ?)",
            "(cm.cleared_before IS NULL OR m.created_at > cm.cleared_before)",
            "NOT EXISTS (SELECT 1 FROM message_deletions md WHERE md.message_id = m.id AND md.user_id = ?)",
            "m.body LIKE ? COLLATE NOCASE",
            *msg_r_clauses,
        ]
        params: list[Any] = [viewer_id, now_iso, viewer_id, like, *msg_r_params]
        if kind:
            clauses.append("m.kind = ?")
            params.append(kind)
        if chat_id:
            clauses.append("m.chat_id = ?")
            params.append(chat_id)

        msg_rows = self.db.fetchall(
            f"""
            SELECT m.* FROM messages m
            JOIN chat_members cm ON cm.chat_id = m.chat_id
            WHERE {' AND '.join(clauses)}
            ORDER BY m.created_at DESC
            LIMIT 50
            """,
            tuple(params),
        )
        messages = [self.serialize_message(r, viewer_id) for r in msg_rows]

        chats = self.list_chats(viewer_id, archived=False, q=q, start=start, end=end, by=by)

        file_clauses = [
            "med.filename LIKE ? COLLATE NOCASE",
            "(med.uploader_id = ? OR EXISTS (SELECT 1 FROM chat_members cm WHERE cm.chat_id = med.chat_id AND cm.user_id = ?))",
            *file_r_clauses,
        ]
        file_params: list[Any] = [like, viewer_id, viewer_id, *file_r_params]
        if chat_id:
            file_clauses.append("med.chat_id = ?")
            file_params.append(chat_id)
        if kind and kind in {"image", "video", "audio", "pdf", "file", "sticker"}:
            file_clauses.append("med.category = ?")
            file_params.append(kind)

        file_rows = self.db.fetchall(
            f"""
            SELECT med.* FROM media med
            WHERE {' AND '.join(file_clauses)}
            ORDER BY med.created_at DESC
            LIMIT 50
            """,
            tuple(file_params),
        )
        files = [
            self.serialize_media(r, viewer_media_salt=viewer_salt, viewer_id=viewer_id)
            for r in file_rows
        ]
        return {"messages": messages, "chats": chats, "files": files}

    def get_storage_stats(self, viewer_id: str) -> dict[str, Any]:
        viewer = self.db.get_user_by_id(viewer_id)
        viewer_salt = viewer["media_salt"] if viewer else ""

        rows = self.db.fetchall(
            """
            SELECT med.* FROM media med
            WHERE med.uploader_id = ?
               OR EXISTS (
                   SELECT 1 FROM chat_members cm
                   WHERE cm.chat_id = med.chat_id AND cm.user_id = ?
               )
            """,
            (viewer_id, viewer_id),
        )
        by_category = {
            "image": 0,
            "video": 0,
            "audio": 0,
            "pdf": 0,
            "file": 0,
            "sticker": 0,
        }
        total_bytes = 0
        chat_agg: dict[str, dict[str, Any]] = {}

        for r in rows:
            size = int(r["size_bytes"] or 0)
            total_bytes += size
            cat = r["category"] if r["category"] in by_category else "file"
            by_category[cat] += size
            cid = r["chat_id"]
            if cid:
                entry = chat_agg.setdefault(
                    cid,
                    {"chat_id": cid, "chat_name": "", "total_bytes": 0, "file_count": 0},
                )
                entry["total_bytes"] += size
                entry["file_count"] += 1

        for cid, entry in chat_agg.items():
            try:
                summary = self.serialize_chat(cid, viewer_id)
                entry["chat_name"] = summary["name"]
            except HTTPException:
                crow = self.db.fetchone("SELECT name FROM chats WHERE id = ?", (cid,))
                entry["chat_name"] = crow["name"] if crow else ""

        by_chat = sorted(chat_agg.values(), key=lambda x: x["total_bytes"], reverse=True)
        largest_rows = sorted(rows, key=lambda r: int(r["size_bytes"] or 0), reverse=True)[:10]
        largest_files = [
            self.serialize_media(r, viewer_media_salt=viewer_salt, viewer_id=viewer_id)
            for r in largest_rows
        ]
        return {
            "total_bytes": total_bytes,
            "by_category": by_category,
            "by_chat": by_chat,
            "largest_files": largest_files,
        }

    def serialize_call(self, call_row: Any, viewer_id: str) -> dict[str, Any]:
        caller = self.db.get_user_by_id(call_row["caller_id"])
        try:
            chat_name = self.serialize_chat(call_row["chat_id"], viewer_id)["name"]
        except HTTPException:
            crow = self.db.fetchone("SELECT name FROM chats WHERE id = ?", (call_row["chat_id"],))
            chat_name = crow["name"] if crow else ""

        try:
            participants = json.loads(call_row["participants_json"] or "[]")
        except json.JSONDecodeError:
            participants = []

        duration_seconds = 0
        if call_row["answered_at"] and call_row["ended_at"]:
            try:
                t1 = datetime.fromisoformat(call_row["answered_at"].replace("Z", "+00:00"))
                t2 = datetime.fromisoformat(call_row["ended_at"].replace("Z", "+00:00"))
                duration_seconds = max(0, int((t2 - t1).total_seconds()))
            except ValueError:
                duration_seconds = 0

        return {
            "id": call_row["id"],
            "chat_id": call_row["chat_id"],
            "chat_name": chat_name,
            "caller_id": call_row["caller_id"],
            "caller_name": caller["display_name"] if caller else "Unknown",
            "call_type": call_row["call_type"],
            "status": call_row["status"],
            "participants": participants,
            "started_at": call_row["started_at"],
            "answered_at": call_row["answered_at"],
            "ended_at": call_row["ended_at"],
            "created_at": call_row["started_at"],
            "updated_at": call_row["ended_at"] or call_row["answered_at"] or call_row["started_at"],
            "duration_seconds": duration_seconds,
        }

    def list_calls(
        self,
        viewer_id: str,
        limit: int = 50,
        *,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
    ) -> list[dict[str, Any]]:
        r_clauses, r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="c.started_at",
            updated="COALESCE(c.ended_at, c.answered_at, c.started_at)",
        )
        clauses = ["cm.user_id = ?"] + r_clauses
        params: list[Any] = [viewer_id, *r_params, max(1, min(100, int(limit)))]
        rows = self.db.fetchall(
            f"""
            SELECT c.* FROM calls c
            JOIN chat_members cm ON cm.chat_id = c.chat_id
            WHERE {' AND '.join(clauses)}
            ORDER BY c.started_at DESC
            LIMIT ?
            """,
            tuple(params),
        )
        return [self.serialize_call(r, viewer_id) for r in rows]

    def list_activity(
        self,
        user_id: str,
        limit: int = 50,
        *,
        start: str | None = None,
        end: str | None = None,
        by: str | None = None,
    ) -> list[dict[str, Any]]:
        r_clauses, r_params = iso_within(
            start,
            end,
            by,
            tz=self.tz,
            created="created_at",
            updated="created_at",
        )
        clauses = ["user_id = ?"] + r_clauses
        params: list[Any] = [user_id, *r_params, max(1, min(200, int(limit)))]
        rows = self.db.fetchall(
            f"""
            SELECT id, actor, via, action, target_type, target_id, summary, undoable, undone, created_at
            FROM activity_log
            WHERE {' AND '.join(clauses)}
            ORDER BY created_at DESC
            LIMIT ?
            """,
            tuple(params),
        )
        return [
            {
                "id": r["id"],
                "actor": r["actor"],
                "via": r["via"],
                "action": r["action"],
                "target_type": r["target_type"],
                "target_id": r["target_id"],
                "summary": r["summary"],
                "undoable": bool(r["undoable"]),
                "undone": bool(r["undone"]),
                "created_at": r["created_at"],
            }
            for r in rows
        ]

    async def undo_activity(self, user_id: str, activity_id: str) -> None:
        row = self.db.fetchone(
            "SELECT * FROM activity_log WHERE id = ? AND user_id = ?",
            (activity_id, user_id),
        )
        if not row:
            raise HTTPException(status_code=404, detail="Activity entry not found")
        if not row["undoable"]:
            raise HTTPException(status_code=400, detail="Activity entry is not undoable")
        if row["undone"]:
            raise HTTPException(status_code=400, detail="Activity entry was already undone")

        try:
            payload = json.loads(row["undo_payload_json"] or "{}")
        except json.JSONDecodeError:
            payload = {}

        if row["action"] == "send_message":
            msg_id = payload.get("message_id") or row["target_id"]
            chat_id = payload.get("chat_id")
            if msg_id:
                self.db.execute(
                    "UPDATE messages SET deleted_for_all = 1, body = '', media_id = NULL, sticker_id = NULL WHERE id = ?",
                    (msg_id,),
                )
                if chat_id:
                    members = self.get_chat_member_ids(chat_id)
                    await self.ws.send_to_users(
                        members,
                        {
                            "type": "message.delete",
                            "chat_id": chat_id,
                            "message_id": msg_id,
                            "scope": "everyone",
                        },
                    )

        self.db.execute("UPDATE activity_log SET undone = 1 WHERE id = ?", (activity_id,))


# ---------------------------------------------------------------------------
# FastAPI App Factory
# ---------------------------------------------------------------------------


def _extract_token(request: Request) -> str:
    auth_header = request.headers.get("authorization", "").strip()
    if auth_header.lower().startswith("bearer "):
        return auth_header[7:].strip()
    cookie_token = request.cookies.get(SESSION_COOKIE_NAME, "").strip()
    return cookie_token


def _device(request: Request, name: str = "") -> str:
    """What the list of devices calls this one; the web app makes "Chrome on Mac" of a browser's long name."""
    return name.strip() or request.headers.get("user-agent", "") or "Browser"


def _set_session_cookie(response: Response, token: str) -> None:
    response.set_cookie(
        key=SESSION_COOKIE_NAME,
        value=token,
        max_age=30 * 24 * 3600,
        httponly=True,
        samesite="lax",
    )


def create_app(data_dir: str | Path | None = None, *, run_background: bool | None = None) -> FastAPI:
    """Create and configure the Pingset FastAPI application."""
    settings = load_settings(data_dir_override=data_dir)
    if run_background is not None:
        settings.run_background = run_background
    db = Database(settings.db_path)
    seed_builtin_stickers(db)
    ws_manager = ConnectionManager()
    service = PingsetService(settings=settings, db=db, ws=ws_manager)
    service.changes.fill()
    service.changes.prune()
    mcp_instance, mcp_asgi = build_mcp_server(service)

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        service.loop = asyncio.get_running_loop()
        if settings.run_background:
            service.notifier.start()
        try:
            async with mcp_instance.session_manager.run():
                yield
        finally:
            service.notifier.stop()
            db.close()

    app = FastAPI(
        title="Pingset",
        description="Your private line, hosted at home.",
        version=__version__,
        docs_url="/api/docs",
        openapi_url="/api/openapi.json",
        lifespan=lifespan,
    )

    @app.exception_handler(timewords.BadTime)
    async def _bad_time_handler(_request: Request, exc: timewords.BadTime) -> JSONResponse:
        return JSONResponse(status_code=400, content={"detail": str(exc)})

    @app.exception_handler(BadCursor)
    async def _bad_cursor_handler(_request: Request, exc: BadCursor) -> JSONResponse:
        return JSONResponse(status_code=400, content={"detail": str(exc)})

    def _actor(principal: AuthPrincipal) -> Actor:
        if principal.auth_type == "api_key":
            return Actor("agent", principal.api_key_name or principal.user["display_name"], "api")
        return Actor("me", principal.user["display_name"], "web")

    app.state.settings = settings
    app.state.db = db
    app.state.ws = ws_manager
    app.state.service = service
    people = app.state.people = service.people
    reach = service.reach

    # -- Dependencies --

    def get_principal(request: Request) -> AuthPrincipal:
        token = _extract_token(request)
        writes = request.method.upper() not in {"GET", "HEAD", "OPTIONS"}
        if writes and "authorization" not in request.headers and token and request.headers.get(HEADER) != "1":
            raise HTTPException(status_code=403, detail="Missing the X-Pingset: 1 header.")
        if token.startswith(BOT_KEY_PREFIX):
            raise HTTPException(status_code=403, detail="Bot keys only work on /api/v1/bot routes")
        principal = service.authenticate_token(token)
        if not principal:
            raise HTTPException(status_code=401, detail="Authentication required")
        if principal.auth_type == "api_key" and principal.scope == "read":
            if writes:
                raise HTTPException(
                    status_code=403,
                    detail="Read-only API key cannot perform write operations",
                )
        return principal

    def require_admin(principal: AuthPrincipal = Depends(get_principal)) -> AuthPrincipal:
        people.need_admin(principal.user)
        return principal

    def need_session(principal: AuthPrincipal = Depends(get_principal)) -> AuthPrincipal:
        """For a person's own account and keys: an agent's key must not open those."""
        if principal.auth_type != "session":
            raise HTTPException(status_code=403, detail="Only a signed-in person can do that, not an API key.")
        return principal

    def signed_in(response: Response, user_id: str, device: str) -> dict[str, Any]:
        token = service.create_session(user_id, device)
        _set_session_cookie(response, token)
        return {"token": token, "user": service.user_out(user_id)}

    # -----------------------------------------------------------------------
    # 1. Health & Auth
    # -----------------------------------------------------------------------

    @app.get("/api/v1/health")
    def health() -> dict[str, Any]:
        return {
            "status": "ok",
            "app": "pingset",
            "version": __version__,
            "users": db.count_users(),
            "registration_open": service.registration_open(),
        }

    @app.get("/api/v1/auth/status")
    def auth_status() -> dict[str, Any]:
        has_users = db.count_users() > 0
        reg_open = service.registration_open()
        return {
            "has_users": has_users,
            "registration_open": reg_open,
            "invite_required": has_users and not reg_open,
        }

    @app.get("/api/v1/auth/state")
    def auth_state() -> dict[str, Any]:
        """What the sign-in page needs to know."""
        first = db.count_users() == 0
        return {
            "needs_owner": first,
            "registration_open": first or service.registration_open(),
            "approval": people.signup["approve"],
            "sso": app.state.sso.state(),
        }

    @app.post("/api/v1/auth/register")
    def register(payload: RegisterRequest, request: Request, response: Response) -> dict[str, Any]:
        user = service.accounts.register(
            payload.email, payload.password, payload.display_name or payload.name, payload.invite_code or ""
        )
        return signed_in(response, user["id"], _device(request, payload.device))

    @app.post("/api/v1/auth/login")
    def login(payload: LoginRequest, request: Request, response: Response) -> dict[str, Any]:
        user = service.accounts.login(payload.email, payload.password)
        answer = signed_in(response, user["id"], _device(request, payload.device))
        db.execute("UPDATE users SET last_seen = ? WHERE id = ?", (utc_now_iso(), user["id"]))
        return answer

    @app.post("/api/v1/auth/logout")
    def logout(response: Response, principal: AuthPrincipal = Depends(get_principal)) -> dict[str, Any]:
        if principal.session_id:
            db.execute("DELETE FROM sessions WHERE id = ?", (principal.session_id,))
        response.delete_cookie(SESSION_COOKIE_NAME)
        return {"ok": True}

    @app.post("/api/v1/auth/logout-all")
    def logout_all(response: Response, principal: AuthPrincipal = Depends(need_session)) -> dict[str, Any]:
        uid = principal.user["id"]
        now = utc_now_iso()
        with db.connect() as conn:
            conn.execute("DELETE FROM sessions WHERE user_id = ?", (uid,))
            conn.execute(
                "UPDATE api_keys SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL",
                (now, uid),
            )
        response.delete_cookie(SESSION_COOKIE_NAME)
        return {"ok": True}

    @app.get("/api/v1/auth/me")
    def get_me(
        request: Request, response: Response, principal: AuthPrincipal = Depends(get_principal)
    ) -> dict[str, Any]:
        if principal.auth_type == "session" and request.headers.get(HEADER) == "1":
            # The web app asks this when it opens: its cookie starts a new 30 days, like the session itself.
            _set_session_cookie(response, _extract_token(request))
        return {"user": service.user_out(principal.user["id"])}

    @app.patch("/api/v1/auth/me")
    def update_me(
        payload: UpdateProfileRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        updates: list[str] = []
        params: list[Any] = []
        if payload.display_name is not None:
            updates.append("display_name = ?")
            params.append(payload.display_name.strip())
        if payload.about is not None:
            updates.append("about = ?")
            params.append(payload.about)
        if payload.status is not None:
            updates.append("status = ?")
            params.append(payload.status)
        if payload.avatar_media_id is not None:
            if payload.avatar_media_id == "":
                updates.append("avatar_media_id = NULL")
            else:
                if not reach.has_media(uid, payload.avatar_media_id):
                    raise HTTPException(status_code=404, detail="Avatar media not found")
                updates.append("avatar_media_id = ?")
                params.append(payload.avatar_media_id)
        if payload.settings is not None:
            current_row = db.get_user_by_id(uid)
            try:
                merged = json.loads(current_row["settings_json"] or "{}")
            except json.JSONDecodeError:
                merged = {}
            merged.update(payload.settings)
            updates.append("settings_json = ?")
            params.append(json.dumps(merged))

        if updates:
            updates.append("updated_at = ?")
            params.append(utc_now_iso())
            params.append(uid)
            db.execute(f"UPDATE users SET {', '.join(updates)} WHERE id = ?", tuple(params))

        return {"user": service.user_out(uid)}

    @app.post("/api/v1/auth/password")
    def change_password(
        payload: ChangePasswordRequest,
        request: Request,
        response: Response,
        principal: AuthPrincipal = Depends(need_session),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        was = db.fetchone("SELECT device FROM sessions WHERE id = ?", (principal.session_id,))
        service.accounts.change_password(uid, payload.current_password, payload.new_password)
        new_token = service.create_session(uid, (was["device"] if was else "") or _device(request))
        _set_session_cookie(response, new_token)
        return {"ok": True, "token": new_token}

    # -----------------------------------------------------------------------
    # API Keys & Activity Audit
    # -----------------------------------------------------------------------

    @app.get("/api/v1/keys")
    def list_api_keys(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        r_clauses, r_params = iso_within(
            from_,
            to,
            by,
            tz=service.tz,
            created="created_at",
            updated="COALESCE(last_used_at, created_at)",
        )
        clauses = ["user_id = ?", "revoked_at IS NULL"] + r_clauses
        rows = db.fetchall(
            f"""
            SELECT id, name, prefix, scope, created_at, last_used_at
            FROM api_keys
            WHERE {' AND '.join(clauses)}
            ORDER BY created_at DESC
            """,
            (principal.user["id"], *r_params),
        )
        return {"keys": [dict(r) for r in rows]}

    @app.post("/api/v1/keys")
    def create_api_key(
        payload: CreateApiKeyRequest,
        principal: AuthPrincipal = Depends(need_session),
    ) -> dict[str, Any]:
        raw_key = generate_api_key()
        key_id = new_id("key_")
        now = utc_now_iso()
        db.execute(
            """
            INSERT INTO api_keys(id, user_id, name, token_hash, prefix, scope, created_at, last_used_at, revoked_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, NULL, NULL)
            """,
            (
                key_id,
                principal.user["id"],
                payload.name.strip(),
                hash_token(raw_key),
                API_KEY_PREFIX,
                payload.scope,
                now,
            ),
        )
        return {
            "key": raw_key,
            "id": key_id,
            "prefix": API_KEY_PREFIX,
            "scope": payload.scope,
            "created_at": now,
        }

    @app.delete("/api/v1/keys/{key_id}")
    def revoke_api_key(
        key_id: str,
        principal: AuthPrincipal = Depends(need_session),
    ) -> dict[str, Any]:
        count = db.execute(
            "UPDATE api_keys SET revoked_at = ? WHERE id = ? AND user_id = ? AND revoked_at IS NULL",
            (utc_now_iso(), key_id, principal.user["id"]),
        )
        if count == 0:
            raise HTTPException(status_code=404, detail="API key not found")
        return {"ok": True}

    @app.get("/api/v1/changes")
    def get_changes(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        kinds: str | None = None,
        actor: str | None = None,
        limit: int = Query(default=50, ge=1, le=200),
        cursor: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return service.changes.list(
            principal.user["id"],
            start=from_,
            end=to,
            kinds=kinds,
            who=actor,
            limit=limit,
            cursor=cursor,
        )

    @app.get("/api/v1/activity")
    def get_activity(
        limit: int = Query(default=50, ge=1, le=200),
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return {
            "items": service.list_activity(
                principal.user["id"], limit=limit, start=from_, end=to, by=by
            )
        }

    @app.post("/api/v1/activity/{activity_id}/undo")
    async def undo_activity_route(
        activity_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        await service.undo_activity(principal.user["id"], activity_id)
        return {"ok": True}

    # -----------------------------------------------------------------------
    # Admin
    # -----------------------------------------------------------------------

    @app.get("/api/v1/admin/users")
    def admin_list_users(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(require_admin),
    ) -> dict[str, Any]:
        return {"users": service.list_users(principal.user["id"], start=from_, end=to, by=by, everybody=True)}

    @app.post("/api/v1/admin/invites")
    def admin_create_invite(
        payload: CreateInviteRequest,
        principal: AuthPrincipal = Depends(require_admin),
    ) -> dict[str, Any]:
        code = generate_invite_code()
        now = utc_now()
        expires_at = None
        if payload.expires_hours:
            expires_at = (now + timedelta(hours=payload.expires_hours)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
        db.execute(
            """
            INSERT INTO invites(code, created_by, max_uses, uses, expires_at, created_at)
            VALUES (?, ?, ?, 0, ?, ?)
            """,
            (
                code,
                principal.user["id"],
                payload.max_uses,
                expires_at,
                now.strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
            ),
        )
        return {"code": code, "max_uses": payload.max_uses, "expires_at": expires_at}

    @app.get("/api/v1/admin/invites")
    def admin_list_invites(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(require_admin),
    ) -> dict[str, Any]:
        r_clauses, r_params = iso_within(
            from_,
            to,
            by,
            tz=service.tz,
            created="created_at",
            updated="created_at",
        )
        where_sql = f"WHERE {' AND '.join(r_clauses)}" if r_clauses else ""
        rows = db.fetchall(f"SELECT * FROM invites {where_sql} ORDER BY created_at DESC", tuple(r_params))
        return {"invites": [dict(r) for r in rows]}

    @app.delete("/api/v1/admin/invites/{code}")
    def admin_delete_invite(
        code: str,
        principal: AuthPrincipal = Depends(require_admin),
    ) -> dict[str, Any]:
        count = db.execute("DELETE FROM invites WHERE code = ?", (code,))
        if count == 0:
            raise HTTPException(status_code=404, detail="Invite not found")
        return {"ok": True}

    @app.patch("/api/v1/admin/settings")
    def admin_update_settings(
        payload: AdminSettingsRequest,
        principal: AuthPrincipal = Depends(require_admin),
    ) -> dict[str, Any]:
        if payload.open_registration is not None:
            db.set_open_registration(payload.open_registration)
        return {"open_registration": service.registration_open()}

    # -----------------------------------------------------------------------
    # 2. Users & Contacts
    # -----------------------------------------------------------------------

    @app.get("/api/v1/contacts")  # also GET /users without the web app's header: see Front in accounts_here.py
    def list_users_route(
        q: str | None = None,
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return {"users": service.list_users(principal.user["id"], q=q, start=from_, end=to, by=by)}

    @app.post("/api/v1/contacts/{user_id}/block")
    def block_user(
        user_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        if user_id == principal.user["id"]:
            raise HTTPException(status_code=400, detail="Cannot block yourself")
        if not db.get_user_by_id(user_id) or user_id not in reach.neighbours(principal.user["id"]) | {
            u["id"] for u in service.list_users(principal.user["id"])
        }:
            raise HTTPException(status_code=404, detail="User not found")
        db.execute(
            "INSERT OR IGNORE INTO blocks(blocker_id, blocked_id, created_at) VALUES (?, ?, ?)",
            (principal.user["id"], user_id, utc_now_iso()),
        )
        return {"ok": True}

    @app.delete("/api/v1/contacts/{user_id}/block")
    def unblock_user(
        user_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        db.execute(
            "DELETE FROM blocks WHERE blocker_id = ? AND blocked_id = ?",
            (principal.user["id"], user_id),
        )
        return {"ok": True}

    @app.get("/api/v1/contacts/blocked")
    def list_blocked_users(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        r_clauses, r_params = iso_within(
            from_,
            to,
            by,
            tz=service.tz,
            created="b.created_at",
            updated="b.created_at",
        )
        uid = principal.user["id"]
        viewer = db.get_user_by_id(uid)
        clauses = ["b.blocker_id = ?"] + r_clauses
        rows = db.fetchall(
            f"""
            SELECT u.* FROM users u
            JOIN blocks b ON b.blocked_id = u.id
            WHERE {' AND '.join(clauses)}
            ORDER BY b.created_at DESC
            """,
            (uid, *r_params),
        )
        return {
            "users": [
                service.serialize_user(
                    r,
                    viewer_media_salt=viewer["media_salt"],
                    viewer_id=uid,
                    is_blocked=True,
                )
                for r in rows
            ]
        }

    # -----------------------------------------------------------------------
    # 3. Chats (1:1 & Groups)
    # -----------------------------------------------------------------------

    @app.get("/api/v1/chats")
    def list_chats_route(
        archived: bool = False,
        q: str | None = None,
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return {
            "chats": service.list_chats(
                principal.user["id"], archived=archived, q=q, start=from_, end=to, by=by
            )
        }

    @app.post("/api/v1/chats/direct")
    async def create_direct_chat(
        payload: DirectChatRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        other_id = payload.user_id
        other = db.get_user_by_id(other_id)
        if other and other["kind"] == "agent" and not service.agents.can_use(other_id, uid):
            raise HTTPException(status_code=403, detail="You are not allowed to use this agent")

        # Idempotent lookup for existing 1:1 chat
        if other_id == uid:
            existing = db.fetchone(
                """
                SELECT c.id FROM chats c
                JOIN chat_members cm ON cm.chat_id = c.id
                WHERE c.type = 'direct' AND cm.user_id = ? AND c.name = ''
                GROUP BY c.id
                HAVING (SELECT COUNT(*) FROM chat_members a WHERE a.chat_id = c.id) = 1
                """,
                (uid,),
            )
        else:
            existing = db.fetchone(
                """
                SELECT c.id FROM chats c
                JOIN chat_members cm1 ON cm1.chat_id = c.id AND cm1.user_id = ?
                JOIN chat_members cm2 ON cm2.chat_id = c.id AND cm2.user_id = ?
                WHERE c.type = 'direct'
                LIMIT 1
                """,
                (uid, other_id),
            )

        if existing:
            return {"chat": service.serialize_chat(existing["id"], uid)}
        # Said before anything else: whether an id exists is none of the business of somebody who can't find people.
        if other_id != uid and not (other and other["kind"] == "agent"):
            if not reach.can(uid, "people"):
                raise errors.Forbidden(reach.FIRST)
            if not other or not reach.findable(uid)(other_id):
                raise HTTPException(status_code=404, detail="Target user not found")

        chat_id = new_id("cht_")
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx() as conn:
            conn.execute(
                """
                INSERT INTO chats(id, type, name, description, avatar_media_id, disappearing_seconds, created_by, created_at, updated_at, seen)
                VALUES (?, 'direct', '', '', NULL, 0, ?, ?, ?, 1)
                """,
                (chat_id, uid, now, now),
            )
            conn.execute(
                "INSERT INTO chat_members(chat_id, user_id, role, joined_at) VALUES (?, ?, 'member', ?)",
                (chat_id, uid, now),
            )
            service.changes.open_span(chat_id, uid, at=now_ts)
            if other_id != uid:
                conn.execute(
                    "INSERT INTO chat_members(chat_id, user_id, role, joined_at) VALUES (?, ?, 'member', ?)",
                    (chat_id, other_id, now),
                )
                service.changes.open_span(chat_id, other_id, at=now_ts)
            cid = service.changes.record(
                "chat.created",
                object=f"chat:{chat_id}",
                title=service.changes.chat_title(chat_id),
                summary="Started a direct chat",
                actor=_actor(principal),
                chat_id=chat_id,
                fetch={"tool": "list_chats", "args": {}},
                at=now_ts,
            )
            conn.execute(
                "UPDATE chat_spans SET join_change_id = ? WHERE chat_id = ? AND join_change_id IS NULL",
                (cid, chat_id),
            )
            service.announce_chat_to_agents(chat_id, {other_id})

        chat_summary = service.serialize_chat(chat_id, uid)
        if other_id != uid and ws_manager.is_online(other_id):
            await ws_manager.send_to_user(
                other_id,
                {"type": "chat.update", "chat": service.serialize_chat(chat_id, other_id)},
            )
        return {"chat": chat_summary}

    @app.post("/api/v1/chats/group")
    async def create_group_chat(
        payload: GroupChatRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        unique_members = {uid}
        findable = reach.findable(uid)
        for mid in payload.member_ids:
            if (service.agents.get(mid) is not None) or (db.get_user_by_id(mid) and findable(mid)):
                unique_members.add(mid)
        service.check_agents_addable(unique_members - {uid}, uid)

        chat_id = new_id("cht_")
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        clean_name = payload.name.strip()
        with db.tx() as conn:
            conn.execute(
                """
                INSERT INTO chats(id, type, name, description, avatar_media_id, disappearing_seconds, created_by, created_at, updated_at, seen)
                VALUES (?, 'group', ?, ?, NULL, 0, ?, ?, ?, 1)
                """,
                (chat_id, clean_name, payload.description, uid, now, now),
            )
            for mid in unique_members:
                role = "admin" if mid == uid else "member"
                conn.execute(
                    "INSERT INTO chat_members(chat_id, user_id, role, joined_at) VALUES (?, ?, ?, ?)",
                    (chat_id, mid, role, now),
                )
                service.changes.open_span(chat_id, mid, at=now_ts)
            cid = service.changes.record(
                "chat.created",
                object=f"chat:{chat_id}",
                title=clean_name,
                summary=f"Created group with {len(unique_members)} members",
                actor=_actor(principal),
                chat_id=chat_id,
                fetch={"tool": "list_chats", "args": {}},
                at=now_ts,
            )
            conn.execute(
                "UPDATE chat_spans SET join_change_id = ? WHERE chat_id = ? AND join_change_id IS NULL",
                (cid, chat_id),
            )
            service.announce_chat_to_agents(chat_id, unique_members)

        chat_summary = service.serialize_chat(chat_id, uid)
        for mid in unique_members:
            if mid != uid and ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "chat.update", "chat": service.serialize_chat(chat_id, mid)},
                )
        return {"chat": chat_summary}

    @app.get("/api/v1/chats/{chat_id}")
    def get_chat(
        chat_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return {"chat": service.serialize_chat(chat_id, principal.user["id"])}

    @app.patch("/api/v1/chats/{chat_id}")
    async def update_chat(
        chat_id: str,
        payload: UpdateChatRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        membership = service.require_chat_member(chat_id, uid)
        chat_row = db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))

        if chat_row["type"] == "group" and membership["role"] != "admin":
            raise HTTPException(status_code=403, detail="Group admin role required")

        updates: list[str] = []
        params: list[Any] = []
        notes: list[str] = []
        old_name = chat_row["name"] or ""
        new_name = old_name
        if payload.name is not None and chat_row["type"] == "group":
            stripped = payload.name.strip()
            updates.append("name = ?")
            params.append(stripped)
            if stripped != old_name:
                new_name = stripped
                notes.append(f"Renamed, was {old_name}" if old_name else "Renamed")
        if payload.description is not None and chat_row["type"] == "group":
            updates.append("description = ?")
            params.append(payload.description)
            if payload.description != (chat_row["description"] or ""):
                notes.append("Updated description")
        if payload.avatar_media_id is not None and chat_row["type"] == "group":
            if payload.avatar_media_id == "":
                updates.append("avatar_media_id = NULL")
                if chat_row["avatar_media_id"] is not None:
                    notes.append("Removed avatar")
            else:
                if not reach.has_media(uid, payload.avatar_media_id):
                    raise HTTPException(status_code=404, detail="Avatar media not found")
                updates.append("avatar_media_id = ?")
                params.append(payload.avatar_media_id)
                if payload.avatar_media_id != chat_row["avatar_media_id"]:
                    notes.append("Updated avatar")
        if payload.disappearing_seconds is not None:
            updates.append("disappearing_seconds = ?")
            params.append(payload.disappearing_seconds)
            if int(payload.disappearing_seconds) != int(chat_row["disappearing_seconds"] or 0):
                notes.append(
                    f"Disappearing timer set to {payload.disappearing_seconds}s"
                    if payload.disappearing_seconds > 0
                    else "Disappearing timer turned off"
                )

        if updates:
            now_ts = utc_now().timestamp()
            now = ts_to_utc_iso(now_ts)
            updates.append("updated_at = ?")
            params.append(now)
            params.append(chat_id)
            with db.tx():
                db.execute(f"UPDATE chats SET {', '.join(updates)} WHERE id = ?", tuple(params))
                if notes:
                    title = new_name if chat_row["type"] == "group" else service.changes.chat_title(chat_id)
                    service.changes.record(
                        "chat.updated",
                        object=f"chat:{chat_id}",
                        title=title,
                        summary="; ".join(notes),
                        actor=_actor(principal),
                        chat_id=chat_id,
                        fetch={"tool": "list_chats", "args": {}},
                        at=now_ts,
                    )

        chat_summary = service.serialize_chat(chat_id, uid)
        for mid in service.get_chat_member_ids(chat_id):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "chat.update", "chat": service.serialize_chat(chat_id, mid)},
                )
        return {"chat": chat_summary}

    @app.patch("/api/v1/chats/{chat_id}/prefs")
    def update_chat_prefs(
        chat_id: str,
        payload: ChatPrefsRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(chat_id, uid)
        updates: list[str] = []
        params: list[Any] = []
        if payload.pinned is not None:
            updates.append("pinned = ?")
            params.append(1 if payload.pinned else 0)
        if payload.muted is not None:
            updates.append("muted = ?")
            params.append(1 if payload.muted else 0)
        if payload.archived is not None:
            updates.append("archived = ?")
            params.append(1 if payload.archived else 0)
        if payload.mark_unread is not None:
            updates.append("mark_unread = ?")
            params.append(1 if payload.mark_unread else 0)
        if updates:
            params.extend([chat_id, uid])
            db.execute(
                f"UPDATE chat_members SET {', '.join(updates)} WHERE chat_id = ? AND user_id = ?",
                tuple(params),
            )
        return {"ok": True}

    @app.post("/api/v1/chats/{chat_id}/members")
    async def add_chat_members(
        chat_id: str,
        payload: AddMembersRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        membership = service.require_chat_member(chat_id, uid)
        chat_row = db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if chat_row["type"] != "group":
            raise HTTPException(status_code=400, detail="Cannot add members to a direct chat")
        if membership["role"] != "admin":
            raise HTTPException(status_code=403, detail="Group admin role required")
        existing = set(service.get_chat_member_ids(chat_id))
        new_ids = {mid for mid in payload.user_ids if mid not in existing}
        service.check_agents_addable(new_ids, uid)

        to_add: list[tuple[str, str]] = []
        seen_add: set[str] = set()
        findable = reach.findable(uid)
        for mid in payload.user_ids:
            if mid in existing or mid in seen_add:
                continue
            urow = db.get_user_by_id(mid)
            if urow and (urow["kind"] == "agent" or findable(mid)):
                to_add.append((mid, str(urow["display_name"])))
                seen_add.add(mid)

        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx() as conn:
            for mid, _mname in to_add:
                conn.execute(
                    "INSERT OR IGNORE INTO chat_members(chat_id, user_id, role, joined_at) VALUES (?, ?, 'member', ?)",
                    (chat_id, mid, now),
                )
                service.changes.open_span(chat_id, mid, at=now_ts)
            conn.execute("UPDATE chats SET updated_at = ? WHERE id = ?", (now, chat_id))
            title = service.changes.chat_title(chat_id)
            first_cid: int | None = None
            for mid, mname in to_add:
                cid = service.changes.record(
                    "member.added",
                    object=f"chat:{chat_id}",
                    title=title,
                    summary=f"Added {mname}",
                    actor=_actor(principal),
                    chat_id=chat_id,
                    fetch={"tool": "list_chats", "args": {}},
                    at=now_ts,
                )
                if first_cid is None:
                    first_cid = cid
            if first_cid is not None:
                for mid, _mname in to_add:
                    conn.execute(
                        "UPDATE chat_spans SET join_change_id = ? "
                        "WHERE chat_id = ? AND user_id = ? AND left_at IS NULL AND join_change_id IS NULL",
                        (first_cid, chat_id, mid),
                    )
            service.announce_chat_to_agents(chat_id, {mid for mid, _ in to_add})

        chat_summary = service.serialize_chat(chat_id, uid)
        for mid in service.get_chat_member_ids(chat_id):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "chat.update", "chat": service.serialize_chat(chat_id, mid)},
                )
        return {"chat": chat_summary}

    @app.delete("/api/v1/chats/{chat_id}/members/{target_user_id}")
    async def remove_chat_member(
        chat_id: str,
        target_user_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        membership = service.require_chat_member(chat_id, uid)
        chat_row = db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if chat_row["type"] != "group":
            raise HTTPException(status_code=400, detail="Cannot remove members from a direct chat")
        if membership["role"] != "admin" and target_user_id != uid:
            raise HTTPException(status_code=403, detail="Group admin role required")

        target_row = db.get_user_by_id(target_user_id)
        target_name = str(target_row["display_name"]) if target_row else "Member"
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            removed = db.execute(
                "DELETE FROM chat_members WHERE chat_id = ? AND user_id = ?",
                (chat_id, target_user_id),
            )
            db.execute("UPDATE chats SET updated_at = ? WHERE id = ?", (now, chat_id))
            if removed > 0:
                is_self = target_user_id == uid
                cid = service.changes.record(
                    "member.left" if is_self else "member.removed",
                    object=f"chat:{chat_id}",
                    title=service.changes.chat_title(chat_id),
                    summary=f"{target_name} left" if is_self else f"Removed {target_name}",
                    actor=_actor(principal),
                    chat_id=chat_id,
                    tombstone=True,
                    fetch={"tool": "list_chats", "args": {}},
                    at=now_ts,
                )
                service.changes.close_span(chat_id, target_user_id, at=now_ts, change_id=cid)

        chat_summary = service.serialize_chat(chat_id, uid)
        for mid in service.get_chat_member_ids(chat_id):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "chat.update", "chat": service.serialize_chat(chat_id, mid)},
                )
        return {"chat": chat_summary}

    @app.patch("/api/v1/chats/{chat_id}/members/{target_user_id}")
    async def update_member_role(
        chat_id: str,
        target_user_id: str,
        payload: UpdateMemberRoleRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        membership = service.require_chat_member(chat_id, uid)
        chat_row = db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if chat_row["type"] != "group":
            raise HTTPException(status_code=400, detail="Roles only apply to group chats")
        if membership["role"] != "admin":
            raise HTTPException(status_code=403, detail="Group admin role required")

        target_mem = db.fetchone(
            "SELECT role FROM chat_members WHERE chat_id = ? AND user_id = ?",
            (chat_id, target_user_id),
        )
        if not target_mem:
            raise HTTPException(status_code=404, detail="Member not found in chat")

        target_row = db.get_user_by_id(target_user_id)
        target_name = str(target_row["display_name"]) if target_row else "Member"
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute(
                "UPDATE chat_members SET role = ? WHERE chat_id = ? AND user_id = ?",
                (payload.role, chat_id, target_user_id),
            )
            db.execute("UPDATE chats SET updated_at = ? WHERE id = ?", (now, chat_id))
            if target_mem["role"] != payload.role:
                service.changes.record(
                    "member.updated",
                    object=f"chat:{chat_id}",
                    title=service.changes.chat_title(chat_id),
                    summary=f"{target_name} set to {payload.role}",
                    actor=_actor(principal),
                    chat_id=chat_id,
                    fetch={"tool": "list_chats", "args": {}},
                    at=now_ts,
                )
        return {"chat": service.serialize_chat(chat_id, uid)}

    @app.post("/api/v1/chats/{chat_id}/leave")
    async def leave_chat(
        chat_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(chat_id, uid)
        chat_row = db.fetchone("SELECT * FROM chats WHERE id = ?", (chat_id,))
        if chat_row["type"] != "group":
            raise HTTPException(status_code=400, detail="Cannot leave a direct chat")

        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute("DELETE FROM chat_members WHERE chat_id = ? AND user_id = ?", (chat_id, uid))
            db.execute("UPDATE chats SET updated_at = ? WHERE id = ?", (now, chat_id))
            cid = service.changes.record(
                "member.left",
                object=f"chat:{chat_id}",
                title=service.changes.chat_title(chat_id),
                summary=f"{principal.user['display_name']} left",
                actor=_actor(principal),
                chat_id=chat_id,
                tombstone=True,
                fetch={"tool": "list_chats", "args": {}},
                at=now_ts,
            )
            service.changes.close_span(chat_id, uid, at=now_ts, change_id=cid)
            remaining = service.get_chat_member_ids(chat_id)
            if remaining:
                # Ensure at least one admin remains
                admins = db.fetchall(
                    "SELECT user_id FROM chat_members WHERE chat_id = ? AND role = 'admin'",
                    (chat_id,),
                )
                if not admins:
                    db.execute(
                        "UPDATE chat_members SET role = 'admin' WHERE chat_id = ? AND user_id = ?",
                        (chat_id, remaining[0]),
                    )

        for mid in remaining:
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "chat.update", "chat": service.serialize_chat(chat_id, mid)},
                )
        return {"ok": True}

    @app.delete("/api/v1/chats/{chat_id}/messages")
    def clear_chat_messages(
        chat_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(chat_id, uid)
        db.execute(
            "UPDATE chat_members SET cleared_before = ?, mark_unread = 0 WHERE chat_id = ? AND user_id = ?",
            (utc_now_iso(), chat_id, uid),
        )
        return {"ok": True}

    # -----------------------------------------------------------------------
    # 4. Messages
    # -----------------------------------------------------------------------

    @app.get("/api/v1/chats/{chat_id}/messages")
    def list_messages_route(
        chat_id: str,
        before_id: str | None = None,
        limit: int = Query(default=50, ge=1, le=100),
        q: str | None = None,
        starred: bool = False,
        pinned: bool = False,
        kind: str | None = None,
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        messages, has_more = service.list_messages(
            principal.user["id"],
            chat_id,
            before_id=before_id,
            limit=limit,
            q=q,
            starred=starred,
            pinned=pinned,
            kind=kind,
            start=from_,
            end=to,
            by=by,
        )
        return {"messages": messages, "has_more": has_more}

    @app.post("/api/v1/chats/{chat_id}/messages")
    async def send_message_route(
        chat_id: str,
        payload: SendMessageRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        via = "api_key" if principal.auth_type == "api_key" else "web"
        actor = principal.api_key_name if principal.auth_type == "api_key" else principal.user["display_name"]
        message = await service.send_message(
            user_id=principal.user["id"],
            chat_id=chat_id,
            kind=payload.kind,
            body=payload.body,
            media_id=payload.media_id,
            sticker_id=payload.sticker_id,
            reply_to_id=payload.reply_to_id,
            forwarded_from_id=payload.forwarded_from_id,
            via=via,
            actor=actor,
        )
        return {"message": message}

    @app.patch("/api/v1/messages/{message_id}")
    async def edit_message(
        message_id: str,
        payload: EditMessageRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if not msg:
            raise HTTPException(status_code=404, detail="Message not found")
        if msg["sender_id"] != uid:
            raise HTTPException(status_code=403, detail="Only the sender can edit a message")
        if msg["deleted_for_all"]:
            raise HTTPException(status_code=400, detail="Cannot edit a deleted message")
        reach.need_write(uid, service.require_chat_member(msg["chat_id"], uid)["chat_id"])

        now = utc_now_iso()
        db.execute(
            "UPDATE messages SET body = ?, edited_at = ? WHERE id = ?",
            (payload.body, now, message_id),
        )
        updated = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        serialized = service.serialize_message(updated, uid)
        for mid in service.get_chat_member_ids(msg["chat_id"]):
            if ws_manager.is_online(mid):
                m_payload = serialized if mid == uid else service.serialize_message(updated, mid)
                await ws_manager.send_to_user(mid, {"type": "message.update", "message": m_payload})
        return {"message": serialized}

    @app.delete("/api/v1/messages/{message_id}")
    async def delete_message(
        message_id: str,
        scope: str = Query(default="me", pattern="^(me|everyone)$"),
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if not msg:
            raise HTTPException(status_code=404, detail="Message not found")
        membership = service.require_chat_member(msg["chat_id"], uid)

        if scope == "everyone":
            if msg["sender_id"] != uid and membership["role"] != "admin":
                raise HTTPException(
                    status_code=403,
                    detail="Only the sender or a group admin can delete for everyone",
                )
            db.execute(
                "UPDATE messages SET deleted_for_all = 1, body = '', media_id = NULL, sticker_id = NULL WHERE id = ?",
                (message_id,),
            )
            await ws_manager.send_to_users(
                service.get_chat_member_ids(msg["chat_id"]),
                {
                    "type": "message.delete",
                    "chat_id": msg["chat_id"],
                    "message_id": message_id,
                    "scope": "everyone",
                },
            )
        else:
            db.execute(
                "INSERT OR IGNORE INTO message_deletions(message_id, user_id, created_at) VALUES (?, ?, ?)",
                (message_id, uid, utc_now_iso()),
            )
            await ws_manager.send_to_user(
                uid,
                {
                    "type": "message.delete",
                    "chat_id": msg["chat_id"],
                    "message_id": message_id,
                    "scope": "me",
                },
            )
        return {"ok": True}

    @app.post("/api/v1/messages/{message_id}/reactions")
    async def toggle_reaction(
        message_id: str,
        payload: ReactionRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if not msg:
            raise HTTPException(status_code=404, detail="Message not found")
        service.require_chat_member(msg["chat_id"], uid)
        reach.need_write(uid, msg["chat_id"])

        existing = db.fetchone(
            "SELECT 1 FROM message_reactions WHERE message_id = ? AND user_id = ? AND emoji = ?",
            (message_id, uid, payload.emoji),
        )
        if existing:
            db.execute(
                "DELETE FROM message_reactions WHERE message_id = ? AND user_id = ? AND emoji = ?",
                (message_id, uid, payload.emoji),
            )
        else:
            db.execute(
                "INSERT INTO message_reactions(message_id, user_id, emoji, created_at) VALUES (?, ?, ?, ?)",
                (message_id, uid, payload.emoji, utc_now_iso()),
            )

        rx_rows = db.fetchall(
            "SELECT emoji, user_id FROM message_reactions WHERE message_id = ? ORDER BY created_at ASC",
            (message_id,),
        )
        rx_map: dict[str, list[str]] = {}
        for rx in rx_rows:
            rx_map.setdefault(rx["emoji"], []).append(rx["user_id"])
        reactions = [{"emoji": e, "user_ids": uids} for e, uids in rx_map.items()]

        await ws_manager.send_to_users(
            service.get_chat_member_ids(msg["chat_id"]),
            {
                "type": "message.reaction",
                "chat_id": msg["chat_id"],
                "message_id": message_id,
                "reactions": reactions,
            },
        )
        return {"reactions": reactions}

    @app.post("/api/v1/messages/{message_id}/pin")
    async def pin_message(
        message_id: str,
        payload: PinMessageRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if not msg:
            raise HTTPException(status_code=404, detail="Message not found")
        service.require_chat_member(msg["chat_id"], uid)
        reach.need_write(uid, msg["chat_id"])

        db.execute("UPDATE messages SET pinned = ? WHERE id = ?", (1 if payload.pinned else 0, message_id))
        updated = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        for mid in service.get_chat_member_ids(msg["chat_id"]):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "message.update", "message": service.serialize_message(updated, mid)},
                )
        return {"ok": True}

    @app.post("/api/v1/messages/{message_id}/star")
    def star_message(
        message_id: str,
        payload: StarMessageRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if not msg:
            raise HTTPException(status_code=404, detail="Message not found")
        service.require_chat_member(msg["chat_id"], uid)

        if payload.starred:
            db.execute(
                "INSERT OR IGNORE INTO message_stars(message_id, user_id, created_at) VALUES (?, ?, ?)",
                (message_id, uid, utc_now_iso()),
            )
        else:
            db.execute(
                "DELETE FROM message_stars WHERE message_id = ? AND user_id = ?",
                (message_id, uid),
            )
        return {"ok": True}

    @app.post("/api/v1/chats/{chat_id}/read")
    async def mark_chat_read(
        chat_id: str,
        payload: ReadChatRequest | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(chat_id, uid)

        up_to_id = payload.up_to_message_id if payload else None
        if not up_to_id:
            latest = db.fetchone(
                "SELECT id FROM messages WHERE chat_id = ? ORDER BY created_at DESC, rowid DESC LIMIT 1",
                (chat_id,),
            )
            up_to_id = latest["id"] if latest else None

        db.execute(
            "UPDATE chat_members SET last_read_message_id = COALESCE(?, last_read_message_id), mark_unread = 0 WHERE chat_id = ? AND user_id = ?",
            (up_to_id, chat_id, uid),
        )
        await ws_manager.send_to_users(
            service.get_chat_member_ids(chat_id),
            {
                "type": "chat.read",
                "chat_id": chat_id,
                "user_id": uid,
                "up_to_message_id": up_to_id,
            },
        )
        return {"ok": True}

    @app.get("/api/v1/search")
    def search_route(
        q: str = Query(..., min_length=1),
        kind: str | None = None,
        chat_id: str | None = None,
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return service.search(
            principal.user["id"],
            query=q,
            kind=kind,
            chat_id=chat_id,
            start=from_,
            end=to,
            by=by,
        )

    @app.post("/api/v1/chats/{chat_id}/summarize")
    async def summarize_chat(
        chat_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(chat_id, uid)
        if not settings.ollama_url:
            return {"summary": "", "model": settings.ollama_model, "available": False}

        messages, _ = service.list_messages(uid, chat_id, limit=40)
        transcript = "\n".join(
            f"{m['sender_name']}: {m['body'] or '[' + m['kind'] + ']'}"
            for m in messages
            if not m["deleted_for_all"]
        )
        prompt = (
            "Summarize the following private chat conversation in 3 concise bullet points.\n\n"
            f"{transcript}"
        )
        try:
            async with httpx.AsyncClient(timeout=20.0) as client:
                resp = await client.post(
                    f"{settings.ollama_url}/api/generate",
                    json={"model": settings.ollama_model, "prompt": prompt, "stream": False},
                )
                resp.raise_for_status()
                data = resp.json()
                return {
                    "summary": str(data.get("response", "")).strip(),
                    "model": settings.ollama_model,
                    "available": True,
                }
        except Exception:
            return {"summary": "", "model": settings.ollama_model, "available": False}

    # -----------------------------------------------------------------------
    # 5. Media, PDFs, Voice Notes & Storage Manager
    # -----------------------------------------------------------------------

    @app.post("/api/v1/media")
    async def upload_media(
        file: UploadFile = File(...),
        chat_id: str | None = Form(default=None),
        category: str | None = Form(default=None),
        duration_ms: int | None = Form(default=None),
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        media = service.save_upload(
            uploader_id=principal.user["id"],
            raw=await file.read(),
            filename=file.filename,
            content_type=file.content_type,
            chat_id=chat_id,
            category=category,
            duration_ms=duration_ms,
        )
        return {"media": media}

    @app.get("/api/v1/media/{media_id}")
    def get_media(
        media_id: str,
        exp: int = Query(...),
        sig: str = Query(...),
        download: int = Query(default=0),
        uid: str | None = Query(default=None),
    ) -> FileResponse:
        mrow = db.fetchone("SELECT * FROM media WHERE id = ?", (media_id,))
        if not mrow:
            raise HTTPException(status_code=404, detail="Media not found")

        signer_user_id = uid or mrow["uploader_id"]
        signer = db.get_user_by_id(signer_user_id)
        if not signer:
            raise HTTPException(status_code=403, detail="Invalid media signature")

        valid = verify_media_signature(
            media_id,
            exp,
            sig,
            settings.secret_key,
            signer["media_salt"],
            uid=uid,
        )
        if not valid:
            raise HTTPException(status_code=403, detail="Invalid or expired media signature")
        if not reach.can(signer_user_id, "chat"):  # the gate lets these addresses through, so this is asked here
            raise HTTPException(status_code=403, detail="This address no longer works")

        file_path = resolve_media_path(settings.media_dir, mrow["stored_name"])
        if not file_path:
            raise HTTPException(status_code=404, detail="Media file missing on disk")

        disposition = "attachment" if download else "inline"
        safe_fn = mrow["filename"].replace('"', "_")
        headers = {
            "Content-Disposition": f'{disposition}; filename="{safe_fn}"',
            "X-Content-Type-Options": "nosniff",
            "Cache-Control": "private, max-age=300",
        }
        if mrow["mime_type"] == "image/svg+xml":
            headers["Content-Security-Policy"] = "default-src 'none'; style-src 'unsafe-inline'; sandbox"

        return FileResponse(
            path=str(file_path),
            media_type=mrow["mime_type"],
            headers=headers,
        )

    @app.delete("/api/v1/media/{media_id}")
    def delete_media(
        media_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        mrow = db.fetchone("SELECT * FROM media WHERE id = ?", (media_id,))
        if not mrow:
            raise HTTPException(status_code=404, detail="Media not found")
        if mrow["uploader_id"] != principal.user["id"] and not people.is_admin(principal.user):
            raise HTTPException(status_code=403, detail="Not permitted to delete this media")

        file_path = resolve_media_path(settings.media_dir, mrow["stored_name"])
        if file_path and file_path.exists():
            try:
                file_path.unlink()
            except OSError:
                pass
        db.execute("DELETE FROM media WHERE id = ?", (media_id,))
        return {"ok": True}

    @app.get("/api/v1/storage")
    def storage_stats(principal: AuthPrincipal = Depends(get_principal)) -> dict[str, Any]:
        return service.get_storage_stats(principal.user["id"])

    # -----------------------------------------------------------------------
    # 6. Stickers
    # -----------------------------------------------------------------------

    @app.get("/api/v1/stickers/packs")
    def get_sticker_packs(principal: AuthPrincipal = Depends(get_principal)) -> dict[str, Any]:
        u = db.get_user_by_id(principal.user["id"])
        return {
            "packs": list_sticker_packs(
                db,
                secret_key=settings.secret_key,
                viewer_media_salt=u["media_salt"],
                viewer_id=u["id"],
                everybody=reach.can(u["id"], "people"),
            )
        }

    @app.post("/api/v1/stickers/packs")
    def create_pack_route(
        payload: CreateStickerPackRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        pack = create_sticker_pack(db, name=payload.name, owner_id=principal.user["id"])
        return {"pack": pack}

    @app.post("/api/v1/stickers/packs/{pack_id}/items")
    async def add_sticker_item(
        pack_id: str,
        file: UploadFile = File(...),
        label: str = Form(...),
        emoji: str = Form(default=""),
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        pack = db.fetchone("SELECT * FROM sticker_packs WHERE id = ?", (pack_id,))
        if not pack:
            raise HTTPException(status_code=404, detail="Sticker pack not found")
        if pack["built_in"]:
            raise HTTPException(status_code=403, detail="Cannot modify built-in sticker packs")
        if pack["owner_id"] != uid and not people.is_admin(principal.user):
            raise HTTPException(status_code=403, detail="Not permitted to modify this sticker pack")

        raw = await file.read()
        try:
            stored = store_media_bytes(
                data=raw,
                filename=file.filename,
                declared_content_type=file.content_type,
                requested_category="sticker",
                media_dir=settings.media_dir,
                max_upload_bytes=min(settings.max_upload_bytes, 10 * 1024 * 1024),
            )
        except MediaValidationError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

        now = utc_now_iso()
        sticker_id = new_id("stk_")
        with db.connect() as conn:
            conn.execute(
                """
                INSERT INTO media(
                    id, uploader_id, chat_id, filename, stored_name, mime_type,
                    category, size_bytes, width, height, duration_ms, created_at
                ) VALUES (?, ?, NULL, ?, ?, ?, 'sticker', ?, ?, ?, NULL, ?)
                """,
                (
                    stored.media_id,
                    uid,
                    stored.filename,
                    stored.stored_name,
                    stored.mime_type,
                    stored.size_bytes,
                    stored.width,
                    stored.height,
                    now,
                ),
            )
            conn.execute(
                """
                INSERT INTO stickers(id, pack_id, label, emoji, media_id, svg_data, created_at)
                VALUES (?, ?, ?, ?, ?, NULL, ?)
                """,
                (sticker_id, pack_id, label.strip(), emoji.strip(), stored.media_id, now),
            )

        srow = db.fetchone("SELECT * FROM stickers WHERE id = ?", (sticker_id,))
        u = db.get_user_by_id(uid)
        return {
            "sticker": serialize_sticker(
                srow,
                secret_key=settings.secret_key,
                viewer_media_salt=u["media_salt"],
                viewer_id=uid,
            )
        }

    @app.get("/api/v1/stickers/items/{sticker_id}/asset")
    def get_builtin_sticker_asset(sticker_id: str) -> Response:
        srow = db.fetchone("SELECT svg_data FROM stickers WHERE id = ?", (sticker_id,))
        if not srow or not srow["svg_data"]:
            raise HTTPException(status_code=404, detail="Sticker asset not found")
        return Response(
            content=srow["svg_data"],
            media_type="image/svg+xml",
            headers={
                "Content-Security-Policy": "default-src 'none'; sandbox",
                "X-Content-Type-Options": "nosniff",
                "Cache-Control": "public, max-age=86400",
            },
        )

    @app.delete("/api/v1/stickers/items/{sticker_id}")
    def delete_sticker_item(
        sticker_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        srow = db.fetchone(
            """
            SELECT s.*, sp.built_in, sp.owner_id
            FROM stickers s
            JOIN sticker_packs sp ON sp.id = s.pack_id
            WHERE s.id = ?
            """,
            (sticker_id,),
        )
        if not srow:
            raise HTTPException(status_code=404, detail="Sticker not found")
        if srow["built_in"]:
            raise HTTPException(status_code=403, detail="Cannot delete built-in stickers")
        if srow["owner_id"] != principal.user["id"] and not people.is_admin(principal.user):
            raise HTTPException(status_code=403, detail="Not permitted to delete this sticker")

        db.execute("DELETE FROM stickers WHERE id = ?", (sticker_id,))
        return {"ok": True}

    # -----------------------------------------------------------------------
    # 7. Calls (Voice & Video via WebRTC)
    # -----------------------------------------------------------------------

    @app.get("/api/v1/calls")
    def list_calls_route(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        return {"calls": service.list_calls(principal.user["id"], start=from_, end=to, by=by)}

    @app.get("/api/v1/calls/config")
    def calls_config(principal: AuthPrincipal = Depends(get_principal)) -> dict[str, Any]:
        return {"ice_servers": settings.ice_servers}

    @app.post("/api/v1/calls")
    async def create_call(
        payload: CreateCallRequest,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        service.require_chat_member(payload.chat_id, uid)
        chat_row = db.fetchone("SELECT type FROM chats WHERE id = ?", (payload.chat_id,))
        if chat_row["type"] == "direct" and any(
            service.agents.get(mid) is not None for mid in service.get_chat_member_ids(payload.chat_id)
        ):
            raise HTTPException(status_code=400, detail="Agents can't take calls")
        if chat_row["type"] == "direct" and any(
            service._is_blocked_between(uid, mid) for mid in service.get_chat_member_ids(payload.chat_id) if mid != uid
        ):
            raise HTTPException(status_code=403, detail="Cannot call a blocked user")
        reach.need_write(uid, payload.chat_id)

        call_id = new_id("cal_")
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        participants = [uid]
        with db.tx():
            db.execute(
                """
                INSERT INTO calls(id, chat_id, caller_id, call_type, status, participants_json, started_at, answered_at, ended_at, seen)
                VALUES (?, ?, ?, ?, 'ringing', ?, ?, NULL, NULL, 1)
                """,
                (call_id, payload.chat_id, uid, payload.call_type, json.dumps(participants), now),
            )
            crow = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
            service.feed.on_call(crow)
            service.changes.record(
                "call.started",
                object=f"call:{call_id}",
                title=service.changes.chat_title(payload.chat_id),
                summary=f"Started a {payload.call_type} call",
                actor=_actor(principal),
                chat_id=payload.chat_id,
                fetch={"tool": "list_calls", "args": {}},
                at=now_ts,
            )

        call_data = service.serialize_call(crow, uid)
        for mid in service.get_chat_member_ids(payload.chat_id):
            if mid != uid and ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "call.ring", "call": service.serialize_call(crow, mid)},
                )
        return {"call": call_data}

    @app.post("/api/v1/calls/{call_id}/join")
    async def join_call(
        call_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        crow = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
        if not crow:
            raise HTTPException(status_code=404, detail="Call not found")
        service.require_chat_member(crow["chat_id"], uid)
        if crow["status"] in {"ended", "missed", "declined"}:
            raise HTTPException(status_code=400, detail="Call has already ended")

        was_ringing = crow["status"] == "ringing" and not crow["answered_at"]
        participants = json.loads(crow["participants_json"] or "[]")
        if uid not in participants:
            participants.append(uid)
        now_ts = utc_now().timestamp()
        answered_at = crow["answered_at"] or ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute(
                "UPDATE calls SET status = 'active', participants_json = ?, answered_at = ? WHERE id = ?",
                (json.dumps(participants), answered_at, call_id),
            )
            if was_ringing:
                service.changes.record(
                    "call.answered",
                    object=f"call:{call_id}",
                    title=service.changes.chat_title(crow["chat_id"]),
                    summary=f"Answered {crow['call_type']} call",
                    actor=_actor(principal),
                    chat_id=crow["chat_id"],
                    fetch={"tool": "list_calls", "args": {}},
                    at=now_ts,
                )
        updated = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
        call_data = service.serialize_call(updated, uid)
        for mid in service.get_chat_member_ids(crow["chat_id"]):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "call.update", "call": service.serialize_call(updated, mid)},
                )
        return {"call": call_data}

    @app.post("/api/v1/calls/{call_id}/decline")
    async def decline_call(
        call_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        crow = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
        if not crow:
            raise HTTPException(status_code=404, detail="Call not found")
        service.require_chat_member(crow["chat_id"], uid)

        already_done = crow["status"] in {"ended", "missed", "declined"}
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute(
                "UPDATE calls SET status = 'declined', ended_at = COALESCE(ended_at, ?) WHERE id = ?",
                (now, call_id),
            )
            if not already_done:
                service.changes.record(
                    "call.declined",
                    object=f"call:{call_id}",
                    title=service.changes.chat_title(crow["chat_id"]),
                    summary=f"Declined {crow['call_type']} call",
                    actor=_actor(principal),
                    chat_id=crow["chat_id"],
                    fetch={"tool": "list_calls", "args": {}},
                    at=now_ts,
                )
        updated = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
        call_data = service.serialize_call(updated, uid)
        for mid in service.get_chat_member_ids(crow["chat_id"]):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "call.update", "call": service.serialize_call(updated, mid)},
                )
        return {"call": call_data}

    @app.post("/api/v1/calls/{call_id}/end")
    async def end_call(
        call_id: str,
        principal: AuthPrincipal = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        crow = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
        if not crow:
            raise HTTPException(status_code=404, detail="Call not found")
        service.require_chat_member(crow["chat_id"], uid)

        already_done = crow["status"] in {"ended", "missed", "declined"}
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        new_status = "missed" if crow["status"] == "ringing" and not crow["answered_at"] else "ended"
        with db.tx():
            db.execute(
                "UPDATE calls SET status = ?, ended_at = COALESCE(ended_at, ?) WHERE id = ?",
                (new_status, now, call_id),
            )
            updated = db.fetchone("SELECT * FROM calls WHERE id = ?", (call_id,))
            call_data = service.serialize_call(updated, uid)
            if not already_done:
                if new_status == "missed":
                    call_summary = f"Missed {crow['call_type']} call"
                else:
                    dur = call_data.get("duration_seconds") or 0
                    if dur >= 60:
                        call_summary = f"Ended {crow['call_type']} call ({dur // 60}m {dur % 60}s)"
                    elif dur > 0:
                        call_summary = f"Ended {crow['call_type']} call ({dur}s)"
                    else:
                        call_summary = f"Ended {crow['call_type']} call"
                service.changes.record(
                    f"call.{new_status}",
                    object=f"call:{call_id}",
                    title=service.changes.chat_title(crow["chat_id"]),
                    summary=call_summary,
                    actor=_actor(principal),
                    chat_id=crow["chat_id"],
                    fetch={"tool": "list_calls", "args": {}},
                    at=now_ts,
                )
        for mid in service.get_chat_member_ids(crow["chat_id"]):
            if ws_manager.is_online(mid):
                await ws_manager.send_to_user(
                    mid,
                    {"type": "call.update", "call": service.serialize_call(updated, mid)},
                )
        return {"call": call_data}

    # -----------------------------------------------------------------------
    # 8. WebSocket Protocol (/api/v1/ws?token=<pss_token>)
    # -----------------------------------------------------------------------

    @app.websocket("/api/v1/ws")
    async def websocket_endpoint(websocket: WebSocket, token: str = Query(default="")) -> None:
        if not token:
            # Signed in with the cookie, as after single sign-on. Only our own page may use it.
            origin = websocket.headers.get("origin", "")
            if not origin or origin.split("://", 1)[-1] == websocket.headers.get("host", ""):
                token = websocket.cookies.get(SESSION_COOKIE_NAME, "")
        principal = service.authenticate_session(token)
        if not principal:
            await websocket.close(code=4401)
            return

        uid = principal.user["id"]
        display_name = principal.user["display_name"]
        came_online = await ws_manager.connect(uid, websocket)
        now = utc_now_iso()
        db.execute("UPDATE users SET last_seen = ? WHERE id = ?", (now, uid))

        if came_online:
            await ws_manager.send_to_users(
                reach.watchers(uid, ws_manager.online_user_ids()),
                {"type": "presence", "user_id": uid, "online": True, "last_seen": now},
            )

        try:
            while True:
                data = await websocket.receive_json()
                if not isinstance(data, dict):
                    continue
                msg_type = data.get("type")

                if msg_type == "ping":
                    await websocket.send_json({"type": "pong"})

                elif msg_type == "typing":
                    chat_id = data.get("chat_id")
                    if not chat_id:
                        continue
                    is_member = db.fetchone(
                        "SELECT 1 FROM chat_members WHERE chat_id = ? AND user_id = ?",
                        (chat_id, uid),
                    )
                    if not is_member or not reach.may_write(uid, chat_id):
                        continue
                    await ws_manager.send_to_users(
                        service.get_chat_member_ids(chat_id),
                        {
                            "type": "typing",
                            "chat_id": chat_id,
                            "user_id": uid,
                            "display_name": display_name,
                            "is_typing": bool(data.get("is_typing", False)),
                        },
                        exclude_user_id=uid,
                    )

                elif msg_type == "read":
                    chat_id = data.get("chat_id")
                    if not chat_id:
                        continue
                    is_member = db.fetchone(
                        "SELECT 1 FROM chat_members WHERE chat_id = ? AND user_id = ?",
                        (chat_id, uid),
                    )
                    if not is_member:
                        continue
                    up_to_id = data.get("message_id")
                    if not up_to_id:
                        latest = db.fetchone(
                            "SELECT id FROM messages WHERE chat_id = ? ORDER BY created_at DESC, rowid DESC LIMIT 1",
                            (chat_id,),
                        )
                        up_to_id = latest["id"] if latest else None
                    db.execute(
                        "UPDATE chat_members SET last_read_message_id = COALESCE(?, last_read_message_id), mark_unread = 0 WHERE chat_id = ? AND user_id = ?",
                        (up_to_id, chat_id, uid),
                    )
                    await ws_manager.send_to_users(
                        service.get_chat_member_ids(chat_id),
                        {
                            "type": "chat.read",
                            "chat_id": chat_id,
                            "user_id": uid,
                            "up_to_message_id": up_to_id,
                        },
                    )

                elif msg_type == "call.signal":
                    call_id = data.get("call_id")
                    target_user_id = data.get("target_user_id")
                    signal_type = data.get("signal_type")
                    sig_payload = data.get("payload", {})
                    if not call_id or not target_user_id or signal_type not in {"offer", "answer", "ice", "media_state"}:
                        continue
                    crow = db.fetchone("SELECT chat_id FROM calls WHERE id = ?", (call_id,))
                    if not crow:
                        continue
                    members = set(service.get_chat_member_ids(crow["chat_id"]))
                    if uid not in members or target_user_id not in members or not reach.may_write(uid, crow["chat_id"]):
                        continue
                    await ws_manager.send_to_user(
                        target_user_id,
                        {
                            "type": "call.signal",
                            "call_id": call_id,
                            "from_user_id": uid,
                            "signal_type": signal_type,
                            "payload": sig_payload,
                        },
                    )
        except WebSocketDisconnect:
            pass
        finally:
            went_offline = await ws_manager.disconnect(uid, websocket)
            last_seen = utc_now_iso()
            db.execute("UPDATE users SET last_seen = ? WHERE id = ?", (last_seen, uid))
            if went_offline:
                await ws_manager.send_to_users(
                    reach.watchers(uid, ws_manager.online_user_ids()),
                    {"type": "presence", "user_id": uid, "online": False, "last_seen": last_seen},
                )
            # The command on the server changes rights in a process of its own; the gate ends this connection then.
            service.rights_changed(uid)

    register_agent_routes(app, service, get_principal, need_session, _extract_token)
    register_feed_routes(app, service, get_principal)

    # -- The shared accounts: People, single sign-on, and the gate before everything --

    def person(request: Request) -> dict[str, Any]:
        return need_session(get_principal(request)).user

    def who(request: Request) -> dict[str, Any] | None:
        got = service.accounts.check(request.cookies.get(SESSION_COOKIE_NAME))
        return got[0] if got and got[1]["kind"] == "session" else None

    def enter(request: Request, response: Response, user: dict[str, Any], device: str) -> dict[str, Any]:
        return signed_in(response, user["id"], _device(request, device))

    app.state.sso = Sso(
        settings.sso,
        Hooks(
            linked=people.linked,
            link=people.link,
            find=service.accounts.find,
            join=service.accounts.join,
            password=lambda email, password, _form: service.accounts.login(email, password),
            enter=enter,
            who=who,
            blocked=people.blocked,
        ),
        Look("Pingset", "#0E1114", "#15191F", "#E6EDF3", "#14B8A6", "#042420", "/app/icon.svg"),
        SESSION_COOKIE_NAME,
        ("com.openvibes.pingset",),
    )
    app.include_router(people_routes.router(people, person, service.accounts.set_password))
    app.include_router(app.state.sso.router())
    app.add_middleware(
        Gate,
        people=people,
        check=service.accounts.check,
        cookie=SESSION_COOKIE_NAME,
        rules=access.RULES,
        tools=access.TOOLS,
        streams=access.STREAMS,
    )
    app.add_middleware(Front)

    # -----------------------------------------------------------------------
    # 9. MCP Server (/mcp)
    # -----------------------------------------------------------------------

    for _mcp_path in ("/mcp", "/mcp/"):
        app.router.routes.append(
            Route(_mcp_path, endpoint=mcp_asgi, methods=["GET", "POST", "DELETE"], include_in_schema=False)
        )

    # -----------------------------------------------------------------------
    # 10. Static Web UI & Landing Page
    # -----------------------------------------------------------------------

    @app.get("/", include_in_schema=False)
    def serve_landing() -> Response:
        landing = WEB_DIR / "landing.html"
        if landing.is_file():
            return FileResponse(str(landing), media_type="text/html")
        return HTMLResponse(
            "<!doctype html><html><head><title>Pingset</title></head>"
            "<body><h1>Pingset</h1><p>Your private line, hosted at home.</p>"
            '<p><a href="/app/">Open Pingset</a> &middot; <a href="/api/docs">API Docs</a></p>'
            "</body></html>"
        )

    @app.get("/app", include_in_schema=False)
    @app.get("/app/", include_in_schema=False)
    @app.get("/app/{asset_path:path}", include_in_schema=False)
    def serve_web_app(asset_path: str = "") -> Response:
        if not WEB_DIR.is_dir():
            raise HTTPException(status_code=404, detail="Web UI assets not installed")
        rel = asset_path.strip("/") or "index.html"
        target = (WEB_DIR / rel).resolve()
        web_root = WEB_DIR.resolve()
        if web_root not in target.parents and target != web_root:
            raise HTTPException(status_code=404, detail="Not found")
        if target.is_dir():
            target = target / "index.html"
        if not target.is_file():
            # SPA fallback for non-asset routes
            index_file = WEB_DIR / "index.html"
            if "." not in Path(rel).name and index_file.is_file():
                return FileResponse(str(index_file), media_type="text/html")
            raise HTTPException(status_code=404, detail="Not found")
        media_type, _ = mimetypes.guess_type(str(target))
        return FileResponse(str(target), media_type=media_type or "application/octet-stream")

    return app
