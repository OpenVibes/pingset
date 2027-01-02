"""How Pingset works, for test_accounts_kit.py."""

from __future__ import annotations

from pingset import access
from pingset.app import create_app
from pingset.sso import SsoSettings

HEADER, SCHEME, RULES = "X-Pingset", "com.openvibes.pingset", access.RULES
PEOPLE, ACCOUNT = "/app/#/settings/people", "/app/#/settings/profile"
KEY = {"name": "agent", "scope": "full"}
V = "/api/v1"
PROBES = {
    "chat": [("GET", f"{V}/contacts", None), ("GET", f"{V}/chats", None), ("GET", f"{V}/chats/x", None), ("GET", f"{V}/chats/x/messages", None),
             ("POST", f"{V}/chats/x/messages", {"body": "hello"}), ("PATCH", f"{V}/messages/x", {"body": "other"}), ("DELETE", f"{V}/messages/x", None),
             ("POST", f"{V}/calls", {"chat_id": "x"}), ("GET", f"{V}/calls", None), ("GET", f"{V}/calls/config", None), ("GET", f"{V}/search?q=a", None),
             ("GET", f"{V}/feed", None), ("GET", f"{V}/changes", None), ("GET", f"{V}/activity", None), ("GET", f"{V}/storage", None),
             ("DELETE", f"{V}/media/x", None), ("GET", f"{V}/stickers/packs", None), ("GET", f"{V}/agents", None)],
    "people": [("POST", f"{V}/chats/direct", {"user_id": "usr_nobody"})],
    "groups": [("POST", f"{V}/chats/group", {"name": "Trip"}), ("POST", f"{V}/chats/x/members", {"user_ids": ["x"]})],
    "agents": [("GET", f"{V}/keys", None), ("DELETE", f"{V}/keys/x", None), ("POST", f"{V}/agents", {"display_name": "Helper"}),
               ("POST", f"{V}/agents/x/key", None), ("PATCH", f"{V}/agents/x", {"about": "x"}), ("DELETE", f"{V}/agents/x", None)],
    "summaries": [("POST", f"{V}/chats/x/summarize", None)],
}
TOOLS = {"chat": [("list_chats", {}), ("list_contacts", {}), ("search_messages", {"query": "a"}), ("send_message", {"chat_id": "x", "body": "hello"}), ("changes", {})]}

PUBLIC = (
    "GET /", "GET /app", "GET /app/", "GET /app/{asset_path:path}",     # the landing page, the web app and its icons, the same for everybody
    "GET /docs/oauth2-redirect", "GET /redoc",                          # empty pages of the API docs
)


def make(tmp_path, sso_url):
    app = create_app(tmp_path / "data", run_background=False)
    app.state.sso.s = app.state.sso.provider.s = SsoSettings(sso_url, "pingset")
    return app


def forget(app):
    """The database as the version before the shared accounts left it."""
    for table in ("sso_links", "people", "people_settings"):
        app.state.db.execute(f"DROP TABLE {table}")


def newcomers_get_all(client, owner_token):
    """For tests of chats, groups and agents themselves: whoever joins from now on may use everything."""
    r = client.put(f"{V}/signup", json={"features": [f.id for f in access.FEATURES]}, headers={"Authorization": f"Bearer {owner_token}"})
    assert r.status_code == 200, r.text
