"""Agent accounts and the bot API (CONTRACT §10)."""

from __future__ import annotations

import hashlib
import io
import json
import sqlite3
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from PIL import Image

from accounts_setup import newcomers_get_all
from pingset.app import create_app
from pingset.db import SCHEMA_SQL


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


@pytest.fixture()
def client(tmp_path: Path):
    app = create_app(data_dir=tmp_path / "data")
    with TestClient(app) as tc:
        yield tc


def _people(client: TestClient) -> tuple[dict, dict, dict]:
    """Alice (owner), Bob and Carol. Cookies are cleared so only the header decides who calls."""
    alice = client.post(
        "/api/v1/auth/register",
        json={"email": "alice@example.com", "password": "password123", "display_name": "Alice"},
    ).json()
    newcomers_get_all(client, alice["token"])
    code = client.post(
        "/api/v1/admin/invites", json={"max_uses": 5}, headers=_auth(alice["token"])
    ).json()["code"]
    others = []
    for name in ("Bob", "Carol"):
        r = client.post(
            "/api/v1/auth/register",
            json={
                "email": f"{name.lower()}@example.com",
                "password": "password123",
                "display_name": name,
                "invite_code": code,
            },
        )
        assert r.status_code == 200, r.text
        others.append(r.json())
    client.cookies.clear()
    return alice, others[0], others[1]


def _make_agent(client: TestClient, owner: dict, allow: list[str] | None = None, name: str = "Helper"):
    r = client.post(
        "/api/v1/agents",
        json={"display_name": name, "about": "Test agent", "allow_user_ids": allow or []},
        headers=_auth(owner["token"]),
    )
    assert r.status_code == 200, r.text
    return r.json()["agent"], r.json()["key"]


def _dm(client: TestClient, person: dict, user_id: str) -> dict:
    r = client.post("/api/v1/chats/direct", json={"user_id": user_id}, headers=_auth(person["token"]))
    assert r.status_code == 200, r.text
    return r.json()["chat"]


def _send(client: TestClient, person: dict, chat_id: str, body: str) -> dict:
    r = client.post(f"/api/v1/chats/{chat_id}/messages", json={"body": body}, headers=_auth(person["token"]))
    assert r.status_code == 200, r.text
    return r.json()["message"]


def _updates(client: TestClient, key: str, since: str | None = None, wait: int = 0) -> dict:
    params = {"wait": wait} | ({"since": since} if since is not None else {})
    r = client.get("/api/v1/bot/updates", params=params, headers=_auth(key))
    assert r.status_code == 200, r.text
    return r.json()


def _bot_send(client: TestClient, key: str, **payload) -> dict:
    r = client.post("/api/v1/bot/messages", json=payload, headers=_auth(key))
    assert r.status_code == 200, r.text
    return r.json()["message"]


def _wait_for(ws, predicate, limit: int = 30) -> dict:
    for _ in range(limit):
        event = ws.receive_json()
        if predicate(event):
            return event
    raise AssertionError("expected WebSocket event never came")


CARD = {
    "title": "Place order?",
    "text": "Buy 10 shares of ACME at 120",
    "buttons": [{"id": "yes", "label": "Allow", "style": "primary"}, {"id": "no", "label": "Don't", "style": "danger"}],
    "single_use": True,
}


# ---------------------------------------------------------------------------
# Agent accounts
# ---------------------------------------------------------------------------


