"""Streamable HTTP MCP server for Pingset, mounted at /mcp."""

from __future__ import annotations

import contextvars
import json
from dataclasses import dataclass
from typing import Any

from mcp.server.transport_security import TransportSecuritySettings

from pingset.mcp_from import RANGE_SENTENCE, By, From, Server, To


@dataclass(slots=True)
class McpAuthContext:
    user_id: str
    key_id: str
    key_name: str
    scope: str  # "read" | "full"


_mcp_auth_var: contextvars.ContextVar[McpAuthContext | None] = contextvars.ContextVar(
    "pingset_mcp_auth",
    default=None,
)


def _require_ctx(*, require_full: bool = False) -> McpAuthContext:
    ctx = _mcp_auth_var.get()
    if ctx is None:
        raise PermissionError("Authentication required")
    if require_full and ctx.scope != "full":
        raise PermissionError("API key requires 'full' scope for this action")
    return ctx


def build_mcp_server(service: Any) -> tuple[Server, Any]:
    """Create the FastMCP instance and an authenticated ASGI wrapper for /mcp."""
    mcp = Server(
        name="pingset",
        instructions=(
            "Pingset self-hosted messaging, calls, files, and activity audit server. "
            f"{RANGE_SENTENCE}"
        ),
        streamable_http_path="/",
        stateless_http=True,
        json_response=True,
        transport_security=TransportSecuritySettings(enable_dns_rebinding_protection=False),
    )

    @mcp.tool()
    def list_chats(
        archived: bool = False,
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """List chats for the authenticated user."""
        ctx = _require_ctx(require_full=False)
        chats = service.list_chats(ctx.user_id, archived=archived, start=from_, end=to, by=by)
        return {"chats": chats}

    @mcp.tool()
    def read_messages(
        chat_id: str,
        limit: int = 30,
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """Read recent messages in a chat."""
        ctx = _require_ctx(require_full=False)
        clamped = max(1, min(100, int(limit)))
        messages, has_more = service.list_messages(
            ctx.user_id, chat_id, limit=clamped, start=from_, end=to, by=by
        )
        return {"messages": messages, "has_more": has_more}

    @mcp.tool()
    def search_messages(
        query: str,
        kind: str | None = None,
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """Search messages across the user's chats."""
        ctx = _require_ctx(require_full=False)
        result = service.search(ctx.user_id, query=query, kind=kind, start=from_, end=to, by=by)
        return {"messages": result["messages"]}

    @mcp.tool()
    async def send_message(
        chat_id: str,
        body: str,
        reply_to_id: str | None = None,
    ) -> dict[str, Any]:
        """Send a text message to a chat (requires full-scope API key; logged and undoable)."""
        ctx = _require_ctx(require_full=True)
        message = await service.send_message(
            user_id=ctx.user_id,
            chat_id=chat_id,
            kind="text",
            body=body,
            reply_to_id=reply_to_id,
            via="mcp",
            actor=ctx.key_name,
        )
        return {"message": message}

    @mcp.tool()
    def list_contacts(
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """List directory contacts and their online status."""
        ctx = _require_ctx(require_full=False)
        return {"users": service.list_users(ctx.user_id, start=from_, end=to, by=by)}

    @mcp.tool()
    def list_calls(
        limit: int = 20,
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """List recent voice and video calls."""
        ctx = _require_ctx(require_full=False)
        clamped = max(1, min(100, int(limit)))
        return {"calls": service.list_calls(ctx.user_id, limit=clamped, start=from_, end=to, by=by)}

    @mcp.tool()
    def get_storage_stats() -> dict[str, Any]:
        """Return storage usage breakdown by category, chat, and largest files."""
        ctx = _require_ctx(require_full=False)
        return service.get_storage_stats(ctx.user_id)

    @mcp.tool()
    def get_activity_log(
        limit: int = 20,
        from_: From | None = None,
        to: To | None = None,
        by: By | None = None,
    ) -> dict[str, Any]:
        """Return recent agent/API activity log entries. For chat, member, call, and agent history use `changes`."""
        ctx = _require_ctx(require_full=False)
        clamped = max(1, min(100, int(limit)))
        return {"items": service.list_activity(ctx.user_id, limit=clamped, start=from_, end=to, by=by)}

    @mcp.tool()
    async def undo_agent_action(activity_id: str) -> dict[str, Any]:
        """Undo a previously logged undoable agent action (requires full-scope API key)."""
        ctx = _require_ctx(require_full=True)
        await service.undo_activity(ctx.user_id, activity_id)
        return {"ok": True}

    @mcp.tool()
    def changes(
        from_: From | None = None,
        to: To | None = None,
        kinds: str | None = None,
        actor: str | None = None,
        limit: int = 50,
        cursor: str | None = None,
    ) -> dict[str, Any]:
        """What happened in Pingset (chats, members, calls, agents), newest first. Never includes message text."""
        ctx = _require_ctx(require_full=False)
        return service.changes.list(
            ctx.user_id,
            start=from_,
            end=to,
            kinds=kinds,
            who=actor,
            limit=limit,
            cursor=cursor,
        )

    inner_app = mcp.streamable_http_app()

    class _AuthenticatedMcpApp:
        async def __call__(self, scope: dict[str, Any], receive: Any, send: Any) -> None:
            if scope["type"] == "lifespan":
                await inner_app(scope, receive, send)
                return

            if scope["type"] != "http":
                await inner_app(scope, receive, send)
                return

            headers = {k.lower(): v for k, v in scope.get("headers", [])}
            auth_header = headers.get(b"authorization", b"").decode("latin-1").strip()
            token = ""
            if auth_header.lower().startswith("bearer "):
                token = auth_header[7:].strip()

            key_info = service.authenticate_api_key(token) if token.startswith("psk_") else None
            if key_info is None:
                body = json.dumps({"detail": "Unauthorized: valid psk_ API key required"}).encode("utf-8")
                await send(
                    {
                        "type": "http.response.start",
                        "status": 401,
                        "headers": [
                            (b"content-type", b"application/json"),
                            (b"content-length", str(len(body)).encode("ascii")),
                        ],
                    }
                )
                await send({"type": "http.response.body", "body": body})
                return

            # Normalize /mcp and /mcp/ to "/" so FastMCP's streamable_http_path="/" matches without a 307 redirect
            normalized_scope = dict(scope)
            if normalized_scope.get("path") in ("", "/mcp", "/mcp/"):
                normalized_scope["path"] = "/"
                normalized_scope["root_path"] = ""

            auth_ctx = McpAuthContext(
                user_id=key_info["user_id"],
                key_id=key_info["id"],
                key_name=key_info["name"],
                scope=key_info["scope"],
            )
            reset_token = _mcp_auth_var.set(auth_ctx)
            try:
                await inner_app(normalized_scope, receive, send)
            finally:
                _mcp_auth_var.reset(reset_token)

    return mcp, _AuthenticatedMcpApp()
