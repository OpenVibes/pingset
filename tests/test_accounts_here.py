"""What only Pingset has: who reaches whom in chats and calls, its keys and agents, and its old database."""

from __future__ import annotations

import io
import json
import shutil
import threading
import time
from contextlib import contextmanager
from pathlib import Path

import pytest
from accounts_setup import HEADER, make, newcomers_get_all
from fastapi.testclient import TestClient
from PIL import Image
from starlette.websockets import WebSocketDisconnect

from pingset.app import create_app
from pingset.cli import main as command

OLD_DB = Path(__file__).parent / "data" / "pingset-0.3.0.db"
OLD_KEYS = json.loads((Path(__file__).parent / "data" / "pingset-0.3.0-answers.json").read_text())["meta"]["keys"]
V = "/api/v1"


class Person:
    """One signed-in person, by Bearer token like the installed apps."""

    def __init__(self, client: TestClient, name: str, **more) -> None:
        r = client.post(f"{V}/auth/register", json={"email": f"{name.lower()}@example.com", "password": "password-123", "display_name": name, **more})
        assert r.status_code == 200, r.text
        client.cookies.clear()
        self.client, self.token, self.id = client, r.json()["token"], r.json()["user"]["id"]

    def __call__(self, method: str, path: str, body=None, key: str = "", **more):
        return self.client.request(method, V + path, json=body, headers={"Authorization": f"Bearer {key or self.token}"}, **more)

    def chat_with(self, other: "Person") -> str:
        r = self("POST", "/chats/direct", {"user_id": other.id})
        assert r.status_code == 200, r.text
        return r.json()["chat"]["id"]

    def says(self, chat: str, body: str = "hello", **more) -> int:
        return self("POST", f"/chats/{chat}/messages", {"body": body, **more}).status_code

    def ws(self):
        return self.client.websocket_connect(f"{V}/ws?token={self.token}")

    def file(self, chat: str = "") -> dict:
        buf = io.BytesIO()
        Image.new("RGB", (4, 4)).save(buf, "PNG")
        r = self.client.post(f"{V}/media", files={"file": ("a.png", buf.getvalue(), "image/png")}, data={"chat_id": chat} if chat else {}, headers={"Authorization": f"Bearer {self.token}"})
        assert r.status_code == 200, r.text
        return r.json()["media"]


@pytest.fixture()
def client(tmp_path):
    with TestClient(make(tmp_path, "")) as c:
        yield c


@pytest.fixture()
def owner(client):
    return Person(client, "Sam")


def set_rights(owner: Person, who: Person, **change) -> None:
    r = owner.client.patch(f"{V}/users/{who.id}", json=change, headers={"Authorization": f"Bearer {owner.token}", HEADER: "1"})
    assert r.status_code == 200, r.text


def names(r) -> set[str]:
    assert r.status_code == 200, r.text
    return {u["display_name"] for u in r.json()["users"]}


def until(ws, kind: str) -> dict:
    for _ in range(20):
        got = ws.receive_json()
        if got["type"] == kind:
            return got
    raise AssertionError(f"no {kind}")


def until_closed(ws) -> int:
    with pytest.raises(WebSocketDisconnect) as e:
        for _ in range(20):
            ws.receive_json()
    return e.value.code


# ---------------------------------------------------------------- newcomers see only themselves


def test_a_newcomer_finds_nobody_and_writes_to_nobody_first(client, owner):
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    assert names(mira("GET", "/contacts")) <= {"Mira"}
    assert names(mira("GET", "/users")) <= {"Mira"}                         # the address the installed apps ask
    there, nobody = mira("POST", "/chats/direct", {"user_id": noor.id}), mira("POST", "/chats/direct", {"user_id": "usr_nobody"})
    assert there.status_code == nobody.status_code == 403 and there.json() == nobody.json()     # doesn't tell who exists
    assert mira("POST", f"/contacts/{noor.id}/block").status_code == 404
    assert names(owner("GET", "/contacts")) >= {"Mira", "Noor"}


