"""Pingset's own accounts behind the shared accounts kit.

The kit speaks to a small database object and to tables `users` and `tokens`. Here sessions and API keys have tables of
their own, people and their agents share `users`, and `users.status` is the line a person shows others. So there is an
adapter over the app's database (`Rows`), a subclass of the kit's `People`, and the two things only a chat app needs:
who may see and write to whom (`Reach`), and two addresses of the installed apps (`Front`).
"""

from __future__ import annotations

import json
import threading
import time
from collections.abc import Callable, Iterable
from pathlib import Path
from typing import Any, ContextManager
from urllib.parse import parse_qs

from fastapi import HTTPException
from starlette.types import ASGIApp, Receive, Scope, Send

from . import access
from .agents import AgentStore
from .auth import (
    API_KEY_PREFIX,
    BOT_KEY_PREFIX,
    SESSION_PREFIX,
    generate_media_salt,
    hash_password,
    hash_token,
    is_expired_iso,
    verify_password,
)
from .db import Database, new_id, utc_now_iso
from .media import resolve_media_path
from .people import People

HEADER = "x-pingset"
MIN_PASSWORD = 6                # what the installed apps were always allowed to send
SEEN_EVERY = 120.0              # seconds


def _error(status: int) -> type[HTTPException]:
    class Refused(HTTPException):
        def __init__(self, detail: str) -> None:
            super().__init__(status_code=status, detail=detail)

    return Refused


class errors:
    Invalid, Unauthorized, Forbidden, NotFound, Conflict, TooMany = (_error(s) for s in (400, 401, 403, 404, 409, 429))


class Rows:
    """The app's database as the kit wants it. Only people are accounts: agents, which also live in `users`, aren't there."""

    def __init__(self, db: Database) -> None:
        self.db = db

    @staticmethod
    def _row(r: Any) -> dict[str, Any]:
        row = dict(r)
        if "media_salt" in row:                     # a row of `users`
            row["name"] = row["display_name"]
            row["presence"] = row.pop("status")     # "available", "busy" …: not whether the account is switched off
        return row

    def q(self, sql: str, params: Iterable[Any] = ()) -> list[dict[str, Any]]:
        rows = self.db.fetchall(sql, tuple(params))
        return [self._row(r) for r in rows if not ("media_salt" in r.keys() and r["kind"] == "agent")]

    def one(self, sql: str, params: Iterable[Any] = ()) -> dict[str, Any] | None:
        return next(iter(self.q(sql, params)), None)

    def val(self, sql: str, params: Iterable[Any] = (), default: Any = None) -> Any:
        row = self.db.fetchone(sql, tuple(params))
        return default if row is None or row[0] is None else row[0]

    def x(self, sql: str, params: Iterable[Any] = ()) -> Any:
        return self.db.conn().execute(sql, tuple(params))

    def tx(self) -> ContextManager[Any]:
        return self.db.tx()


