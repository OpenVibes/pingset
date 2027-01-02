"""What the server writes into its log: every request, and nothing in it that lets a reader of the log in."""

from __future__ import annotations

import os
import re
import socket
import subprocess
import sys
import time
from pathlib import Path

import httpx
import pytest
from websockets.exceptions import InvalidStatus
from websockets.sync.client import connect

MADE_UP = "pss_" + "x" * 43


def _free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@pytest.mark.parametrize("level", ["info", "debug"])
def test_no_secret_reaches_the_log(tmp_path: Path, level: str) -> None:
    """A real server as it runs in its container, with everything it writes."""
    port, log = _free_port(), tmp_path / "log"
    env = {k: v for k, v in os.environ.items() if not k.startswith(("PINGSET_", "SSO_"))}
    with log.open("wb") as out:
        server = subprocess.Popen(
            [sys.executable, "-m", "pingset.cli", "serve", "--host", "127.0.0.1", "--port", str(port),
             "--data-dir", str(tmp_path / "data"), "--log-level", level],
            stdout=out, stderr=subprocess.STDOUT, env=env)
    try:
        with httpx.Client(base_url=f"http://127.0.0.1:{port}") as web:
            for _ in range(150):
                try:
                    web.get("/api/v1/health")
                    break
                except httpx.TransportError:
                    time.sleep(0.1)
            token = web.post("/api/v1/auth/register", json={"email": "maya@example.com", "password": "made-up-123", "display_name": "Maya"}).json()["token"]
            ws = f"ws://127.0.0.1:{port}/api/v1/ws"
            with connect(f"{ws}?token={token}") as live:                       # the phones, the Mac and the web app
                live.send('{"type": "ping"}')
                assert "pong" in live.recv(timeout=10)
            with connect(ws, additional_headers={"Cookie": f"pingset_session={token}"}) as live:
                live.send('{"type": "ping"}')
                assert "pong" in live.recv(timeout=10)
            with pytest.raises(InvalidStatus):                                 # a session that has ended
                connect(f"{ws}?token={MADE_UP}")
            web.cookies.clear()
            web.get("/api/v1/media/med_1", params={"exp": 1, "sig": "5ec2e7" * 10, "download": 1})
            web.get("/api/v1/auth/sso/callback", params={"code": "c0de" * 10, "state": "57a7e" * 8})
            web.get(f"/api/v1/health?tok%65n={token}&wait=25&x={token}")
    finally:
        server.terminate()
        server.wait(20)

    lines = log.read_text()
    for secret in (token, MADE_UP, "5ec2e7" * 10, "c0de" * 10, "57a7e" * 8):
        assert secret not in lines and secret[4:] not in lines, "a secret is in the log"
    # every request still has its line, with who asked and what came of it
    who = r"INFO: +127\.0\.0\.1:\d+ - "
    for line in (
        r'"WebSocket /api/v1/ws\?token=\*\*\*" \[accepted\]',
        r'"WebSocket /api/v1/ws" \[accepted\]',
        r'"WebSocket /api/v1/ws\?token=\*\*\*" 403',
        r'"POST /api/v1/auth/register HTTP/1\.1" 200 OK',
        r'"GET /api/v1/media/med_1\?exp=1&sig=\*\*\*&download=1 HTTP/1\.1" 40\d',
        r'"GET /api/v1/auth/sso/callback\?code=\*\*\*&state=\*\*\* HTTP/1\.1" 4\d\d',
        r'"GET /api/v1/health\?tok%65n=\*\*\*&wait=25&x=pss_\*\*\* HTTP/1\.1" 200 OK',
    ):
        assert re.search(who + line, lines), f"no line like {line}"
    assert "connection open" in lines and f"Uvicorn running on http://127.0.0.1:{port}" in lines
