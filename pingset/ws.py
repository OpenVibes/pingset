"""Async WebSocket connection manager and WebRTC signaling hub for Pingset."""

from __future__ import annotations

import asyncio
from collections.abc import Iterable
from typing import Any

from fastapi import WebSocket


class ConnectionManager:
    """Tracks live WebSocket connections per user and routes realtime/WebRTC events."""

    def __init__(self) -> None:
        self._connections: dict[str, set[WebSocket]] = {}
        self._lock = asyncio.Lock()

    async def connect(self, user_id: str, websocket: WebSocket) -> bool:
        """Accept a WebSocket and register it for user_id. Returns True if user just came online."""
        await websocket.accept()
        async with self._lock:
            sockets = self._connections.setdefault(user_id, set())
            was_offline = len(sockets) == 0
            sockets.add(websocket)
            return was_offline

    async def disconnect(self, user_id: str, websocket: WebSocket) -> bool:
        """Unregister a WebSocket. Returns True if user has no remaining connections."""
        async with self._lock:
            sockets = self._connections.get(user_id)
            if not sockets:
                return False
            sockets.discard(websocket)
            if not sockets:
                self._connections.pop(user_id, None)
                return True
            return False

    def is_online(self, user_id: str) -> bool:
        return bool(self._connections.get(user_id))

    def online_user_ids(self) -> set[str]:
        return set(self._connections.keys())

    async def send_to_user(self, user_id: str, payload: dict[str, Any]) -> None:
        async with self._lock:
            sockets = list(self._connections.get(user_id, ()))
        if not sockets:
            return
        dead: list[WebSocket] = []
        for ws in sockets:
            try:
                await ws.send_json(payload)
            except Exception:
                dead.append(ws)
        if dead:
            async with self._lock:
                user_sockets = self._connections.get(user_id)
                if user_sockets:
                    for ws in dead:
                        user_sockets.discard(ws)
                    if not user_sockets:
                        self._connections.pop(user_id, None)

    async def send_to_users(
        self,
        user_ids: Iterable[str],
        payload: dict[str, Any],
        *,
        exclude_user_id: str | None = None,
    ) -> None:
        unique_ids = {uid for uid in user_ids if uid and uid != exclude_user_id}
        if not unique_ids:
            return
        await asyncio.gather(*(self.send_to_user(uid, payload) for uid in unique_ids))

    async def broadcast(
        self,
        payload: dict[str, Any],
        *,
        exclude_user_id: str | None = None,
    ) -> None:
        async with self._lock:
            targets = [uid for uid in self._connections.keys() if uid != exclude_user_id]
        if not targets:
            return
        await asyncio.gather(*(self.send_to_user(uid, payload) for uid in targets))
