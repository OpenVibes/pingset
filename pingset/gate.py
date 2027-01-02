"""Stands in front of the whole app and turns away what a person may not do. Accounts kit 1: the same file in every app, don't change it here.

The app keeps one table in its access.py, read from the top, the first match counts:

    RULES = (("*",     "/api/v1/auth/**",  ANY),            # anybody who is signed in
             ("GET",   "/api/v1/items/**", "see"),          # people with the feature "see"
             ("WRITE", "/api/v1/items/**", "change"),       # POST, PUT, PATCH, DELETE
             ("GET",   "/api/v1/stream",   ("see", "x")),   # any of these features
             ("*",     "/api/v1/server",   ADMIN))
    TOOLS = {"list_items": "see", "add_item": "change"}     # the agents' tools at /mcp

`*` is one part of a path, `/**` is the path itself and everything below it. What is under /api/ and in no rule is for
admins only, and so is a tool that isn't listed: something new is closed until somebody decides who may use it.
Other MCP requests go by their method in the same table: {"resources/read": "see"}.
An agent key may do what its owner may do. Without the feature `agents` (if the app has one) the person's keys do nothing.
"""

from __future__ import annotations

import asyncio
import json
import re
import threading
from typing import Any, Callable, Iterable

import anyio
from starlette.requests import HTTPConnection
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from .people import NO_ACCESS, WAITS, People

OPEN, ANY, ADMIN = "@open", "@any", "@admin"       # no account needed, any account (also one that waits), admins
WRITES = ("POST", "PUT", "PATCH", "DELETE")
MCP_MAX = 64 << 20
LOOK_AGAIN = 30.0                 # seconds
HARMLESS = ("", "initialize", "ping", "logging/setLevel", "tools/list", "prompts/list", "resources/list", "resources/templates/list")


def _pattern(path: str) -> re.Pattern[str]:
    below = path.endswith("/**")
    parts = [r"[^/]+" if p == "*" or p.startswith("{") else re.escape(p) for p in (path[:-3] if below else path).split("/")]
    return re.compile("/".join(parts) + (r"(/.*)?" if below else ""), re.S)


