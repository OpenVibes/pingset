"""Fill a throwaway Pingset server with made-up people, chats and files.

    python scripts/seed_demo.py http://127.0.0.1:8851

Every person, message and file here is invented. Never run it against a real server.
"""
from __future__ import annotations

import io
import struct
import sys
import wave
import math

import httpx

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8851").rstrip("/")
PASSWORD = "demo-pass-123"
PEOPLE = [
    ("maya@example.com", "Maya Chen", "Building things at home"),
    ("leo@example.com", "Leo Park", "On the road this week"),
    ("sara@example.com", "Sara Okafor", "Coffee first"),
    ("tom@example.com", "Tom Weiss", "Ask me about synths"),
    ("ivy@example.com", "Ivy Moreau", ""),
]


def client(token: str | None = None) -> httpx.Client:
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    return httpx.Client(base_url=BASE + "/api/v1", headers=headers, timeout=20)


def png(color: tuple[int, int, int], w: int = 640, h: int = 420) -> bytes:
    from PIL import Image, ImageDraw

    img = Image.new("RGB", (w, h), color)
    d = ImageDraw.Draw(img)
    for i in range(0, w, 40):
        d.line([(i, h), (i + 160, 0)], fill=tuple(min(255, c + 30) for c in color), width=12)
    buf = io.BytesIO()
    img.save(buf, "PNG")
    return buf.getvalue()


def wav(seconds: float = 3.0) -> bytes:
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        frames = b"".join(
            struct.pack("<h", int(6000 * math.sin(2 * math.pi * 330 * t / 16000) * (0.5 + 0.5 * math.sin(t / 3000))))
            for t in range(int(16000 * seconds))
        )
        w.writeframes(frames)
    return buf.getvalue()


def pdf() -> bytes:
    body = b"BT /F1 24 Tf 72 720 Td (Trip plan - made-up demo) Tj ET"
    objs = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length %d >>stream\n" % len(body) + body + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    out = io.BytesIO()
    out.write(b"%PDF-1.4\n")
    offsets = []
    for i, o in enumerate(objs, 1):
        offsets.append(out.tell())
        out.write(b"%d 0 obj\n" % i + o + b"\nendobj\n")
    xref = out.tell()
    out.write(b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1))
    for off in offsets:
        out.write(b"%010d 00000 n \n" % off)
    out.write(b"trailer << /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref))
    return out.getvalue()


def main() -> None:
    tokens: dict[str, str] = {}
    ids: dict[str, str] = {}
    c = client()
    if c.get("/auth/status").json()["has_users"]:
        sys.exit("server already has accounts; use a fresh data folder")
    for i, (email, name, about) in enumerate(PEOPLE):
        r = c.post("/auth/register", json={"email": email, "password": PASSWORD, "display_name": name})
        r.raise_for_status()
        tokens[email] = r.json()["token"]
        ids[email] = r.json()["user"]["id"]
        if i == 0:  # the others may use everything
            everything = ["chat", "people", "groups", "agents", "summaries"]
            client(tokens[email]).put("/signup", json={"features": everything}).raise_for_status()
        if about:
            client(tokens[email]).patch("/auth/me", json={"about": about})
    maya, leo, sara, tom, ivy = (client(tokens[p[0]]) for p in PEOPLE)
    M, L, S, T, I = (ids[p[0]] for p in PEOPLE)

    def send(cl: httpx.Client, chat: str, **kw) -> dict:
        r = cl.post(f"/chats/{chat}/messages", json=kw)
        r.raise_for_status()
        return r.json()["message"]

    def upload(cl: httpx.Client, chat: str, name: str, data: bytes, mime: str, cat: str) -> str:
        r = cl.post("/media", files={"file": (name, data, mime)}, data={"chat_id": chat, "category": cat})
        r.raise_for_status()
        return r.json()["media"]["id"]

    # Direct: Maya <-> Leo
    d1 = maya.post("/chats/direct", json={"user_id": L}).json()["chat"]["id"]
    m = send(leo, d1, body="Landed! The hotel is right by the old harbour.")
    send(maya, d1, body="Nice, send a picture when you can 📸", reply_to_id=m["id"])
    send(leo, d1, kind="image", media_id=upload(leo, d1, "harbour.png", png((24, 92, 120)), "image/png", "image"), body="Sunset from the balcony")
    r = send(maya, d1, body="That colour is unreal")
    leo.post(f"/messages/{r['id']}/reactions", json={"emoji": "❤️"})
    send(leo, d1, kind="audio", media_id=upload(leo, d1, "voice-note.wav", wav(), "audio/wav", "audio"))
    send(maya, d1, body="Call me tonight? I'll tell you about the new shelf.")
    leo.post(f"/chats/{d1}/read", json={})

    # Group: Weekend trip
    g = maya.post("/chats/group", json={"name": "Weekend trip", "description": "Cabin, Sat–Sun", "member_ids": [L, S, T]}).json()["chat"]["id"]
    send(maya, g, body="Plan for Saturday is in the PDF, shout if anything's off")
    send(maya, g, kind="pdf", media_id=upload(maya, g, "trip-plan.pdf", pdf(), "application/pdf", "pdf"))
    p = send(sara, g, body="I'll bring the board games 🎲")
    maya.post(f"/messages/{p['id']}/pin", json={"pinned": True})
    send(tom, g, body="Can someone grab firewood on the way?")
    q = send(leo, g, body="On it, I'm driving past the shop anyway")
    for cl, e in ((maya, "👍"), (sara, "👍"), (tom, "🙏")):
        cl.post(f"/messages/{q['id']}/reactions", json={"emoji": e})
    send(sara, g, kind="image", media_id=upload(sara, g, "cabin.png", png((70, 96, 52)), "image/png", "image"), body="The cabin 🌲")

    # Direct: Maya <-> Sara, Maya <-> Tom, Maya <-> Ivy
    d2 = maya.post("/chats/direct", json={"user_id": S}).json()["chat"]["id"]
    send(sara, d2, body="Did you get the recipe I sent?")
    send(maya, d2, body="Yes! Trying it Sunday")
    send(sara, d2, body="Let me know how the crust turns out")
    d3 = tom.post("/chats/direct", json={"user_id": M}).json()["chat"]["id"]
    send(tom, d3, body="Found a cheap Juno-style synth, worth it?")
    d4 = ivy.post("/chats/direct", json={"user_id": M}).json()["chat"]["id"]
    send(ivy, d4, body="Hi Maya, thanks for the invite 👋")
    maya.patch(f"/chats/{g}/prefs", json={"pinned": True})

    # Call history
    call = leo.post("/calls", json={"chat_id": d1, "call_type": "video"}).json()["call"]
    maya.post(f"/calls/{call['id']}/join")
    leo.post(f"/calls/{call['id']}/end")
    call = tom.post("/calls", json={"chat_id": d3, "call_type": "voice"}).json()["call"]
    tom.post(f"/calls/{call['id']}/end")

    print(f"seeded {BASE}: sign in as maya@example.com / {PASSWORD} (also leo, sara, tom, ivy)")


if __name__ == "__main__":
    main()
