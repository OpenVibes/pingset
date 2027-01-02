"""A stand-in for the sign-on service, for tests. Accounts kit 1: the same file in every app."""

from __future__ import annotations

import base64
import hashlib
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, parse_qsl, urlsplit


class FakeSso:
    """`with FakeSso() as sso:` then `sso.url` is the provider and `sso.come_back(start_url, person)` the address the browser returns to."""

    def __enter__(self) -> "FakeSso":
        self.codes: dict[str, dict] = {}
        self.calls: list[str] = []
        fake = self

        class H(BaseHTTPRequestHandler):
            def log_message(self, *_: object) -> None: ...

            def say(self, body: dict, status: int = 200) -> None:
                raw = json.dumps(body).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self) -> None:
                fake.calls.append(self.path)
                if self.path == "/.well-known/openid-configuration":
                    return self.say({"issuer": fake.url, "authorization_endpoint": fake.url + "/authorize", "token_endpoint": fake.url + "/token",
                                     "userinfo_endpoint": fake.url + "/userinfo"})
                got = fake.codes.get(self.headers.get("Authorization", "")[7:])
                self.say(got["person"]) if self.path == "/userinfo" and got else self.say({"error": "invalid_token"}, 401)

            def do_POST(self) -> None:
                f = dict(parse_qsl(self.rfile.read(int(self.headers.get("Content-Length", 0))).decode()))
                got = fake.codes.get(f.get("code", ""))
                s256 = base64.urlsafe_b64encode(hashlib.sha256(f.get("code_verifier", "").encode()).digest()).rstrip(b"=").decode()
                if not got or got["used"] or got["challenge"] != s256 or got["back"] != f.get("redirect_uri") or got["client"] != f.get("client_id"):
                    return self.say({"error": "invalid_grant"}, 400)
                got["used"] = True
                self.say({"access_token": f["code"], "token_type": "Bearer"})

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), H)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return self

    def __exit__(self, *_: object) -> None:
        self.server.shutdown()
        self.server.server_close()

    def come_back(self, start: str, person: dict) -> str:
        """What the real service does once somebody is signed in there: path and query of the app's callback."""
        q = {k: v[0] for k, v in parse_qs(urlsplit(start).query).items()}
        assert start.startswith(self.url + "/authorize?") and q["response_type"] == "code" and q["code_challenge_method"] == "S256", start
        code = f"code-{len(self.codes)}"
        self.codes[code] = {"person": person, "challenge": q["code_challenge"], "back": q["redirect_uri"], "client": q["client_id"], "used": False}
        return f"{urlsplit(q['redirect_uri']).path}?code={code}&state={q['state']}"
