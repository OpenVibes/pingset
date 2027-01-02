"""REST routes for agent accounts (`/api/v1/agents`), card presses and the bot API (`/api/v1/bot`)."""

from __future__ import annotations

import json
from collections.abc import Callable
from typing import TYPE_CHECKING, Any, Literal

from fastapi import Depends, FastAPI, File, Form, HTTPException, Query, Request, UploadFile
from pydantic import BaseModel, Field

from pingset.agents import AGENT_CAP, AGENT_STATES, PROFILE_MAX_BYTES, Card, card_fallback
from pingset.auth import BOT_KEY_PREFIX, generate_bot_key, generate_media_salt, hash_token
from pingset.bot_hub import RateLimiter
from pingset.people import NO_ACCESS
from pingset.db import Actor, iso_within, new_id, ts_to_utc_iso, utc_now, utc_now_iso

if TYPE_CHECKING:
    from pingset.app import AuthPrincipal, PingsetService


class CreateAgentRequest(BaseModel):
    display_name: str = Field(..., min_length=1, max_length=80)
    about: str = Field(default="", max_length=300)
    avatar_media_id: str | None = None
    allow_user_ids: list[str] = Field(default_factory=list)


class UpdateAgentRequest(BaseModel):
    display_name: str | None = Field(default=None, min_length=1, max_length=80)
    about: str | None = Field(default=None, max_length=300)
    avatar_media_id: str | None = None
    allow_user_ids: list[str] | None = None


class PressRequest(BaseModel):
    button_id: str = Field(..., min_length=1, max_length=64)


class AgentActionRequest(BaseModel):
    action: Literal["stop", "undo", "new_conversation"]
    value: str | None = Field(default=None, max_length=200)
    chat_id: str | None = None


class BotSendRequest(BaseModel):
    chat_id: str
    body: str = Field(default="", max_length=16000)
    media_id: str | None = None
    reply_to_id: str | None = None
    card: Card | None = None
    note: bool = False


class BotEditRequest(BaseModel):
    body: str | None = Field(default=None, min_length=1, max_length=16000)
    card: Card | None = None


class BotStatusRequest(BaseModel):
    state: str = Field(..., pattern=f"^({'|'.join(AGENT_STATES)})$")
    line: str = Field(default="", max_length=120)
    chat_id: str | None = None


class BotProfileRequest(BaseModel):
    profile: dict[str, Any]