def test_writing_back_is_fine_once_somebody_wrote(client, owner):
    mira = Person(client, "Mira")
    chat = owner.chat_with(mira)
    assert mira.says(chat) == 403                                           # an empty chat isn't a message
    assert mira("POST", "/calls", {"chat_id": chat}).status_code == 403
    assert owner.says(chat) == 200
    assert mira.says(chat, "hi") == 200
    assert mira("POST", "/calls", {"chat_id": chat}).status_code == 200
    assert "Sam" in names(mira("GET", "/contacts"))


def test_a_group_shows_its_members_but_not_their_addresses(client, owner):
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    group = owner("POST", "/chats/group", {"name": "Trip", "member_ids": [mira.id, noor.id]}).json()["chat"]["id"]
    assert mira.says(group) == 200
    seen = {m["user_id"]: m["email"] for m in mira("GET", f"/chats/{group}").json()["chat"]["members"]}
    assert seen[noor.id] == "" and seen[mira.id] == "mira@example.com"
    assert {m["email"] for m in owner("GET", f"/chats/{group}").json()["chat"]["members"]} >= {"noor@example.com", "mira@example.com"}
    assert mira("POST", "/chats/direct", {"user_id": noor.id}).status_code == 403


def test_two_people_and_their_data(client, owner):
    newcomers_get_all(client, owner.token)
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    chat = owner.chat_with(mira)
    picture = mira.file(chat)
    assert mira.says(chat, "between us", kind="image", media_id=picture["id"]) == 200
    message = owner("GET", f"/chats/{chat}/messages").json()["messages"][-1]["id"]
    for method, path, body in (("GET", f"/chats/{chat}", None), ("GET", f"/chats/{chat}/messages", None), ("POST", f"/chats/{chat}/messages", {"body": "x"}),
                               ("PATCH", f"/messages/{message}", {"body": "x"}), ("DELETE", f"/messages/{message}", None), ("POST", f"/messages/{message}/star", {"starred": True}),
                               ("POST", "/calls", {"chat_id": chat}), ("DELETE", f"/media/{picture['id']}", None), ("PATCH", "/auth/me", {"avatar_media_id": picture["id"]}),
                               ("POST", f"/chats/{chat}/summarize", None)):
        assert noor(method, path, body).status_code in (403, 404), (method, path)
    mine = noor.chat_with(owner)
    assert noor.says(mine, kind="image", media_id=picture["id"]) in (403, 404)      # knowing an id isn't having the file
    assert noor("GET", "/search?q=between").json()["messages"] == []
    assert noor("GET", "/storage").json()["total_bytes"] == 0
    assert noor("GET", "/keys").json()["keys"] == [] and all(i["actor"] != "Mira" for i in noor("GET", "/activity").json()["items"])


def test_presence_only_reaches_who_shares_a_chat_or_finds_people(client, owner):
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    with owner.ws() as sees, mira.ws() as blind:
        until(sees, "presence")                                             # Mira came
        with noor.ws():
            assert until(sees, "presence")["user_id"] == noor.id
            blind.send_json({"type": "ping"})
            assert blind.receive_json() == {"type": "pong"}                 # and nothing before it


# ---------------------------------------------------------------- switched off


def test_the_live_connection_and_the_call_end_with_the_account(client, owner):
    mira = Person(client, "Mira")
    chat = owner.chat_with(mira)
    owner.says(chat)
    call = owner("POST", "/calls", {"chat_id": chat}).json()["call"]["id"]
    assert mira("POST", f"/calls/{call}/join").status_code == 200
    with owner.ws() as other, mira.ws() as ws:
        set_rights(owner, mira, status="blocked")
        assert until_closed(ws) in (4401, 4403)
        got = until(other, "call.update")["call"]
        assert got["id"] == call and got["status"] == "ended"
    with pytest.raises(WebSocketDisconnect), mira.ws() as ws:
        ws.receive_json()
    assert mira("POST", f"/calls/{call}/join").status_code == 401


