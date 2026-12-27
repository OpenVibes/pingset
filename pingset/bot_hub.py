"""Bot runtime: the per-agent update queue with long-poll, send rate limit and edit coalescing."""

from __future__ import annotations

import asyncio
import json
import threading
import time
from collections import deque
from collections.abc import Awaitable, Callable
from datetime import timedelta
from typing import Any

from pingset.db import Database, utc_now, utc_now_iso

UPDATE_TTL = timedelta(days=7)
BATCH_LIMIT = 100


class UpdateQueue:
    """Stores updates in SQLite (kept 7 days) and wakes long-polls when one arrives."""

    def __init__(self, db: Database) -> None:
        self.db = db
        self._lock = threading.Lock()
        self._waiters: dict[str, set[tuple[asyncio.AbstractEventLoop, asyncio.Event]]] = {}

    def push(self, agent_id: str, kind: str, payload: dict[str, Any]) -> None:
        self.db.execute(
            "INSERT INTO bot_updates(agent_id, type, payload_json, created_at) VALUES (?, ?, ?, ?)",
            (agent_id, kind, json.dumps(payload), utc_now_iso()),
        )

        def _wake() -> None:
            with self._lock:
                waiters = list(self._waiters.get(agent_id, ()))
            # Pushes can come from worker threads; set each event on its own loop.
            for loop, event in waiters:
                loop.call_soon_threadsafe(event.set)

        self.db.after(_wake)

    def clear(self, agent_id: str) -> None:
        self.db.execute("DELETE FROM bot_updates WHERE agent_id = ?", (agent_id,))

    def _fetch(self, agent_id: str, since: int) -> list[dict[str, Any]]:
        rows = self.db.fetchall(
            "SELECT * FROM bot_updates WHERE agent_id = ? AND seq > ? ORDER BY seq ASC LIMIT ?",
            (agent_id, since, BATCH_LIMIT),
        )
        return [
            {"id": str(r["seq"]), "type": r["type"], "at": r["created_at"], **json.loads(r["payload_json"])}
            for r in rows
        ]

    async def poll(self, agent_id: str, since: int, wait: float) -> tuple[list[dict[str, Any]], str]:
        cutoff = (utc_now() - UPDATE_TTL).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
        self.db.execute("DELETE FROM bot_updates WHERE agent_id = ? AND created_at < ?", (agent_id, cutoff))

        # Register before reading so a push between the read and the wait is not missed.
        waiter = (asyncio.get_running_loop(), asyncio.Event())
        with self._lock:
            self._waiters.setdefault(agent_id, set()).add(waiter)
        try:
            updates = self._fetch(agent_id, since)
            if not updates and wait > 0:
                try:
                    await asyncio.wait_for(waiter[1].wait(), timeout=wait)
                except TimeoutError:
                    pass
                updates = self._fetch(agent_id, since)
        finally:
            with self._lock:
                self._waiters[agent_id].discard(waiter)
                if not self._waiters[agent_id]:
                    del self._waiters[agent_id]
        cursor = updates[-1]["id"] if updates else str(since)
        return updates, cursor


class RateLimiter:
    """Sliding-window limit: at most `limit` hits per `window` seconds per key."""

    def __init__(self, limit: int = 60, window: float = 60.0) -> None:
        self.limit = limit
        self.window = window
        self._hits: dict[str, deque[float]] = {}
        self._lock = threading.Lock()

    def hit(self, key: str) -> bool:
        now = time.monotonic()
        with self._lock:
            hits = self._hits.setdefault(key, deque())
            while hits and hits[0] <= now - self.window:
                hits.popleft()
            if len(hits) >= self.limit:
                return False
            hits.append(now)
            return True


class EditCoalescer:
    """Sends at most one `message.update` per message every `interval` seconds; the last edit always goes out."""

    def __init__(self, interval: float = 0.5) -> None:
        self.interval = interval
        self._last: dict[str, float] = {}
        self._pending: set[str] = set()
        self._tasks: set[asyncio.Task[None]] = set()

    async def submit(self, message_id: str, broadcast: Callable[[], Awaitable[None]]) -> None:
        if message_id in self._pending:
            return  # the scheduled broadcast reads the newest version when it fires
        now = time.monotonic()
        delay = self._last.get(message_id, 0.0) + self.interval - now
        if delay <= 0:
            self._forget_old(now)
            self._last[message_id] = now
            await broadcast()
            return
        self._pending.add(message_id)

        async def later() -> None:
            await asyncio.sleep(delay)
            self._pending.discard(message_id)
            self._last[message_id] = time.monotonic()
            await broadcast()

        task = asyncio.create_task(later())
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)

    def _forget_old(self, now: float) -> None:
        if len(self._last) > 1000:
            self._last = {k: v for k, v in self._last.items() if now - v < self.interval}
