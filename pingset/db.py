"""SQLite database schema and low-level helper layer for Pingset."""

from __future__ import annotations

import json
import sqlite3
import threading
import time
import uuid
from collections.abc import Callable
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone, tzinfo
from pathlib import Path
from typing import Any, Iterator

from pingset import timewords
from pingset.notify import init_outbox


@dataclass(frozen=True, slots=True)
class Actor:
    type: str
    name: str
    via: str


SYSTEM = Actor("app", "Pingset", "system")


def utc_now() -> datetime:
    return datetime.fromtimestamp(time.time(), timezone.utc)


def utc_now_iso() -> str:
    return utc_now().strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def iso_to_ts(iso_str: str | None) -> float:
    if not iso_str:
        return 0.0
    return datetime.fromisoformat(str(iso_str).replace("Z", "+00:00")).timestamp()


def ts_to_utc_iso(ts: float) -> str:
    return datetime.fromtimestamp(ts, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def iso_within(
    start: str | None,
    end: str | None,
    by: str | None = None,
    tz: tzinfo = timezone.utc,
    created: str = "created_at",
    updated: str = "updated_at",
    now: float | None = None,
) -> tuple[list[str], list[str]]:
    """Build SQL range conditions for TEXT UTC ISO-8601 (%Y-%m-%dT%H:%M:%S.%fZ) columns."""
    by_clean = (by or "created").strip().lower()
    if by_clean not in ("created", "updated"):
        raise timewords.BadTime("`by` is created or updated.")
    col = created if by_clean == "created" else updated
    a, b = timewords.span(start, end, tz, now)
    clauses: list[str] = []
    params: list[str] = []
    if a is not None:
        clauses.append(f"{col} >= ?")
        params.append(ts_to_utc_iso(a))
    if b is not None:
        clauses.append(f"{col} < ?")
        params.append(ts_to_utc_iso(b))
    return clauses, params


def new_id(prefix: str = "") -> str:
    raw = uuid.uuid4().hex
    return f"{prefix}{raw}" if prefix else raw


SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,
    email TEXT NOT NULL UNIQUE COLLATE NOCASE,
    display_name TEXT NOT NULL,
    password_hash TEXT NOT NULL,
    media_salt TEXT NOT NULL,
    role TEXT NOT NULL DEFAULT 'member' CHECK (role IN ('owner', 'admin', 'member')),
    about TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'available',
    avatar_media_id TEXT,
    settings_json TEXT NOT NULL DEFAULT '{}',
    last_seen TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash TEXT NOT NULL UNIQUE,
    prefix TEXT NOT NULL DEFAULT 'pss_',
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    last_used_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS api_keys (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    prefix TEXT NOT NULL DEFAULT 'psk_',
    scope TEXT NOT NULL DEFAULT 'read' CHECK (scope IN ('read', 'full')),
    created_at TEXT NOT NULL,
    last_used_at TEXT,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS invites (
    code TEXT PRIMARY KEY,
    created_by TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    max_uses INTEGER NOT NULL DEFAULT 1,
    uses INTEGER NOT NULL DEFAULT 0,
    expires_at TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS blocks (
    blocker_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    blocked_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TEXT NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id)
);

CREATE TABLE IF NOT EXISTS chats (
    id TEXT PRIMARY KEY,
    type TEXT NOT NULL CHECK (type IN ('direct', 'group')),
    name TEXT NOT NULL DEFAULT '',
    description TEXT NOT NULL DEFAULT '',
    avatar_media_id TEXT,
    disappearing_seconds INTEGER NOT NULL DEFAULT 0,
    created_by TEXT REFERENCES users(id) ON DELETE SET NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS chat_members (
    chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role TEXT NOT NULL DEFAULT 'member' CHECK (role IN ('admin', 'member')),
    pinned INTEGER NOT NULL DEFAULT 0,
    muted INTEGER NOT NULL DEFAULT 0,
    archived INTEGER NOT NULL DEFAULT 0,
    mark_unread INTEGER NOT NULL DEFAULT 0,
    cleared_before TEXT,
    last_read_message_id TEXT,
    joined_at TEXT NOT NULL,
    PRIMARY KEY (chat_id, user_id)
);

CREATE TABLE IF NOT EXISTS messages (
    id TEXT PRIMARY KEY,
    chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    sender_id TEXT REFERENCES users(id) ON DELETE SET NULL,
    kind TEXT NOT NULL DEFAULT 'text',
    body TEXT NOT NULL DEFAULT '',
    media_id TEXT,
    sticker_id TEXT,
    reply_to_id TEXT,
    forwarded INTEGER NOT NULL DEFAULT 0,
    pinned INTEGER NOT NULL DEFAULT 0,
    edited_at TEXT,
    deleted_for_all INTEGER NOT NULL DEFAULT 0,
    expires_at TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS message_deletions (
    message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TEXT NOT NULL,
    PRIMARY KEY (message_id, user_id)
);

CREATE TABLE IF NOT EXISTS message_reactions (
    message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    emoji TEXT NOT NULL,
    created_at TEXT NOT NULL,
    PRIMARY KEY (message_id, user_id, emoji)
);

CREATE TABLE IF NOT EXISTS message_stars (
    message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TEXT NOT NULL,
    PRIMARY KEY (message_id, user_id)
);

CREATE TABLE IF NOT EXISTS media (
    id TEXT PRIMARY KEY,
    uploader_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    chat_id TEXT REFERENCES chats(id) ON DELETE SET NULL,
    filename TEXT NOT NULL,
    stored_name TEXT NOT NULL,
    mime_type TEXT NOT NULL,
    category TEXT NOT NULL,
    size_bytes INTEGER NOT NULL,
    width INTEGER,
    height INTEGER,
    duration_ms INTEGER,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sticker_packs (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    owner_id TEXT REFERENCES users(id) ON DELETE SET NULL,
    built_in INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS stickers (
    id TEXT PRIMARY KEY,
    pack_id TEXT NOT NULL REFERENCES sticker_packs(id) ON DELETE CASCADE,
    label TEXT NOT NULL,
    emoji TEXT NOT NULL DEFAULT '',
    media_id TEXT,
    svg_data TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS calls (
    id TEXT PRIMARY KEY,
    chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    caller_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    call_type TEXT NOT NULL DEFAULT 'voice' CHECK (call_type IN ('voice', 'video')),
    status TEXT NOT NULL DEFAULT 'ringing' CHECK (status IN ('ringing', 'active', 'ended', 'missed', 'declined')),
    participants_json TEXT NOT NULL DEFAULT '[]',
    started_at TEXT NOT NULL,
    answered_at TEXT,
    ended_at TEXT
);

CREATE TABLE IF NOT EXISTS activity_log (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    actor TEXT NOT NULL,
    via TEXT NOT NULL,
    action TEXT NOT NULL,
    target_type TEXT NOT NULL,
    target_id TEXT NOT NULL,
    summary TEXT NOT NULL,
    undo_payload_json TEXT NOT NULL DEFAULT '{}',
    undoable INTEGER NOT NULL DEFAULT 0,
    undone INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS app_settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS agents (
    user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    owner_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    key_hash TEXT UNIQUE,
    allow_json TEXT NOT NULL DEFAULT '[]',
    state TEXT NOT NULL DEFAULT 'idle',
    line TEXT NOT NULL DEFAULT '',
    status_chat_id TEXT,
    status_at TEXT,
    profile_json TEXT NOT NULL DEFAULT '{}',
    disabled_at TEXT,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS bot_updates (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    agent_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    created_at TEXT NOT NULL
);

-- Feed (CONTRACT §11): one row per event per person; message and call rows point at the live record.
CREATE TABLE IF NOT EXISTS feed_events (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    type TEXT NOT NULL,
    chat_id TEXT,
    ref_id TEXT,
    agent_json TEXT,
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_token_hash ON sessions(token_hash);
CREATE INDEX IF NOT EXISTS idx_sessions_user_id ON sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_api_keys_token_hash ON api_keys(token_hash);
CREATE INDEX IF NOT EXISTS idx_api_keys_user_id ON api_keys(user_id);
CREATE INDEX IF NOT EXISTS idx_chat_members_user_id ON chat_members(user_id);
CREATE INDEX IF NOT EXISTS idx_messages_chat_created ON messages(chat_id, created_at);
CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender_id);
CREATE INDEX IF NOT EXISTS idx_media_chat ON media(chat_id);
CREATE INDEX IF NOT EXISTS idx_media_uploader ON media(uploader_id);
CREATE INDEX IF NOT EXISTS idx_calls_chat_started ON calls(chat_id, started_at);
CREATE INDEX IF NOT EXISTS idx_activity_user_created ON activity_log(user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_agents_owner ON agents(owner_id);
CREATE INDEX IF NOT EXISTS idx_bot_updates_agent ON bot_updates(agent_id, seq);
CREATE INDEX IF NOT EXISTS idx_feed_user_seq ON feed_events(user_id, seq);
"""

# Columns added after 0.1.1. ALTER TABLE keeps databases made by older servers working.
ADDED_COLUMNS = [
    ("users", "kind", "kind TEXT NOT NULL DEFAULT 'person'"),
    ("messages", "card_json", "card_json TEXT"),
    ("messages", "note", "note INTEGER NOT NULL DEFAULT 0"),
    ("users", "updated_at", "updated_at TEXT"),
    ("agents", "updated_at", "updated_at TEXT"),
    ("chats", "seen", "seen INTEGER"),
    ("calls", "seen", "seen INTEGER"),
    ("agents", "seen", "seen INTEGER"),
    ("activity_log", "seen", "seen INTEGER"),
    ("sessions", "device", "device TEXT NOT NULL DEFAULT ''"),
]

CHANGES_SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS changes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    at REAL NOT NULL,
    kind TEXT NOT NULL,
    object TEXT NOT NULL DEFAULT '',
    title TEXT NOT NULL DEFAULT '',
    summary TEXT NOT NULL DEFAULT '',
    actor_type TEXT NOT NULL DEFAULT '',
    actor_name TEXT NOT NULL DEFAULT '',
    actor_via TEXT NOT NULL DEFAULT '',
    chat_id TEXT,
    agent_id TEXT,
    owner_id TEXT,
    tombstone INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS chat_spans (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    chat_id TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    joined_at REAL NOT NULL,
    left_at REAL,
    join_change_id INTEGER,
    leave_change_id INTEGER
);

CREATE INDEX IF NOT EXISTS idx_changes_at ON changes(at DESC, id DESC);
CREATE INDEX IF NOT EXISTS idx_changes_chat ON changes(chat_id, at);
CREATE INDEX IF NOT EXISTS idx_changes_owner ON changes(owner_id, at);
CREATE INDEX IF NOT EXISTS idx_chat_spans_user_chat ON chat_spans(user_id, chat_id, joined_at);
"""


class Database:
    """Thread-safe SQLite database wrapper using WAL mode, foreign keys, and nestable transactions."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._local = threading.local()
        self._conns_lock = threading.Lock()
        self._conns: dict[threading.Thread, sqlite3.Connection] = {}
        self._init_schema()

    def _open_conn(self, *, autocommit: bool = True) -> sqlite3.Connection:
        conn = sqlite3.connect(
            str(self.db_path),
            timeout=15.0,
            check_same_thread=False,
            isolation_level=None if autocommit else "",
        )
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA foreign_keys = ON;")
        conn.execute("PRAGMA busy_timeout = 5000;")
        return conn

    def _init_schema(self) -> None:
        conn = self._open_conn(autocommit=False)
        try:
            conn.execute("PRAGMA journal_mode = WAL;")
            conn.executescript(SCHEMA_SQL)
            conn.executescript(CHANGES_SCHEMA_SQL)
            init_outbox(conn)
            for table, column, ddl in ADDED_COLUMNS:
                existing = {row[1] for row in conn.execute(f"PRAGMA table_info({table})")}
                if column not in existing:
                    conn.execute(f"ALTER TABLE {table} ADD COLUMN {ddl}")
            # Feed seq 1 is never used, so a client that got cursor 1 on an empty feed still sees the first event.
            conn.execute(
                "INSERT INTO sqlite_sequence(name, seq) SELECT 'feed_events', 1 "
                "WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = 'feed_events')"
            )
            conn.commit()
        finally:
            conn.close()

    def conn(self) -> sqlite3.Connection:
        c: sqlite3.Connection | None = getattr(self._local, "conn", None)
        if c is None:
            c = self._open_conn(autocommit=True)
            self._local.conn = c
            self._local.tx_depth = 0
            self._local.after = []
            with self._conns_lock:
                self._close_ended_threads()
                self._conns[threading.current_thread()] = c
        return c

    def _close_ended_threads(self) -> None:
        """Close what ended threads left open: the web server's worker threads come and go all day,
        and each connection holds two open files. Call with `_conns_lock` held."""
        for thread in [t for t in self._conns if not t.is_alive()]:
            try:
                self._conns.pop(thread).close()
            except sqlite3.Error:
                pass

    def close(self) -> None:
        with self._conns_lock:
            conns = list(self._conns.values())
            self._conns.clear()
        for c in conns:
            try:
                c.close()
            except Exception:
                pass
        if hasattr(self._local, "conn"):
            self._local.conn = None
            self._local.tx_depth = 0
            self._local.after = []

    def after(self, fn: Callable[[], None]) -> None:
        """Run `fn` once the outermost transaction commits, or immediately if not inside one."""
        depth = getattr(self._local, "tx_depth", 0)
        if depth > 0:
            self._local.after.append(fn)
        else:
            fn()

    @contextmanager
    def tx(self) -> Iterator[sqlite3.Connection]:
        """Atomic transaction; nestable via savepoints. `after()` callbacks fire only after commit."""
        c = self.conn()
        depth = getattr(self._local, "tx_depth", 0)
        if depth == 0:
            c.execute("BEGIN IMMEDIATE")
            self._local.tx_depth = 1
            self._local.after = []
            try:
                yield c
                c.execute("COMMIT")
            except Exception:
                try:
                    c.execute("ROLLBACK")
                except sqlite3.Error:
                    pass
                self._local.after = []
                raise
            finally:
                self._local.tx_depth = 0
            callbacks = list(self._local.after)
            self._local.after = []
            for cb in callbacks:
                cb()
        else:
            sp = f"sp_{depth}"
            c.execute(f"SAVEPOINT {sp}")
            self._local.tx_depth = depth + 1
            try:
                yield c
                c.execute(f"RELEASE SAVEPOINT {sp}")
            except Exception:
                try:
                    c.execute(f"ROLLBACK TO SAVEPOINT {sp}")
                    c.execute(f"RELEASE SAVEPOINT {sp}")
                except sqlite3.Error:
                    pass
                raise
            finally:
                self._local.tx_depth = depth

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        """Transaction context manager; joins an active `tx()` if already inside one."""
        with self.tx() as c:
            yield c

    def fetchone(self, sql: str, params: tuple[Any, ...] = ()) -> sqlite3.Row | None:
        return self.conn().execute(sql, params).fetchone()

    def fetchall(self, sql: str, params: tuple[Any, ...] = ()) -> list[sqlite3.Row]:
        return self.conn().execute(sql, params).fetchall()

    def execute(self, sql: str, params: tuple[Any, ...] = ()) -> int:
        cur = self.conn().execute(sql, params)
        return cur.rowcount

    def get_setting(self, key: str, default: str | None = None) -> str | None:
        row = self.fetchone("SELECT value FROM app_settings WHERE key = ?", (key,))
        return str(row["value"]) if row is not None else default

    def set_setting(self, key: str, value: str) -> None:
        self.execute(
            "INSERT INTO app_settings(key, value) VALUES (?, ?) "
            "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            (key, value),
        )

    def get_open_registration(self, env_default: bool) -> bool:
        val = self.get_setting("open_registration")
        if val is None:
            return env_default
        return val.lower() in {"1", "true", "yes", "on"}

    def set_open_registration(self, enabled: bool) -> bool:
        self.set_setting("open_registration", "true" if enabled else "false")
        return enabled

    def count_users(self) -> int:
        row = self.fetchone("SELECT COUNT(*) AS cnt FROM users WHERE kind = 'person'")
        return int(row["cnt"]) if row else 0

    def get_user_by_id(self, user_id: str) -> sqlite3.Row | None:
        return self.fetchone("SELECT * FROM users WHERE id = ?", (user_id,))

    def get_user_by_email(self, email: str) -> sqlite3.Row | None:
        return self.fetchone("SELECT * FROM users WHERE email = ?", (email.strip().lower(),))

    def log_activity(
        self,
        *,
        user_id: str,
        actor: str,
        via: str,
        action: str,
        target_type: str,
        target_id: str,
        summary: str,
        undo_payload: dict[str, Any] | None = None,
        undoable: bool = False,
    ) -> str:
        act_id = new_id("act_")
        now = utc_now_iso()
        self.execute(
            """
            INSERT INTO activity_log(
                id, user_id, actor, via, action, target_type, target_id,
                summary, undo_payload_json, undoable, undone, created_at, seen
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, 1)
            """,
            (
                act_id,
                user_id,
                actor,
                via,
                action,
                target_type,
                target_id,
                summary,
                json.dumps(undo_payload or {}),
                1 if undoable else 0,
                now,
            ),
        )
        return act_id
