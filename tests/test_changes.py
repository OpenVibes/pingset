"""Tests for times, ranges, `changes`, membership visibility, 30-day tombstones, and alerts in Pingset."""

from __future__ import annotations

import json
import os
import shutil
import sqlite3
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient

from pingset import timewords
from accounts_setup import newcomers_get_all
from pingset import access
from pingset.app import create_app

DATA_DIR = Path(__file__).resolve().parent / "data"
OLD_DB = DATA_DIR / "pingset-0.3.0.db"
OLD_ANSWERS = DATA_DIR / "pingset-0.3.0-answers.json"
OLD_CODE_ROOT = Path(os.environ.get("OLD_CODE", "/no/old/code"))          # a checkout of the release before `changes`

ADDED_TIME_KEYS = {"created_at", "updated_at", "deleted_at"}


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def _mcp_rpc(client: TestClient, api_key: str, method: str, params: dict | None = None, req_id: int = 1):
    payload: dict[str, Any] = {"jsonrpc": "2.0", "id": req_id, "method": method}
    if params is not None:
        payload["params"] = params
    return client.post(
        "/mcp/",
        json=payload,
        headers={
            "Authorization": f"Bearer {api_key}",
            "Accept": "application/json, text/event-stream",
            "Content-Type": "application/json",
        },
    )


def _mcp_call(client: TestClient, api_key: str, name: str, args: dict[str, Any]) -> tuple[bool, Any]:
    r = _mcp_rpc(client, api_key, "tools/call", {"name": name, "arguments": args})
    assert r.status_code == 200, r.text
    res = r.json()["result"]
    text = "".join(c.get("text", "") for c in res.get("content", []))
    is_err = bool(res.get("isError"))
    if is_err:
        return True, text
    return False, json.loads(text)


def _strip_added_times(new_val: Any, old_val: Any) -> Any:
    """Drop only newly added created_at/updated_at/deleted_at keys that weren't in old_val."""
    if isinstance(new_val, dict) and isinstance(old_val, dict):
        out = {}
        for k, v in new_val.items():
            if k in ADDED_TIME_KEYS and k not in old_val:
                assert v is None or isinstance(v, str), f"Unexpected time value for {k}: {v!r}"
                continue
            out[k] = _strip_added_times(v, old_val.get(k)) if k in old_val else v
        return out
    if isinstance(new_val, list) and isinstance(old_val, list) and len(new_val) == len(old_val):
        return [_strip_added_times(nv, ov) for nv, ov in zip(new_val, old_val)]
    return new_val


def _register_people(client: TestClient, names: tuple[str, ...] = ("Ada", "Bob", "Cara")) -> list[dict[str, Any]]:
    first = client.post(
        "/api/v1/auth/register",
        json={"email": f"{names[0].lower()}@example.com", "password": "password123", "display_name": names[0]},
    )
    assert first.status_code == 200, first.text
    people = [first.json()]
    newcomers_get_all(client, people[0]["token"])
    if len(names) > 1:
        inv = client.post(
            "/api/v1/admin/invites",
            json={"max_uses": len(names) + 2},
            headers=_auth(people[0]["token"]),
        ).json()["code"]
        for n in names[1:]:
            r = client.post(
                "/api/v1/auth/register",
                json={
                    "email": f"{n.lower()}@example.com",
                    "password": "password123",
                    "display_name": n,
                    "invite_code": inv,
                },
            )
            assert r.status_code == 200, r.text
            people.append(r.json())
    client.cookies.clear()
    return people


def _make_clock(monkeypatch: pytest.MonkeyPatch, start_iso: str):
    box = [datetime.fromisoformat(start_iso.replace("Z", "+00:00")).timestamp()]
    monkeypatch.setattr(time, "time", lambda: box[0])

    def set_to(iso_str: str) -> float:
        box[0] = datetime.fromisoformat(iso_str.replace("Z", "+00:00")).timestamp()
        return box[0]

    def advance(seconds: float) -> float:
        box[0] += seconds
        return box[0]

    return box, set_to, advance


# ---------------------------------------------------------------------------
# 1. Old v0.3.0 database migration & recorded answers unchanged
# ---------------------------------------------------------------------------


