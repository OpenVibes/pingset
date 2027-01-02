"""Comprehensive test suite for Pingset backend, WebSockets, media, stickers, calls, and MCP."""

from __future__ import annotations

import io
import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from PIL import Image

from accounts_setup import newcomers_get_all
from pingset.app import create_app


def _make_png_bytes(width: int = 16, height: int = 12) -> bytes:
    buf = io.BytesIO()
    img = Image.new("RGB", (width, height), color=(24, 144, 255))
    img.save(buf, format="PNG")
    return buf.getvalue()


def _auth(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


@pytest.fixture()
def client(tmp_path: Path):
    app = create_app(data_dir=tmp_path / "data")
    with TestClient(app) as tc:
        yield tc


def _register_owner_and_member(client: TestClient) -> tuple[dict, dict]:
    """Register owner (Alice) and invited member (Bob), returning their auth responses."""
    r1 = client.post(
        "/api/v1/auth/register",
        json={
            "email": "alice@example.com",
            "password": "password123",
            "display_name": "Alice",
        },
    )
    assert r1.status_code == 200, r1.text
    alice = r1.json()
    assert alice["user"]["role"] == "owner"
    newcomers_get_all(client, alice["token"])

    inv = client.post(
        "/api/v1/admin/invites",
        json={"max_uses": 5, "expires_hours": 24},
        headers=_auth(alice["token"]),
    )
    assert inv.status_code == 200, inv.text
    code = inv.json()["code"]

    r2 = client.post(
        "/api/v1/auth/register",
        json={
            "email": "bob@example.com",
            "password": "password456",
            "display_name": "Bob",
            "invite_code": code,
        },
    )
    assert r2.status_code == 200, r2.text
    bob = r2.json()
    assert bob["user"]["role"] == "member"
    return alice, bob


# ---------------------------------------------------------------------------
# 1. Health, Auth, Invites, Password Rotation
# ---------------------------------------------------------------------------


def test_health_and_auth_lifecycle(client: TestClient):
    h = client.get("/api/v1/health")
    assert h.status_code == 200
    assert h.json() == {
        "status": "ok",
        "app": "pingset",
        "version": "0.4.0",
        "users": 0,
        "registration_open": True,
    }

    st = client.get("/api/v1/auth/status").json()
    assert st == {"has_users": False, "registration_open": True, "invite_required": False}

    # First user becomes owner
    r1 = client.post(
        "/api/v1/auth/register",
        json={"email": "Owner@Example.com", "password": "secret123", "display_name": "Owner"},
    )
    assert r1.status_code == 200
    owner = r1.json()
    assert owner["token"].startswith("pss_")
    assert owner["user"]["role"] == "owner"
    assert owner["user"]["email"] == "owner@example.com"

    # Signing up stays open, until an admin closes it
    st2 = client.get("/api/v1/auth/status").json()
    assert st2 == {"has_users": True, "registration_open": True, "invite_required": False}
    closed = client.patch("/api/v1/admin/settings", json={"open_registration": False}, headers=_auth(owner["token"]))
    assert closed.status_code == 200 and closed.json()["open_registration"] is False
    st2 = client.get("/api/v1/auth/status").json()
    assert st2 == {"has_users": True, "registration_open": False, "invite_required": True}

    blocked_reg = client.post(
        "/api/v1/auth/register",
        json={"email": "new@example.com", "password": "secret123", "display_name": "Newbie"},
    )
    assert blocked_reg.status_code == 403

    # Create single-use invite and register
    inv = client.post(
        "/api/v1/admin/invites",
        json={"max_uses": 1, "expires_hours": 12},
        headers=_auth(owner["token"]),
    ).json()
    assert len(client.get("/api/v1/admin/invites", headers=_auth(owner["token"])).json()["invites"]) == 1

    r2 = client.post(
        "/api/v1/auth/register",
        json={
            "email": "member@example.com",
            "password": "secret456",
            "display_name": "Member",
            "invite_code": inv["code"],
        },
    )
    assert r2.status_code == 200
    member = r2.json()
    assert member["user"]["role"] == "member"

    # Reusing exhausted single-use invite fails
    r3 = client.post(
        "/api/v1/auth/register",
        json={
            "email": "third@example.com",
            "password": "secret789",
            "display_name": "Third",
            "invite_code": inv["code"],
        },
    )
    assert r3.status_code == 403

    # Non-admin cannot access admin endpoints
    assert client.get("/api/v1/admin/users", headers=_auth(member["token"])).status_code == 403

    # Admin opens registration dynamically
    upd = client.patch(
        "/api/v1/admin/settings",
        json={"open_registration": True},
        headers=_auth(owner["token"]),
    )
    assert upd.status_code == 200
    assert upd.json()["open_registration"] is True

    r4 = client.post(
        "/api/v1/auth/register",
        json={"email": "open@example.com", "password": "secret789", "display_name": "Open User"},
    )
    assert r4.status_code == 200

    # Login, profile update, logout
    login_resp = client.post(
        "/api/v1/auth/login",
        json={"email": "member@example.com", "password": "secret456"},
    )
    assert login_resp.status_code == 200
    tok = login_resp.json()["token"]

    me_upd = client.patch(
        "/api/v1/auth/me",
        json={"about": "Self-hosted fan", "status": "busy", "settings": {"theme": "dark"}},
        headers=_auth(tok),
    )
    assert me_upd.status_code == 200
    assert me_upd.json()["user"]["about"] == "Self-hosted fan"
    assert me_upd.json()["user"]["settings"]["theme"] == "dark"

    assert client.post("/api/v1/auth/logout", headers=_auth(tok)).status_code == 200
    assert client.get("/api/v1/auth/me", headers=_auth(tok)).status_code == 401


def test_password_change_invalidates_signed_media_urls_and_sessions(client: TestClient):
    alice, _ = _register_owner_and_member(client)
    old_token = alice["token"]

    # Create a second session for Alice
    second_login = client.post(
        "/api/v1/auth/login",
        json={"email": "alice@example.com", "password": "password123"},
    ).json()["token"]

    # Upload an image and verify signed URL works
    png = _make_png_bytes(32, 24)
    up = client.post(
        "/api/v1/media",
        files={"file": ("photo.png", png, "image/png")},
        headers=_auth(old_token),
    )
    assert up.status_code == 200
    old_url = up.json()["media"]["url"]
    assert client.get(old_url).status_code == 200

    # Change password -> rotates media_salt and invalidates old sessions
    ch = client.post(
        "/api/v1/auth/password",
        json={"current_password": "password123", "new_password": "newpassword789"},
        headers=_auth(old_token),
    )
    assert ch.status_code == 200
    new_token = ch.json()["token"]
    assert new_token != old_token

    # Old sessions are invalid
    assert client.get("/api/v1/auth/me", headers=_auth(old_token)).status_code == 401
    assert client.get("/api/v1/auth/me", headers=_auth(second_login)).status_code == 401
    # New session works
    assert client.get("/api/v1/auth/me", headers=_auth(new_token)).status_code == 200
    # Old signed media URL is now rejected!
    assert client.get(old_url).status_code == 403


# ---------------------------------------------------------------------------
# 2. Chats, Group Management, Blocking & Messages
# ---------------------------------------------------------------------------


def test_chats_groups_and_blocking(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    # Add a third user Charlie
    inv = client.post(
        "/api/v1/admin/invites",
        json={"max_uses": 2},
        headers=_auth(alice["token"]),
    ).json()["code"]
    charlie = client.post(
        "/api/v1/auth/register",
        json={
            "email": "charlie@example.com",
            "password": "password789",
            "display_name": "Charlie",
            "invite_code": inv,
        },
    ).json()

    # Direct chat is idempotent
    dm1 = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    dm2 = client.post(
        "/api/v1/chats/direct",
        json={"user_id": alice["user"]["id"]},
        headers=_auth(bob["token"]),
    ).json()["chat"]
    assert dm1["id"] == dm2["id"]
    assert dm1["name"] == "Bob"
    assert dm2["name"] == "Alice"

    # Block prevents DM messaging
    assert client.post(
        f"/api/v1/contacts/{bob['user']['id']}/block",
        headers=_auth(alice["token"]),
    ).status_code == 200
    blocked_list = client.get("/api/v1/contacts/blocked", headers=_auth(alice["token"])).json()["users"]
    assert len(blocked_list) == 1 and blocked_list[0]["id"] == bob["user"]["id"]

    send_blocked = client.post(
        f"/api/v1/chats/{dm1['id']}/messages",
        json={"body": "Hello?"},
        headers=_auth(bob["token"]),
    )
    assert send_blocked.status_code == 403

    assert client.delete(
        f"/api/v1/contacts/{bob['user']['id']}/block",
        headers=_auth(alice["token"]),
    ).status_code == 200

    # Group chat creation, rename, member management, role promotion, prefs, leave, clear
    grp = client.post(
        "/api/v1/chats/group",
        json={
            "name": "Home Ops",
            "description": "Family server",
            "member_ids": [bob["user"]["id"]],
        },
        headers=_auth(alice["token"]),
    ).json()["chat"]
    gid = grp["id"]
    assert grp["type"] == "group"
    assert len(grp["members"]) == 2

    # Rename group & set disappearing timer
    upd = client.patch(
        f"/api/v1/chats/{gid}",
        json={"name": "Home HQ", "disappearing_seconds": 3600},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    assert upd["name"] == "Home HQ"
    assert upd["disappearing_seconds"] == 3600

    # Non-admin Bob cannot rename
    assert client.patch(
        f"/api/v1/chats/{gid}",
        json={"name": "Hijack"},
        headers=_auth(bob["token"]),
    ).status_code == 403

    # Add Charlie and promote Bob to admin
    added = client.post(
        f"/api/v1/chats/{gid}/members",
        json={"user_ids": [charlie["user"]["id"]]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    assert len(added["members"]) == 3

    promoted = client.patch(
        f"/api/v1/chats/{gid}/members/{bob['user']['id']}",
        json={"role": "admin"},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    bob_member = next(m for m in promoted["members"] if m["user_id"] == bob["user"]["id"])
    assert bob_member["role"] == "admin"

    # Prefs: pin, mute, archive, mark_unread
    assert client.patch(
        f"/api/v1/chats/{gid}/prefs",
        json={"pinned": True, "muted": True, "archived": True, "mark_unread": True},
        headers=_auth(alice["token"]),
    ).status_code == 200

    archived_chats = client.get("/api/v1/chats?archived=true", headers=_auth(alice["token"])).json()["chats"]
    assert any(c["id"] == gid and c["pinned"] and c["muted"] and c["unread_count"] >= 1 for c in archived_chats)

    # Clear history for Alice
    client.post(f"/api/v1/chats/{gid}/messages", json={"body": "Before clear"}, headers=_auth(bob["token"]))
    assert client.delete(f"/api/v1/chats/{gid}/messages", headers=_auth(alice["token"])).status_code == 200
    alice_msgs = client.get(f"/api/v1/chats/{gid}/messages", headers=_auth(alice["token"])).json()["messages"]
    assert alice_msgs == []
    # Bob still sees the message
    bob_msgs = client.get(f"/api/v1/chats/{gid}/messages", headers=_auth(bob["token"])).json()["messages"]
    assert len(bob_msgs) == 1

    # Charlie leaves group
    assert client.post(f"/api/v1/chats/{gid}/leave", headers=_auth(charlie["token"])).status_code == 200
    assert client.get(f"/api/v1/chats/{gid}", headers=_auth(charlie["token"])).status_code == 404


def test_messages_full_lifecycle(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    dm = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    cid = dm["id"]

    # Send message
    m1 = client.post(
        f"/api/v1/chats/{cid}/messages",
        json={"body": "Hello Bob!"},
        headers=_auth(alice["token"]),
    ).json()["message"]
    assert m1["body"] == "Hello Bob!"
    assert m1["kind"] == "text"

    # Reply
    m2 = client.post(
        f"/api/v1/chats/{cid}/messages",
        json={"body": "Hey Alice!", "reply_to_id": m1["id"]},
        headers=_auth(bob["token"]),
    ).json()["message"]
    assert m2["reply_to"]["id"] == m1["id"]
    assert m2["reply_to"]["body"] == "Hello Bob!"

    # Edit (sender only)
    assert client.patch(
        f"/api/v1/messages/{m1['id']}",
        json={"body": "Nope"},
        headers=_auth(bob["token"]),
    ).status_code == 403

    m1_edited = client.patch(
        f"/api/v1/messages/{m1['id']}",
        json={"body": "Hello Bob (edited)!"},
        headers=_auth(alice["token"]),
    ).json()["message"]
    assert m1_edited["body"] == "Hello Bob (edited)!"
    assert m1_edited["edited_at"] is not None

    # Reactions toggle
    rx1 = client.post(
        f"/api/v1/messages/{m1['id']}/reactions",
        json={"emoji": "👍"},
        headers=_auth(bob["token"]),
    ).json()["reactions"]
    assert rx1 == [{"emoji": "👍", "user_ids": [bob["user"]["id"]]}]
    rx2 = client.post(
        f"/api/v1/messages/{m1['id']}/reactions",
        json={"emoji": "👍"},
        headers=_auth(bob["token"]),
    ).json()["reactions"]
    assert rx2 == []

    # Pin & Star
    assert client.post(f"/api/v1/messages/{m1['id']}/pin", json={"pinned": True}, headers=_auth(alice["token"])).status_code == 200
    assert client.post(f"/api/v1/messages/{m2['id']}/star", json={"starred": True}, headers=_auth(alice["token"])).status_code == 200

    pinned_msgs = client.get(f"/api/v1/chats/{cid}/messages?pinned=true", headers=_auth(alice["token"])).json()["messages"]
    assert [m["id"] for m in pinned_msgs] == [m1["id"]]

    starred_msgs = client.get(f"/api/v1/chats/{cid}/messages?starred=true", headers=_auth(alice["token"])).json()["messages"]
    assert [m["id"] for m in starred_msgs] == [m2["id"]]

    # Forward message
    fwd = client.post(
        f"/api/v1/chats/{cid}/messages",
        json={"forwarded_from_id": m2["id"]},
        headers=_auth(alice["token"]),
    ).json()["message"]
    assert fwd["forwarded"] is True
    assert fwd["body"] == "Hey Alice!"

    # Read receipts
    assert client.post(
        f"/api/v1/chats/{cid}/read",
        json={"up_to_message_id": fwd["id"]},
        headers=_auth(bob["token"]),
    ).status_code == 200
    alice_view = client.get(f"/api/v1/chats/{cid}/messages", headers=_auth(alice["token"])).json()["messages"]
    assert alice_view[0]["status"] == "read"

    # Search
    sr = client.get("/api/v1/search?q=edited", headers=_auth(alice["token"])).json()
    assert len(sr["messages"]) == 1 and sr["messages"][0]["id"] == m1["id"]

    # Delete for me vs everyone
    assert client.delete(f"/api/v1/messages/{m2['id']}?scope=me", headers=_auth(alice["token"])).status_code == 200
    alice_ids = [m["id"] for m in client.get(f"/api/v1/chats/{cid}/messages", headers=_auth(alice["token"])).json()["messages"]]
    bob_ids = [m["id"] for m in client.get(f"/api/v1/chats/{cid}/messages", headers=_auth(bob["token"])).json()["messages"]]
    assert m2["id"] not in alice_ids
    assert m2["id"] in bob_ids

    assert client.delete(f"/api/v1/messages/{m1['id']}?scope=everyone", headers=_auth(alice["token"])).status_code == 200
    bob_msgs = client.get(f"/api/v1/chats/{cid}/messages", headers=_auth(bob["token"])).json()["messages"]
    m1_bob = next(m for m in bob_msgs if m["id"] == m1["id"])
    assert m1_bob["deleted_for_all"] is True
    assert m1_bob["body"] == ""

    # Summarize without Ollama configured returns available=False
    summ = client.post(f"/api/v1/chats/{cid}/summarize", headers=_auth(alice["token"])).json()
    assert summ["available"] is False


# ---------------------------------------------------------------------------
# 3. Media Upload, SVG Sanitization, Storage Stats & Stickers
# ---------------------------------------------------------------------------


def test_media_upload_svg_sanitization_and_storage(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    dm = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    cid = dm["id"]

    # PNG upload
    png = _make_png_bytes(40, 30)
    up_png = client.post(
        "/api/v1/media",
        files={"file": ("../../evil/shot.png", png, "image/png")},
        data={"chat_id": cid},
        headers=_auth(alice["token"]),
    ).json()["media"]
    assert up_png["category"] == "image"
    assert up_png["filename"] == "shot.png"
    assert up_png["width"] == 40 and up_png["height"] == 30
    assert client.get(up_png["url"]).status_code == 200
    dl = client.get(up_png["download_url"])
    assert dl.status_code == 200
    assert "attachment" in dl.headers["content-disposition"]

    # PDF upload
    pdf_bytes = b"%PDF-1.4\n1 0 obj <<>> endobj\ntrailer <<>>\n%%EOF\n"
    up_pdf = client.post(
        "/api/v1/media",
        files={"file": ("report.pdf", pdf_bytes, "application/pdf")},
        data={"chat_id": cid},
        headers=_auth(alice["token"]),
    ).json()["media"]
    assert up_pdf["category"] == "pdf"
    assert up_pdf["mime_type"] == "application/pdf"

    # Malicious SVG upload -> sanitized (scripts, onload, foreignObject, image, external href removed)
    dirty_svg = (
        b'<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" onload="alert(1)">'
        b"<script>alert('xss')</script>"
        b'<foreignObject><div>bad</div></foreignObject>'
        b'<image href="https://evil.example/track.png"/>'
        b'<a xlink:href="javascript:alert(2)"><circle cx="10" cy="10" r="8" onclick="evil()"/></a>'
        b"</svg>"
    )
    up_svg = client.post(
        "/api/v1/media",
        files={"file": ("icon.svg", dirty_svg, "image/svg+xml")},
        data={"chat_id": cid},
        headers=_auth(alice["token"]),
    ).json()["media"]
    assert up_svg["mime_type"] == "image/svg+xml"
    served_svg = client.get(up_svg["url"])
    assert served_svg.status_code == 200
    assert "sandbox" in served_svg.headers.get("content-security-policy", "")
    svg_text = served_svg.text.lower()
    assert "<script" not in svg_text
    assert "onload" not in svg_text
    assert "onclick" not in svg_text
    assert "javascript:" not in svg_text
    assert "foreignobject" not in svg_text
    assert "evil.example" not in svg_text
    assert "circle" in svg_text

    # SVG with DOCTYPE/XXE is rejected outright
    xxe_svg = b'<!DOCTYPE svg [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><svg>&xxe;</svg>'
    assert client.post(
        "/api/v1/media",
        files={"file": ("xxe.svg", xxe_svg, "image/svg+xml")},
        headers=_auth(alice["token"]),
    ).status_code == 400

    # Storage stats
    stats = client.get("/api/v1/storage", headers=_auth(alice["token"])).json()
    assert stats["total_bytes"] >= len(png) + len(pdf_bytes)
    assert stats["by_category"]["pdf"] == len(pdf_bytes)
    assert stats["by_category"]["image"] >= len(png)
    assert len(stats["by_chat"]) == 1 and stats["by_chat"][0]["chat_id"] == cid
    assert len(stats["largest_files"]) == 3

    # Delete media
    assert client.delete(f"/api/v1/media/{up_pdf['id']}", headers=_auth(alice["token"])).status_code == 200
    assert client.get(up_pdf["url"]).status_code == 404


def test_stickers_builtin_and_custom(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    packs = client.get("/api/v1/stickers/packs", headers=_auth(alice["token"])).json()["packs"]
    names = {p["name"] for p in packs}
    assert {"Everyday", "Signals"}.issubset(names)
    for p in packs:
        if p["built_in"]:
            assert len(p["stickers"]) == 8

    # Fetch built-in sticker SVG asset
    first_sticker = packs[0]["stickers"][0]
    asset = client.get(first_sticker["url"])
    assert asset.status_code == 200
    assert asset.headers["content-type"].startswith("image/svg+xml")
    assert "<svg" in asset.text

    # Create custom pack & upload sticker
    custom = client.post(
        "/api/v1/stickers/packs",
        json={"name": "Custom Vibes"},
        headers=_auth(alice["token"]),
    ).json()["pack"]
    item = client.post(
        f"/api/v1/stickers/packs/{custom['id']}/items",
        files={"file": ("badge.png", _make_png_bytes(64, 64), "image/png")},
        data={"label": "Badge", "emoji": "⭐"},
        headers=_auth(alice["token"]),
    ).json()["sticker"]
    assert item["label"] == "Badge"
    assert client.get(item["url"]).status_code == 200

    # Send sticker message
    dm = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    msg = client.post(
        f"/api/v1/chats/{dm['id']}/messages",
        json={"sticker_id": first_sticker["id"]},
        headers=_auth(alice["token"]),
    ).json()["message"]
    assert msg["kind"] == "sticker"
    assert msg["sticker"]["id"] == first_sticker["id"]

    # Delete custom sticker, but cannot delete built-in sticker
    assert client.delete(f"/api/v1/stickers/items/{item['id']}", headers=_auth(alice["token"])).status_code == 200
    assert client.delete(f"/api/v1/stickers/items/{first_sticker['id']}", headers=_auth(alice["token"])).status_code == 403


# ---------------------------------------------------------------------------
# 4. WebSocket Realtime Messaging, Typing & WebRTC Call Signaling
# ---------------------------------------------------------------------------


def test_websocket_messaging_typing_and_webrtc_signaling(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    dm = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    cid = dm["id"]

    with client.websocket_connect(f"/api/v1/ws?token={alice['token']}") as ws_alice:
        with client.websocket_connect(f"/api/v1/ws?token={bob['token']}") as ws_bob:
            # Alice receives Bob's online presence event
            pres = ws_alice.receive_json()
            assert pres["type"] == "presence"
            assert pres["user_id"] == bob["user"]["id"]
            assert pres["online"] is True

            # Ping/pong
            ws_alice.send_json({"type": "ping"})
            assert ws_alice.receive_json() == {"type": "pong"}

            # Typing indicator
            ws_alice.send_json({"type": "typing", "chat_id": cid, "is_typing": True})
            typ = ws_bob.receive_json()
            assert typ["type"] == "typing"
            assert typ["chat_id"] == cid
            assert typ["user_id"] == alice["user"]["id"]
            assert typ["is_typing"] is True

            # Live message broadcast
            sent = client.post(
                f"/api/v1/chats/{cid}/messages",
                json={"body": "Live ping!"},
                headers=_auth(alice["token"]),
            ).json()["message"]
            ev_bob = ws_bob.receive_json()
            assert ev_bob["type"] == "message.new"
            assert ev_bob["message"]["id"] == sent["id"]
            ev_alice = ws_alice.receive_json()
            assert ev_alice["type"] == "message.new"

            # Call creation -> Bob receives call.ring
            call = client.post(
                "/api/v1/calls",
                json={"chat_id": cid, "call_type": "video"},
                headers=_auth(alice["token"]),
            ).json()["call"]
            assert call["status"] == "ringing"
            ring = ws_bob.receive_json()
            assert ring["type"] == "call.ring"
            assert ring["call"]["id"] == call["id"]

            # WebRTC offer relay Alice -> Bob
            ws_alice.send_json(
                {
                    "type": "call.signal",
                    "call_id": call["id"],
                    "target_user_id": bob["user"]["id"],
                    "signal_type": "offer",
                    "payload": {"sdp": "v=0...offer"},
                }
            )
            sig = ws_bob.receive_json()
            assert sig["type"] == "call.signal"
            assert sig["from_user_id"] == alice["user"]["id"]
            assert sig["signal_type"] == "offer"
            assert sig["payload"]["sdp"] == "v=0...offer"

            # Bob joins call -> both receive call.update
            joined = client.post(
                f"/api/v1/calls/{call['id']}/join",
                headers=_auth(bob["token"]),
            ).json()["call"]
            assert joined["status"] == "active"
            assert bob["user"]["id"] in joined["participants"]
            assert ws_alice.receive_json()["type"] == "call.update"
            assert ws_bob.receive_json()["type"] == "call.update"

            # End call
            ended = client.post(
                f"/api/v1/calls/{call['id']}/end",
                headers=_auth(alice["token"]),
            ).json()["call"]
            assert ended["status"] == "ended"
            assert ended["ended_at"] is not None

    # Decline lifecycle on a second call + call history
    call2 = client.post(
        "/api/v1/calls",
        json={"chat_id": cid, "call_type": "voice"},
        headers=_auth(alice["token"]),
    ).json()["call"]
    declined = client.post(
        f"/api/v1/calls/{call2['id']}/decline",
        headers=_auth(bob["token"]),
    ).json()["call"]
    assert declined["status"] == "declined"

    history = client.get("/api/v1/calls", headers=_auth(alice["token"])).json()["calls"]
    assert len(history) == 2


# ---------------------------------------------------------------------------
# 5. API Keys (read vs full), MCP Server, Activity Log & Undo
# ---------------------------------------------------------------------------


def _mcp_rpc(client: TestClient, api_key: str, method: str, params: dict | None = None, req_id: int = 1):
    payload: dict = {"jsonrpc": "2.0", "id": req_id, "method": method}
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


def test_api_keys_mcp_and_activity_undo(client: TestClient):
    alice, bob = _register_owner_and_member(client)
    dm = client.post(
        "/api/v1/chats/direct",
        json={"user_id": bob["user"]["id"]},
        headers=_auth(alice["token"]),
    ).json()["chat"]
    cid = dm["id"]

    # Create read-only and full API keys
    read_key = client.post(
        "/api/v1/keys",
        json={"name": "Reader Bot", "scope": "read"},
        headers=_auth(alice["token"]),
    ).json()
    full_key = client.post(
        "/api/v1/keys",
        json={"name": "Assistant Bot", "scope": "full"},
        headers=_auth(alice["token"]),
    ).json()
    assert read_key["key"].startswith("psk_")
    assert full_key["key"].startswith("psk_")

    # REST scope enforcement: read key can GET, cannot POST
    assert client.get("/api/v1/chats", headers=_auth(read_key["key"])).status_code == 200
    assert client.post(
        f"/api/v1/chats/{cid}/messages",
        json={"body": "Blocked"},
        headers=_auth(read_key["key"]),
    ).status_code == 403

    # MCP rejects missing/invalid auth
    assert client.post("/mcp/", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"}).status_code == 401

    # MCP tools/list returns all 10 tools
    tools_resp = _mcp_rpc(client, read_key["key"], "tools/list")
    assert tools_resp.status_code == 200, tools_resp.text
    tool_names = {t["name"] for t in tools_resp.json()["result"]["tools"]}
    assert tool_names == {
        "list_chats",
        "read_messages",
        "search_messages",
        "send_message",
        "list_contacts",
        "list_calls",
        "get_storage_stats",
        "get_activity_log",
        "undo_agent_action",
        "changes",
    }

    # MCP read tool succeeds with read key
    lc = _mcp_rpc(client, read_key["key"], "tools/call", {"name": "list_chats", "arguments": {}})
    assert lc.status_code == 200
    assert lc.json()["result"]["isError"] is False

    # MCP write tool rejected with read-only key
    denied = _mcp_rpc(
        client,
        read_key["key"],
        "tools/call",
        {"name": "send_message", "arguments": {"chat_id": cid, "body": "Should fail"}},
    )
    assert denied.status_code == 200
    assert denied.json()["result"]["isError"] is True

    # MCP send_message succeeds with full key and logs undoable activity
    sent = _mcp_rpc(
        client,
        full_key["key"],
        "tools/call",
        {"name": "send_message", "arguments": {"chat_id": cid, "body": "Sent via MCP"}},
    )
    assert sent.status_code == 200
    sent_res = sent.json()["result"]
    assert sent_res["isError"] is False
    msg_data = json.loads(sent_res["content"][0]["text"])["message"]
    assert msg_data["body"] == "Sent via MCP"

    # Check activity log via REST
    act_items = client.get("/api/v1/activity", headers=_auth(alice["token"])).json()["items"]
    assert len(act_items) == 1
    act = act_items[0]
    assert act["via"] == "mcp"
    assert act["actor"] == "Assistant Bot"
    assert act["undoable"] is True
    assert act["undone"] is False
    # The summary names the chat (the other person in a DM), not its id
    assert act["summary"] == "Sent message in Bob: Sent via MCP"
    assert cid not in act["summary"]

    # Undo via REST
    undo_resp = client.post(f"/api/v1/activity/{act['id']}/undo", headers=_auth(alice["token"]))
    assert undo_resp.status_code == 200

    # Message is now deleted_for_all and activity is marked undone
    msgs = client.get(f"/api/v1/chats/{cid}/messages", headers=_auth(alice["token"])).json()["messages"]
    assert msgs[0]["deleted_for_all"] is True
    act_after = client.get("/api/v1/activity", headers=_auth(alice["token"])).json()["items"]
    assert act_after[0]["undone"] is True

    # Revoke key
    assert client.delete(f"/api/v1/keys/{read_key['id']}", headers=_auth(alice["token"])).status_code == 200
    assert client.get("/api/v1/chats", headers=_auth(read_key["key"])).status_code == 401
