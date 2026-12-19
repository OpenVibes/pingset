"""The per-person feed (CONTRACT §11): what a phone should hear about while its live connection is down."""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Callable
from typing import Any

from pingset.db import Database, utc_now_iso

KEEP_PER_USER = 500
PAGE_LIMIT = 200


class FeedStore:
    """Writes feed events for the right people and reads them back by cursor."""

    def __init__(self, db: Database) -> None:
        self.db = db

    def add(
        self,
        user_id: str,
        kind: str,
        chat_id: str | None,
        *,
        ref_id: str | None = None,
        agent: dict[str, Any] | None = None,
    ) -> int:
        with self.db.connect() as conn:
            cur = conn.execute(
                "INSERT INTO feed_events(user_id, type, chat_id, ref_id, agent_json, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (user_id, kind, chat_id, ref_id, json.dumps(agent) if agent else None, utc_now_iso()),
            )
            seq = int(cur.lastrowid)
            conn.execute(
                "DELETE FROM feed_events WHERE user_id = ? AND seq <= ("
                "SELECT seq FROM feed_events WHERE user_id = ? ORDER BY seq DESC LIMIT 1 OFFSET ?)",
                (user_id, user_id, KEEP_PER_USER),
            )
        return seq

    def on_message(self, msg_row: sqlite3.Row) -> None:
        """A new message: every person in the chat except the sender, unless they muted it."""
        rows = self.db.fetchall(
            "SELECT cm.user_id, cm.muted, u.kind FROM chat_members cm "
            "JOIN users u ON u.id = cm.user_id WHERE cm.chat_id = ?",
            (msg_row["chat_id"],),
        )
        for r in rows:
            if r["user_id"] == msg_row["sender_id"] or r["kind"] != "person" or r["muted"]:
                continue
            self.add(r["user_id"], "message", msg_row["chat_id"], ref_id=msg_row["id"])

    def on_call(self, call_row: sqlite3.Row) -> None:
        """A call starts ringing: every person in the chat except the caller."""
        rows = self.db.fetchall(
            "SELECT cm.user_id FROM chat_members cm JOIN users u ON u.id = cm.user_id "
            "WHERE cm.chat_id = ? AND u.kind = 'person' AND cm.user_id != ?",
            (call_row["chat_id"], call_row["caller_id"]),
        )
        for r in rows:
            self.add(r["user_id"], "call", call_row["chat_id"], ref_id=call_row["id"])

    def on_agent_needs_you(self, agent_id: str, line: str, chat_id: str | None, people: set[str]) -> None:
        agent = {"user_id": agent_id, "state": "needs_you", "line": line, "chat_id": chat_id}
        for uid in sorted(people):
            self.add(uid, "agent", chat_id, agent=agent)

    def high_water(self) -> int:
        row = self.db.fetchone("SELECT seq FROM sqlite_sequence WHERE name = 'feed_events'")
        return int(row["seq"]) if row else 0

    def read(
        self, user_id: str, since: int, render: Callable[[sqlite3.Row], dict[str, Any] | None]
    ) -> dict[str, Any]:
        """Events after `since`, oldest first. `render` returns None for events no longer worth showing."""
        top = self.high_water()
        if since <= 0:
            return {"seq": top, "events": [], "more": False}
        rows = self.db.fetchall(
            "SELECT * FROM feed_events WHERE user_id = ? AND seq > ? AND seq <= ? ORDER BY seq ASC LIMIT ?",
            (user_id, since, top, PAGE_LIMIT + 1),
        )
        more = len(rows) > PAGE_LIMIT
        rows = rows[:PAGE_LIMIT]
        events = []
        for r in rows:
            body = render(r)
            if body is not None:
                events.append({"seq": r["seq"], "at": r["created_at"], "type": r["type"], "chat_id": r["chat_id"], **body})
        return {"seq": rows[-1]["seq"] if more else top, "events": events, "more": more}