def _once(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
    """An object that names something twice could mean one thing here and another in the app."""
    if len(dict(pairs)) != len(pairs):
        raise ValueError("named twice")
    return dict(pairs)


class Gate:
    """app.add_middleware(Gate, people=…, check=auth.check, cookie=COOKIE, rules=RULES, tools=TOOLS, streams=("/api/v1/stream",))

    check(raw)   the app's own: (user, token) for a session or key, or None
    streams      connections that stay open. They end when somebody's rights change; the app comes back and is asked again.
    """

    def __init__(self, app: ASGIApp, people: People, check: Callable[[str | None], Any], cookie: str, rules: Iterable[tuple[str, str, Any]],
                 tools: dict[str, Any] | None = None, streams: tuple[str, ...] = (), guarded: tuple[str, ...] = ("/api/",), mcp: str = "/mcp",
                 sessions: str = "session", is_key: Callable[[dict[str, Any]], bool] | None = None) -> None:
        self.app, self.people, self.check, self.cookie, self.guarded, self.mcp = app, people, check, cookie, guarded, mcp
        self.rules = [(m, _pattern(p), need) for m, p, need in rules]
        self.tools, self.streams = tools or {}, tuple(_pattern(s) for s in streams)
        self.sessions, self.is_key = sessions, is_key or (lambda token: token.get("kind") != sessions)
        known = {*people.ids, OPEN, ANY, ADMIN}
        for need in [r[2] for r in self.rules] + list(self.tools.values()):
            wrong = {need} - known if isinstance(need, str) else set(need) - set(people.ids)
            if wrong:
                raise ValueError(f"access.py names a feature that doesn't exist: {sorted(wrong)[0]}")
        self.lock, self.going = threading.Lock(), {}       # type: ignore[var-annotated]
        before = people.on_change

        def changed(user_id: Any) -> None:
            before(user_id)
            self.end(user_id)

        people.on_change = changed

    # ------------------------------------------------------------------ the decision

    def rule(self, method: str, path: str) -> Any:
        """What this request needs, or None when no rule speaks about it."""
        kind = "GET" if method in ("GET", "HEAD", "OPTIONS", "WEBSOCKET") else "WRITE"
        for m, p, need in self.rules:
            if m in ("*", method, kind) and p.fullmatch(path):
                return need
        return ADMIN if path.startswith(self.guarded) else None

    def no(self, user: dict[str, Any], need: Any) -> str | None:
        """Why this person may not, or None."""
        if need == ANY:
            return None
        if need == ADMIN:
            return None if self.people.is_admin(user) else "Only an admin can do that."
        if self.people.can(user, *((need,) if isinstance(need, str) else need)):
            return None
        return WAITS if self.people.status(user) == "waiting" else NO_ACCESS

    def key_off(self, user: dict[str, Any], token: dict[str, Any]) -> bool:
        return "agents" in self.people.ids and self.is_key(token) and not self.people.can(user, "agents")

    def key_in_cookie(self, conn: HTTPConnection) -> bool:
        """Anything but a session (an agent's key, a computer's) where a session belongs. With it somebody could connect a single sign-on account of their own to the key's owner."""
        raw = conn.cookies.get(self.cookie) if self.cookie else None
        got = self.check(raw) if raw else None
        return bool(got) and got[1].get("kind") != self.sessions

    def who(self, conn: HTTPConnection) -> Any:
        h = conn.headers.get("authorization") or ""
        return self.check(h[7:].strip() if h.lower().startswith("bearer ") else conn.cookies.get(self.cookie))

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] not in ("http", "websocket"):
            return await self.app(scope, receive, send)
        path, conn = scope["path"], HTTPConnection(scope)
        if path == self.mcp or path.startswith(self.mcp + "/"):
            return await self._mcp(scope, receive, send, conn)
        need = self.rule(scope.get("method", "WEBSOCKET"), path)
        if "/auth/sso/" in path and await asyncio.to_thread(self.key_in_cookie, conn):
            return await self._refuse(scope, receive, send, 403, "A key can't sign anybody in.")
        if need is None or need == OPEN:
            return await self.app(scope, receive, send)
        got = await asyncio.to_thread(self.who, conn)
        if not got:
            return await self._refuse(scope, receive, send, 401, "Sign in first.")
        no = NO_ACCESS if self.key_off(*got[:2]) else self.no(got[0], need)
        if no:
            return await self._refuse(scope, receive, send, 403, no)
        if scope["type"] == "websocket" or any(s.fullmatch(path) for s in self.streams):
            def still() -> bool:
                now = self.who(conn)
                return bool(now) and not (self.key_off(*now[:2]) or self.no(now[0], need))

            return await self._watched(got[0]["id"], still, scope, receive, send)
        await self.app(scope, receive, send)

    @staticmethod
    async def _refuse(scope: Scope, receive: Receive, send: Send, status: int, detail: str) -> None:
        if scope["type"] == "websocket":
            await receive()
            return await send({"type": "websocket.close", "code": 4401 if status == 401 else 4403, "reason": detail})
        body = json.dumps({"detail": detail}).encode()
        await send({"type": "http.response.start", "status": status, "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]})
        await send({"type": "http.response.body", "body": body})

    # ------------------------------------------------------------------ connections that stay open

    def end(self, user_id: Any) -> None:
        """Ends this person's open connections."""
        with self.lock:
            mine = [x for k, x in self.going.items() if k[0] == user_id]
        for loop, stop in mine:
            loop.call_soon_threadsafe(stop.set)

    async def _watched(self, user_id: Any, still: Callable[[], bool], scope: Scope, receive: Receive, send: Send) -> None:
        stop, begun, over = asyncio.Event(), False, False

        async def through(m: Message) -> None:
            nonlocal begun, over
            begun = begun or m["type"] in ("http.response.start", "websocket.accept")
            over = over or m["type"] == "websocket.close" or (m["type"] == "http.response.body" and not m.get("more_body"))
            await send(m)

        key = (user_id, id(stop))
        with self.lock:
            self.going[key] = (asyncio.get_running_loop(), stop)
        work, wait = asyncio.ensure_future(self.app(scope, receive, through)), asyncio.ensure_future(stop.wait())
        try:
            # asked again now and then: the command on the server changes rights in a process of its own
            while not (await asyncio.wait({work, wait}, timeout=LOOK_AGAIN, return_when=asyncio.FIRST_COMPLETED))[0]:
                if not await asyncio.to_thread(still):
                    break
            if work.done():
                return work.result()
            work.cancel()
            await asyncio.wait({work}, timeout=5)
            if begun and not over:
                await send({"type": "websocket.close", "code": 4403} if scope["type"] == "websocket" else {"type": "http.response.body", "body": b""})
        finally:
            with self.lock:
                self.going.pop(key, None)
            wait.cancel()
            if not work.done():                             # cut off from outside: the app may still tidy up behind itself
                with anyio.CancelScope(shield=True):
                    if scope["type"] == "websocket":        # it hears by itself that the other side is gone
                        await asyncio.wait({work}, timeout=3)
                    work.cancel()
                    await asyncio.wait({work}, timeout=5)

    # ------------------------------------------------------------------ the agents' tools

    async def _mcp(self, scope: Scope, receive: Receive, send: Send, conn: HTTPConnection) -> None:
        got = await asyncio.to_thread(self.who, conn)
        if not got:                                         # the app says it in its own words
            return await self.app(scope, receive, send)
        user, token = got[0], got[1]
        if self.key_off(user, token) or self.people.status(user) != "active":
            return await self._refuse(scope, receive, send, 403, NO_ACCESS)
        if scope["method"] != "POST" or self.people.is_admin(user):
            return await self.app(scope, receive, send)
        body = b""
        while True:
            m = await receive()
            if m["type"] != "http.request":
                return
            body += m.get("body", b"")
            if len(body) > MCP_MAX:
                return await self._refuse(scope, receive, send, 413, "That's too long.")
            if not m.get("more_body"):
                break
        try:
            asked = json.loads(body, object_pairs_hook=_once)
        except (ValueError, RecursionError):
            return await self._refuse(scope, receive, send, 400, "That isn't readable JSON.")
        for one in asked if isinstance(asked, list) else [asked]:
            method = str(one.get("method") or "") if isinstance(one, dict) else ""
            if method == "tools/call":
                params = one.get("params")
                name = params.get("name") if isinstance(params, dict) else None
                no = self.no(user, self.tools.get(str(name), ADMIN))
                if no:
                    return await self._say(send, {"jsonrpc": "2.0", "id": one.get("id"), "result": {"content": [{"type": "text", "text": no}], "isError": True}})
            elif method not in HARMLESS and not method.startswith("notifications/"):
                no = self.no(user, self.tools.get(method, ADMIN))
                if no:
                    return await self._say(send, {"jsonrpc": "2.0", "id": one.get("id"), "error": {"code": -32001, "message": no}})
        sent = False

        async def again() -> Message:
            nonlocal sent
            if sent:
                return await receive()
            sent = True
            return {"type": "http.request", "body": body, "more_body": False}

        await self.app(scope, again, send)

    @staticmethod
    async def _say(send: Send, answer: dict[str, Any]) -> None:
        body = json.dumps(answer).encode()
        await send({"type": "http.response.start", "status": 200, "headers": [(b"content-type", b"application/json"), (b"content-length", str(len(body)).encode())]})
        await send({"type": "http.response.body", "body": body})


def every_route(app: Any) -> list[tuple[str, str]]:
    """(method, path) of everything the app answers, also inside included routers. Method `*` is a mounted app."""
    out: list[tuple[str, str]] = []

    def walk(routes: Iterable[Any], before: str) -> None:
        for r in routes:
            if hasattr(r, "original_router"):               # newer FastAPI keeps an included router as one entry
                walk(r.original_router.routes, before + r.include_context.prefix)
            elif not hasattr(r, "path"):
                raise TypeError(f"gate.py can't look inside {type(r).__name__}")
            elif getattr(r, "methods", None):
                out.extend((m, before + r.path) for m in sorted(r.methods) if m not in ("HEAD", "OPTIONS"))
            else:
                out.append(("WEBSOCKET" if "WebSocket" in type(r).__name__ else "*", before + r.path))

    walk(app.routes, "")
    return out


def unlisted(app: Any, rules: Iterable[tuple[str, str, Any]], guarded: tuple[str, ...] = ("/api/",)) -> list[str]:
    """Guarded routes that no rule speaks about. A test keeps this empty, so nobody is locked out by forgetting one."""
    ready = [(m, _pattern(p)) for m, p, _ in rules]
    out = []
    for method, route in every_route(app):
        path = re.sub(r"\{[^}]+\}", "x", route)
        kind = "GET" if method in ("GET", "WEBSOCKET") else "WRITE"
        if path.startswith(guarded) and not any(m in ("*", method, kind) and p.fullmatch(path) for m, p in ready):
            out.append(f"{method} {route}")
    return out


def outside(app: Any, guarded: tuple[str, ...] = ("/api/",), mcp: str = "/mcp") -> list[str]:
    """Routes this gate never looks at. A test compares them with the list in accounts_setup.py, so each one was thought about."""
    return sorted({f"{m} {p}" for m, p in every_route(app) if not p.startswith(guarded) and p != mcp and not p.startswith(mcp + "/")})