def register_agent_routes(
    app: FastAPI,
    service: PingsetService,
    get_principal: Callable[..., AuthPrincipal],
    need_session: Callable[..., AuthPrincipal],
    extract_token: Callable[[Request], str],
) -> None:
    db = service.db
    agents = service.agents
    person_actions = RateLimiter(limit=30, window=60.0)

    def serialize_agent(agent_id: str, viewer_id: str) -> dict[str, Any]:
        viewer = db.get_user_by_id(viewer_id)
        return service.serialize_user(
            db.get_user_by_id(agent_id), viewer_media_salt=viewer["media_salt"], viewer_id=viewer_id
        )

    def clean_allow_list(user_ids: list[str], owner_id: str) -> list[str]:
        cleaned = sorted(set(user_ids) - {owner_id})
        findable = service.reach.findable(owner_id)
        for uid in cleaned:
            row = db.get_user_by_id(uid)
            if row is None or row["kind"] != "person" or not findable(uid):
                raise HTTPException(status_code=400, detail=f"Unknown person in allow-list: {uid}")
        return cleaned

    def check_avatar(media_id: str, owner_id: str) -> None:
        if media_id and not service.reach.has_media(owner_id, media_id):
            raise HTTPException(status_code=404, detail="Avatar media not found")

    def owned_agent(agent_id: str, principal: AuthPrincipal) -> Any:
        row = agents.active(agent_id)
        if row is None or not agents.can_use(agent_id, principal.user["id"]):
            raise HTTPException(status_code=404, detail="Agent not found")
        if row["owner_id"] != principal.user["id"]:
            raise HTTPException(status_code=403, detail="Only the agent's owner can change it")
        return row

    def actor_for(principal: AuthPrincipal) -> Actor:
        if principal.auth_type == "api_key":
            return Actor("agent", principal.api_key_name or principal.user["display_name"], "api")
        return Actor("me", principal.user["display_name"], "web")

    def log(principal: AuthPrincipal, action: str, agent_id: str, summary: str) -> None:
        db.log_activity(
            user_id=principal.user["id"],
            actor=principal.api_key_name if principal.auth_type == "api_key" else principal.user["display_name"],
            via="api_key" if principal.auth_type == "api_key" else "web",
            action=action,
            target_type="agent",
            target_id=agent_id,
            summary=summary,
        )

    # -- Agents (person side) --

    @app.get("/api/v1/agents")
    def list_agents(
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        principal: Any = Depends(get_principal),
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        clauses = ["u.kind = 'agent'"]
        params: list[Any] = []
        r_clauses, r_params = iso_within(
            from_,
            to,
            by,
            tz=service.tz,
            created="u.created_at",
            updated="COALESCE(a.updated_at, u.updated_at, u.created_at)",
        )
        clauses.extend(r_clauses)
        params.extend(r_params)
        rows = db.fetchall(
            f"""
            SELECT u.id FROM users u
            JOIN agents a ON a.user_id = u.id
            WHERE {' AND '.join(clauses)}
            ORDER BY u.display_name COLLATE NOCASE ASC
            """,
            tuple(params),
        )
        visible = agents.visible_ids(uid)
        return {"agents": [serialize_agent(r["id"], uid) for r in rows if r["id"] in visible]}

    @app.post("/api/v1/agents")
    def create_agent(
        payload: CreateAgentRequest, principal: Any = Depends(need_session)
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        if agents.count_owned(uid) >= AGENT_CAP:
            raise HTTPException(status_code=400, detail=f"You can have at most {AGENT_CAP} agents")
        allow = clean_allow_list(payload.allow_user_ids, uid)
        if payload.avatar_media_id:
            check_avatar(payload.avatar_media_id, principal.user["id"])

        agent_id = new_id("usr_")
        key = generate_bot_key()
        now_dt = utc_now()
        now_ts = now_dt.timestamp()
        now = ts_to_utc_iso(now_ts)
        clean_name = payload.display_name.strip()
        with db.tx() as conn:
            # Agents never log in: the email is a unique placeholder and the password hash matches nothing.
            conn.execute(
                """
                INSERT INTO users(
                    id, email, display_name, password_hash, media_salt, role,
                    about, status, avatar_media_id, settings_json, last_seen, created_at, updated_at, kind
                ) VALUES (?, ?, ?, '!', ?, 'member', ?, 'available', ?, '{}', NULL, ?, ?, 'agent')
                """,
                (
                    agent_id,
                    f"{agent_id}@agents.invalid",
                    clean_name,
                    generate_media_salt(),
                    payload.about,
                    payload.avatar_media_id or None,
                    now,
                    now,
                ),
            )
            conn.execute(
                "INSERT INTO agents(user_id, owner_id, key_hash, allow_json, created_at, updated_at, seen) "
                "VALUES (?, ?, ?, ?, ?, ?, 1)",
                (agent_id, uid, hash_token(key), json.dumps(allow), now, now),
            )
            log(principal, "create_agent", agent_id, f"Made agent {clean_name}")
            service.changes.record(
                "agent.created",
                object=f"agent:{agent_id}",
                title=clean_name,
                summary="Created agent",
                actor=actor_for(principal),
                agent_id=agent_id,
                owner_id=uid,
                fetch={"tool": "list_contacts", "args": {}},
                at=now_ts,
            )
        return {"agent": serialize_agent(agent_id, uid), "key": key}

    @app.patch("/api/v1/agents/{agent_id}")
    def update_agent(
        agent_id: str, payload: UpdateAgentRequest, principal: Any = Depends(get_principal)
    ) -> dict[str, Any]:
        row = owned_agent(agent_id, principal)
        user_row = db.get_user_by_id(agent_id)
        updates: list[str] = []
        params: list[Any] = []
        notes: list[str] = []
        old_name = str(row["display_name"])
        new_name = old_name
        if payload.display_name is not None:
            stripped = payload.display_name.strip()
            updates.append("display_name = ?")
            params.append(stripped)
            if stripped != old_name:
                new_name = stripped
                notes.append(f"Renamed, was {old_name}")
        if payload.about is not None:
            updates.append("about = ?")
            params.append(payload.about)
            if user_row and payload.about != (user_row["about"] or ""):
                notes.append("Updated description")
        if payload.avatar_media_id is not None:
            check_avatar(payload.avatar_media_id, principal.user["id"])
            new_av = payload.avatar_media_id or None
            updates.append("avatar_media_id = ?")
            params.append(new_av)
            if user_row and new_av != user_row["avatar_media_id"]:
                notes.append("Updated avatar")
        new_allow: list[str] | None = None
        if payload.allow_user_ids is not None:
            new_allow = clean_allow_list(payload.allow_user_ids, row["owner_id"])
            old_allow = sorted(json.loads(row["allow_json"] or "[]"))
            if new_allow != old_allow:
                notes.append("Updated allow-list")

        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            if updates:
                updates.append("updated_at = ?")
                params.append(now)
                db.execute(f"UPDATE users SET {', '.join(updates)} WHERE id = ?", (*params, agent_id))
            if new_allow is not None:
                db.execute(
                    "UPDATE agents SET allow_json = ?, updated_at = ? WHERE user_id = ?",
                    (json.dumps(new_allow), now, agent_id),
                )
            elif notes:
                db.execute("UPDATE agents SET updated_at = ? WHERE user_id = ?", (now, agent_id))
            log(principal, "update_agent", agent_id, f"Changed agent {new_name}")
            if notes:
                service.changes.record(
                    "agent.updated",
                    object=f"agent:{agent_id}",
                    title=new_name,
                    summary="; ".join(notes),
                    actor=actor_for(principal),
                    agent_id=agent_id,
                    owner_id=row["owner_id"],
                    fetch={"tool": "list_contacts", "args": {}},
                    at=now_ts,
                )
        return {"agent": serialize_agent(agent_id, principal.user["id"])}

    @app.post("/api/v1/agents/{agent_id}/key")
    def rotate_agent_key(agent_id: str, principal: Any = Depends(need_session)) -> dict[str, Any]:
        row = owned_agent(agent_id, principal)
        key = generate_bot_key()
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute(
                "UPDATE agents SET key_hash = ?, updated_at = ? WHERE user_id = ?",
                (hash_token(key), now, agent_id),
            )
            log(principal, "rotate_agent_key", agent_id, f"New key for agent {row['display_name']}")
            service.changes.record(
                "agent.key_rotated",
                object=f"agent:{agent_id}",
                title=str(row["display_name"]),
                summary="Rotated bot key",
                actor=actor_for(principal),
                agent_id=agent_id,
                owner_id=row["owner_id"],
                fetch={"tool": "list_contacts", "args": {}},
                at=now_ts,
            )
        return {"key": key}

    @app.delete("/api/v1/agents/{agent_id}")
    def disable_agent(agent_id: str, principal: Any = Depends(need_session)) -> dict[str, Any]:
        row = owned_agent(agent_id, principal)
        now_ts = utc_now().timestamp()
        now = ts_to_utc_iso(now_ts)
        with db.tx():
            db.execute(
                "UPDATE agents SET disabled_at = ?, updated_at = ?, key_hash = NULL, state = 'off' WHERE user_id = ?",
                (now, now, agent_id),
            )
            service.updates.clear(agent_id)
            log(principal, "disable_agent", agent_id, f"Turned off agent {row['display_name']}")
            service.changes.record(
                "agent.disabled",
                object=f"agent:{agent_id}",
                title=str(row["display_name"]),
                summary="Disabled agent",
                actor=actor_for(principal),
                agent_id=agent_id,
                owner_id=row["owner_id"],
                tombstone=True,
                fetch={"tool": "list_contacts", "args": {}},
                at=now_ts,
            )
        return {"ok": True}

    @app.get("/api/v1/agents/{agent_id}/profile")
    def agent_profile(agent_id: str, principal: Any = Depends(get_principal)) -> dict[str, Any]:
        row = agents.active(agent_id)
        if row is None:
            raise HTTPException(status_code=404, detail="Agent not found")
        if not agents.can_use(agent_id, principal.user["id"]):
            raise HTTPException(status_code=403, detail="You are not allowed to use this agent")
        return {"profile": json.loads(row["profile_json"] or "{}"), "status": agents.status(row)}

    @app.post("/api/v1/agents/{agent_id}/action")
    def agent_action(
        agent_id: str, payload: AgentActionRequest, principal: Any = Depends(get_principal)
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        if agents.active(agent_id) is None:
            raise HTTPException(status_code=404, detail="Agent not found")
        if not agents.can_use(agent_id, uid):
            raise HTTPException(status_code=403, detail="You are not allowed to use this agent")
        if payload.chat_id:
            members = set(service.get_chat_member_ids(payload.chat_id))
            if not {uid, agent_id} <= members:
                raise HTTPException(status_code=400, detail="You and the agent must both be in that chat")
        if not person_actions.hit(uid):
            raise HTTPException(
                status_code=429, detail="Too many actions: 30 a minute", headers={"Retry-After": "5"}
            )
        service.updates.push(
            agent_id,
            "action",
            {"action": payload.action, "value": payload.value, "user_id": uid, "chat_id": payload.chat_id},
        )
        return {"ok": True}

    # -- Card presses (person side) --

    @app.post("/api/v1/messages/{message_id}/press")
    async def press_button(
        message_id: str, payload: PressRequest, principal: Any = Depends(get_principal)
    ) -> dict[str, Any]:
        uid = principal.user["id"]
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if msg is None or not msg["card_json"] or msg["deleted_for_all"]:
            raise HTTPException(status_code=404, detail="Card not found")
        service.require_chat_member(msg["chat_id"], uid)
        agent_id = msg["sender_id"]
        if not agents.can_use(agent_id, uid):
            raise HTTPException(status_code=403, detail="You are not allowed to use this agent")
        card = json.loads(msg["card_json"])
        if payload.button_id not in {b["id"] for b in card["buttons"]}:
            raise HTTPException(status_code=400, detail="No such button on this card")
        if card.get("single_use") and card.get("pressed"):
            raise HTTPException(status_code=409, detail="This card was already answered")

        now = utc_now_iso()
        card["pressed"] = {"button_id": payload.button_id, "user_id": uid, "at": now}
        # Compare-and-set on the stored JSON so two quick presses can't both win.
        changed = db.execute(
            "UPDATE messages SET card_json = ? WHERE id = ? AND card_json = ?",
            (json.dumps(card), message_id, msg["card_json"]),
        )
        if not changed:
            raise HTTPException(status_code=409, detail="This card was already answered")

        await service.broadcast_message_update(message_id)
        service.updates.push(
            agent_id,
            "press",
            {"message_id": message_id, "button_id": payload.button_id, "user_id": uid, "chat_id": msg["chat_id"]},
        )
        updated = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        return {"message": service.serialize_message(updated, uid)}

    # -- Bot API (psb_ keys only) --

    def get_bot(request: Request) -> Any:
        token = extract_token(request)
        if not token:
            raise HTTPException(status_code=401, detail="Authentication required")
        if not token.startswith(BOT_KEY_PREFIX):
            raise HTTPException(status_code=403, detail="Bot routes need a bot key (psb_)")
        row = agents.by_key(token)
        if row is None:
            raise HTTPException(status_code=401, detail="Unknown or revoked bot key")
        return row

    def count_send(agent_id: str) -> None:
        if not service.bot_sends.hit(agent_id):
            raise HTTPException(
                status_code=429,
                detail="Too many sends: 60 a minute per bot",
                headers={"Retry-After": "5"},
            )

    def own_message(message_id: str, agent_id: str) -> Any:
        msg = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        if msg is None or msg["sender_id"] != agent_id:
            raise HTTPException(status_code=404, detail="Message not found")
        if msg["deleted_for_all"]:
            raise HTTPException(status_code=400, detail="Cannot edit a deleted message")
        return msg

    @app.get("/api/v1/bot/me")
    def bot_me(bot: Any = Depends(get_bot)) -> dict[str, Any]:
        return {"agent": serialize_agent(bot["user_id"], bot["user_id"])}

    @app.get("/api/v1/bot/updates")
    async def bot_updates(
        request: Request,
        since: str | None = None,
        wait: int = Query(default=0, ge=0, le=30),
        bot: Any = Depends(get_bot),
    ) -> dict[str, Any]:
        if since is not None and not since.isdigit():
            raise HTTPException(status_code=400, detail="Bad cursor")
        updates, cursor = await service.updates.poll(bot["user_id"], int(since or 0), wait)
        if wait:  # the key may have been taken back, or its owner switched off, while this waited
            get_bot(request)
            if not service.reach.can(bot["user_id"], "chat"):
                raise HTTPException(status_code=403, detail=NO_ACCESS)
        return {"updates": updates, "cursor": cursor}

    @app.get("/api/v1/bot/chats/{chat_id}/messages")
    def bot_chat_messages(
        chat_id: str,
        before_id: str | None = None,
        limit: int = Query(default=50, ge=1, le=100),
        from_: str | None = Query(default=None, alias="from"),
        to: str | None = None,
        by: str | None = None,
        bot: Any = Depends(get_bot),
    ) -> dict[str, Any]:
        # The bot never sees what people outside its allow-list wrote.
        senders = agents.allowed_ids(bot) | {bot["user_id"]}
        messages, has_more = service.list_messages(
            bot["user_id"],
            chat_id,
            before_id=before_id,
            limit=limit,
            sender_ids=senders,
            start=from_,
            end=to,
            by=by,
        )
        return {"messages": messages, "has_more": has_more}

    @app.post("/api/v1/bot/messages")
    async def bot_send(payload: BotSendRequest, bot: Any = Depends(get_bot)) -> dict[str, Any]:
        if payload.card is not None and (payload.note or payload.media_id):
            raise HTTPException(status_code=400, detail="A card can't also be a note or carry media")
        if payload.note and payload.media_id:
            raise HTTPException(status_code=400, detail="A note is text only")
        count_send(bot["user_id"])
        message = await service.send_message(
            user_id=bot["user_id"],
            chat_id=payload.chat_id,
            body=payload.body,
            media_id=payload.media_id,
            reply_to_id=payload.reply_to_id,
            via="bot",
            actor=bot["display_name"],
            card=payload.card.model_dump() if payload.card else None,
            note=payload.note,
        )
        return {"message": message}

    @app.patch("/api/v1/bot/messages/{message_id}")
    async def bot_edit(message_id: str, payload: BotEditRequest, bot: Any = Depends(get_bot)) -> dict[str, Any]:
        msg = own_message(message_id, bot["user_id"])
        if payload.body is None and payload.card is None:
            raise HTTPException(status_code=400, detail="Send body or card")
        if payload.card is None and msg["card_json"]:
            raise HTTPException(status_code=400, detail="This message is a card: send card to change it")
        if payload.card is not None and msg["kind"] != "text":
            raise HTTPException(status_code=400, detail="Only text messages can become cards")
        count_send(bot["user_id"])

        if payload.card is not None:
            card = payload.card.model_dump()
            pressed = json.loads(msg["card_json"]).get("pressed") if msg["card_json"] else None
            if pressed:
                card["pressed"] = pressed
            db.execute(
                "UPDATE messages SET body = ?, card_json = ? WHERE id = ?",
                (card_fallback(card), json.dumps(card), message_id),
            )
        else:
            # No edited_at: a bot edit streams its own reply as it is written, which isn't an "edit" to show.
            db.execute("UPDATE messages SET body = ? WHERE id = ?", (payload.body, message_id))
        await service.edits.submit(message_id, lambda: service.broadcast_message_update(message_id))
        updated = db.fetchone("SELECT * FROM messages WHERE id = ?", (message_id,))
        return {"message": service.serialize_message(updated, bot["user_id"])}

    @app.post("/api/v1/bot/media")
    async def bot_upload(
        file: UploadFile = File(...),
        chat_id: str | None = Form(default=None),
        category: str | None = Form(default=None),
        duration_ms: int | None = Form(default=None),
        bot: Any = Depends(get_bot),
    ) -> dict[str, Any]:
        media = service.save_upload(
            uploader_id=bot["user_id"],
            raw=await file.read(),
            filename=file.filename,
            content_type=file.content_type,
            chat_id=chat_id,
            category=category,
            duration_ms=duration_ms,
        )
        return {"media": media}

    @app.post("/api/v1/bot/status")
    async def bot_status(payload: BotStatusRequest, bot: Any = Depends(get_bot)) -> dict[str, Any]:
        agent_id = bot["user_id"]
        if payload.chat_id:
            service.require_chat_member(payload.chat_id, agent_id)
            targets = set(service.get_chat_member_ids(payload.chat_id))
        else:
            rows = db.fetchall(
                "SELECT DISTINCT b.user_id FROM chat_members a JOIN chat_members b ON b.chat_id = a.chat_id "
                "WHERE a.user_id = ?",
                (agent_id,),
            )
            targets = {r["user_id"] for r in rows}
        now = utc_now_iso()
        db.execute(
            "UPDATE agents SET state = ?, line = ?, status_chat_id = ?, status_at = ? WHERE user_id = ?",
            (payload.state, payload.line, payload.chat_id, now, agent_id),
        )
        # Repeating the same needs_you (same line) is not news; a new question is.
        if payload.state == "needs_you" and (bot["state"], bot["line"]) != ("needs_you", payload.line):
            service.feed.on_agent_needs_you(agent_id, payload.line, payload.chat_id, agents.allowed_ids(bot))
        event = {
            "type": "agent.status",
            "user_id": agent_id,
            "state": payload.state,
            "line": payload.line,
            "chat_id": payload.chat_id,
            "at": now,
        }
        await service.ws.send_to_users(targets, event, exclude_user_id=agent_id)
        return {"ok": True, "status": {k: v for k, v in event.items() if k != "type"}}

    @app.put("/api/v1/bot/profile")
    def bot_profile(payload: BotProfileRequest, bot: Any = Depends(get_bot)) -> dict[str, Any]:
        raw = json.dumps(payload.profile)
        if len(raw.encode("utf-8")) > PROFILE_MAX_BYTES:
            raise HTTPException(status_code=413, detail="Profile is over 64 KB")
        db.execute("UPDATE agents SET profile_json = ? WHERE user_id = ?", (raw, bot["user_id"]))
        return {"profile": payload.profile}
