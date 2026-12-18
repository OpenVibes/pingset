"""Agent accounts: storage, who may use them, and button cards."""

from __future__ import annotations

import json
import sqlite3
from typing import Any, Literal

from pydantic import BaseModel, Field, field_validator

from pingset.auth import hash_token
from pingset.db import Database

AGENT_CAP = 20
PROFILE_MAX_BYTES = 64 * 1024
AGENT_STATES = ("idle", "working", "needs_you", "off")


class CardButton(BaseModel):
    id: str = Field(..., min_length=1, max_length=64)
    label: str = Field(..., min_length=1, max_length=40)
    style: Literal["primary", "danger", "plain"] = "plain"


class Card(BaseModel):
    title: str = Field(default="", max_length=200)
    text: str = Field(..., min_length=1, max_length=4000)
    buttons: list[CardButton] = Field(..., min_length=1, max_length=4)
    single_use: bool = False

    @field_validator("buttons")
    @classmethod
    def unique_ids(cls, buttons: list[CardButton]) -> list[CardButton]:
        if len({b.id for b in buttons}) != len(buttons):
            raise ValueError("Button ids must be unique")
        return buttons


def card_fallback(card: dict[str, Any]) -> str:
    """Plain text that apps without card support show instead of the card."""
    lines = [card["title"]] if card.get("title") else []
    lines.append(card["text"])
    lines.append(" ".join(f"[{b['label']}]" for b in card["buttons"]))
    return "\n".join(lines)


def mentions(body: str, display_name: str) -> bool:
    return f"@{display_name}".lower() in (body or "").lower()


class AgentStore:
    """Reads and writes the agents table (one row per agent user)."""

    def __init__(self, db: Database) -> None:
        self.db = db

    def get(self, agent_id: str) -> sqlite3.Row | None:
        return self.db.fetchone(
            "SELECT a.*, u.display_name FROM agents a JOIN users u ON u.id = a.user_id WHERE a.user_id = ?",
            (agent_id,),
        )

    def active(self, agent_id: str) -> sqlite3.Row | None:
        row = self.get(agent_id)
        return row if row is not None and not row["disabled_at"] else None

    def by_key(self, token: str) -> sqlite3.Row | None:
        return self.db.fetchone(
            "SELECT a.*, u.display_name FROM agents a JOIN users u ON u.id = a.user_id "
            "WHERE a.key_hash = ? AND a.disabled_at IS NULL",
            (hash_token(token),),
        )

    @staticmethod
    def allowed_ids(row: sqlite3.Row) -> set[str]:
        return set(json.loads(row["allow_json"] or "[]")) | {row["owner_id"]}

    def can_use(self, agent_id: str, user_id: str) -> bool:
        row = self.active(agent_id)
        return row is not None and user_id in self.allowed_ids(row)

    def visible_ids(self, viewer_id: str) -> set[str]:
        """Active agents the viewer owns or is allowed to use."""
        rows = self.db.fetchall(
            """
            SELECT user_id FROM agents
            WHERE disabled_at IS NULL
              AND (owner_id = ? OR EXISTS (SELECT 1 FROM json_each(allow_json) WHERE value = ?))
            """,
            (viewer_id, viewer_id),
        )
        return {r["user_id"] for r in rows}

    def count_owned(self, owner_id: str) -> int:
        row = self.db.fetchone(
            "SELECT COUNT(*) AS cnt FROM agents WHERE owner_id = ? AND disabled_at IS NULL",
            (owner_id,),
        )
        return int(row["cnt"]) if row else 0

    def in_chat(self, chat_id: str) -> list[sqlite3.Row]:
        return self.db.fetchall(
            """
            SELECT a.*, u.display_name FROM chat_members cm
            JOIN agents a ON a.user_id = cm.user_id
            JOIN users u ON u.id = a.user_id
            WHERE cm.chat_id = ? AND a.disabled_at IS NULL
            """,
            (chat_id,),
        )

    def status(self, row: sqlite3.Row) -> dict[str, Any]:
        return {
            "state": row["state"],
            "line": row["line"],
            "chat_id": row["status_chat_id"],
            "updated_at": row["status_at"],
        }

    def public(self, row: sqlite3.Row, viewer_id: str) -> dict[str, Any]:
        """The `agent` block on a user object; the owner and the bot also see the allow-list."""
        data = {"owner_id": row["owner_id"], **self.status(row)}
        if viewer_id in (row["owner_id"], row["user_id"]):
            data["allow_user_ids"] = sorted(json.loads(row["allow_json"] or "[]"))
            data["disabled"] = bool(row["disabled_at"])
        return data
