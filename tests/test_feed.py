"""Feed (CONTRACT §11): which events each person gets, the cursor, paging, the 500 kept and restarts."""

from __future__ import annotations

from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from accounts_setup import newcomers_get_all
from pingset.app import create_app
from pingset.feed import KEEP_PER_USER


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


@pytest.fixture()
def client(tmp_path: Path):
    app = create_app(data_dir=tmp_path / "data")
    with TestClient(app) as tc:
        yield tc


def _people(client: TestClient) -> tuple[dict, dict, dict]:
    alice = client.post(
        "/api/v1/auth/register",
        json={"email": "alice@example.com", "password": "password123", "display_name": "Alice"},
    ).json()
    newcomers_get_all(client, alice["token"])
    code = client.post("/api/v1/admin/invites", json={"max_uses": 5}, headers=_auth(alice["token"])).json()["code"]
    others = []
    for name in ("Bob", "Carol"):
        others.append(
            client.post(
                "/api/v1/auth/register",
                json={
                    "email": f"{name.lower()}@example.com",
                    "password": "password123",
                    "display_name": name,
                    "invite_code": code,
                },
            ).json()
        )
    client.cookies.clear()
    return alice, others[0], others[1]


def _dm(client: TestClient, person: dict, user_id: str) -> dict:
    return client.post("/api/v1/chats/direct", json={"user_id": user_id}, headers=_auth(person["token"])).json()["chat"]


def _send(client: TestClient, person: dict, chat_id: str, body: str) -> dict:
    r = client.post(f"/api/v1/chats/{chat_id}/messages", json={"body": body}, headers=_auth(person["token"]))
    assert r.status_code == 200, r.text
    return r.json()["message"]


def _cursor(client: TestClient, person: dict) -> int:
    r = client.get("/api/v1/feed", headers=_auth(person["token"]))
    assert r.status_code == 200
    assert r.json()["events"] == []
    return r.json()["seq"]


def _feed(client: TestClient, person: dict, since: int) -> dict:
    r = client.get(f"/api/v1/feed?since={since}", headers=_auth(person["token"]))
    assert r.status_code == 200, r.text
    return r.json()


def test_feed_messages_skip_sender_and_muted_chats(client: TestClient) -> None:
    alice, bob, carol = _people(client)
    chat = _dm(client, alice, bob["user"]["id"])
    start = _cursor(client, bob)
    assert start >= 1

    msg = _send(client, alice, chat["id"], "hi bob")
    feed = _feed(client, bob, start)
    assert [e["type"] for e in feed["events"]] == ["message"]
    event = feed["events"][0]
    assert event["chat_id"] == chat["id"] and event["message"]["id"] == msg["id"]
    assert event["message"]["body"] == "hi bob" and event["seq"] == feed["seq"] and event["at"]
    assert feed["more"] is False
    assert _feed(client, alice, start)["events"] == []
    assert _feed(client, bob, feed["seq"])["events"] == []

    client.patch(f"/api/v1/chats/{chat['id']}/prefs", json={"muted": True}, headers=_auth(bob["token"]))
    _send(client, alice, chat["id"], "muted now")
    assert _feed(client, bob, feed["seq"])["events"] == []

    # Deleted messages drop out of the feed.
    other = _dm(client, carol, bob["user"]["id"])
    mark = _cursor(client, bob)
    gone = _send(client, carol, other["id"], "oops")
    client.delete(f"/api/v1/messages/{gone['id']}?scope=everyone", headers=_auth(carol["token"]))
    assert _feed(client, bob, mark)["events"] == []


def test_feed_call_only_while_ringing(client: TestClient) -> None:
    alice, bob, _ = _people(client)
    chat = _dm(client, alice, bob["user"]["id"])
    start = _cursor(client, bob)
    call = client.post("/api/v1/calls", json={"chat_id": chat["id"], "call_type": "voice"}, headers=_auth(alice["token"])).json()["call"]

    events = _feed(client, bob, start)["events"]
    assert [e["type"] for e in events] == ["call"]
    assert events[0]["call"]["id"] == call["id"] and events[0]["call"]["status"] == "ringing"
    assert _feed(client, alice, start)["events"] == []

    client.post(f"/api/v1/calls/{call['id']}/end", headers=_auth(alice["token"]))
    assert _feed(client, bob, start)["events"] == []