class PingsetPeople(People):
    """The kit's rules; only sessions, keys and what goes with a removed account are kept in other tables."""

    def __init__(self, db: Database, media_dir: Path) -> None:
        self.media_dir = media_dir
        self.leaving: Callable[[str], None] = lambda user_id: None      # before an account is removed
        super().__init__(Rows(db), errors, access.FEATURES, access.NEWCOMERS)

    def devices(self, user_id: Any) -> list[dict[str, Any]]:
        return [{"id": s["id"], "name": s["device"] or "Browser", "signed_in_at": s["created_at"], "last_used_at": s["last_used_at"]}
                for s in self.db.q("SELECT * FROM sessions WHERE user_id=? AND expires_at>? ORDER BY last_used_at DESC", (user_id, utc_now_iso()))]

    def keys_of(self, user_id: Any) -> int:
        """API keys, and the keys of this person's agents."""
        return self.db.val("SELECT (SELECT COUNT(*) FROM api_keys WHERE user_id=? AND revoked_at IS NULL) + "
                           "(SELECT COUNT(*) FROM agents WHERE owner_id=? AND disabled_at IS NULL)", (user_id, user_id), 0)

    def sign_out(self, user_id: Any, device: Any = None) -> int:
        n = self.db.x("DELETE FROM sessions WHERE user_id=? AND (? IS NULL OR id=?)", (user_id, device, device)).rowcount
        self.on_change(user_id)
        return n

    def remove(self, by: dict[str, Any], user_id: Any) -> dict[str, Any]:
        """Also their agents, files and sticker packs. What they wrote stays in the chats of the others, who keep those chats."""
        u = self.user(user_id)
        self.may_change(by, u)
        self.leaving(u["id"])
        with self.db.tx():
            gone = [u["id"], *(r["user_id"] for r in self.db.q("SELECT user_id FROM agents WHERE owner_id=?", (u["id"],)))]
            ids = json.dumps(gone)
            files = [r["stored_name"] for r in self.db.q("SELECT stored_name FROM media WHERE uploader_id IN (SELECT value FROM json_each(?))", (ids,))]
            chats = json.dumps([r["chat_id"] for r in self.db.q("SELECT DISTINCT chat_id FROM chat_members WHERE user_id IN (SELECT value FROM json_each(?))", (ids,))])
            for one in gone:                        # a direct chat is called after the other person; keep that name
                self.db.x("UPDATE chats SET name=(SELECT display_name FROM users WHERE id=?) WHERE type='direct' AND name='' "
                          "AND id IN (SELECT chat_id FROM chat_members WHERE user_id=?)", (one, one))
            for a in self.db.q("SELECT user_id, allow_json FROM agents"):
                allowed = json.loads(a["allow_json"] or "[]")
                if u["id"] in allowed:
                    self.db.x("UPDATE agents SET allow_json=? WHERE user_id=?", (json.dumps([i for i in allowed if i != u["id"]]), a["user_id"]))
            self.db.x("DELETE FROM sticker_packs WHERE owner_id=?", (u["id"],))
            self.db.x("DELETE FROM changes WHERE owner_id=?", (u["id"],))
            self.db.x("DELETE FROM users WHERE id IN (SELECT value FROM json_each(?)) AND kind='agent'", (ids,))
            super().remove(by, u["id"])
            # a chat nobody is in any more: notes to oneself, chats with one's own agents
            self.db.x("DELETE FROM changes WHERE chat_id IN (SELECT value FROM json_each(?)) AND chat_id NOT IN (SELECT chat_id FROM chat_members)", (chats,))
            self.db.x("DELETE FROM chats WHERE id IN (SELECT value FROM json_each(?)) AND id NOT IN (SELECT chat_id FROM chat_members)", (chats,))
            # a group whose only admin is gone: whoever has been there longest looks after it
            self.db.x("UPDATE chat_members SET role='admin' WHERE rowid IN (SELECT (SELECT m.rowid FROM chat_members m WHERE m.chat_id=c.id ORDER BY m.joined_at, m.rowid LIMIT 1) "
                      "FROM chats c WHERE c.type='group' AND c.id IN (SELECT value FROM json_each(?)) "
                      "AND NOT EXISTS (SELECT 1 FROM chat_members a WHERE a.chat_id=c.id AND a.role='admin'))", (chats,))
        for name in files:
            path = resolve_media_path(self.media_dir, name)
            if path:
                path.unlink(missing_ok=True)
        return u