def test_a_call_stops_ringing_at_somebody_who_is_switched_off(client, owner):
    mira = Person(client, "Mira")
    chat = owner.chat_with(mira)
    with owner.ws() as ws:
        call = owner("POST", "/calls", {"chat_id": chat}).json()["call"]["id"]
        set_rights(owner, mira, status="blocked")
        for _ in range(5):
            got = until(ws, "call.update")["call"]
            if got["status"] != "ringing":
                break
    assert got["id"] == call and got["status"] == "missed"


def test_a_group_call_goes_on_without_whoever_lost_chats(client, owner):
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    group = owner("POST", "/chats/group", {"name": "Trip", "member_ids": [mira.id, noor.id]}).json()["chat"]["id"]
    call = owner("POST", "/calls", {"chat_id": group}).json()["call"]["id"]
    for p in (mira, noor):
        assert p("POST", f"/calls/{call}/join").status_code == 200
    with noor.ws() as ws:
        set_rights(owner, mira, features=[])
        got = until(ws, "call.update")["call"]
    assert got["status"] == "active" and mira.id not in json.dumps(got["participants"]) and noor.id in json.dumps(got["participants"])
    assert mira("GET", "/chats").status_code == 403


def test_links_to_files_stop_with_the_account_they_were_made_for(client, owner):
    mira = Person(client, "Mira")
    chat = owner.chat_with(mira)
    owner.says(chat, kind="image", media_id=owner.file(chat)["id"])
    link = mira("GET", f"/chats/{chat}/messages").json()["messages"][-1]["media"]["url"]
    assert client.get(link).status_code == 200
    assert client.get(link.split("?")[0]).status_code == 422                # without the signature, as ever
    set_rights(owner, mira, features=[])
    assert client.get(link).status_code == 403
    set_rights(owner, mira, features=["chat"], status="blocked")
    assert client.get(link).status_code == 403


def test_an_agent_stops_with_its_owners_right(client, owner):
    newcomers_get_all(client, owner.token)
    mira = Person(client, "Mira")
    made = mira("POST", "/agents", {"display_name": "Helper"}).json()
    key = mira("POST", "/keys", {"name": "Script", "scope": "full"}).json()["key"]
    bot, full = (lambda m, p, b=None: mira(m, p, b, key=made["key"])), (lambda m, p, b=None: mira(m, p, b, key=key))
    assert bot("GET", "/bot/updates").status_code == 200 and full("GET", "/chats").status_code == 200

    waiting: list = []                                                      # a request that was already waiting for news
    t = threading.Thread(target=lambda: waiting.append(bot("GET", "/bot/updates?wait=3")))
    t.start()
    time.sleep(0.4)
    set_rights(owner, mira, features=["chat", "people"])
    chat = mira.chat_with(owner)
    assert mira.says(chat) == 200                                           # the person goes on
    t.join(10)
    assert waiting[0].status_code == 403 or waiting[0].json()["updates"] == []
    assert bot("GET", "/bot/updates").status_code == 403 and full("GET", "/chats").status_code == 403
    asked = client.post("/mcp/", json={"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": "list_chats", "arguments": {}}},
                        headers={"Authorization": f"Bearer {key}", "Accept": "application/json, text/event-stream"})
    assert asked.status_code == 403 or asked.json()["result"]["isError"], asked.text
    set_rights(owner, mira, features=["chat", "agents"], status="blocked")
    assert bot("GET", "/bot/updates").status_code == 401 and full("GET", "/chats").status_code == 401


def test_keys_open_no_keys_and_no_account(client, owner):
    key = owner("POST", "/keys", {"name": "Script", "scope": "full"}).json()["key"]
    agent = owner("POST", "/agents", {"display_name": "Helper"}).json()["agent"]["id"]
    for method, path, body in (("POST", "/keys", {"name": "more"}), ("POST", "/agents", {"display_name": "x"}), ("POST", f"/agents/{agent}/key", None), ("DELETE", f"/agents/{agent}", None),
                               ("POST", "/auth/password", {"current_password": "password-123", "new_password": "password-456"}), ("POST", "/auth/logout-all", None), ("DELETE", "/auth/sso", None)):
        assert owner(method, path, body, key=key).status_code == 403, path
    assert owner("GET", "/auth/me").status_code == 200


