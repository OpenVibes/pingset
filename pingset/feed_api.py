"""REST route for the feed (CONTRACT §11)."""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Callable
from typing import TYPE_CHECKING, Any

from fastapi import Depends, FastAPI, Query

from pingset.db import utc_now_iso

if TYPE_CHECKING:
    from pingset.app import AuthPrincipal, PingsetService


def register_feed_routes(
    app: FastAPI, service: PingsetService, get_principal: Callable[..., AuthPrincipal]
) -> None:
    db = service.db

    def visible_message(message_id: str, viewer_id: str) -> sqlite3.Row | None:
        """The message as the viewer may still see it: not deleted, expired or cleared away."""
        return db.fetchone(
            """
            SELECT m.* FROM messages m
            JOIN chat_members cm ON cm.chat_id = m.chat_id AND cm.user_id = ?
            WHERE m.id = ? AND m.deleted_for_all = 0
              AND (m.expires_at IS NULL OR m.expires_at > ?)
              AND (cm.cleared_before IS NULL OR m.created_at > cm.cleared_before)
              AND NOT EXISTS (SELECT 1 FROM message_deletions md WHERE md.message_id = m.id AND md.user_id = ?)
            """,
            (viewer_id, message_id, utc_now_iso(), viewer_id),
        )

    def render(viewer_id: str) -> Callable[[sqlite3.Row], dict[str, Any] | None]:
        def one(event: sqlite3.Row) -> dict[str, Any] | None:
            if event["type"] == "agent":
                return {"agent": json.loads(event["agent_json"])}
            if event["type"] == "call":
                call = db.fetchone("SELECT * FROM calls WHERE id = ?", (event["ref_id"],))
                if call is None or call["status"] != "ringing":
                    return None
                return {"call": service.serialize_call(call, viewer_id)}
            msg = visible_message(event["ref_id"], viewer_id)
            return {"message": service.serialize_message(msg, viewer_id)} if msg is not None else None

        return one

    @app.get("/api/v1/feed")
    def read_feed(
        since: int | None = Query(default=None, ge=0), principal: Any = Depends(get_principal)
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        return service.feed.read(uid, since or 0, render(uid))