class Accounts:
    """Signing up, signing in, passwords, and whose a session or key is."""

    def __init__(self, db: Database, people: PingsetPeople, agents: AgentStore, registration_open: Callable[[], bool]) -> None:
        self.db, self.people, self.agents, self.registration_open = db, people, agents, registration_open
        self._fails: dict[str, list[float]] = {}
        self._seen: dict[str, float] = {}
        self._lock = threading.Lock()

    # ------------------------------------------------------------------ wrong passwords

    def _wait(self, key: str) -> None:
        with self._lock:
            now = time.time()
            self._fails = {k: v for k, v in self._fails.items() if now - v[-1] < 600}
            if len([t for t in self._fails.get(key, []) if now - t < 600]) >= 5:
                raise errors.TooMany("Too many wrong attempts. Wait 10 minutes and try again.")

    def _failed(self, key: str) -> None:
        with self._lock:
            self._fails.setdefault(key, []).append(time.time())

    def _right(self, key: str) -> None:
        with self._lock:
            self._fails.pop(key, None)

    # ------------------------------------------------------------------ signing up and in

    def find(self, email: str) -> dict[str, Any] | None:
        return self.people.db.one("SELECT * FROM users WHERE email=?", ((email or "").strip().lower(),))

    def _invite(self, code: str) -> dict[str, Any]:
        if not code:
            raise errors.Forbidden("Registration is closed; invite code required")
        inv = self.people.db.one("SELECT * FROM invites WHERE code=?", (code,))
        if not inv:
            raise errors.Forbidden("Invalid invite code")
        if is_expired_iso(inv["expires_at"]):
            raise errors.Forbidden("Invite code has expired")
        if int(inv["uses"]) >= int(inv["max_uses"]):
            raise errors.Forbidden("Invite code has reached max uses")
        return inv

    def register(self, email: str, password: str, name: str = "", invite: str = "") -> dict[str, Any]:
        self._rules(password)
        return self.join(email, name, hash_password(password), invite)

    def join(self, email: str, name: str = "", stored: str = "", invite: str = "") -> dict[str, Any]:
        """A new account; without a password it opens by single sign-on only. The first one owns the server.

        An invitation is the extra way in: past a closed registration, and past waiting for an admin. It gives no more rights.
        """
        email, invite = (email or "").strip().lower(), (invite or "").strip()
        if "@" not in email or "." not in email.split("@", 1)[-1] or " " in email or len(email) > 320:
            raise errors.Invalid("Valid email address is required")
        uid, now = new_id("usr_"), utc_now_iso()
        with self.db.tx():
            first = self.db.count_users() == 0
            if self.db.get_user_by_email(email):
                raise errors.Conflict("Email is already registered")
            invited = False
            if not first and not self.registration_open():
                self._invite(invite)
                invited = True
            elif not first and invite and self.people.signup["approve"]:
                try:
                    self._invite(invite)
                    invited = True
                except errors.Forbidden:
                    pass                            # registration is open: they wait like anybody else
            self.people.db.x(
                "INSERT INTO users(id, email, display_name, password_hash, media_salt, role, about, status, avatar_media_id, settings_json, last_seen, created_at, updated_at) "
                "VALUES (?, ?, ?, ?, ?, ?, '', 'available', NULL, '{}', ?, ?, ?)",
                (uid, email, (name or "").strip()[:80] or email.split("@")[0], stored, generate_media_salt(), "owner" if first else "member", now, now, now))
            if invited:
                self.people.db.x("UPDATE invites SET uses = uses + 1 WHERE code=?", (invite,))
            self.people.joined(uid, first, features=self.people.signup["features"] if invited else None)
        return self.people.user(uid)

    def login(self, email: str, password: str) -> dict[str, Any]:
        key = (email or "").strip().lower()
        self._wait(key)
        u = self.find(key)
        if u is None or not verify_password(password or "", u["password_hash"]):
            self._failed(key)
            raise errors.Unauthorized("Invalid email or password")
        self._right(key)
        if self.people.blocked(u):
            raise errors.Forbidden("This account is switched off. Ask an admin of this server.")
        return u

    # ------------------------------------------------------------------ passwords

    @staticmethod
    def _rules(password: str) -> None:
        if not MIN_PASSWORD <= len(password or "") <= 256:
            raise errors.Invalid(f"Use {MIN_PASSWORD} to 256 characters for the password.")

    def set_password(self, user_id: str, new: str) -> None:
        """Signs every device out and makes the addresses of files they were given worthless."""
        self._rules(new)
        with self.db.tx():
            self.db.execute("UPDATE users SET password_hash=?, media_salt=? WHERE id=?", (hash_password(new), generate_media_salt(), user_id))
            self.db.execute("DELETE FROM sessions WHERE user_id=?", (user_id,))

    def change_password(self, user_id: str, current: str, new: str) -> None:
        key, stored = f"pw:{user_id}", self.people.user(user_id)["password_hash"]
        self._wait(key)
        if stored and not verify_password(current or "", stored):       # none yet: made by single sign-on
            self._failed(key)
            raise errors.Invalid("Current password is incorrect")
        self._right(key)
        self.set_password(user_id, new)

    # ------------------------------------------------------------------ sessions and keys

    def check(self, raw: str | None) -> tuple[dict[str, Any], dict[str, Any]] | None:
        """(person, token) for the gate. An agent's own key stands for the person who made the agent."""
        raw, hashed = raw or "", hash_token(raw or "")
        if raw.startswith(SESSION_PREFIX):
            token, kind = self.db.fetchone("SELECT * FROM sessions WHERE token_hash=?", (hashed,)), "session"
            if token is None or is_expired_iso(token["expires_at"]):
                return None
            uid = token["user_id"]
        elif raw.startswith(API_KEY_PREFIX):
            token, kind = self.db.fetchone("SELECT * FROM api_keys WHERE token_hash=? AND revoked_at IS NULL", (hashed,)), "key"
            uid = token["user_id"] if token else None
        elif raw.startswith(BOT_KEY_PREFIX):
            token, kind = self.agents.by_key(raw), "bot"
            uid = token["owner_id"] if token else None
        else:
            return None
        u = self.people.db.one("SELECT * FROM users WHERE id=?", (uid,)) if uid else None
        return None if u is None or self.people.blocked(u) else (u, dict(token) | {"kind": kind})

    def seen(self, user_id: str) -> None:
        now = time.time()
        if now - self._seen.get(user_id, 0) > SEEN_EVERY:
            self._seen[user_id] = now
            self.people.seen(user_id)