def test_agent_create_rotate_disable_and_key_hashed(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    aid = agent["id"]

    assert key.startswith("psb_")
    assert agent["kind"] == "agent"
    assert agent["email"] == ""
    assert agent["agent"]["owner_id"] == alice["user"]["id"]
    assert agent["agent"]["state"] == "idle"
    assert agent["agent"]["allow_user_ids"] == [bob["user"]["id"]]

    # Stored hashed only, never shown again
    db_path = client.app.state.settings.db_path
    with sqlite3.connect(db_path) as conn:
        stored = conn.execute("SELECT key_hash FROM agents WHERE user_id = ?", (aid,)).fetchone()[0]
        dump = "\n".join(conn.iterdump())
    assert stored == hashlib.sha256(key.encode()).hexdigest()
    assert key not in dump
    listed = client.get("/api/v1/agents", headers=_auth(alice["token"])).json()["agents"]
    assert [a["id"] for a in listed] == [aid]
    assert key not in json.dumps(listed)

    me = client.get("/api/v1/bot/me", headers=_auth(key))
    assert me.status_code == 200
    assert me.json()["agent"]["id"] == aid

    # People already have kind "person"
    assert client.get("/api/v1/auth/me", headers=_auth(alice["token"])).json()["user"]["kind"] == "person"

    # Agents can't log in
    email = f"{aid}@agents.invalid"
    assert client.post("/api/v1/auth/login", json={"email": email, "password": "!"}).status_code == 401

    # Owner edits; an allowed person can't; a stranger can't even see it
    upd = client.patch(
        f"/api/v1/agents/{aid}", json={"display_name": "Trader", "about": "Trades"}, headers=_auth(alice["token"])
    )
    assert upd.status_code == 200 and upd.json()["agent"]["display_name"] == "Trader"
    assert client.patch(f"/api/v1/agents/{aid}", json={"about": "x"}, headers=_auth(bob["token"])).status_code == 403
    assert client.patch(f"/api/v1/agents/{aid}", json={"about": "x"}, headers=_auth(carol["token"])).status_code == 404
    bad_allow = client.patch(
        f"/api/v1/agents/{aid}", json={"allow_user_ids": ["usr_nope"]}, headers=_auth(alice["token"])
    )
    assert bad_allow.status_code == 400

    # Rotate: old key dies, new key works
    new_key = client.post(f"/api/v1/agents/{aid}/key", headers=_auth(alice["token"])).json()["key"]
    assert new_key.startswith("psb_") and new_key != key
    assert client.get("/api/v1/bot/me", headers=_auth(key)).status_code == 401
    assert client.get("/api/v1/bot/me", headers=_auth(new_key)).status_code == 200
    assert client.post(f"/api/v1/agents/{aid}/key", headers=_auth(bob["token"])).status_code == 403

    # A chat with history, then disable
    dm = _dm(client, bob, aid)
    _send(client, bob, dm["id"], "hello before shutdown")
    assert client.delete(f"/api/v1/agents/{aid}", headers=_auth(bob["token"])).status_code == 403
    assert client.delete(f"/api/v1/agents/{aid}", headers=_auth(alice["token"])).status_code == 200

    assert client.get("/api/v1/bot/me", headers=_auth(new_key)).status_code == 401
    assert client.get("/api/v1/agents", headers=_auth(alice["token"])).json()["agents"] == []
    users = client.get("/api/v1/users", headers=_auth(bob["token"])).json()["users"]
    assert aid not in {u["id"] for u in users}
    msgs = client.get(f"/api/v1/chats/{dm['id']}/messages", headers=_auth(bob["token"]))
    assert msgs.status_code == 200 and msgs.json()["messages"][0]["body"] == "hello before shutdown"
    assert client.post("/api/v1/chats/direct", json={"user_id": aid}, headers=_auth(bob["token"])).status_code == 403

    actions = [i["action"] for i in client.get("/api/v1/activity", headers=_auth(alice["token"])).json()["items"]]
    assert {"create_agent", "update_agent", "rotate_agent_key", "disable_agent"} <= set(actions)

    # Health still counts people only
    assert client.get("/api/v1/health").json()["users"] == 3


def test_agent_cap_per_account(client: TestClient):
    alice, _, _ = _people(client)
    for i in range(20):
        _make_agent(client, alice, name=f"Agent {i}")
    over = client.post("/api/v1/agents", json={"display_name": "One too many"}, headers=_auth(alice["token"]))
    assert over.status_code == 400
    first = client.get("/api/v1/agents", headers=_auth(alice["token"])).json()["agents"][0]
    client.delete(f"/api/v1/agents/{first['id']}", headers=_auth(alice["token"]))
    _make_agent(client, alice, name="Replacement")


def test_bot_keys_and_person_auth_stay_on_their_own_routes(client: TestClient):
    alice, bob, _ = _people(client)
    _, key = _make_agent(client, alice)
    api_key = client.post(
        "/api/v1/keys", json={"name": "Script", "scope": "full"}, headers=_auth(alice["token"])
    ).json()["key"]

    for method, path in [
        ("GET", "/api/v1/chats"),
        ("GET", "/api/v1/users"),
        ("GET", "/api/v1/auth/me"),
        ("GET", "/api/v1/agents"),
        ("POST", "/api/v1/chats/direct"),
        ("POST", "/api/v1/messages/msg_x/press"),
    ]:
        assert client.request(method, path, json={}, headers=_auth(key)).status_code == 403, path

    for token in (alice["token"], api_key):
        assert client.get("/api/v1/bot/me", headers=_auth(token)).status_code == 403
        assert client.get("/api/v1/bot/updates", headers=_auth(token)).status_code == 403
        assert client.post("/api/v1/bot/messages", json={"chat_id": "x", "body": "x"}, headers=_auth(token)).status_code == 403
    assert client.get("/api/v1/bot/me").status_code == 401
    assert client.get("/api/v1/bot/me", headers=_auth("psb_not-a-key")).status_code == 401


# ---------------------------------------------------------------------------
# Allow-list
# ---------------------------------------------------------------------------


def test_allow_list_controls_visibility_chats_and_delivery(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    aid = agent["id"]

    # /users: only people the agent serves see it
    def users_of(p):
        return {u["id"]: u for u in client.get("/api/v1/users", headers=_auth(p["token"])).json()["users"]}

    assert aid not in users_of(carol)
    assert users_of(bob)[aid]["kind"] == "agent"
    assert "allow_user_ids" not in users_of(bob)[aid]["agent"]
    assert users_of(alice)[aid]["agent"]["allow_user_ids"] == [bob["user"]["id"]]
    assert aid not in {a["id"] for a in client.get("/api/v1/agents", headers=_auth(carol["token"])).json()["agents"]}
    assert aid in {a["id"] for a in client.get("/api/v1/agents", headers=_auth(bob["token"])).json()["agents"]}

    # Direct chats
    assert client.post("/api/v1/chats/direct", json={"user_id": aid}, headers=_auth(carol["token"])).status_code == 403
    dm = _dm(client, bob, aid)
    first = _updates(client, key)
    assert [u["type"] for u in first["updates"]] == ["chat"]
    assert first["updates"][0]["chat"]["id"] == dm["id"]
    cursor = first["cursor"]

    # Groups: only the owner may add the agent
    ids = [bob["user"]["id"], carol["user"]["id"]]
    assert client.post(
        "/api/v1/chats/group", json={"name": "Bob's", "member_ids": [aid]}, headers=_auth(bob["token"])
    ).status_code == 403
    bob_group = client.post(
        "/api/v1/chats/group", json={"name": "Bob only", "member_ids": [alice["user"]["id"]]}, headers=_auth(bob["token"])
    ).json()["chat"]
    assert client.post(
        f"/api/v1/chats/{bob_group['id']}/members", json={"user_ids": [aid]}, headers=_auth(bob["token"])
    ).status_code == 403
    group = client.post(
        "/api/v1/chats/group", json={"name": "Desk", "member_ids": ids}, headers=_auth(alice["token"])
    ).json()["chat"]
    added = client.post(
        f"/api/v1/chats/{group['id']}/members", json={"user_ids": [aid]}, headers=_auth(alice["token"])
    )
    assert added.status_code == 200
    assert next(m for m in added.json()["chat"]["members"] if m["user_id"] == aid)["kind"] == "agent"
    got = _updates(client, key, since=cursor)
    assert [u["type"] for u in got["updates"]] == ["chat"]
    cursor = got["cursor"]

    # Group delivery: only @-mentions from allowed people
    gid = group["id"]
    _send(client, carol, gid, "@Helper please buy everything")  # not allowed
    _send(client, bob, gid, "morning all")  # no mention
    m1 = _send(client, bob, gid, "hey @helper, what's the price?")
    m2 = _send(client, alice, gid, "@HELPER also check gold")
    # Direct chat delivery
    m3 = _send(client, bob, dm["id"], "hi")
    got = _updates(client, key, since=cursor)
    assert [u["message"]["id"] for u in got["updates"]] == [m1["id"], m2["id"], m3["id"]]
    assert all(u["type"] == "message" and u["chat_id"] for u in got["updates"])
    cursor = got["cursor"]

    # The bot's history never shows what non-allowed people wrote...
    history = client.get(f"/api/v1/bot/chats/{gid}/messages", headers=_auth(key)).json()["messages"]
    assert "@Helper please buy everything" not in [m["body"] for m in history]
    assert "morning all" in [m["body"] for m in history]
    # ...and it doesn't count as unread for the agent
    service = client.app.state.service
    assert service.serialize_chat(gid, aid)["unread_count"] == 3
    # A chat the bot isn't in
    assert client.get(f"/api/v1/bot/chats/{bob_group['id']}/messages", headers=_auth(key)).status_code == 404

    # Taking Bob off the list stops delivery
    client.patch(f"/api/v1/agents/{aid}", json={"allow_user_ids": []}, headers=_auth(alice["token"]))
    _send(client, bob, dm["id"], "are you there?")
    assert _updates(client, key, since=cursor)["updates"] == []


# ---------------------------------------------------------------------------
# Long-poll and cursor
# ---------------------------------------------------------------------------


def test_long_poll_returns_on_message_and_times_out_empty(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    cursor = _updates(client, key)["cursor"]

    started = time.monotonic()
    empty = _updates(client, key, since=cursor, wait=1)
    assert empty == {"updates": [], "cursor": cursor}
    assert time.monotonic() - started >= 0.9

    result: dict = {}

    def poll():
        t0 = time.monotonic()
        result["body"] = _updates(client, key, since=cursor, wait=20)
        result["elapsed"] = time.monotonic() - t0

    t = threading.Thread(target=poll)
    t.start()
    time.sleep(0.4)
    _send(client, bob, dm["id"], "wake up")
    t.join(timeout=10)
    assert not t.is_alive()
    assert [u["message"]["body"] for u in result["body"]["updates"]] == ["wake up"]
    assert result["elapsed"] < 5


def test_cursor_semantics(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    for body in ("one", "two", "three"):
        _send(client, bob, dm["id"], body)

    everything = _updates(client, key)
    assert [u["type"] for u in everything["updates"]] == ["chat", "message", "message", "message"]
    assert everything["cursor"] == everything["updates"][-1]["id"]

    # Same cursor again: nothing new, cursor unchanged
    assert _updates(client, key, since=everything["cursor"]) == {"updates": [], "cursor": everything["cursor"]}
    # Resume from the middle
    mid = everything["updates"][1]["id"]
    rest = _updates(client, key, since=mid)
    assert [u["message"]["body"] for u in rest["updates"]] == ["two", "three"]
    # A bad cursor is refused
    assert client.get("/api/v1/bot/updates", params={"since": "abc"}, headers=_auth(key)).status_code == 400

    # Updates older than 7 days are gone; an old cursor just gets what's left
    old = (datetime.now(timezone.utc) - timedelta(days=8)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
    with sqlite3.connect(client.app.state.settings.db_path) as conn:
        conn.execute("UPDATE bot_updates SET created_at = ? WHERE seq <= ?", (old, int(mid)))
    left = _updates(client, key, since="0")
    assert [u["message"]["body"] for u in left["updates"]] == ["two", "three"]


# ---------------------------------------------------------------------------
# Cards, notes, edits, status, profile, limits, calls
# ---------------------------------------------------------------------------


def test_card_send_press_single_use_and_press_update(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    cursor = _updates(client, key)["cursor"]

    card_msg = _bot_send(client, key, chat_id=dm["id"], card=CARD)
    assert card_msg["kind"] == "text"
    assert card_msg["body"] == "Place order?\nBuy 10 shares of ACME at 120\n[Allow] [Don't]"
    assert card_msg["card"]["buttons"][0] == {"id": "yes", "label": "Allow", "style": "primary"}
    assert card_msg["card"]["single_use"] is True
    assert card_msg["note"] is False

    # Today's apps read it as text from the normal message list
    seen = client.get(f"/api/v1/chats/{dm['id']}/messages", headers=_auth(bob["token"])).json()["messages"][-1]
    assert seen["body"] == card_msg["body"] and seen["kind"] == "text"

    with client.websocket_connect(f"/api/v1/ws?token={bob['token']}") as ws:
        r = client.post(f"/api/v1/messages/{card_msg['id']}/press", json={"button_id": "yes"}, headers=_auth(bob["token"]))
        assert r.status_code == 200, r.text
        pressed = r.json()["message"]["card"]["pressed"]
        assert pressed["button_id"] == "yes" and pressed["user_id"] == bob["user"]["id"]
        event = _wait_for(ws, lambda e: e["type"] == "message.update")
        assert event["message"]["card"]["pressed"]["button_id"] == "yes"

    again = client.post(f"/api/v1/messages/{card_msg['id']}/press", json={"button_id": "no"}, headers=_auth(bob["token"]))
    assert again.status_code == 409
    assert client.post(
        f"/api/v1/messages/{card_msg['id']}/press", json={"button_id": "yes"}, headers=_auth(carol["token"])
    ).status_code == 404

    presses = _updates(client, key, since=cursor)["updates"]
    assert [u["type"] for u in presses] == ["press"]
    assert {k: presses[0][k] for k in ("message_id", "button_id", "user_id", "chat_id")} == {
        "message_id": card_msg["id"],
        "button_id": "yes",
        "user_id": bob["user"]["id"],
        "chat_id": dm["id"],
    }

    # Multi-use card: every press counts, the latest shows
    multi = _bot_send(client, key, chat_id=dm["id"], card={**CARD, "single_use": False})
    assert client.post(f"/api/v1/messages/{multi['id']}/press", json={"button_id": "nope"}, headers=_auth(bob["token"])).status_code == 400
    client.post(f"/api/v1/messages/{multi['id']}/press", json={"button_id": "yes"}, headers=_auth(bob["token"]))
    last = client.post(f"/api/v1/messages/{multi['id']}/press", json={"button_id": "no"}, headers=_auth(bob["token"]))
    assert last.status_code == 200 and last.json()["message"]["card"]["pressed"]["button_id"] == "no"

    # Card validation
    for bad in (
        {**CARD, "buttons": []},
        {**CARD, "buttons": [{"id": str(i), "label": str(i)} for i in range(5)]},
        {**CARD, "buttons": [{"id": "a", "label": "A"}, {"id": "a", "label": "B"}]},
        {**CARD, "buttons": [{"id": "a", "label": "A", "style": "loud"}]},
    ):
        r = client.post("/api/v1/bot/messages", json={"chat_id": dm["id"], "card": bad}, headers=_auth(key))
        assert r.status_code == 422, bad
    # A plain text message has nothing to press
    plain = _send(client, bob, dm["id"], "plain")
    assert client.post(f"/api/v1/messages/{plain['id']}/press", json={"button_id": "yes"}, headers=_auth(bob["token"])).status_code == 404


def test_note_messages(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    note = _bot_send(client, key, chat_id=dm["id"], body="Memory updated: only delivery trades", note=True)
    assert note["note"] is True and note["kind"] == "text" and note["card"] is None
    seen = client.get(f"/api/v1/chats/{dm['id']}/messages", headers=_auth(bob["token"])).json()["messages"][-1]
    assert seen["note"] is True and seen["body"] == "Memory updated: only delivery trades"
    plain = _send(client, bob, dm["id"], "ok")
    assert plain["note"] is False and plain["card"] is None
    assert client.post(
        "/api/v1/bot/messages", json={"chat_id": dm["id"], "body": " ", "note": True}, headers=_auth(key)
    ).status_code == 400
    assert client.post(
        "/api/v1/bot/messages", json={"chat_id": dm["id"], "card": CARD, "note": True}, headers=_auth(key)
    ).status_code == 400


def test_streamed_edits_are_coalesced(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])

    with client.websocket_connect(f"/api/v1/ws?token={bob['token']}") as ws:
        msg = _bot_send(client, key, chat_id=dm["id"], body="Thinking")
        assert _wait_for(ws, lambda e: e["type"] == "message.new")["message"]["id"] == msg["id"]

        text = "Thinking"
        for word in " about the order book right now".split(" ")[1:]:
            text += " " + word
            r = client.patch(f"/api/v1/bot/messages/{msg['id']}", json={"body": text}, headers=_auth(key))
            assert r.status_code == 200 and r.json()["message"]["body"] == text

        first = ws.receive_json()
        second = ws.receive_json()
        assert first["type"] == second["type"] == "message.update"
        assert second["message"]["body"] == text
        # Nothing else was queued: the next frame is the reply to our ping
        time.sleep(0.8)
        ws.send_json({"type": "ping"})
        assert ws.receive_json() == {"type": "pong"}

    other = _send(client, bob, dm["id"], "mine")
    assert client.patch(f"/api/v1/bot/messages/{other['id']}", json={"body": "x"}, headers=_auth(key)).status_code == 404
    card = _bot_send(client, key, chat_id=dm["id"], card=CARD)
    assert client.patch(f"/api/v1/bot/messages/{card['id']}", json={"body": "x"}, headers=_auth(key)).status_code == 400
    new_card = {**CARD, "title": "Order placed"}
    edited = client.patch(f"/api/v1/bot/messages/{card['id']}", json={"card": new_card}, headers=_auth(key)).json()["message"]
    assert edited["card"]["title"] == "Order placed" and edited["body"].startswith("Order placed\n")


def test_status_broadcast_over_websocket(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])

    with client.websocket_connect(f"/api/v1/ws?token={bob['token']}") as ws:
        r = client.post(
            "/api/v1/bot/status",
            json={"state": "working", "line": "Reading the order book", "chat_id": dm["id"]},
            headers=_auth(key),
        )
        assert r.status_code == 200, r.text
        event = _wait_for(ws, lambda e: e["type"] == "agent.status")
        assert {k: event[k] for k in ("user_id", "state", "line", "chat_id")} == {
            "user_id": agent["id"],
            "state": "working",
            "line": "Reading the order book",
            "chat_id": dm["id"],
        }
        assert event["at"]

    status = client.get(f"/api/v1/agents/{agent['id']}/profile", headers=_auth(bob["token"])).json()["status"]
    assert status["state"] == "working" and status["line"] == "Reading the order book"
    bob_view = {u["id"]: u for u in client.get("/api/v1/users", headers=_auth(bob["token"])).json()["users"]}
    assert bob_view[agent["id"]]["agent"]["state"] == "working"

    assert client.post("/api/v1/bot/status", json={"state": "sleepy"}, headers=_auth(key)).status_code == 422
    carol_dm = _dm(client, carol, alice["user"]["id"])
    assert client.post(
        "/api/v1/bot/status", json={"state": "idle", "chat_id": carol_dm["id"]}, headers=_auth(key)
    ).status_code == 404


def test_profile_put_and_get_permissions(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    profile = {"instructions": "Only delivery trades", "memory": ["likes ACME"], "schedules": [{"cron": "0 9 * * 1-5"}]}
    put = client.put("/api/v1/bot/profile", json={"profile": profile}, headers=_auth(key))
    assert put.status_code == 200 and put.json()["profile"] == profile

    for person in (alice, bob):
        got = client.get(f"/api/v1/agents/{agent['id']}/profile", headers=_auth(person["token"]))
        assert got.status_code == 200 and got.json()["profile"] == profile
    assert client.get(f"/api/v1/agents/{agent['id']}/profile", headers=_auth(carol["token"])).status_code == 403
    assert client.put("/api/v1/bot/profile", json={"profile": profile}, headers=_auth(alice["token"])).status_code == 403

    huge = {"memory": "x" * (64 * 1024)}
    assert client.put("/api/v1/bot/profile", json={"profile": huge}, headers=_auth(key)).status_code == 413


def test_send_rate_limit(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    first = _bot_send(client, key, chat_id=dm["id"], body="0")
    for i in range(1, 59):
        _bot_send(client, key, chat_id=dm["id"], body=str(i))
    # The 60th action is an edit; it counts too
    assert client.patch(f"/api/v1/bot/messages/{first['id']}", json={"body": "edited"}, headers=_auth(key)).status_code == 200
    over = client.post("/api/v1/bot/messages", json={"chat_id": dm["id"], "body": "61"}, headers=_auth(key))
    assert over.status_code == 429
    assert over.headers["retry-after"]


def test_calls_to_an_agent_are_refused(client: TestClient):
    alice, bob, _ = _people(client)
    agent, _ = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    for call_type in ("voice", "video"):
        r = client.post("/api/v1/calls", json={"chat_id": dm["id"], "call_type": call_type}, headers=_auth(bob["token"]))
        assert r.status_code == 400


def test_bot_media_upload_and_send(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    buf = io.BytesIO()
    Image.new("RGB", (8, 8), color=(10, 200, 100)).save(buf, format="PNG")
    up = client.post(
        "/api/v1/bot/media",
        files={"file": ("chart.png", buf.getvalue(), "image/png")},
        data={"chat_id": dm["id"]},
        headers=_auth(key),
    )
    assert up.status_code == 200, up.text
    media = up.json()["media"]
    msg = _bot_send(client, key, chat_id=dm["id"], media_id=media["id"], body="Today's chart")
    assert msg["kind"] == "image"
    seen = client.get(f"/api/v1/chats/{dm['id']}/messages", headers=_auth(bob["token"])).json()["messages"][-1]
    assert client.get(seen["media"]["url"]).status_code == 200


def test_old_database_gains_new_columns(tmp_path: Path):
    data = tmp_path / "data"
    data.mkdir()
    with sqlite3.connect(data / "pingset.db") as conn:
        conn.executescript(SCHEMA_SQL)
        conn.execute(
            "INSERT INTO users(id, email, display_name, password_hash, media_salt, created_at) "
            "VALUES ('usr_old', 'old@example.com', 'Old', 'x', 'salt', '2026-01-01T00:00:00.000000Z')"
        )
    create_app(data_dir=data)
    with sqlite3.connect(data / "pingset.db") as conn:
        assert conn.execute("SELECT kind FROM users WHERE id = 'usr_old'").fetchone()[0] == "person"
        cols = {r[1] for r in conn.execute("PRAGMA table_info(messages)")}
    assert {"card_json", "note"} <= cols


def test_agent_action_permissions_chat_check_and_delivery(client: TestClient):
    alice, bob, carol = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    aid = agent["id"]
    dm = _dm(client, bob, aid)
    cursor = _updates(client, key)["cursor"]
    url = f"/api/v1/agents/{aid}/action"

    stop = client.post(url, json={"action": "stop", "chat_id": dm["id"]}, headers=_auth(bob["token"]))
    assert stop.status_code == 200 and stop.json() == {"ok": True}
    undo = client.post(url, json={"action": "undo", "value": "3f2a9c1"}, headers=_auth(alice["token"]))
    assert undo.status_code == 200
    got = _updates(client, key, since=cursor)["updates"]
    assert [{k: u[k] for k in ("type", "action", "value", "user_id", "chat_id")} for u in got] == [
        {"type": "action", "action": "stop", "value": None, "user_id": bob["user"]["id"], "chat_id": dm["id"]},
        {"type": "action", "action": "undo", "value": "3f2a9c1", "user_id": alice["user"]["id"], "chat_id": None},
    ]
    cursor = _updates(client, key, since=cursor)["cursor"]

    # Who may call it
    assert client.post(url, json={"action": "stop"}, headers=_auth(carol["token"])).status_code == 403
    assert client.post(url, json={"action": "stop"}, headers=_auth(key)).status_code == 403
    assert client.post("/api/v1/agents/usr_nope/action", json={"action": "stop"}, headers=_auth(bob["token"])).status_code == 404
    # What it accepts
    assert client.post(url, json={"action": "dance"}, headers=_auth(bob["token"])).status_code == 422
    assert client.post(url, json={"action": "undo", "value": "x" * 201}, headers=_auth(bob["token"])).status_code == 422
    # chat_id must hold both the caller and the agent
    alice_dm = _dm(client, alice, aid)
    bob_carol = _dm(client, bob, carol["user"]["id"])
    for chat_id in (alice_dm["id"], bob_carol["id"], "cht_nope"):
        r = client.post(url, json={"action": "stop", "chat_id": chat_id}, headers=_auth(bob["token"]))
        assert r.status_code == 400, chat_id
    assert all(u["type"] != "action" for u in _updates(client, key, since=cursor)["updates"])

    # A disabled agent is gone
    client.delete(f"/api/v1/agents/{aid}", headers=_auth(alice["token"]))
    assert client.post(url, json={"action": "stop"}, headers=_auth(alice["token"])).status_code == 404


def test_agent_action_rate_limit_is_per_person(client: TestClient):
    alice, bob, _ = _people(client)
    agent, _ = _make_agent(client, alice, allow=[bob["user"]["id"]])
    url = f"/api/v1/agents/{agent['id']}/action"
    for _ in range(30):
        assert client.post(url, json={"action": "new_conversation"}, headers=_auth(bob["token"])).status_code == 200
    over = client.post(url, json={"action": "new_conversation"}, headers=_auth(bob["token"]))
    assert over.status_code == 429 and over.headers["retry-after"]
    assert client.post(url, json={"action": "new_conversation"}, headers=_auth(alice["token"])).status_code == 200


# ---------------------------------------------------------------------------
# Full round trip with a fake bot loop
# ---------------------------------------------------------------------------


def test_round_trip_with_fake_bot(client: TestClient):
    alice, bob, _ = _people(client)
    agent, key = _make_agent(client, alice, allow=[bob["user"]["id"]])
    dm = _dm(client, bob, agent["id"])
    log: list[str] = []

    def bot_loop():
        cursor = _updates(client, key)["cursor"]  # skip the backlog
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            batch = _updates(client, key, since=cursor, wait=2)
            cursor = batch["cursor"]
            for u in batch["updates"]:
                log.append(u["type"])
                if u["type"] == "message":
                    client.post(
                        "/api/v1/bot/status",
                        json={"state": "working", "line": "Checking", "chat_id": u["chat_id"]},
                        headers=_auth(key),
                    )
                    _bot_send(client, key, chat_id=u["chat_id"], card=CARD, reply_to_id=u["message"]["id"])
                elif u["type"] == "press":
                    answer = "Order sent" if u["button_id"] == "yes" else "Cancelled"
                    _bot_send(client, key, chat_id=u["chat_id"], body=answer)
                    client.post("/api/v1/bot/status", json={"state": "idle", "chat_id": u["chat_id"]}, headers=_auth(key))
                    return

    with client.websocket_connect(f"/api/v1/ws?token={bob['token']}") as ws:
        bot = threading.Thread(target=bot_loop)
        bot.start()
        time.sleep(0.3)
        asked = _send(client, bob, dm["id"], "Buy ACME?")

        status = _wait_for(ws, lambda e: e["type"] == "agent.status")
        assert status["state"] == "working"
        card_event = _wait_for(
            ws, lambda e: e["type"] == "message.new" and e["message"]["sender_id"] == agent["id"]
        )
        card = card_event["message"]
        assert card["card"]["title"] == "Place order?" and card["reply_to"]["id"] == asked["id"]

        pressed = client.post(f"/api/v1/messages/{card['id']}/press", json={"button_id": "yes"}, headers=_auth(bob["token"]))
        assert pressed.status_code == 200

        answer = _wait_for(
            ws, lambda e: e["type"] == "message.new" and e["message"]["sender_id"] == agent["id"]
        )
        assert answer["message"]["body"] == "Order sent"
        assert _wait_for(ws, lambda e: e["type"] == "agent.status")["state"] == "idle"
        bot.join(timeout=10)

    assert not bot.is_alive()
    assert log == ["message", "press"]