def test_old_answers_unchanged_after_migration(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    assert OLD_DB.is_file() and OLD_ANSWERS.is_file()
    fixture = json.loads(OLD_ANSWERS.read_text(encoding="utf-8"))
    meta = fixture["meta"]
    keys = meta["keys"]
    chats = meta["chats"]

    # Freeze time at the snapshot timestamp so tombstones & relative checks are deterministic.
    monkeypatch.setattr(time, "time", lambda: float(meta["saved_ts"]))

    data_dir = tmp_path / "data"
    data_dir.mkdir()
    shutil.copyfile(OLD_DB, data_dir / "pingset.db")

    app = create_app(data_dir=data_dir, run_background=False)
    with TestClient(app) as client:
        rest_checks = {
            "ada_chats": ("/api/v1/chats", keys["ada_read"]),
            "bob_chats": ("/api/v1/chats", keys["bob_read"]),
            "cara_chats": ("/api/v1/chats", keys["cara_read"]),
            "ada_dm_chat": (f"/api/v1/chats/{chats['dm_ab']}", keys["ada_read"]),
            "ada_grp_chat": (f"/api/v1/chats/{chats['grp']}", keys["ada_read"]),
            "ada_dm_messages": (f"/api/v1/chats/{chats['dm_ab']}/messages", keys["ada_read"]),
            "ada_grp_messages": (f"/api/v1/chats/{chats['grp']}/messages", keys["ada_read"]),
            "ada_calls": ("/api/v1/calls", keys["ada_read"]),
            "bob_calls": ("/api/v1/calls", keys["bob_read"]),
            "ada_users": ("/api/v1/users", keys["ada_read"]),
            "cara_users": ("/api/v1/users", keys["cara_read"]),
            "ada_agents": ("/api/v1/agents", keys["ada_read"]),
            "bob_agents": ("/api/v1/agents", keys["bob_read"]),
            "cara_agents": ("/api/v1/agents", keys["cara_read"]),
            "ada_activity": ("/api/v1/activity", keys["ada_read"]),
            "ada_search": ("/api/v1/search?q=harbor", keys["ada_read"]),
            "ada_storage": ("/api/v1/storage", keys["ada_read"]),
            "ada_feed": ("/api/v1/feed?since=1", keys["ada_read"]),
            "bob_feed": ("/api/v1/feed?since=1", keys["bob_read"]),
            "cara_feed": ("/api/v1/feed?since=1", keys["cara_read"]),
            "ada_admin_invites": ("/api/v1/admin/invites", keys["ada_read"]),
            "ada_blocked": ("/api/v1/contacts/blocked", keys["ada_read"]),
            "ada_me": ("/api/v1/auth/me", keys["ada_read"]),
        }
        for label, (path, key) in rest_checks.items():
            r = client.get(path, headers=_auth(key))
            assert r.status_code == 200, (label, r.text)
            got = r.json()
            expected = fixture["rest"][label]
            if label == "ada_me":  # what the shared accounts added to it
                added = {k: got["user"].pop(k) for k in set(got["user"]) - set(expected["user"]) - ADDED_TIME_KEYS}
                features = [f.id for f in access.FEATURES]
                assert added == {"name": "Ada", "admin": True, "features": features, "sso": False, "has_password": True}
            assert _strip_added_times(got, expected) == expected, f"REST drift on {label}"

        # Verify added timestamp fields actually exist on listed records
        assert "created_at" in client.get("/api/v1/chats", headers=_auth(keys["ada_read"])).json()["chats"][0]
        assert "updated_at" in client.get("/api/v1/users", headers=_auth(keys["ada_read"])).json()["users"][0]
        first_call = client.get("/api/v1/calls", headers=_auth(keys["ada_read"])).json()["calls"][0]
        assert "created_at" in first_call and "updated_at" in first_call
        first_msg = client.get(
            f"/api/v1/chats/{chats['dm_ab']}/messages", headers=_auth(keys["ada_read"])
        ).json()["messages"][0]
        assert "updated_at" in first_msg

        # Verify feed structure & events preserved verbatim (modulo added timestamps on embedded objects)
        bob_feed = client.get("/api/v1/feed?since=1", headers=_auth(keys["bob_read"])).json()
        assert [e["type"] for e in bob_feed["events"]] == ["message", "message", "agent", "call"]

        # Verify MCP answers unchanged (plus new `changes` tool in tools/list)
        tools_now = sorted(
            t["name"] for t in _mcp_rpc(client, keys["ada_read"], "tools/list").json()["result"]["tools"]
        )
        assert sorted(fixture["mcp"]["tools"] + ["changes"]) == tools_now
        for tool_name, args in [
            ("list_chats", {}),
            ("read_messages", {"chat_id": chats["dm_ab"]}),
            ("search_messages", {"query": "harbor"}),
            ("list_contacts", {}),
            ("list_calls", {}),
            ("get_storage_stats", {}),
            ("get_activity_log", {}),
        ]:
            err, got = _mcp_call(client, keys["ada_read"], tool_name, args)
            assert not err, (tool_name, got)
            assert _strip_added_times(got, fixture["mcp"][tool_name]) == fixture["mcp"][tool_name], tool_name

        # Check imported changes: ZERO words from any message (even MCP send_message activity_log!)
        for who in ("ada", "bob", "cara"):
            resp = client.get("/api/v1/changes", headers=_auth(keys[f"{who}_read"]))
            assert resp.status_code == 200
            dumped = json.dumps(resp.json())
            for secret in ("SECRET_DM_ALPHA", "SECRET_MCP_BETA", "SECRET_GROUP_GAMMA", "SECRET_BC_DELTA", "lantern"):
                assert secret not in dumped, f"Message word leaked to {who}: {secret}"

        ada_ch = client.get("/api/v1/changes", headers=_auth(keys["ada_read"])).json()["changes"]
        bob_ch = client.get("/api/v1/changes", headers=_auth(keys["bob_read"])).json()["changes"]
        cara_ch = client.get("/api/v1/changes", headers=_auth(keys["cara_read"])).json()["changes"]

        # Ada sees her agents (Compass created, OldBot created + disabled) and her chats/calls, NOT Bob-Cara DM!
        ada_objs = {c["object"] for c in ada_ch}
        assert f"chat:{chats['dm_ab']}" in ada_objs
        assert f"chat:{chats['grp']}" in ada_objs
        assert f"chat:{chats['dm_bc']}" not in ada_objs
        assert f"call:{meta['calls']['bc']}" not in ada_objs
        assert f"agent:{meta['agents']['compass']}" in ada_objs
        assert f"agent:{meta['agents']['oldbot']}" in ada_objs
        assert "pingset.agent.disabled" in {c["kind"] for c in ada_ch}

        # Bob and Cara never see Ada's agent lifecycle rows
        assert not any(c["kind"].startswith("pingset.agent.") for c in bob_ch)
        assert not any(c["kind"].startswith("pingset.agent.") for c in cara_ch)

        # Cara joined grp at 11:00 (created at 10:00): she must NOT see chat.created for grp,
        # MUST see member.added (11:00) and call_grp (12:00), and MUST NOT see dm_ab.
        cara_grp_kinds = [c["kind"] for c in cara_ch if c["object"] == f"chat:{chats['grp']}"]
        assert "pingset.chat.created" not in cara_grp_kinds
        assert "pingset.member.added" in cara_grp_kinds
        assert f"call:{meta['calls']['grp']}" in {c["object"] for c in cara_ch}
        assert f"chat:{chats['dm_ab']}" not in {c["object"] for c in cara_ch}

        count_first = len(ada_ch)

    # Re-opening the same DB a second time must NOT duplicate imported changes (`seen = 1`)
    app2 = create_app(data_dir=data_dir, run_background=False)
    with TestClient(app2) as client2:
        ada_ch2 = client2.get("/api/v1/changes", headers=_auth(keys["ada_read"])).json()["changes"]
        assert len(ada_ch2) == count_first


# ---------------------------------------------------------------------------
# 2. Old DB -> new code -> old v0.3.0 code -> new code roundtrip
# ---------------------------------------------------------------------------


@pytest.mark.skipif(not OLD_CODE_ROOT.is_dir(), reason="needs OLD_CODE, a checkout of 0.3.0")
def test_old_database_new_old_new_roundtrip(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    fixture = json.loads(OLD_ANSWERS.read_text(encoding="utf-8"))
    meta = fixture["meta"]
    keys = meta["keys"]
    users = meta["users"]

    monkeypatch.setattr(time, "time", lambda: float(meta["saved_ts"]) + 3600)
    data_dir = tmp_path / "data"
    data_dir.mkdir()
    shutil.copyfile(OLD_DB, data_dir / "pingset.db")

    # Step A: open with NEW code and add a group + agent
    app1 = create_app(data_dir=data_dir, run_background=False)
    with TestClient(app1) as c1:
        g_new = c1.post(
            "/api/v1/chats/group",
            json={"name": "Bridge Deck", "member_ids": [users["bob"]]},
            headers=_auth(keys["ada_full"]),
        )
        assert g_new.status_code == 200, g_new.text
        bridge_id = g_new.json()["chat"]["id"]
        ag_new = c1.post(
            "/api/v1/agents",
            json={"display_name": "Lantern"},
            headers=_auth(keys["ada_full"]),
        )
        assert ag_new.status_code == 200, ag_new.text
        lantern_id = ag_new.json()["agent"]["id"]

    # Step B: open the SAME DB with OLD v0.3.0 code in a clean subprocess, read & write data
    old_script = """
import json, sys
from pathlib import Path
old_root = sys.argv[1]
data_dir = sys.argv[2]
ada_full = sys.argv[3]
bob_id = sys.argv[4]
bridge_id = sys.argv[5]
lantern_id = sys.argv[6]
sys.path = [old_root] + [p for p in sys.path if Path(p).resolve() != Path.cwd().resolve()]
import pingset
assert old_root in pingset.__file__, pingset.__file__
from fastapi.testclient import TestClient
from pingset.app import create_app

app = create_app(data_dir=data_dir)
with TestClient(app) as tc:
    h = {"Authorization": f"Bearer {ada_full}"}
    chats = tc.get("/api/v1/chats", headers=h).json()["chats"]
    assert any(c["id"] == bridge_id for c in chats), "old code lost new group"
    agents = tc.get("/api/v1/agents", headers=h).json()["agents"]
    assert any(a["id"] == lantern_id for a in agents), "old code lost new agent"
    g_old = tc.post("/api/v1/chats/group", json={"name": "Rollback Cabin", "member_ids": [bob_id]}, headers=h)
    assert g_old.status_code == 200, g_old.text
    cid = g_old.json()["chat"]["id"]
    m_old = tc.post(f"/api/v1/chats/{cid}/messages", json={"body": "SECRET_ROLLBACK_MSG"}, headers=h)
    assert m_old.status_code == 200, m_old.text
    print(json.dumps({"rollback_chat_id": cid}))
"""
    proc = subprocess.run(
        [
            sys.executable,
            "-c",
            old_script,
            str(OLD_CODE_ROOT),
            str(data_dir),
            keys["ada_full"],
            users["bob"],
            bridge_id,
            lantern_id,
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    assert proc.returncode == 0, f"Old v0.3.0 failed:\nSTDOUT:\n{proc.stdout}\nSTDERR:\n{proc.stderr}"
    rollback_chat_id = json.loads(proc.stdout.strip().splitlines()[-1])["rollback_chat_id"]

    # Step C: open again with NEW code — everything survives and fill() picks up the rollback chat (NOT its message!)
    app2 = create_app(data_dir=data_dir, run_background=False)
    with TestClient(app2) as c2:
        chats_now = {c["id"] for c in c2.get("/api/v1/chats", headers=_auth(keys["ada_read"])).json()["chats"]}
        assert {bridge_id, rollback_chat_id, meta["chats"]["dm_ab"], meta["chats"]["grp"]} <= chats_now
        ch = c2.get("/api/v1/changes", headers=_auth(keys["ada_read"])).json()["changes"]
        assert any(c["object"] == f"chat:{rollback_chat_id}" and c["kind"] == "pingset.chat.created" for c in ch)
        assert "SECRET_ROLLBACK_MSG" not in json.dumps(ch)


# ---------------------------------------------------------------------------
# 3. Messages NEVER appear in changes or alerts
# ---------------------------------------------------------------------------


def test_messages_never_in_changes_or_alerts(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("NOTIFY_URL", "http://127.0.0.1:9")
    monkeypatch.setenv("NOTIFY_KEY", "test-notify-key")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob = _register_people(client, ("Ada", "Bob"))
        ada_full = client.post(
            "/api/v1/keys", json={"name": "Script", "scope": "full"}, headers=_auth(ada["token"])
        ).json()["key"]
        dm = client.post(
            "/api/v1/chats/direct", json={"user_id": bob["user"]["id"]}, headers=_auth(ada["token"])
        ).json()["chat"]
        ag_res = client.post(
            "/api/v1/agents",
            json={"display_name": "Scout", "allow_user_ids": [bob["user"]["id"]]},
            headers=_auth(ada["token"]),
        ).json()
        ag_id, ag_key = ag_res["agent"]["id"], ag_res["key"]
        bot_dm = client.post(
            "/api/v1/chats/direct", json={"user_id": ag_id}, headers=_auth(ada["token"])
        ).json()["chat"]

        before_changes = app.state.db.fetchone("SELECT COUNT(*) AS n FROM changes")["n"]
        before_alerts = app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"]
        assert before_changes >= 3 and before_alerts >= 3

        # Now perform every message operation with unique canary words
        m1 = client.post(
            f"/api/v1/chats/{dm['id']}/messages",
            json={"body": "CANARY_REST_MSG alpha"},
            headers=_auth(ada["token"]),
        ).json()["message"]
        err, mcp_msg = _mcp_call(
            client, ada_full, "send_message", {"chat_id": dm["id"], "body": "CANARY_MCP_MSG beta"}
        )
        assert not err
        client.patch(f"/api/v1/messages/{m1['id']}", json={"body": "CANARY_EDITED_MSG gamma"}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/messages/{m1['id']}/reactions", json={"emoji": "👍"}, headers=_auth(bob["token"]))
        client.post(f"/api/v1/messages/{m1['id']}/pin", json={"pinned": True}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/messages/{m1['id']}/star", json={"starred": True}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/chats/{dm['id']}/read", json={"up_to_message_id": m1["id"]}, headers=_auth(bob["token"]))
        client.delete(f"/api/v1/messages/{m1['id']}?scope=me", headers=_auth(bob["token"]))
        client.delete(f"/api/v1/messages/{m1['id']}?scope=everyone", headers=_auth(ada["token"]))
        client.delete(f"/api/v1/chats/{dm['id']}/messages", headers=_auth(ada["token"]))

        act = client.get("/api/v1/activity", headers=_auth(ada["token"])).json()["items"]
        mcp_act = next(i for i in act if i["action"] == "send_message")
        assert client.post(f"/api/v1/activity/{mcp_act['id']}/undo", headers=_auth(ada["token"])).status_code == 200

        # Bot messages, notes, cards, edits, presses, status
        bm = client.post(
            "/api/v1/bot/messages",
            json={"chat_id": bot_dm["id"], "body": "CANARY_BOT_MSG delta"},
            headers=_auth(ag_key),
        ).json()["message"]
        client.patch(f"/api/v1/bot/messages/{bm['id']}", json={"body": "CANARY_BOT_EDIT eps"}, headers=_auth(ag_key))
        client.post(
            "/api/v1/bot/messages",
            json={"chat_id": bot_dm["id"], "body": "CANARY_BOT_NOTE zeta", "note": True},
            headers=_auth(ag_key),
        )
        card_m = client.post(
            "/api/v1/bot/messages",
            json={
                "chat_id": bot_dm["id"],
                "card": {
                    "title": "CANARY_CARD_TITLE",
                    "text": "CANARY_CARD_BODY",
                    "buttons": [{"id": "ok", "label": "OK"}],
                },
            },
            headers=_auth(ag_key),
        ).json()["message"]
        client.post(f"/api/v1/messages/{card_m['id']}/press", json={"button_id": "ok"}, headers=_auth(ada["token"]))
        client.post(
            "/api/v1/bot/status",
            json={"state": "needs_you", "line": "CANARY_STATUS_LINE", "chat_id": bot_dm["id"]},
            headers=_auth(ag_key),
        )

        after_changes = app.state.db.fetchone("SELECT COUNT(*) AS n FROM changes")["n"]
        after_alerts = app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"]
        assert after_changes == before_changes
        assert after_alerts == before_alerts

        all_ch = json.dumps([dict(r) for r in app.state.db.fetchall("SELECT * FROM changes")])
        all_al = json.dumps([dict(r) for r in app.state.db.fetchall("SELECT * FROM notify_outbox")])
        assert "CANARY_" not in all_ch
        assert "CANARY_" not in all_al


# ---------------------------------------------------------------------------
# 4. Membership visibility window: only chats in, from join, ends at leave
# ---------------------------------------------------------------------------


def test_membership_window_join_leave_and_rejoin(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    _box, set_to, _adv = _make_clock(monkeypatch, "2026-12-10T08:00:00Z")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob, cara, dan = _register_people(client, ("Ada", "Bob", "Cara", "Dan"))

        # T1: Ada creates group "Crew" with Bob
        set_to("2026-12-10T09:00:00Z")
        grp = client.post(
            "/api/v1/chats/group",
            json={"name": "Crew", "member_ids": [bob["user"]["id"]]},
            headers=_auth(ada["token"]),
        ).json()["chat"]
        gid = grp["id"]

        # T2: Ada renames to "Crew v2" (before Cara joins)
        set_to("2026-12-10T10:00:00Z")
        client.patch(f"/api/v1/chats/{gid}", json={"name": "Crew v2"}, headers=_auth(ada["token"]))

        # T3: Ada adds Cara
        set_to("2026-12-10T11:00:00Z")
        client.post(f"/api/v1/chats/{gid}/members", json={"user_ids": [cara["user"]["id"]]}, headers=_auth(ada["token"]))

        # T4: Ada promotes Bob
        set_to("2026-12-10T12:00:00Z")
        client.patch(f"/api/v1/chats/{gid}/members/{bob['user']['id']}", json={"role": "admin"}, headers=_auth(ada["token"]))

        # T5: Bob leaves
        set_to("2026-12-10T13:00:00Z")
        client.post(f"/api/v1/chats/{gid}/leave", headers=_auth(bob["token"]))

        # T6: Ada renames to "Secret After Bob"
        set_to("2026-12-10T14:00:00Z")
        client.patch(f"/api/v1/chats/{gid}", json={"name": "Secret After Bob"}, headers=_auth(ada["token"]))

        # T7: Call after Bob left
        set_to("2026-12-10T15:00:00Z")
        cal = client.post("/api/v1/calls", json={"chat_id": gid, "call_type": "voice"}, headers=_auth(ada["token"])).json()["call"]
        set_to("2026-12-10T15:01:00Z")
        client.post(f"/api/v1/calls/{cal['id']}/join", headers=_auth(cara["token"]))
        set_to("2026-12-10T15:05:00Z")
        client.post(f"/api/v1/calls/{cal['id']}/end", headers=_auth(ada["token"]))

        ada_ch = client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]
        bob_ch = client.get("/api/v1/changes", headers=_auth(bob["token"])).json()["changes"]
        cara_ch = client.get("/api/v1/changes", headers=_auth(cara["token"])).json()["changes"]
        dan_ch = client.get("/api/v1/changes", headers=_auth(dan["token"])).json()["changes"]

        # Dan was never in the group
        assert dan_ch == []

        # Cara joined at T3: never sees chat.created (T1) or "Crew v2" rename (T2)
        cara_kinds = [c["kind"] for c in cara_ch]
        assert "pingset.chat.created" not in cara_kinds
        assert not any(c["title"] == "Crew" or c["summary"] == "Renamed, was Crew" for c in cara_ch)
        assert "pingset.member.added" in cara_kinds
        assert "pingset.member.left" in cara_kinds
        assert "pingset.call.ended" in cara_kinds
        assert any(c["title"] == "Secret After Bob" for c in cara_ch)

        # Bob left at T5: sees T1..T5 including his own member.left, NEVER sees T6 ("Secret After Bob") or T7 (call)
        bob_kinds = [c["kind"] for c in bob_ch]
        assert "pingset.chat.created" in bob_kinds
        assert "pingset.member.left" in bob_kinds
        assert "Secret After Bob" not in json.dumps(bob_ch)
        assert not any(k.startswith("pingset.call.") for k in bob_kinds)

        # Ada sees the full timeline
        assert len(ada_ch) == 9  # created, rename, add cara, promote bob, bob left, rename, call start/answer/end

        # T8: Bob is re-added; T9: renamed again — Bob must STILL never see the gap T6..T7!
        set_to("2026-12-10T16:00:00Z")
        client.post(f"/api/v1/chats/{gid}/members", json={"user_ids": [bob["user"]["id"]]}, headers=_auth(ada["token"]))
        set_to("2026-12-10T17:00:00Z")
        client.patch(f"/api/v1/chats/{gid}", json={"name": "Crew Reborn"}, headers=_auth(ada["token"]))

        bob_after = client.get("/api/v1/changes", headers=_auth(bob["token"])).json()["changes"]
        assert any(c["title"] == "Crew Reborn" for c in bob_after)
        assert not any(c["title"] == "Secret After Bob" and c["kind"] == "pingset.chat.updated" for c in bob_after)
        assert not any(c["kind"].startswith("pingset.call.") for c in bob_after)

        # T10: Ada removes Cara; T11: Ada changes disappearing timer -> Cara sees removal, NOT timer change
        set_to("2026-12-10T18:00:00Z")
        client.delete(f"/api/v1/chats/{gid}/members/{cara['user']['id']}", headers=_auth(ada["token"]))
        set_to("2026-12-10T19:00:00Z")
        client.patch(f"/api/v1/chats/{gid}", json={"disappearing_seconds": 3600}, headers=_auth(ada["token"]))

        cara_after = client.get("/api/v1/changes", headers=_auth(cara["token"])).json()["changes"]
        assert any(c["kind"] == "pingset.member.removed" for c in cara_after)
        assert not any("Disappearing timer" in c["summary"] for c in cara_after)


def test_membership_window_same_timestamp_burst(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    """Even when join/leave/rename happen at the exact same timestamp, join/leave boundaries hold."""
    _box, _set_to, _adv = _make_clock(monkeypatch, "2026-12-11T10:00:00Z")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob, cara = _register_people(client, ("Ada", "Bob", "Cara"))
        gid = client.post(
            "/api/v1/chats/group",
            json={"name": "BurstZero", "member_ids": [bob["user"]["id"]]},
            headers=_auth(ada["token"]),
        ).json()["chat"]["id"]
        client.patch(f"/api/v1/chats/{gid}", json={"name": "BeforeCara"}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/chats/{gid}/members", json={"user_ids": [cara["user"]["id"]]}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/chats/{gid}/leave", headers=_auth(bob["token"]))
        client.patch(f"/api/v1/chats/{gid}", json={"name": "AfterBob"}, headers=_auth(ada["token"]))

        cara_ch = client.get("/api/v1/changes", headers=_auth(cara["token"])).json()["changes"]
        bob_ch = client.get("/api/v1/changes", headers=_auth(bob["token"])).json()["changes"]

        assert not any(c["kind"] == "pingset.chat.created" for c in cara_ch)
        assert not any(c["kind"] == "pingset.chat.updated" and c["title"] == "BeforeCara" for c in cara_ch)
        assert "BurstZero" not in json.dumps(cara_ch)
        assert any(c["kind"] == "pingset.member.added" for c in cara_ch)
        assert any(c["title"] == "AfterBob" for c in cara_ch)

        assert any(c["kind"] == "pingset.member.left" for c in bob_ch)
        assert not any(c["title"] == "AfterBob" for c in bob_ch)


# ---------------------------------------------------------------------------
# 5. Cross-account isolation, agent visibility, key scopes & alerts isolation
# ---------------------------------------------------------------------------


def test_visibility_other_accounts_agents_and_key_scopes(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("NOTIFY_URL", "http://127.0.0.1:9")
    monkeypatch.setenv("NOTIFY_KEY", "test-key")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob, cara = _register_people(client, ("Ada", "Bob", "Cara"))

        # Bob & Cara private DM + call -> invisible to owner Ada AND zero alerts for owner!
        dm_bc = client.post(
            "/api/v1/chats/direct", json={"user_id": cara["user"]["id"]}, headers=_auth(bob["token"])
        ).json()["chat"]
        cal_bc = client.post(
            "/api/v1/calls", json={"chat_id": dm_bc["id"], "call_type": "voice"}, headers=_auth(bob["token"])
        ).json()["call"]
        client.post(f"/api/v1/calls/{cal_bc['id']}/decline", headers=_auth(cara["token"]))

        assert client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"] == []
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0

        # Bob creates his own agent -> invisible to Ada and zero alerts to Ada's Pingdesk
        bob_ag = client.post("/api/v1/agents", json={"display_name": "BobBot"}, headers=_auth(bob["token"])).json()
        assert client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"] == []
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0
        assert any(
            c["object"] == f"agent:{bob_ag['agent']['id']}"
            for c in client.get("/api/v1/changes", headers=_auth(bob["token"])).json()["changes"]
        )

        # Ada creates, edits, rotates key, disables agent "Radar" allowing Bob
        radar = client.post(
            "/api/v1/agents",
            json={"display_name": "Radar", "allow_user_ids": [bob["user"]["id"]]},
            headers=_auth(ada["token"]),
        ).json()
        rid, rkey1 = radar["agent"]["id"], radar["key"]
        client.patch(f"/api/v1/agents/{rid}", json={"display_name": "Radar2"}, headers=_auth(ada["token"]))
        rkey2 = client.post(f"/api/v1/agents/{rid}/key", headers=_auth(ada["token"])).json()["key"]

        # Bot key psb_ is refused on /changes and /mcp
        assert client.get("/api/v1/changes", headers=_auth(rkey2)).status_code == 403
        assert client.post("/mcp/", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"}, headers=_auth(rkey2)).status_code == 401
        assert client.get("/api/v1/changes").status_code == 401

        client.delete(f"/api/v1/agents/{rid}", headers=_auth(ada["token"]))

        ada_ch = client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]
        ada_kinds = {c["kind"] for c in ada_ch}
        assert {
            "pingset.agent.created",
            "pingset.agent.updated",
            "pingset.agent.key_rotated",
            "pingset.agent.disabled",
        } <= ada_kinds
        # Bot keys NEVER appear in changes or alerts
        outbox_text = json.dumps([dict(r) for r in app.state.db.fetchall("SELECT * FROM notify_outbox")])
        assert rkey1 not in json.dumps(ada_ch) and rkey2 not in json.dumps(ada_ch)
        assert rkey1 not in outbox_text and rkey2 not in outbox_text

        # Bob (even though allowed) and Cara never see Ada's agent management rows
        for p in (bob, cara):
            ch = client.get("/api/v1/changes", headers=_auth(p["token"])).json()["changes"]
            assert not any(c["object"] == f"agent:{rid}" for c in ch)

        # Read vs Full API key on /changes and MCP
        ro = client.post("/api/v1/keys", json={"name": "RO", "scope": "read"}, headers=_auth(ada["token"])).json()["key"]
        rw = client.post("/api/v1/keys", json={"name": "RW", "scope": "full"}, headers=_auth(ada["token"])).json()["key"]
        assert client.get("/api/v1/changes", headers=_auth(ro)).status_code == 200
        assert client.get("/api/v1/changes", headers=_auth(rw)).status_code == 200
        assert client.post("/api/v1/chats/group", json={"name": "No"}, headers=_auth(ro)).status_code == 403
        err, got = _mcp_call(client, ro, "changes", {"from": "last 7 days"})
        assert not err and len(got["changes"]) >= 4
        # /mcp (without trailing slash) also works directly with no 307 redirect
        direct = client.post(
            "/mcp",
            json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"},
            headers={
                "Authorization": f"Bearer {ro}",
                "Accept": "application/json, text/event-stream",
                "Content-Type": "application/json",
            },
            follow_redirects=False,
        )
        assert direct.status_code == 200


# ---------------------------------------------------------------------------
# 6. Time ranges on every list/search (REST & MCP), end-of-to, TZ, errors
# ---------------------------------------------------------------------------


def test_time_ranges_all_lists_and_end_of_to_included(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("PINGSET_TZ", "Asia/Kolkata")
    _box, set_to, _adv = _make_clock(monkeypatch, "2026-12-01T10:00:00Z")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob = _register_people(client, ("Ada", "Bob"))
        ada_full = client.post(
            "/api/v1/keys", json={"name": "Bot", "scope": "full"}, headers=_auth(ada["token"])
        ).json()["key"]

        # Create day-1 chat, message, call, agent, invite, block
        set_to("2026-12-01T12:00:00Z")
        g1 = client.post(
            "/api/v1/chats/group", json={"name": "Early Harbor", "member_ids": [bob["user"]["id"]]}, headers=_auth(ada["token"])
        ).json()["chat"]
        m1 = client.post(
            f"/api/v1/chats/{g1['id']}/messages", json={"body": "harbor early"}, headers=_auth(ada["token"])
        ).json()["message"]
        c1 = client.post("/api/v1/calls", json={"chat_id": g1["id"], "call_type": "voice"}, headers=_auth(ada["token"])).json()["call"]
        client.post(f"/api/v1/calls/{c1['id']}/end", headers=_auth(ada["token"]))
        ag1 = client.post("/api/v1/agents", json={"display_name": "EarlyAgent"}, headers=_auth(ada["token"])).json()["agent"]
        client.post("/api/v1/admin/invites", json={"max_uses": 1}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/contacts/{bob['user']['id']}/block", headers=_auth(ada["token"]))

        # Edge timestamp right at the end of 2026-12-01 UTC (23:59:59.500Z) — in Kolkata it's 2026-12-02 05:29:59+05:30!
        # Let's test exact end-of-second in UTC explicitly via ISO with offset, AND end-of-day in Kolkata (18:29:59.500Z = 23:59:59.500+05:30).
        set_to("2026-12-01T18:29:59.500000Z")
        g_edge = client.post(
            "/api/v1/chats/group", json={"name": "Midnight Edge"}, headers=_auth(ada["token"])
        ).json()["chat"]

        # Day-5 records (2026-12-05)
        set_to("2026-12-05T10:00:00Z")
        g2 = client.post(
            "/api/v1/chats/group", json={"name": "Late Harbor", "member_ids": [bob["user"]["id"]]}, headers=_auth(ada["token"])
        ).json()["chat"]
        m2 = client.post(
            f"/api/v1/chats/{g2['id']}/messages", json={"body": "harbor late"}, headers=_auth(ada["token"])
        ).json()["message"]
        c2 = client.post("/api/v1/calls", json={"chat_id": g2["id"], "call_type": "video"}, headers=_auth(ada["token"])).json()["call"]
        client.post(f"/api/v1/calls/{c2['id']}/end", headers=_auth(ada["token"]))
        ag2 = client.post("/api/v1/agents", json={"display_name": "LateAgent"}, headers=_auth(ada["token"])).json()["agent"]

        # Day-10 edit on g1 and m1 so `by=updated` diverges from `by=created`
        set_to("2026-12-10T10:00:00Z")
        client.patch(f"/api/v1/chats/{g1['id']}", json={"description": "Edited day 10"}, headers=_auth(ada["token"]))
        client.patch(f"/api/v1/messages/{m1['id']}", json={"body": "harbor early edited"}, headers=_auth(ada["token"]))
        client.patch(f"/api/v1/agents/{ag1['id']}", json={"about": "Edited"}, headers=_auth(ada["token"]))

        # Verify TZ offset (+05:30) in /api/v1/changes
        ch_all = client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]
        assert all(c["at"].endswith("+05:30") for c in ch_all)

        # End of `to=2026-12-01` (whole day in Asia/Kolkata -> up to 18:29:59.999999Z) includes g_edge!
        day1_chats = client.get("/api/v1/chats?to=2026-12-01", headers=_auth(ada["token"])).json()["chats"]
        assert {c["id"] for c in day1_chats} == {g1["id"], g_edge["id"]}
        # Whole second inclusion for explicit date-time in `to`:
        edge_exact = client.get(
            "/api/v1/chats?from=2026-12-01T18:29:59Z&to=2026-12-01T18:29:59Z",
            headers=_auth(ada["token"]),
        ).json()["chats"]
        assert [c["id"] for c in edge_exact] == [g_edge["id"]]
        # `to=2026-12-01T18:29:58Z` excludes g_edge!
        before_edge = client.get(
            "/api/v1/chats?from=2026-12-01T18:29:58Z&to=2026-12-01T18:29:58Z",
            headers=_auth(ada["token"]),
        ).json()["chats"]
        assert before_edge == []

        # `by=created` vs `by=updated` on chats, messages, agents
        assert [c["id"] for c in client.get("/api/v1/chats?from=2026-12-10&by=created", headers=_auth(ada["token"])).json()["chats"]] == []
        assert [c["id"] for c in client.get("/api/v1/chats?from=2026-12-10&by=updated", headers=_auth(ada["token"])).json()["chats"]] == [g1["id"]]
        assert [m["id"] for m in client.get(f"/api/v1/chats/{g1['id']}/messages?from=2026-12-10&by=created", headers=_auth(ada["token"])).json()["messages"]] == []
        assert [m["id"] for m in client.get(f"/api/v1/chats/{g1['id']}/messages?from=2026-12-10&by=updated", headers=_auth(ada["token"])).json()["messages"]] == [m1["id"]]
        assert [a["id"] for a in client.get("/api/v1/agents?from=2026-12-10&by=created", headers=_auth(ada["token"])).json()["agents"]] == []
        assert [a["id"] for a in client.get("/api/v1/agents?from=2026-12-10&by=updated", headers=_auth(ada["token"])).json()["agents"]] == [ag1["id"]]

        # Calls, search, users, activity, keys, invites, blocked all accept from/to
        assert [c["id"] for c in client.get("/api/v1/calls?from=2026-12-05&to=2026-12-05", headers=_auth(ada["token"])).json()["calls"]] == [c2["id"]]
        sr = client.get("/api/v1/search?q=harbor&from=2026-12-05&to=2026-12-05", headers=_auth(ada["token"])).json()
        assert [m["id"] for m in sr["messages"]] == [m2["id"]]
        assert [c["id"] for c in sr["chats"]] == [g2["id"]]
        assert len(client.get("/api/v1/users?from=2026-12-05&to=2026-12-05", headers=_auth(ada["token"])).json()["users"]) == 1  # ag2
        assert len(client.get("/api/v1/admin/users?from=2026-12-05&to=2026-12-05", headers=_auth(ada["token"])).json()["users"]) == 1
        assert len(client.get("/api/v1/activity?from=2026-12-10", headers=_auth(ada["token"])).json()["items"]) == 1
        assert len(client.get("/api/v1/keys?from=2026-12-05", headers=_auth(ada["token"])).json()["keys"]) == 0
        assert len(client.get("/api/v1/admin/invites?from=2026-12-05", headers=_auth(ada["token"])).json()["invites"]) == 0
        assert len(client.get("/api/v1/contacts/blocked?to=2026-12-02", headers=_auth(ada["token"])).json()["users"]) == 1
        assert len(client.get("/api/v1/contacts/blocked?from=2026-12-05", headers=_auth(ada["token"])).json()["users"]) == 0

        # MCP list/search tools with from/to/by
        err, mcp_chats = _mcp_call(client, ada_full, "list_chats", {"from": "2026-12-10", "by": "updated"})
        assert not err and [c["id"] for c in mcp_chats["chats"]] == [g1["id"]]
        err, mcp_msgs = _mcp_call(client, ada_full, "read_messages", {"chat_id": g1["id"], "from": "2026-12-10", "by": "updated"})
        assert not err and [m["id"] for m in mcp_msgs["messages"]] == [m1["id"]]
        err, mcp_srch = _mcp_call(client, ada_full, "search_messages", {"query": "harbor", "from": "2026-12-05", "to": "2026-12-05"})
        assert not err and [m["id"] for m in mcp_srch["messages"]] == [m2["id"]]
        err, mcp_calls = _mcp_call(client, ada_full, "list_calls", {"from": "2026-12-05", "to": "2026-12-05"})
        assert not err and [c["id"] for c in mcp_calls["calls"]] == [c2["id"]]
        err, mcp_contacts = _mcp_call(client, ada_full, "list_contacts", {"from": "2026-12-05", "to": "2026-12-05"})
        assert not err and [u["id"] for u in mcp_contacts["users"]] == [ag2["id"]]
        err, mcp_act = _mcp_call(client, ada_full, "get_activity_log", {"from": "2026-12-10"})
        assert not err and len(mcp_act["items"]) == 1

        # Bad time, bad `by`, bad cursor -> 400 over REST and isError over MCP
        bad = client.get("/api/v1/changes?from=someday+maybe", headers=_auth(ada["token"]))
        assert bad.status_code == 400 and "last 7 days" in bad.json()["detail"]
        assert client.get("/api/v1/chats?by=bogus", headers=_auth(ada["token"])).status_code == 400
        assert client.get("/api/v1/changes?cursor=999999", headers=_auth(ada["token"])).status_code == 400
        err, txt = _mcp_call(client, ada_full, "changes", {"from": "someday maybe"})
        assert err and "last 7 days" in txt


# ---------------------------------------------------------------------------
# 7. Filters, cursor paging, and no-op silence
# ---------------------------------------------------------------------------


def test_filters_cursor_paging_and_no_op_silence(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    _box, _set_to, advance = _make_clock(monkeypatch, "2026-12-12T10:00:00Z")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob = _register_people(client, ("Ada", "Bob"))
        rw_key = client.post(
            "/api/v1/keys", json={"name": "OpsBot", "scope": "full"}, headers=_auth(ada["token"])
        ).json()["key"]

        # Create 5 changes via session & API key
        g = client.post(
            "/api/v1/chats/group", json={"name": "Alpha", "member_ids": [bob["user"]["id"]]}, headers=_auth(ada["token"])
        ).json()["chat"]
        advance(10)
        client.patch(f"/api/v1/chats/{g['id']}", json={"name": "Alpha2"}, headers=_auth(rw_key))
        advance(10)
        cal = client.post("/api/v1/calls", json={"chat_id": g["id"], "call_type": "voice"}, headers=_auth(ada["token"])).json()["call"]
        advance(10)
        client.post(f"/api/v1/calls/{cal['id']}/end", headers=_auth(rw_key))
        advance(10)
        # A new agent comes with a key, and a key can't make keys
        assert client.post("/api/v1/agents", json={"display_name": "Pilot"}, headers=_auth(rw_key)).status_code == 403
        ag = client.post("/api/v1/agents", json={"display_name": "Pilot"}, headers=_auth(ada["token"])).json()["agent"]

        # No-op edits/calls/DMs must NOT add changes
        count_before = len(client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"])
        assert count_before == 5
        client.patch(f"/api/v1/chats/{g['id']}", json={"name": "Alpha2"}, headers=_auth(ada["token"]))
        client.patch(f"/api/v1/chats/{g['id']}/members/{bob['user']['id']}", json={"role": "member"}, headers=_auth(ada["token"]))
        client.patch(f"/api/v1/agents/{ag['id']}", json={"display_name": "Pilot"}, headers=_auth(ada["token"]))
        client.post(f"/api/v1/calls/{cal['id']}/end", headers=_auth(ada["token"]))
        client.post(f"/api/v1/calls/{cal['id']}/decline", headers=_auth(ada["token"]))
        dm1 = client.post("/api/v1/chats/direct", json={"user_id": bob["user"]["id"]}, headers=_auth(ada["token"])).json()["chat"]
        dm2 = client.post("/api/v1/chats/direct", json={"user_id": bob["user"]["id"]}, headers=_auth(ada["token"])).json()["chat"]
        assert dm1["id"] == dm2["id"]
        assert len(client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]) == 6  # only dm1 created

        # Kinds filter (with and without app prefix, comma-separated)
        calls_only = client.get("/api/v1/changes?kinds=call", headers=_auth(ada["token"])).json()["changes"]
        assert {c["kind"] for c in calls_only} == {"pingset.call.started", "pingset.call.missed"}
        multi = client.get("/api/v1/changes?kinds=pingset.agent,call.missed", headers=_auth(ada["token"])).json()["changes"]
        assert {c["kind"] for c in multi} == {"pingset.agent.created", "pingset.call.missed"}

        # Actor filter (type and name)
        by_agent = client.get("/api/v1/changes?actor=agent", headers=_auth(ada["token"])).json()["changes"]
        assert len(by_agent) == 2 and all(c["actor"]["name"] == "OpsBot" for c in by_agent)
        by_name = client.get("/api/v1/changes?actor=OpsBot", headers=_auth(ada["token"])).json()["changes"]
        assert [c["id"] for c in by_name] == [c["id"] for c in by_agent]

        # Cursor pagination (limit=2 -> 3 pages, no duplicates or missing rows)
        seen_ids: list[int] = []
        cursor: str | None = None
        pages = 0
        while True:
            url = "/api/v1/changes?limit=2" + (f"&cursor={cursor}" if cursor else "")
            page = client.get(url, headers=_auth(ada["token"])).json()
            seen_ids.extend(c["id"] for c in page["changes"])
            cursor = page["next_cursor"]
            pages += 1
            if cursor is None:
                break
        assert pages == 3 and len(seen_ids) == 6 and len(set(seen_ids)) == 6


# ---------------------------------------------------------------------------
# 8. 30-day tombstones and clock 45 days ahead
# ---------------------------------------------------------------------------


def test_tombstones_30_days_and_45_days_ahead(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    _box, set_to, advance = _make_clock(monkeypatch, "2026-12-01T10:00:00Z")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob, cara = _register_people(client, ("Ada", "Bob", "Cara"))
        gid = client.post(
            "/api/v1/chats/group",
            json={"name": "Voyage", "member_ids": [bob["user"]["id"], cara["user"]["id"]]},
            headers=_auth(ada["token"]),
        ).json()["chat"]["id"]
        ag = client.post("/api/v1/agents", json={"display_name": "TempBot"}, headers=_auth(ada["token"])).json()["agent"]

        advance(60)
        client.delete(f"/api/v1/chats/{gid}/members/{bob['user']['id']}", headers=_auth(ada["token"]))
        client.post(f"/api/v1/chats/{gid}/leave", headers=_auth(cara["token"]))
        client.delete(f"/api/v1/agents/{ag['id']}", headers=_auth(ada["token"]))

        tomb_kinds = {"pingset.member.removed", "pingset.member.left", "pingset.agent.disabled"}

        # Day 29: tombstones are still visible
        advance(29 * 86400)
        ch_29 = client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]
        assert tomb_kinds <= {c["kind"] for c in ch_29}

        # Day 31: tombstones drop out of `changes` even before prune(), while created rows remain
        advance(2 * 86400)
        ch_31 = client.get("/api/v1/changes", headers=_auth(ada["token"])).json()["changes"]
        assert tomb_kinds.isdisjoint({c["kind"] for c in ch_31})
        assert {"pingset.chat.created", "pingset.agent.created"} <= {c["kind"] for c in ch_31}

        # prune() physically deletes the 3 expired tombstone rows
        pruned = app.state.service.changes.prune()
        assert pruned == 3

        # Day 45 ahead: ranges & new events still work cleanly
        advance(14 * 86400)
        assert client.get("/api/v1/changes?from=last+7+days", headers=_auth(ada["token"])).json()["changes"] == []
        client.post("/api/v1/chats/group", json={"name": "Day45"}, headers=_auth(ada["token"]))
        today_ch = client.get("/api/v1/changes?from=today", headers=_auth(ada["token"])).json()["changes"]
        assert len(today_ch) == 1 and today_ch[0]["title"] == "Day45"


# ---------------------------------------------------------------------------
# 9. Alerts off without env, atomic tx rollback, `db.after` deferral, delivery
# ---------------------------------------------------------------------------


def test_no_alerts_without_env(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.delenv("NOTIFY_URL", raising=False)
    monkeypatch.delenv("NOTIFY_KEY", raising=False)
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob = _register_people(client, ("Ada", "Bob"))
        assert not app.state.service.notifier.enabled
        client.post("/api/v1/chats/group", json={"name": "Quiet", "member_ids": [bob["user"]["id"]]}, headers=_auth(ada["token"]))
        client.post("/api/v1/agents", json={"display_name": "QuietBot"}, headers=_auth(ada["token"]))
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0


def test_alerts_atomic_rollback_and_after_deferral(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setenv("NOTIFY_URL", "http://127.0.0.1:9")
    monkeypatch.setenv("NOTIFY_KEY", "secret-notify-key")
    app = create_app(data_dir=tmp_path / "data", run_background=False)
    with TestClient(app) as client:
        ada, bob = _register_people(client, ("Ada", "Bob"))
        woken: list[int] = []
        monkeypatch.setattr(app.state.service.notifier, "wake", lambda: woken.append(1))

        # 1. Trigger on notify_outbox aborts agent creation -> users, agents, activity_log, changes all roll back!
        app.state.db.execute(
            "CREATE TRIGGER fail_outbox BEFORE INSERT ON notify_outbox "
            "BEGIN SELECT RAISE(ABORT, 'outbox boom'); END;"
        )
        with pytest.raises(sqlite3.IntegrityError):
            client.post("/api/v1/agents", json={"display_name": "GhostBot"}, headers=_auth(ada["token"]))
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM agents")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM changes")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM activity_log")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0
        assert woken == []
        app.state.db.execute("DROP TRIGGER fail_outbox")

        # 2. Trigger on UPDATE chat_spans fires AFTER changes.record() queued db.after(notifier.wake):
        #    proves the transaction rolls back AND notifier.wake is NEVER called before commit!
        app.state.db.execute(
            "CREATE TRIGGER fail_span_upd BEFORE UPDATE ON chat_spans "
            "BEGIN SELECT RAISE(ABORT, 'span boom'); END;"
        )
        with pytest.raises(sqlite3.IntegrityError):
            client.post(
                "/api/v1/chats/group",
                json={"name": "GhostGroup", "member_ids": [bob["user"]["id"]]},
                headers=_auth(ada["token"]),
            )
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM chats")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM chat_spans")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM changes")["n"] == 0
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0
        assert woken == []
        app.state.db.execute("DROP TRIGGER fail_span_upd")

        # 3. Normal commit enqueues info alert, calls wake() after commit, and flushes cleanly
        r = client.post(
            "/api/v1/chats/group",
            json={"name": "RealGroup", "member_ids": [bob["user"]["id"]]},
            headers=_auth(ada["token"]),
        )
        assert r.status_code == 200
        assert len(woken) == 1
        rows = app.state.db.fetchall("SELECT payload FROM notify_outbox")
        assert len(rows) == 1
        payload = json.loads(rows[0]["payload"])
        assert payload["app"] == "pingset"
        assert payload["kind"] == "pingset.chat.created"
        assert payload["needs"] == "info"
        assert payload["fetch"] == {"tool": "list_chats", "args": {}}

        sent_batches: list[dict[str, Any]] = []

        def fake_post(body: dict[str, Any]):
            sent_batches.append(body)
            return 200, {"accepted": [{"key": a["key"]} for a in body["alerts"]], "rejected": []}, None, ""

        monkeypatch.setattr(app.state.service.notifier, "_post", fake_post)
        res = app.state.service.notifier.flush_once()
        assert res == {"sent": 1, "rejected": 0, "retry": 0}
        assert len(sent_batches) == 1
        assert app.state.db.fetchone("SELECT COUNT(*) AS n FROM notify_outbox")["n"] == 0