class Reach:
    """Who may see and write to whom. Without the right `people` that is only who wrote or called first."""

    FIRST = "You can write to somebody here once they wrote to you. To start chats yourself, ask an admin to switch on Find people."

    def __init__(self, db: Database, people: PingsetPeople, agents: AgentStore) -> None:
        self.db, self.people, self.agents = db, people, agents

    def can(self, user_id: str, feature: str) -> bool:
        """Whether this is switched on for a person; for an agent, whether its owner still may have it do that."""
        agent = self.agents.get(user_id)
        row = self.db.get_user_by_id(agent["owner_id"] if agent else user_id)
        return row is not None and self.people.can(dict(row), feature) and (agent is None or self.people.can(dict(row), "agents"))

    def met(self, user_id: str) -> set[str]:
        """Everybody who wrote to this person in a direct chat, called them or answered their call."""
        return {r["id"] for r in self.db.fetchall(
            """
            SELECT DISTINCT other.user_id AS id FROM chat_members me
            JOIN chats c ON c.id = me.chat_id AND c.type = 'direct'
            JOIN chat_members other ON other.chat_id = c.id AND other.user_id != me.user_id
            WHERE me.user_id = ? AND (
                EXISTS (SELECT 1 FROM messages m WHERE m.chat_id = c.id AND m.sender_id = other.user_id)
                OR EXISTS (SELECT 1 FROM calls k, json_each(k.participants_json) p WHERE k.chat_id = c.id AND p.value = other.user_id))
            """, (user_id,))}

    def out_of_sight(self) -> set[str]:
        """People who wait for an admin or are switched off: nobody finds them."""
        return {r["user_id"] for r in self.db.fetchall("SELECT user_id FROM people WHERE status != 'active'")}

    def findable(self, user_id: str) -> Callable[[str], bool]:
        """A test for other people's ids: may this person find them?"""
        hidden, met = self.out_of_sight(), self.met(user_id)
        everybody = self.can(user_id, "people")
        return lambda other: other == user_id or other in met or (everybody and other not in hidden)

    def knows(self, user_id: str) -> Callable[[str], bool]:
        """A test for other people's ids: may this person see their email address?"""
        if self.can(user_id, "people"):
            return lambda other: True
        met = self.met(user_id)
        return lambda other: other == user_id or other in met

    def may_write(self, user_id: str, chat_id: str) -> bool:
        """In a chat the person is in. Groups are fine: somebody invited them. So are agents: their owner allows it."""
        chat = self.db.fetchone("SELECT type FROM chats WHERE id = ?", (chat_id,))
        if chat is None or chat["type"] != "direct" or self.agents.get(user_id) is not None or self.can(user_id, "people"):
            return True
        others = [r["user_id"] for r in self.db.fetchall("SELECT user_id FROM chat_members WHERE chat_id = ? AND user_id != ?", (chat_id, user_id))]
        met = self.met(user_id)
        return all(o in met or self.agents.get(o) is not None for o in others)

    def need_write(self, user_id: str, chat_id: str) -> None:
        if not self.may_write(user_id, chat_id):
            raise errors.Forbidden(self.FIRST)

    def has_media(self, user_id: str, media_id: str) -> bool:
        """Their own file, or one from a chat they are in. Knowing an id isn't enough to pass a file on."""
        return self.db.fetchone(
            """
            SELECT 1 FROM media f WHERE f.id = ? AND (f.uploader_id = ?
                OR EXISTS (SELECT 1 FROM chat_members cm WHERE cm.chat_id = f.chat_id AND cm.user_id = ?)
                OR EXISTS (SELECT 1 FROM messages m JOIN chat_members cm ON cm.chat_id = m.chat_id AND cm.user_id = ? WHERE m.media_id = f.id))
            """, (media_id, user_id, user_id, user_id)) is not None

    def has_sticker(self, user_id: str, sticker_id: str) -> bool:
        return self.db.fetchone(
            """
            SELECT 1 FROM stickers s JOIN sticker_packs p ON p.id = s.pack_id WHERE s.id = ? AND (p.built_in = 1 OR p.owner_id = ? OR ?
                OR EXISTS (SELECT 1 FROM messages m JOIN chat_members cm ON cm.chat_id = m.chat_id AND cm.user_id = ? WHERE m.sticker_id = s.id))
            """, (sticker_id, user_id, int(self.can(user_id, "people")), user_id)) is not None

    def neighbours(self, user_id: str) -> set[str]:
        """Everybody who is in a chat with this person."""
        return {r["id"] for r in self.db.fetchall(
            "SELECT DISTINCT o.user_id AS id FROM chat_members me JOIN chat_members o ON o.chat_id = me.chat_id WHERE me.user_id = ?", (user_id,))}

    def watchers(self, user_id: str, online: Iterable[str]) -> set[str]:
        """Who of those online may know that this person comes and goes."""
        shared = self.neighbours(user_id)
        return {o for o in online if o != user_id and (o in shared or self.can(o, "people"))}


class Front:
    """Stands before the gate and puts two requests of the installed apps into the form it understands.

    - The live connection carries its session in the address (`/ws?token=…`); the gate reads headers.
    - `GET /users` was the list of contacts before the People page took that address. The web app says who it is with
      `X-Pingset: 1`; without that header the request means the contacts, as it always did.
    """

    def __init__(self, app: ASGIApp) -> None:
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] == "websocket" and scope["path"] == "/api/v1/ws":
            token = (parse_qs(scope.get("query_string", b"").decode("latin-1")).get("token") or [""])[0]
            if token:
                headers = [(k, v) for k, v in scope["headers"] if k.lower() != b"authorization"]
                scope = dict(scope) | {"headers": [*headers, (b"authorization", b"Bearer " + token.encode("latin-1", "replace"))]}
        elif scope["type"] == "http" and scope["path"] == "/api/v1/users" and scope["method"] in ("GET", "HEAD"):
            if dict(scope["headers"]).get(HEADER.encode()) != b"1":
                scope = dict(scope) | {"path": "/api/v1/contacts", "raw_path": b"/api/v1/contacts"}
        await self.app(scope, receive, send)
