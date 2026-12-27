"""`changes`: what happened in Pingset (chats, members, calls, agents), in the words of docs/CHANGES.md.

Messages are NEVER recorded here (never a word, not even a first line, and no alerts for messages).
A person sees only chats they are in, from when they joined, and a chat they left ends there.
Agent lifecycle changes are visible to that agent's owner. All alerts are info.
"""

from __future__ import annotations

import time
from collections.abc import Iterable
from typing import TYPE_CHECKING, Any

from pingset import timewords
from pingset.db import SYSTEM, Actor, Database, iso_to_ts

if TYPE_CHECKING:
    from pingset.notify import Notifier

APP = "pingset"
KEPT_DAYS = 30
CHUNK = 300


class BadCursor(ValueError):
    """Cursor that does not refer to a known change row."""


def _clean(text: str, limit: int = 200) -> str:
    return " ".join((text or "").split())[:limit]


def wanted(kinds: str | Iterable[str] | None) -> list[str]:
    names = kinds.split(",") if isinstance(kinds, str) else kinds or []
    clean = [k.strip().lower().removeprefix(APP + ".") for k in names if k and k.strip()]
    return [f"{APP}.{k}" for k in clean if k != APP]


class Changes:
    def __init__(self, db: Database, tz: str = "UTC", notifier: "Notifier | None" = None) -> None:
        self.db = db
        self.tz = timewords.zone(tz)
        self.notifier = notifier

    def server_owner_id(self) -> str | None:
        row = self.db.fetchone(
            "SELECT id FROM users WHERE kind = 'person' AND role = 'owner' ORDER BY created_at ASC LIMIT 1"
        )
        if row:
            return str(row["id"])
        row = self.db.fetchone("SELECT id FROM users WHERE kind = 'person' ORDER BY created_at ASC LIMIT 1")
        return str(row["id"]) if row else None

    def chat_title(self, chat_id: str) -> str:
        """Neutral chat title containing no message text: group name or member names for a DM."""
        chat = self.db.fetchone("SELECT type, name FROM chats WHERE id = ?", (chat_id,))
        if not chat:
            return "A chat"
        if chat["type"] == "group":
            return _clean(chat["name"] or "Group chat", 200)
        if chat["name"]:
            return _clean(chat["name"], 200)
        members = self.db.fetchall(
            """
            SELECT u.display_name FROM chat_members cm
            JOIN users u ON u.id = cm.user_id
            WHERE cm.chat_id = ?
            ORDER BY cm.joined_at ASC, u.display_name COLLATE NOCASE ASC
            """,
            (chat_id,),
        )
        names = [str(m["display_name"]) for m in members if m["display_name"]]
        if len(names) >= 2:
            return _clean(f"{names[0]} & {names[1]}", 200)
        if len(names) == 1:
            return _clean(names[0], 200)
        return "Direct chat"

    # ------------------------------------------------------------------ membership spans

    def open_span(
        self,
        chat_id: str,
        user_id: str,
        *,
        at: float,
        change_id: int | None = None,
    ) -> None:
        existing = self.db.fetchone(
            "SELECT id FROM chat_spans WHERE chat_id = ? AND user_id = ? AND left_at IS NULL",
            (chat_id, user_id),
        )
        if existing is not None:
            return
        self.db.execute(
            """
            INSERT INTO chat_spans(chat_id, user_id, joined_at, left_at, join_change_id, leave_change_id)
            VALUES (?, ?, ?, NULL, ?, NULL)
            """,
            (chat_id, user_id, at, change_id),
        )

    def close_span(
        self,
        chat_id: str,
        user_id: str,
        *,
        at: float,
        change_id: int | None = None,
    ) -> None:
        self.db.execute(
            """
            UPDATE chat_spans
            SET left_at = ?, leave_change_id = ?
            WHERE chat_id = ? AND user_id = ? AND left_at IS NULL
            """,
            (at, change_id, chat_id, user_id),
        )

    def _owner_visible(
        self,
        *,
        chat_id: str | None,
        owner_id: str | None,
        at: float,
        change_id: int,
    ) -> bool:
        srv_owner = self.server_owner_id()
        if not srv_owner:
            return False
        if chat_id is not None:
            row = self.db.fetchone(
                """
                SELECT 1 FROM chat_spans s
                WHERE s.chat_id = ?
                  AND s.user_id = ?
                  AND (? > s.joined_at OR (? = s.joined_at AND (s.join_change_id IS NULL OR ? >= s.join_change_id)))
                  AND (
                      s.left_at IS NULL
                      OR ? < s.left_at
                      OR (? = s.left_at AND (s.leave_change_id IS NULL OR ? <= s.leave_change_id))
                  )
                LIMIT 1
                """,
                (chat_id, srv_owner, at, at, change_id, at, at, change_id),
            )
            return row is not None
        if owner_id is not None:
            return owner_id == srv_owner
        return False

    # ------------------------------------------------------------------ recording & alerts

    def record(
        self,
        kind: str,
        *,
        object: str = "",  # noqa: A002
        title: str = "",
        summary: str = "",
        actor: Actor = SYSTEM,
        chat_id: str | None = None,
        agent_id: str | None = None,
        owner_id: str | None = None,
        tombstone: bool = False,
        alert: bool = True,
        fetch: dict[str, Any] | None = None,
        at: float | None = None,
    ) -> int:
        ts = time.time() if at is None else float(at)
        full = kind if kind.startswith(APP + ".") else f"{APP}.{kind}"
        clean_title = _clean(title, 200)
        clean_summary = _clean(summary, 200)
        cur = self.db.conn().execute(
            """
            INSERT INTO changes(
                at, kind, object, title, summary,
                actor_type, actor_name, actor_via,
                chat_id, agent_id, owner_id, tombstone
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                ts,
                full,
                (object or "")[:128],
                clean_title,
                clean_summary,
                actor.type,
                (actor.name or "")[:80],
                actor.via,
                chat_id,
                agent_id,
                owner_id,
                1 if tombstone else 0,
            ),
        )
        cid = int(cur.lastrowid)
        if alert:
            self.notify(
                full,
                object=object,
                title=clean_title,
                summary=clean_summary,
                actor=actor,
                chat_id=chat_id,
                owner_id=owner_id,
                change_id=cid,
                fetch=fetch,
                at=ts,
            )
        return cid

    def notify(
        self,
        kind: str,
        *,
        object: str = "",  # noqa: A002
        title: str = "",
        summary: str = "",
        actor: Actor = SYSTEM,
        chat_id: str | None = None,
        owner_id: str | None = None,
        change_id: int = 0,
        fetch: dict[str, Any] | None = None,
        at: float | None = None,
    ) -> None:
        if not self.notifier or not self.notifier.enabled:
            return
        ts = time.time() if at is None else float(at)
        if not self._owner_visible(chat_id=chat_id, owner_id=owner_id, at=ts, change_id=change_id):
            return
        full = kind if kind.startswith(APP + ".") else f"{APP}.{kind}"
        if title and summary and not summary.lower().startswith(title.lower()):
            line = f"{title}: {summary}"
        else:
            line = summary or title or full
        self.notifier.enqueue(
            self.db.conn(),
            kind=full,
            object=object,
            summary=_clean(line, 200),
            actor={"type": actor.type, "name": actor.name, "via": actor.via},
            needs="info",
            fetch=fetch,
            at=timewords.iso(ts, self.tz),
        )
        self.db.after(self.notifier.wake)

    # ------------------------------------------------------------------ import from older versions

    def fill(self) -> None:
        """Import chats, members, calls and agent lifecycle rows written by older versions (`seen IS NULL`).

        Never imports messages or `send_message` activity rows.
        """
        with self.db.tx():
            now_ts = time.time()

            # 1. Sync chat_spans with current chat_members (backfill old DBs or rollback changes).
            members = self.db.fetchall(
                "SELECT chat_id, user_id, joined_at FROM chat_members ORDER BY joined_at ASC"
            )
            live_pairs = {(r["chat_id"], r["user_id"]) for r in members}
            for m in members:
                self.open_span(m["chat_id"], m["user_id"], at=iso_to_ts(m["joined_at"]))

            open_spans = self.db.fetchall(
                "SELECT id, chat_id, user_id FROM chat_spans WHERE left_at IS NULL"
            )
            for s in open_spans:
                if (s["chat_id"], s["user_id"]) not in live_pairs:
                    crow = self.db.fetchone("SELECT updated_at FROM chats WHERE id = ?", (s["chat_id"],))
                    left_ts = iso_to_ts(crow["updated_at"]) if crow and crow["updated_at"] else now_ts
                    self.db.execute("UPDATE chat_spans SET left_at = ? WHERE id = ?", (left_ts, s["id"]))

            # 2. Import unseen chats (and members who joined a group after creation).
            unseen_chats = self.db.fetchall("SELECT * FROM chats WHERE seen IS NULL ORDER BY created_at ASC")
            for c in unseen_chats:
                creator_name = ""
                if c["created_by"]:
                    u = self.db.get_user_by_id(c["created_by"])
                    if u:
                        creator_name = str(u["display_name"])
                title = self.chat_title(c["id"])
                created_ts = iso_to_ts(c["created_at"])
                self.record(
                    "chat.created",
                    object=f"chat:{c['id']}",
                    title=title,
                    summary="Created group" if c["type"] == "group" else "Started a direct chat",
                    actor=Actor("me", creator_name, ""),
                    chat_id=c["id"],
                    alert=False,
                    at=created_ts,
                )
                if c["type"] == "group":
                    later_members = self.db.fetchall(
                        """
                        SELECT cm.user_id, cm.joined_at, u.display_name
                        FROM chat_members cm
                        JOIN users u ON u.id = cm.user_id
                        WHERE cm.chat_id = ? AND cm.joined_at > ?
                        ORDER BY cm.joined_at ASC
                        """,
                        (c["id"], c["created_at"]),
                    )
                    for lm in later_members:
                        self.record(
                            "member.added",
                            object=f"chat:{c['id']}",
                            title=title,
                            summary=f"Added {lm['display_name']}",
                            actor=Actor("me", "", ""),
                            chat_id=c["id"],
                            alert=False,
                            at=iso_to_ts(lm["joined_at"]),
                        )
            if unseen_chats:
                self.db.execute("UPDATE chats SET seen = 1 WHERE seen IS NULL")

            # 3. Import unseen calls.
            unseen_calls = self.db.fetchall("SELECT * FROM calls WHERE seen IS NULL ORDER BY started_at ASC")
            for cal in unseen_calls:
                caller = self.db.get_user_by_id(cal["caller_id"])
                caller_name = str(caller["display_name"]) if caller else ""
                title = self.chat_title(cal["chat_id"])
                self.record(
                    "call.started",
                    object=f"call:{cal['id']}",
                    title=title,
                    summary=f"Started a {cal['call_type']} call",
                    actor=Actor("me", caller_name, ""),
                    chat_id=cal["chat_id"],
                    alert=False,
                    at=iso_to_ts(cal["started_at"]),
                )
                if cal["status"] in ("ended", "missed", "declined") and cal["ended_at"]:
                    verb = {"ended": "Ended", "missed": "Missed", "declined": "Declined"}[cal["status"]]
                    self.record(
                        f"call.{cal['status']}",
                        object=f"call:{cal['id']}",
                        title=title,
                        summary=f"{verb} {cal['call_type']} call",
                        actor=Actor("me", "", ""),
                        chat_id=cal["chat_id"],
                        alert=False,
                        at=iso_to_ts(cal["ended_at"]),
                    )
            if unseen_calls:
                self.db.execute("UPDATE calls SET seen = 1 WHERE seen IS NULL")

            # 4. Import unseen agent activity_log entries (strictly skipping send_message!).
            action_map = {
                "create_agent": ("agent.created", "Created agent", False),
                "update_agent": ("agent.updated", "Updated agent", False),
                "rotate_agent_key": ("agent.key_rotated", "Rotated bot key", False),
                "disable_agent": ("agent.disabled", "Disabled agent", True),
            }
            seen_created_agents: set[str] = set()
            unseen_act = self.db.fetchall(
                "SELECT * FROM activity_log WHERE seen IS NULL ORDER BY created_at ASC"
            )
            for row in unseen_act:
                act_name = row["action"]
                if act_name not in action_map:
                    # Explicitly skip send_message and any non-agent activity rows!
                    continue
                kind, default_summary, is_tomb = action_map[act_name]
                agent_id = row["target_id"]
                if act_name == "create_agent":
                    seen_created_agents.add(agent_id)
                u = self.db.get_user_by_id(agent_id)
                title = str(u["display_name"]) if u else "Agent"
                via = "api" if row["via"] == "api_key" else (row["via"] or "")
                actor_type = "agent" if row["via"] in ("api_key", "mcp") else "me"
                self.record(
                    kind,
                    object=f"agent:{agent_id}",
                    title=title,
                    summary=default_summary,
                    actor=Actor(actor_type, str(row["actor"] or ""), via),
                    agent_id=agent_id,
                    owner_id=row["user_id"],
                    tombstone=is_tomb,
                    alert=False,
                    at=iso_to_ts(row["created_at"]),
                )
            if unseen_act:
                self.db.execute("UPDATE activity_log SET seen = 1 WHERE seen IS NULL")

            # 5. Any unseen agent rows without a create_agent activity entry.
            unseen_agents = self.db.fetchall(
                """
                SELECT a.*, u.display_name FROM agents a
                JOIN users u ON u.id = a.user_id
                WHERE a.seen IS NULL
                ORDER BY a.created_at ASC
                """
            )
            for ag in unseen_agents:
                if ag["user_id"] not in seen_created_agents:
                    owner = self.db.get_user_by_id(ag["owner_id"])
                    owner_name = str(owner["display_name"]) if owner else ""
                    self.record(
                        "agent.created",
                        object=f"agent:{ag['user_id']}",
                        title=str(ag["display_name"]),
                        summary="Created agent",
                        actor=Actor("me", owner_name, ""),
                        agent_id=ag["user_id"],
                        owner_id=ag["owner_id"],
                        alert=False,
                        at=iso_to_ts(ag["created_at"]),
                    )
                    if ag["disabled_at"]:
                        self.record(
                            "agent.disabled",
                            object=f"agent:{ag['user_id']}",
                            title=str(ag["display_name"]),
                            summary="Disabled agent",
                            actor=Actor("me", owner_name, ""),
                            agent_id=ag["user_id"],
                            owner_id=ag["owner_id"],
                            tombstone=True,
                            alert=False,
                            at=iso_to_ts(ag["disabled_at"]),
                        )
            if unseen_agents:
                self.db.execute("UPDATE agents SET seen = 1 WHERE seen IS NULL")

    # ------------------------------------------------------------------ pruning and reading

    def prune(self) -> int:
        return self.db.execute(
            "DELETE FROM changes WHERE tombstone = 1 AND at < ?",
            (time.time() - KEPT_DAYS * 86400,),
        )

    def _out(self, r: Any) -> dict[str, Any]:
        return {
            "id": int(r["id"]),
            "at": timewords.iso(r["at"], self.tz),
            "kind": r["kind"],
            "object": r["object"],
            "title": r["title"],
            "actor": {
                "type": r["actor_type"],
                "name": r["actor_name"],
                "via": r["actor_via"],
            },
            "summary": r["summary"],
        }

    def list(
        self,
        user_id: str,
        start: str | None = None,
        end: str | None = None,
        kinds: str | Iterable[str] | None = None,
        who: str | None = None,
        limit: int = 50,
        cursor: str | None = None,
    ) -> dict[str, Any]:
        where, args = timewords.within(start, end, tz=self.tz, created="c.at")
        # Visibility:
        # - chat/member/call rows: only chats the caller was in, from join to leave (ends at leave).
        # - agent rows (no chat_id): only the agent's owner.
        where.append(
            """(
                (c.chat_id IS NOT NULL AND EXISTS (
                    SELECT 1 FROM chat_spans s
                    WHERE s.chat_id = c.chat_id
                      AND s.user_id = ?
                      AND (
                          c.at > s.joined_at
                          OR (c.at = s.joined_at AND (s.join_change_id IS NULL OR c.id >= s.join_change_id))
                      )
                      AND (
                          s.left_at IS NULL
                          OR c.at < s.left_at
                          OR (c.at = s.left_at AND (s.leave_change_id IS NULL OR c.id <= s.leave_change_id))
                      )
                ))
                OR (c.chat_id IS NULL AND c.owner_id = ?)
            )"""
        )
        args.extend([user_id, user_id])
        where.append("NOT (c.tombstone = 1 AND c.at < ?)")
        args.append(time.time() - KEPT_DAYS * 86400)

        below_at, below_id = float("inf"), 0
        if cursor:
            row = (
                self.db.fetchone("SELECT at, id FROM changes WHERE id = ?", (int(cursor),))
                if str(cursor).isdigit()
                else None
            )
            if not row:
                raise BadCursor("That cursor isn't one of ours. Start from the first page.")
            below_at, below_id = float(row["at"]), int(row["id"])

        limit = max(1, min(200, int(limit)))
        names = wanted(kinds)
        who_clean = (who or "").strip().lower()
        found: list[dict[str, Any]] = []
        while len(found) <= limit:
            if below_at == float("inf"):
                rows = self.db.fetchall(
                    f"SELECT c.* FROM changes c WHERE {' AND '.join(where)} ORDER BY c.at DESC, c.id DESC LIMIT ?",
                    (*args, CHUNK),
                )
            else:
                rows = self.db.fetchall(
                    f"SELECT c.* FROM changes c WHERE {' AND '.join(where)} "
                    "AND (c.at < ? OR (c.at = ? AND c.id < ?)) ORDER BY c.at DESC, c.id DESC LIMIT ?",
                    (*args, below_at, below_at, below_id, CHUNK),
                )
            for r in rows:
                c = self._out(r)
                if names and not any(c["kind"] == k or c["kind"].startswith(k + ".") for k in names):
                    continue
                if who_clean and who_clean not in (c["actor"]["type"].lower(), c["actor"]["name"].lower()):
                    continue
                found.append(c)
            if len(rows) < CHUNK:
                break
            below_at, below_id = float(rows[-1]["at"]), int(rows[-1]["id"])
        page = found[:limit]
        return {
            "changes": page,
            "next_cursor": str(page[-1]["id"]) if len(found) > limit else None,
        }
