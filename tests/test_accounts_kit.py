"""The rules every app keeps about accounts. Accounts kit 1: the same file in every app; `accounts_setup.py` next to it says how this app works.

accounts_setup.py has:
    HEADER    the app's own header for writes with a cookie, for example "X-Hourloft"
    make(tmp_path, sso_url)   the app on a data folder (the same folder again means a restart), single sign-on set to that address
    PROBES    {feature id: [(method, path, JSON body or None), ...]}   requests the server must refuse without that feature
    TOOLS     {feature id: [(MCP tool, arguments), ...]}               tools it must refuse without that feature ({} without MCP)
    KEY       the JSON body of POST /api/v1/keys for a key that may do everything, or None if the app has no keys
    SCHEME    the address scheme of its phone or computer app, if it has one (its application id)
    RULES     the app's own table from access.py
    PUBLIC    every address outside /api/ and /mcp, as gate.outside() names them: the gate never looks at these, so each must be
              harmless (pages, icons) or check the person and the right feature itself. Say which in a comment.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
import resource
from importlib import import_module

import pytest
from fastapi.testclient import TestClient

import accounts_setup as setup
from sso_fake import FakeSso

# every test here starts the app on a folder of its own, and a container allows only 1024 open files at first
_soft, _hard = resource.getrlimit(resource.RLIMIT_NOFILE)
if 0 <= _soft < 8192:
    resource.setrlimit(resource.RLIMIT_NOFILE, (8192 if _hard < 0 else min(8192, _hard), _hard))

PW = "correct-horse-battery"
A = "/api/v1"


@pytest.fixture(scope="module")
def sso():
    with FakeSso() as s:
        yield s


@pytest.fixture()
def server(tmp_path, sso):
    """Makes the app; a second call starts it again on the same data."""
    opened = []

    def start():
        c = TestClient(setup.make(tmp_path, sso.url), follow_redirects=False)
        c.__enter__()
        opened.append(c)
        return c.app

    yield start
    for c in reversed(opened):
        c.__exit__(None, None, None)


@pytest.fixture()
def app(server):
    return server()


def browser(app):
    return TestClient(app, headers={setup.HEADER: "1"}, follow_redirects=False)


def sign_up(app, email, pw=PW):
    c = browser(app)
    r = c.post(f"{A}/auth/register", json={"email": email, "password": pw, "name": email.split("@")[0]})
    assert r.status_code in (200, 201), r.text
    return c


def me(c):
    r = c.get(f"{A}/auth/me")
    assert r.status_code == 200, r.text
    return r.json()["user"]


def allow(owner, c, features):
    r = owner.patch(f"{A}/users/{me(c)['id']}", json={"features": list(features)})
    assert r.status_code == 200, r.text


def ids(owner):
    return [f["id"] for f in owner.get(f"{A}/users").json()["features"]]


def go(sso, c, person, **q):
    """One click on the button, and back."""
    r = c.get(f"{A}/auth/sso/start", params=q)
    assert r.status_code == 302, r.text
    return c.get(sso.come_back(r.headers["location"], person))


def person(name, **over):
    return {"sub": f"sub-{name}", "email": f"{name}@example.com", "name": name.title()} | over


# ---------------------------------------------------------------------- who is admin

def test_the_first_account_is_the_admin_and_later_ones_are_not(app):
    s = browser(app).get(f"{A}/auth/state").json()
    assert s["needs_owner"] is True and s["registration_open"] is True
    owner, second = sign_up(app, "owner@example.com"), sign_up(app, "second@example.com")
    assert me(owner)["admin"] is True and me(owner)["role"] == "owner"
    assert me(second)["admin"] is False and me(second)["role"] == "member"
    s = browser(app).get(f"{A}/auth/state").json()
    assert s["needs_owner"] is False and s["registration_open"] is True
    assert s["sso"]["name"] and s["sso"]["start"] == f"{A}/auth/sso/start"


def test_asking_for_admin_rights_while_signing_up_does_nothing(app):
    sign_up(app, "owner@example.com")
    c = browser(app)
    c.post(f"{A}/auth/register", json={"email": "sly@example.com", "password": PW, "name": "Sly", "role": "owner", "admin": True, "features": ["all"], "status": "active"})
    assert me(c)["admin"] is False and me(c)["role"] == "member"


def test_members_reach_nothing_of_the_admins(app):
    owner, c, other = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com"), sign_up(app, "b@example.com")
    allow(owner, c, ids(owner))                       # even with every feature on
    oid, mine, uid = me(owner)["id"], me(c)["id"], me(other)["id"]
    for method, path, body in (("GET", "/users", None), ("PATCH", f"/users/{mine}", {"role": "admin"}), ("PATCH", f"/users/{uid}", {"features": []}), ("DELETE", f"/users/{uid}", None),
                               ("POST", f"/users/{oid}/password", None), ("POST", f"/users/{uid}/sign-out", {}), ("PUT", "/signup", {"features": []})):
        assert c.request(method, A + path, json=body).status_code == 403, (method, path)
        assert browser(app).request(method, A + path, json=body).status_code == 401, (method, path)
    assert me(c)["admin"] is False and me(owner)["role"] == "owner"


def test_the_owner_makes_admins_and_nobody_touches_the_owner(app):
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    assert owner.patch(f"{A}/users/{me(c)['id']}", json={"role": "admin"}).status_code == 200
    assert me(c)["admin"] is True and set(me(c)["features"]) == set(ids(owner))
    for body in ({"role": "member"}, {"status": "blocked"}, {"features": []}):
        assert c.patch(f"{A}/users/{me(owner)['id']}", json=body).status_code == 403
    assert c.delete(f"{A}/users/{me(owner)['id']}").status_code == 403


# ---------------------------------------------------------------------- rights

def key_of(c):
    r = c.post(f"{A}/keys", json=setup.KEY)
    assert r.status_code in (200, 201), r.text
    found = re.search(r'"([a-z]{2,4}_[A-Za-z0-9_\-]{30,})"', r.text)
    assert found, r.text
    return found[1]


def with_key(app, key):
    return TestClient(app, headers={"Authorization": f"Bearer {key}"}, follow_redirects=False)


@pytest.mark.parametrize("feature", sorted(setup.PROBES))
def test_what_is_switched_off_is_refused_by_the_server(app, feature):
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    everything = ids(owner)
    needs = {f["id"]: f["needs"] for f in owner.get(f"{A}/users").json()["features"]}
    without = [f for f in everything if f != feature and needs[f] != feature]
    key = None
    if setup.KEY is not None:
        allow(owner, c, everything)
        key = with_key(app, key_of(c))
    for method, path, body in setup.PROBES[feature]:
        allow(owner, c, without)
        r = c.request(method, path, json=body)
        assert r.status_code == 403, f"{method} {path} without {feature}: {r.status_code} {r.text[:200]}"
        if key:
            r = key.request(method, path, json=body)
            assert r.status_code in (401, 403), f"a key, {method} {path} without {feature}: {r.status_code} {r.text[:200]}"
        allow(owner, c, everything)
        r = c.request(method, path, json=body)
        assert r.status_code not in (401, 403), f"{method} {path} with {feature}: {r.status_code} {r.text[:200]}"


def part(app, name):
    """A module of the app, for example its gate."""
    return import_module(type(app.state.people).__module__.rsplit(".", 1)[0] + "." + name)


def test_every_address_has_a_rule(app):
    gate = part(app, "gate")
    assert ("PATCH", f"{A}/users/{{user_id}}") in gate.every_route(app)        # it really sees the routes
    assert gate.unlisted(app, setup.RULES) == []
    assert gate.outside(app) == sorted(setup.PUBLIC), "think about each address the gate doesn't look at"


def test_somebody_without_any_right_is_refused_everywhere(app):
    gate, owner, c, nobody = part(app, "gate"), sign_up(app, "owner@example.com"), sign_up(app, "a@example.com"), browser(app)
    allow(owner, c, [])
    rules = [(m, gate._pattern(p), need) for m, p, need in setup.RULES]
    tried = 0
    for method, route in gate.every_route(app):
        path = re.sub(r"\{[^}]+\}", "1", route)
        kind = "GET" if method == "GET" else "WRITE"
        need = next((n for m, p, n in rules if m in ("*", method, kind) and p.fullmatch(path)), None)
        if not path.startswith("/api/") or method in ("*", "WEBSOCKET") or need == gate.OPEN:
            continue
        assert nobody.request(method, path).status_code == 401, f"{method} {path} without an account"
        if need != gate.ANY:
            assert c.request(method, path).status_code == 403, f"{method} {path} without any right"
        tried += 1
    assert tried > 5


def test_every_tool_is_listed(app):
    if not setup.TOOLS:
        pytest.skip("no MCP")
    status, got = rpc(with_key(app, key_of(sign_up(app, "owner@example.com"))), "tools/list", {})
    assert status == 200 and {t["name"] for t in got["result"]["tools"]} == {t for t in part(app, "access").TOOLS if "/" not in t}


def test_tricks_around_the_tools(app):
    if not setup.TOOLS:
        pytest.skip("no MCP")
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    allow(owner, c, ids(owner))
    key, head = with_key(app, key_of(c)), {"Accept": "application/json, text/event-stream", "Content-Type": "application/json"}
    allow(owner, c, ["agents"] if ids(owner) == ["agents"] else [])
    tool = next(t for probes in setup.TOOLS.values() for t, _ in probes)
    call = {"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {"name": tool, "arguments": {}}}
    twice = json.dumps(call)[:-1] + ', "method": "ping"}'
    for path in ("/mcp", "/mcp/", "/mcp/x", "/mcp//"):
        for body in (json.dumps(call), json.dumps([call]), twice, "{" + json.dumps(call)):
            r = key.post(path, content=body, headers=head)
            assert r.status_code >= 400 or "may not do that" in r.text or "Only an admin" in r.text, (path, body, r.status_code, r.text[:200])


def test_every_feature_has_a_probe(app):
    owner = sign_up(app, "owner@example.com")
    assert set(ids(owner)) == set(setup.PROBES) | set(setup.TOOLS)


def rpc(c, method, params):
    r = c.post("/mcp", json={"jsonrpc": "2.0", "id": 1, "method": method, "params": params}, headers={"Accept": "application/json, text/event-stream"})
    if r.status_code != 200:
        return r.status_code, None
    line = next((x[5:] for x in r.text.splitlines() if x.startswith("data:")), r.text)
    return 200, json.loads(line)


@pytest.mark.parametrize("feature", sorted(setup.TOOLS))
def test_tools_are_refused_too(app, feature):
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    everything = ids(owner)
    needs = {f["id"]: f["needs"] for f in owner.get(f"{A}/users").json()["features"]}
    allow(owner, c, everything)
    key = with_key(app, key_of(c))
    for tool, args in setup.TOOLS[feature]:
        allow(owner, c, [f for f in everything if f != feature and needs[f] != feature])
        status, got = rpc(key, "tools/call", {"name": tool, "arguments": args})
        refused = status in (401, 403) or "error" in got or got["result"].get("isError")
        assert refused, f"{tool} without {feature}: {got}"
        allow(owner, c, everything)
        status, got = rpc(key, "tools/call", {"name": tool, "arguments": args})
        assert status == 200 and "may not do that" not in json.dumps(got), f"{tool} with {feature}: {status} {got}"


def test_new_people_get_what_the_admin_chose(app):
    owner = sign_up(app, "owner@example.com")
    all_ = ids(owner)
    default = owner.get(f"{A}/users").json()["signup"]["features"]
    assert me(sign_up(app, "a@example.com"))["features"] == default
    assert owner.put(f"{A}/signup", json={"features": all_}).status_code == 200
    assert me(sign_up(app, "b@example.com"))["features"] == all_
    assert owner.put(f"{A}/signup", json={"features": [], "approve": True}).status_code == 200
    c = sign_up(app, "c@example.com")
    assert me(c)["status"] == "waiting" and me(c)["features"] == []
    assert owner.put(f"{A}/signup", json={"features": ["no-such-thing"]}).status_code in (400, 422)


def test_switching_an_account_off_ends_everything(app):
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    allow(owner, c, ids(owner))
    key, uid = with_key(app, key_of(c)) if setup.KEY is not None else None, me(c)["id"]
    assert owner.patch(f"{A}/users/{uid}", json={"status": "blocked"}).status_code == 200
    assert c.get(f"{A}/auth/me").status_code == 401
    assert browser(app).post(f"{A}/auth/login", json={"email": "a@example.com", "password": PW}).status_code == 403
    if key:
        assert key.get(f"{A}/auth/me").status_code == 401
    assert owner.patch(f"{A}/users/{uid}", json={"status": "active"}).status_code == 200
    assert browser(app).post(f"{A}/auth/login", json={"email": "a@example.com", "password": PW}).status_code == 200


def test_an_admin_sets_a_forgotten_password(app):
    owner, c = sign_up(app, "owner@example.com"), sign_up(app, "a@example.com")
    new = owner.post(f"{A}/users/{me(c)['id']}/password").json()["password"]
    assert c.get(f"{A}/auth/me").status_code == 401
    assert browser(app).post(f"{A}/auth/login", json={"email": "a@example.com", "password": PW}).status_code == 401
    assert browser(app).post(f"{A}/auth/login", json={"email": "a@example.com", "password": new}).status_code == 200


# ---------------------------------------------------------------------- single sign-on

def test_one_click_makes_an_ordinary_account_and_opens_it_again(app, sso):
    owner = sign_up(app, "owner@example.com")
    c = browser(app)
    r = go(sso, c, person("mira", admin=True, role="owner"))
    assert r.status_code == 200 and 'http-equiv="refresh"' in r.text and "url=/app/" in r.text
    first = me(c)
    assert first["email"] == "mira@example.com" and first["admin"] is False and first["role"] == "member" and first["sso"] is True and first["has_password"] is False
    again = browser(app)
    go(sso, again, person("mira", email="moved@example.com"))           # known by its id, not by its email
    assert me(again)["id"] == first["id"] and me(again)["admin"] is False
    assert len(owner.get(f"{A}/users").json()["users"]) == 2


def test_the_very_first_account_may_come_from_single_sign_on(app, sso):
    c = browser(app)
    go(sso, c, person("first"))
    assert me(c)["role"] == "owner" and me(c)["admin"] is True


def test_an_existing_account_is_connected_with_its_password_only(app, sso):
    sign_up(app, "owner@example.com")
    c = browser(app)
    r = go(sso, c, person("x", sub="sub-thief", email="owner@example.com"))
    assert r.status_code == 200 and 'type="password"' in r.text and c.get(f"{A}/auth/me").status_code == 401
    ticket = re.search(r'name="ticket" value="([^"]+)"', r.text)[1]
    r = c.post(f"{A}/auth/sso/connect", data={"ticket": ticket, "password": "wrong-password"})
    assert r.status_code == 401 and c.get(f"{A}/auth/me").status_code == 401
    ticket = re.search(r'name="ticket" value="([^"]+)"', r.text)[1]
    stranger = browser(app)
    assert stranger.post(f"{A}/auth/sso/connect", data={"ticket": ticket, "password": PW}).status_code == 400            # the ticket belongs to one browser
    r = go(sso, c, person("x", sub="sub-owner", email="owner@example.com"))
    ticket = re.search(r'name="ticket" value="([^"]+)"', r.text)[1]
    assert c.post(f"{A}/auth/sso/connect", data={"ticket": ticket, "password": PW}).status_code == 200
    assert me(c)["role"] == "owner" and me(c)["sso"] is True
    later = browser(app)
    assert 'type="password"' not in go(sso, later, person("x", sub="sub-owner", email="owner@example.com")).text
    assert me(later)["role"] == "owner"


def test_connecting_from_the_settings(app, sso):
    c = sign_up(app, "owner@example.com")
    assert browser(app).get(f"{A}/auth/sso/start", params={"connect": 1}).status_code == 401
    go(sso, c, person("other", sub="sub-o"), connect=1)
    later = browser(app)
    go(sso, later, person("other", sub="sub-o"))
    assert me(later)["email"] == "owner@example.com" and me(later)["sso"] is True
    assert c.delete(f"{A}/auth/sso").status_code == 200 and me(c)["sso"] is False


def test_an_agent_key_in_the_cookie_connects_nothing(app, sso):
    if setup.KEY is None:
        pytest.skip("this app has no agent keys")
    c = sign_up(app, "owner@example.com")
    key, thief = key_of(c), browser(app)
    for name in dict(c.cookies):
        thief.cookies.set(name, key)
    for more in ({}, {"Authorization": "Bearer nothing"}, {"Authorization": f"Bearer {key}"}):
        assert thief.get(f"{A}/auth/sso/start", params={"connect": 1}, headers=more).status_code == 403
    assert me(c)["sso"] is False


def test_a_switched_off_account_stays_out(app, sso):
    owner, c = sign_up(app, "owner@example.com"), browser(app)
    go(sso, c, person("mira"))
    owner.patch(f"{A}/users/{me(c)['id']}", json={"status": "blocked"})
    again = browser(app)
    assert go(sso, again, person("mira")).status_code == 403 and again.get(f"{A}/auth/me").status_code == 401


def test_a_sign_in_belongs_to_the_browser_that_started_it(app, sso):
    sign_up(app, "owner@example.com")
    a, b = browser(app), browser(app)
    back = sso.come_back(a.get(f"{A}/auth/sso/start").headers["location"], person("mira"))
    assert b.get(back).status_code == 400 and b.get(f"{A}/auth/me").status_code == 401
    assert a.get(back).status_code == 400                                 # used up
    assert a.get(f"{A}/auth/sso/callback?code=x&state=made-up").status_code == 400
    for evil in ("//evil.example", "https://evil.example", "/\\evil.example", "javascript:alert(1)"):
        assert "evil" not in go(sso, browser(app), person("n"), next=evil).text and "alert" not in go(sso, browser(app), person("n"), next=evil).text


def test_an_app_on_a_phone_gets_its_session_with_its_own_secret(app, sso):
    sign_up(app, "owner@example.com")
    scheme = getattr(setup, "SCHEME", None)
    c, verifier = browser(app), "v" * 64
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    assert c.get(f"{A}/auth/sso/start", params={"app": "evil.app", "challenge": challenge}).status_code == 400
    if not scheme:
        pytest.skip("this app has no phone or computer app")

    def code():
        r = go(sso, browser(app), person("mira"), app=scheme, challenge=challenge, state="st-1", device="Pixel 9")
        got = re.search(re.escape(scheme) + r"://sso\?code=([\w\-]+)&amp;state=st-1", r.text)
        assert got and "http-equiv" not in r.text, r.text                # a touch brings the person back, never a jump
        return got[1]

    plain = TestClient(app, follow_redirects=False)
    assert plain.post(f"{A}/auth/sso/finish", json={"code": code(), "verifier": "w" * 64}).status_code == 401
    one = code()
    r = plain.post(f"{A}/auth/sso/finish", json={"code": one, "verifier": verifier, "device": "Pixel 9"})
    assert r.status_code == 200, r.text
    assert TestClient(app, headers={"Authorization": f"Bearer {r.json()['token']}"}).get(f"{A}/auth/me").json()["user"]["email"] == "mira@example.com"
    assert plain.post(f"{A}/auth/sso/finish", json={"code": one, "verifier": verifier}).status_code == 401


# ---------------------------------------------------------------------- the update

def test_accounts_sessions_and_keys_from_before_still_work(server):
    """A database without the kit's tables, as every server had before, is opened by this version."""
    app = server()
    owner = sign_up(app, "owner@example.com")
    c = sign_up(app, "old-member@example.com")
    allow(owner, c, ids(owner))
    keys = [key_of(x) for x in (owner, c)] if setup.KEY is not None else []
    forget = getattr(setup, "forget", None)
    if forget:
        forget(app)
    else:
        for table in ("sso_links", "people", "people_settings"):
            app.state.db.x(f"DROP TABLE {table}")
    later = server()
    for before, role in ((owner, "owner"), (c, "member")):
        now = browser(later)
        now.cookies = before.cookies
        assert me(now)["role"] == role and set(me(now)["features"]) == set(ids_of(later, owner))
    for k in keys:
        assert with_key(later, k).get(f"{A}/auth/me").status_code == 200
    assert browser(later).post(f"{A}/auth/login", json={"email": "owner@example.com", "password": PW}).status_code == 200


def ids_of(app, owner):
    c = browser(app)
    c.cookies = owner.cookies
    return ids(c)