def test_feed_agent_needs_you_only(client: TestClient) -> None:
    alice, bob, carol = _people(client)
    r = client.post(
        "/api/v1/agents",
        json={"display_name": "Trader", "allow_user_ids": [bob["user"]["id"]]},
        headers=_auth(alice["token"]),
    )
    agent, key = r.json()["agent"], r.json()["key"]
    chat = _dm(client, alice, agent["id"])
    marks = {p["user"]["id"]: _cursor(client, p) for p in (alice, bob, carol)}

    def status(state: str, line: str) -> None:
        r = client.post("/api/v1/bot/status", json={"state": state, "line": line, "chat_id": chat["id"]}, headers=_auth(key))
        assert r.status_code == 200, r.text

    status("working", "Reading charts")
    assert _feed(client, alice, marks[alice["user"]["id"]])["events"] == []

    status("needs_you", "Buy 10 shares?")
    status("needs_you", "Buy 10 shares?")  # the same question again is not news
    for person in (alice, bob):
        events = _feed(client, person, marks[person["user"]["id"]])["events"]
        assert [e["type"] for e in events] == ["agent"]
        assert events[0]["agent"] == {"user_id": agent["id"], "state": "needs_you", "line": "Buy 10 shares?", "chat_id": chat["id"]}
    assert _feed(client, carol, marks[carol["user"]["id"]])["events"] == []


def test_feed_keeps_last_500_and_pages_200(client: TestClient) -> None:
    alice, bob, _ = _people(client)
    chat = _dm(client, alice, bob["user"]["id"])
    msg = _send(client, alice, chat["id"], "one message, many events")
    store = client.app.state.service.feed
    start = _cursor(client, bob)
    for _ in range(KEEP_PER_USER + 20):
        store.add(bob["user"]["id"], "message", chat["id"], ref_id=msg["id"])
    kept = client.app.state.db.fetchone("SELECT COUNT(*) AS n FROM feed_events WHERE user_id = ?", (bob["user"]["id"],))
    assert kept["n"] == KEEP_PER_USER

    seen, cursor, calls = 0, start, 0
    while True:
        page = _feed(client, bob, cursor)
        assert len(page["events"]) <= 200
        seen += len(page["events"])
        cursor, calls = page["seq"], calls + 1
        if not page["more"]:
            break
    assert seen == KEEP_PER_USER and calls == 3


def test_feed_survives_restart_and_seq_grows(tmp_path: Path) -> None:
    data = tmp_path / "data"
    with TestClient(create_app(data_dir=data)) as c1:
        alice, bob, _ = _people(c1)
        chat = _dm(c1, alice, bob["user"]["id"])
        start = _cursor(c1, bob)
        _send(c1, alice, chat["id"], "before restart")
    with TestClient(create_app(data_dir=data)) as c2:
        feed = _feed(c2, bob, start)
        assert [e["message"]["body"] for e in feed["events"]] == ["before restart"]
        _send(c2, alice, chat["id"], "after restart")
        assert _feed(c2, bob, feed["seq"])["events"][0]["seq"] > feed["seq"]


def test_feed_group_messages_and_cleared_chats(client: TestClient) -> None:
    alice, bob, carol = _people(client)
    group = client.post(
        "/api/v1/chats/group",
        json={"name": "Team", "member_ids": [bob["user"]["id"], carol["user"]["id"]]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    marks = {p["user"]["id"]: _cursor(client, p) for p in (alice, bob, carol)}
    _send(client, carol, group["id"], "hello team")
    assert [e["message"]["body"] for e in _feed(client, alice, marks[alice["user"]["id"]])["events"]] == ["hello team"]
    assert _feed(client, carol, marks[carol["user"]["id"]])["events"] == []

    # Clearing the chat on one phone hides what came before from that person's feed.
    client.delete(f"/api/v1/chats/{group['id']}/messages", headers=_auth(bob["token"]))
    assert _feed(client, bob, marks[bob["user"]["id"]])["events"] == []


def test_feed_needs_a_person(client: TestClient) -> None:
    alice, _, _ = _people(client)
    assert client.get("/api/v1/feed").status_code == 401
    bot_key = client.post("/api/v1/agents", json={"display_name": "Bot"}, headers=_auth(alice["token"])).json()["key"]
    assert client.get("/api/v1/feed", headers=_auth(bot_key)).status_code == 403
    read_key = client.post("/api/v1/keys", json={"name": "ro", "scope": "read"}, headers=_auth(alice["token"])).json()["key"]
    page = client.get("/api/v1/feed?since=1", headers=_auth(read_key))
    assert page.status_code == 200 and set(page.json()) == {"seq", "events", "more"}
    assert client.get("/api/v1/feed?since=-1", headers=_auth(alice["token"])).status_code == 422