# ---------------------------------------------------------------- getting in


def test_an_invitation_opens_a_closed_registration_and_gives_no_more_rights(client, owner):
    assert owner("PATCH", "/admin/settings", {"open_registration": False}).json()["open_registration"] is False
    body = {"email": "mira@example.com", "password": "password-123", "display_name": "Mira"}
    assert client.post(f"{V}/auth/register", json=body).status_code == 403
    code = owner("POST", "/admin/invites", {"max_uses": 1}).json()["code"]
    mira = Person(client, "Mira", invite_code=code)
    me = mira("GET", "/auth/me").json()["user"]
    assert me["features"] == ["chat"] and me["admin"] is False and me["status"] == "available"
    assert client.post(f"{V}/auth/register", json=body | {"email": "noor@example.com", "invite_code": code}).status_code == 403


def test_somebody_who_waits_gets_nothing_and_is_not_found(client, owner):
    r = client.put(f"{V}/signup", json={"approve": True}, headers={"Authorization": f"Bearer {owner.token}", HEADER: "1"})
    assert r.status_code == 200
    code = owner("POST", "/admin/invites", {"max_uses": 1}).json()["code"]
    mira, noor = Person(client, "Mira"), Person(client, "Noor", invite_code=code)
    assert mira("GET", "/auth/me").json()["user"]["status"] == "waiting" and mira("GET", "/chats").status_code == 403
    assert noor("GET", "/chats").status_code == 200                         # an admin let Noor in by the invitation
    assert "Mira" not in names(owner("GET", "/contacts"))
    set_rights(owner, mira, status="active")
    assert mira("GET", "/chats").status_code == 200 and "Mira" in names(owner("GET", "/contacts"))


@pytest.mark.parametrize("name,value,is_open", [("PINGSET_REGISTRATION", "closed", False), ("PINGSET_OPEN_REGISTRATION", "false", False),
                                                ("PINGSET_OPEN_REGISTRATION", "", True), ("PINGSET_REGISTRATION", "open", True)])
def test_the_registration_settings(tmp_path, monkeypatch, name, value, is_open):
    monkeypatch.setenv(name, value)
    with TestClient(create_app(tmp_path / "data", run_background=False)) as c:
        assert c.get(f"{V}/auth/status").json()["registration_open"] is is_open
        owner = Person(c, "Sam")                                            # the first account always gets in
        r = c.post(f"{V}/auth/register", json={"email": "mira@example.com", "password": "password-123"})
        assert (r.status_code == 200) is is_open
        if name == "PINGSET_REGISTRATION" and not is_open:                  # the switch in the app doesn't open it
            assert owner("PATCH", "/admin/settings", {"open_registration": True}).status_code == 200
            assert c.get(f"{V}/auth/status").json()["registration_open"] is False


def test_a_strange_page_cannot_use_the_cookie(client, owner):
    client.post(f"{V}/auth/login", json={"email": "sam@example.com", "password": "password-123"})
    assert client.get(f"{V}/chats").status_code == 200
    body = {"name": "Trip", "member_ids": []}
    assert client.post(f"{V}/chats/group", json=body).status_code == 403
    assert client.post(f"{V}/chats/group", json=body, headers={HEADER: "1"}).status_code == 200
    with client.websocket_connect(f"{V}/ws") as ws:
        ws.send_json({"type": "ping"})
        assert ws.receive_json() == {"type": "pong"}
    with pytest.raises(WebSocketDisconnect), client.websocket_connect(f"{V}/ws", headers={"Origin": "http://evil.example.com"}) as ws:
        ws.receive_json()


def test_the_line_a_person_shows_is_not_the_state_of_the_account(client, owner):
    assert owner("PATCH", "/auth/me", {"status": "busy"}).json()["user"]["status"] == "busy"
    assert owner("GET", "/auth/me").json()["user"]["status"] == "busy"
    people = client.get(f"{V}/users", headers={"Authorization": f"Bearer {owner.token}", HEADER: "1"}).json()["users"]
    assert people[0]["status"] == "active"
    assert owner("GET", "/users").json()["users"][0]["status"] == "busy"    # the installed apps' list


# ---------------------------------------------------------------- an account goes


def test_removing_an_account_leaves_the_chats_of_the_others(client, owner, tmp_path):
    newcomers_get_all(client, owner.token)
    mira, noor = Person(client, "Mira"), Person(client, "Noor")
    chat = mira.chat_with(owner)
    mira.says(chat, "remember this")
    mira.says(chat, kind="image", media_id=mira.file(chat)["id"])
    group = mira("POST", "/chats/group", {"name": "Trip", "member_ids": [owner.id, noor.id]}).json()["chat"]["id"]
    agent = mira("POST", "/agents", {"display_name": "Helper", "allow_user_ids": [noor.id]}).json()
    files = lambda: [f for f in (tmp_path / "data" / "media").rglob("*") if f.is_file()]  # noqa: E731
    assert len(files()) >= 1
    r = client.delete(f"{V}/users/{mira.id}", headers={"Authorization": f"Bearer {owner.token}", HEADER: "1"})
    assert r.status_code == 200, r.text
    assert files() == []
    assert mira("GET", "/auth/me").status_code == 401 and mira("GET", "/bot/updates", key=agent["key"]).status_code == 401
    left = {c["id"]: c for c in owner("GET", "/chats").json()["chats"]}
    assert left[chat]["name"] == "Mira"
    assert "remember this" in [m["body"] for m in owner("GET", f"/chats/{chat}/messages").json()["messages"]]
    assert "admin" in {m["role"] for m in left[group]["members"]}           # somebody still looks after the group
    assert noor("GET", "/agents").json()["agents"] == []
    Person(client, "Mira")                                                  # the address is free again


# ---------------------------------------------------------------- the database of the version before


@contextmanager
def old_server(tmp_path):
    with TestClient(create_app(tmp_path / "data", run_background=False)) as c:
        yield c


def test_an_old_database_opens_twice_and_keeps_everybody_as_they_were(tmp_path):
    (tmp_path / "data").mkdir()
    shutil.copyfile(OLD_DB, tmp_path / "data" / "pingset.db")
    answers = []
    for _ in range(2):
        with old_server(tmp_path) as c:
            got = {}
            for who in ("ada_read", "bob_read", "cara_read"):
                h = {"Authorization": f"Bearer {OLD_KEYS[who]}"}
                me = c.get(f"{V}/auth/me", headers=h).json()["user"]
                assert me["features"] == ["chat", "people", "groups", "agents", "summaries"]
                assert (me["role"], me["admin"]) == (("owner", True) if who == "ada_read" else ("member", False))
                assert me["status"] not in ("active", "blocked", "waiting")
                assert c.get(f"{V}/admin/users", headers=h).status_code == (200 if me["admin"] else 403)
                got[who] = [me["id"], [x["id"] for x in c.get(f"{V}/chats", headers=h).json()["chats"]], len(c.get(f"{V}/users", headers=h).json()["users"])]
            answers.append(got)
    assert answers[0] == answers[1] and all(chats for _, chats, _ in answers[0].values())


def test_the_command_on_the_server(tmp_path, monkeypatch, capsys):
    (tmp_path / "data").mkdir()
    shutil.copyfile(OLD_DB, tmp_path / "data" / "pingset.db")
    monkeypatch.setenv("PINGSET_DATA", str(tmp_path / "data"))
    assert command(["admin", "list"]) == 0 and "ada@example.com" in capsys.readouterr().out
    assert command(["admin", "allow", "bob@example.com", "chat"]) == 0
    assert command(["admin", "block", "ada@example.com"]) == 1              # the owner stays
    capsys.readouterr()
    assert command(["admin", "password", "cara@example.com"]) == 0
    new = capsys.readouterr().out.split("com: ")[1].split("\n")[0]
    with old_server(tmp_path) as c:
        assert c.get(f"{V}/auth/me", headers={"Authorization": f"Bearer {OLD_KEYS['bob_read']}"}).status_code == 403      # a key without `agents`
        assert c.post(f"{V}/auth/login", json={"email": "cara@example.com", "password": new}).status_code == 200
