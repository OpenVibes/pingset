"""Single sign-on: one account that opens every app. Accounts kit 1: the same file in every app, don't change it here.

Works with Latchwell and with any other OpenID Connect provider. Off until SSO_URL is set:

    SSO_URL            the provider's address, for example http://my-server:8600
    SSO_CLIENT_ID      this app's name there (default: the app's own short name)
    SSO_CLIENT_SECRET  only for providers that want one
    SSO_NAME           what the button says after "Continue with" (default: single sign-on)

Each may also be written with the app's own prefix (KATORI_SSO_URL). The browser goes to the provider and comes back with a
code; this server changes the code for the person's id, name and email (authorization code flow with PKCE).

Who comes back is matched by the provider's own id for them, never by email alone: anyone can write any email into a new
account. If an account with the same email exists here, its password is asked once and the two are connected.
A new person gets an ordinary account, exactly as if they had signed up. Signing in this way never gives admin rights.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import html
import json
import os
import re
import secrets
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Callable

from fastapi import APIRouter, Request
from fastapi.responses import HTMLResponse, JSONResponse, RedirectResponse, Response
from pydantic import BaseModel

FLOW_SECONDS, CODE_SECONDS, MAX_OPEN = 900, 120, 2000
PASSWORD_FIELD = "password"


class SsoError(Exception):
    def __init__(self, detail: str, status: int = 400) -> None:
        super().__init__(detail)
        self.detail, self.status = detail, status


@dataclass
class SsoSettings:
    url: str = ""
    client_id: str = ""
    client_secret: str = ""
    name: str = "single sign-on"

    @classmethod
    def from_env(cls, prefix: str, client_id: str) -> "SsoSettings":
        def e(name: str, default: str = "") -> str:
            return (os.environ.get(f"{prefix}_{name}") or os.environ.get(name) or default).strip()

        return cls(e("SSO_URL").rstrip("/"), e("SSO_CLIENT_ID", client_id), e("SSO_CLIENT_SECRET"), e("SSO_NAME", "single sign-on"))


@dataclass
class Look:
    """How the two small pages of this file look: the app's own colours."""

    app: str
    ground: str = "#151617"
    panel: str = "#1e2021"
    ink: str = "#eceae6"
    accent: str = "#d8b46a"
    on_accent: str = "#151617"
    icon: str = ""                                 # an address on this server, for example /app/favicon.png


@dataclass
class Hooks:
    """What the app does itself.

    linked(issuer, sub)                 the account this identity opens, or None
    link(issuer, sub, user_id, email)   remember it
    find(email)                         the account with this email, or None
    join(email, name)                   make an ordinary account without a password (the very first one owns the server)
    password(email, password, form)     the account if the password is right, else the app's own error, with its throttle
    enter(request, response, user, device)   start a session: sets the cookie, returns {"token", "user"}
    who(request)                        the signed-in account of this browser, or None
    blocked(user)                       whether it is switched off
    extra(user)                         more fields for the password page, as HTML (a second factor), or ""
    """

    linked: Callable[[str, str], dict[str, Any] | None]
    link: Callable[[str, str, Any, str], None]
    find: Callable[[str], dict[str, Any] | None]
    join: Callable[[str, str], dict[str, Any]]
    password: Callable[[str, str, dict[str, str]], dict[str, Any]]
    enter: Callable[[Request, Response, dict[str, Any], str], dict[str, Any]]
    who: Callable[[Request], dict[str, Any] | None]
    blocked: Callable[[dict[str, Any]], bool]
    extra: Callable[[dict[str, Any]], str] = lambda user: ""


@dataclass
class Flow:
    browser: str                                   # hash of this browser's cookie: nobody else can finish the flow
    back: str                                      # redirect_uri, the same at both ends
    next: str
    verifier: str = field(default_factory=lambda: secrets.token_urlsafe(48))
    scheme: str = ""                               # an app on a phone or computer waits for the answer
    challenge: str = ""
    app_state: str = ""
    device: str = ""
    connect: Any = None                            # the signed-in account that wants to be connected
    identity: dict[str, str] | None = None
    until: float = field(default_factory=lambda: time.time() + FLOW_SECONDS)


def _hash(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def _s256(verifier: str) -> str:
    return base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii", "replace")).digest()).rstrip(b"=").decode()


def _device(agent: str) -> str:
    """"Chrome on Mac" for the list of devices."""
    def find(signs: dict[str, str]) -> str:
        return next((name for name, sign in signs.items() if re.search(sign, agent)), "")

    what = find({"Edge": "Edg", "Opera": "OPR/", "Firefox": "Firefox|FxiOS", "Chrome": "Chrome|CriOS", "Safari": "Safari"}) or "Browser"
    where = find({"Android": "Android", "iPhone": "iPhone", "iPad": "iPad", "Mac": "Mac OS X", "Windows": "Windows", "Linux": "Linux|X11"})
    return f"{what} on {where}" if where else what


class _Shelf:
    """A few open things by their secret name, each used once, gone after a while."""

    def __init__(self) -> None:
        self.lock, self.items = threading.Lock(), {}    # type: ignore[var-annotated]

    def put(self, item: Any) -> str:
        key = secrets.token_urlsafe(32)
        with self.lock:
            now = time.time()
            self.items = {k: v for k, v in self.items.items() if v.until > now}
            while len(self.items) >= MAX_OPEN:
                self.items.pop(next(iter(self.items)))
            self.items[_hash(key)] = item
        return key

    def look(self, key: str) -> Any:
        with self.lock:
            item = self.items.get(_hash(key or ""))
        return item if item and item.until > time.time() else None

    def take(self, key: str) -> Any:
        with self.lock:
            item = self.items.pop(_hash(key or ""), None)
        return item if item and item.until > time.time() else None


@dataclass
class _Code:
    user_id: Any
    user: dict[str, Any]
    challenge: str
    device: str
    until: float = field(default_factory=lambda: time.time() + CODE_SECONDS)


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *_: Any, **__: Any) -> None:
        return None


class Provider:
    """The few calls this server makes to the sign-on service. Never follows redirects, reads at most 1 MB."""

    def __init__(self, settings: SsoSettings) -> None:
        self.s, self.found, self.at = settings, {}, 0.0    # type: ignore[var-annotated]
        self.opener = urllib.request.build_opener(_NoRedirect)

    def call(self, url: str, form: dict[str, str] | None = None, headers: dict[str, str] | None = None) -> dict[str, Any]:
        if urllib.parse.urlsplit(url).scheme not in ("http", "https"):
            raise SsoError("The sign-on service gave an address that isn't a web address.", 502)
        data = urllib.parse.urlencode(form).encode() if form is not None else None
        try:
            with self.opener.open(urllib.request.Request(url, data=data, headers={"Accept": "application/json"} | (headers or {})), timeout=8) as r:
                got = json.loads(r.read(1 << 20))
        except urllib.error.HTTPError as e:
            raise SsoError("The sign-on service refused that. Try again.", 502 if e.code >= 500 else 400) from e
        except (OSError, ValueError) as e:
            raise SsoError("The sign-on service can't be reached right now. Sign in with your email and password.", 502) from e
        if not isinstance(got, dict):
            raise SsoError("The sign-on service gave an answer this app doesn't understand.", 502)
        return got

    def addresses(self) -> dict[str, Any]:
        if not self.found or time.time() - self.at > 3600:
            got = self.call(self.s.url + "/.well-known/openid-configuration")
            if str(got.get("issuer", "")).rstrip("/") != self.s.url or not all(got.get(k) for k in ("authorization_endpoint", "token_endpoint", "userinfo_endpoint")):
                raise SsoError("The sign-on service isn't set up for this address.", 502)
            self.found, self.at = got, time.time()
        return self.found

    def start(self, flow: Flow, state: str) -> str:
        return self.addresses()["authorization_endpoint"] + "?" + urllib.parse.urlencode({
            "response_type": "code", "client_id": self.s.client_id, "redirect_uri": flow.back, "scope": "openid email profile",
            "state": state, "code_challenge": _s256(flow.verifier), "code_challenge_method": "S256"})

    def identity(self, flow: Flow, code: str) -> dict[str, str]:
        form = {"grant_type": "authorization_code", "code": code, "redirect_uri": flow.back, "client_id": self.s.client_id, "code_verifier": flow.verifier}
        if self.s.client_secret:
            form["client_secret"] = self.s.client_secret
        token = str(self.call(self.addresses()["token_endpoint"], form).get("access_token") or "")
        me = self.call(self.addresses()["userinfo_endpoint"], headers={"Authorization": f"Bearer {token}"})
        sub, email = str(me.get("sub") or ""), str(me.get("email") or "").strip().lower()
        if not sub or "@" not in email:
            raise SsoError("Your single sign-on account has no email address, and this app needs one.")
        return {"sub": sub, "email": email, "name": str(me.get("name") or "")[:80]}


class Finish(BaseModel):
    code: str
    verifier: str
    device: str = ""


class Sso:
    """`app.include_router(Sso(...).router())`, and `sso.state()` inside the answer of /auth/state."""

    def __init__(self, settings: SsoSettings, hooks: Hooks, look: Look, cookie: str, schemes: tuple[str, ...] = (), home: str = "/app/",
                 prefix: str = "/api/v1/auth/sso") -> None:
        self.s, self.hooks, self.look, self.schemes, self.home, self.prefix = settings, hooks, look, schemes, home, prefix
        self.cookie = f"{cookie}_sso"
        self.provider = Provider(settings)
        self.flows, self.asked, self.codes = _Shelf(), _Shelf(), _Shelf()

    @property
    def on(self) -> bool:
        return bool(self.s.url)

    def state(self) -> dict[str, str] | None:
        """For the sign-in page: null means no button."""
        return {"name": self.s.name, "start": f"{self.prefix}/start"} if self.on else None

    # ------------------------------------------------------------------ going there

    def _origin(self, request: Request) -> str:
        host = request.headers.get("host") or ""
        if not re.fullmatch(r"[A-Za-z0-9.\-]+(:\d+)?|\[[0-9A-Fa-f:]+\](:\d+)?", host):
            raise SsoError("That address can't be used to sign in.")
        proto = request.headers.get("x-forwarded-proto", "").split(",")[0].strip() or request.url.scheme
        return f"{'https' if proto == 'https' else 'http'}://{host}"       # the provider only accepts addresses it knows

    def _next(self, wanted: str) -> str:
        return wanted if re.fullmatch(r"/(?![/\\])[^\s\\]{0,500}", wanted or "") else self.home

    def start(self, request: Request) -> Response:
        if not self.on:
            raise SsoError("Single sign-on isn't set up on this server.", 404)
        q = request.query_params
        mine = request.cookies.get(self.cookie) or ""
        browser = mine if re.fullmatch(r"[\w\-]{43}", mine) else secrets.token_urlsafe(32)
        origin = self._origin(request)
        flow = Flow(_hash(browser), f"{origin}{self.prefix}/callback", self._next(q.get("next", "")))
        if q.get("app"):
            if q["app"] not in self.schemes or not re.fullmatch(r"[\w\-]{43}", q.get("challenge", "")):
                raise SsoError("This app can't sign in that way. Update it and try again.")
            flow.scheme, flow.challenge = q["app"], q["challenge"]
            flow.app_state, flow.device = re.sub(r"[^\w\-]", "", q.get("state", ""))[:100], q.get("device", "").strip()[:80]
        elif q.get("connect"):
            user = self.hooks.who(request)
            if not user:
                raise SsoError("Sign in first, then connect single sign-on.", 401)
            flow.connect = user["id"]
        r = RedirectResponse(self.provider.start(flow, self.flows.put(flow)), 302, headers={"Cache-Control": "no-store"})
        r.set_cookie(self.cookie, browser, max_age=FLOW_SECONDS, httponly=True, samesite="lax", path=self.prefix, secure=origin.startswith("https"))
        return r

    # ------------------------------------------------------------------ coming back

    def _mine(self, request: Request, flow: Flow | None) -> Flow:
        if flow is None or not hmac.compare_digest(flow.browser, _hash(request.cookies.get(self.cookie) or "")):
            raise SsoError("That sign-in took too long or started somewhere else. Try again.")
        return flow

    def callback(self, request: Request) -> Response:
        q = request.query_params
        flow = self._mine(request, self.flows.take(q.get("state", "")))
        if q.get("error") or not q.get("code"):
            raise SsoError("You didn't finish signing in. Try again.")
        flow.identity = self.provider.identity(flow, q["code"])
        who, issuer = flow.identity, self.s.url
        user = self.hooks.linked(issuer, who["sub"])
        if flow.connect is not None:
            now = self.hooks.who(request)
            if now is not None and now["id"] != flow.connect:
                raise SsoError("You signed in as somebody else meanwhile. Try again.")
            if user is not None and user["id"] != flow.connect:
                raise SsoError("That single sign-on account already opens another account here.", 409)
            self.hooks.link(issuer, who["sub"], flow.connect, who["email"])
            return self._page("Connected", self._go(flow.next, "Back to the app"), refresh=flow.next)
        if user is None:
            same = self.hooks.find(who["email"])
            if same is not None:
                return self._ask(flow, same)
            user = self.hooks.join(who["email"], who["name"])
            self.hooks.link(issuer, who["sub"], user["id"], who["email"])
        return self._finish(request, flow, user)

    def connect(self, request: Request, form: dict[str, str]) -> Response:
        """The password of the account that was here first, asked once."""
        flow = self._mine(request, self.asked.take(form.get("ticket", "")))
        who = flow.identity or {}
        same = self.hooks.find(who["email"])
        if same is None:
            raise SsoError("That account is gone. Try again.")
        try:
            user = self.hooks.password(who["email"], form.get(PASSWORD_FIELD, ""), form)
        except Exception as e:
            if not hasattr(e, "detail"):
                raise
            return self._ask(flow, same, str(e.detail), getattr(e, "status", getattr(e, "status_code", 401)))
        self.hooks.link(self.s.url, who["sub"], user["id"], who["email"])
        return self._finish(request, flow, user)

    def _finish(self, request: Request, flow: Flow, user: dict[str, Any]) -> Response:
        if self.hooks.blocked(user):
            raise SsoError("This account is switched off. Ask an admin of this server.", 403)
        if flow.scheme:
            code = self.codes.put(_Code(user["id"], user, flow.challenge, flow.device))
            to = f"{flow.scheme}://sso?" + urllib.parse.urlencode({"code": code} | ({"state": flow.app_state} if flow.app_state else {}))
            # a button, not a jump: browsers open apps only after a touch, and no other app can pick this up unseen
            return self._page(f"You're signed in as {user['email']}", self._go(to, f"Continue in {self.look.app}"))
        r = self._page("Signed in", self._go(flow.next, f"Open {self.look.app}"), refresh=flow.next)
        self.hooks.enter(request, r, user, _device(request.headers.get("user-agent", "")))     # the page itself goes on, so a strict cookie travels along
        return r

    def finish(self, request: Request, response: Response, code: str, verifier: str, device: str) -> dict[str, Any]:
        """The phone or computer app fetches its session with the code and the secret it kept."""
        c = self.codes.take(code)
        if c is None or not hmac.compare_digest(c.challenge, _s256(verifier)):
            raise SsoError("That sign-in is no longer valid. Try again.", 401)
        if self.hooks.blocked(c.user):
            raise SsoError("This account is switched off. Ask an admin of this server.", 403)
        return self.hooks.enter(request, response, c.user, (device or c.device).strip()[:80])

    # ------------------------------------------------------------------ the pages

    @staticmethod
    def _go(to: str, label: str) -> str:
        return f'<a class="go" href="{html.escape(to, quote=True)}">{html.escape(label)}</a>'

    def _ask(self, flow: Flow, same: dict[str, Any], wrong: str = "", status: int = 200) -> Response:
        ticket, email = self.asked.put(flow), html.escape(flow.identity["email"] if flow.identity else "")
        if not (same.get("password") or same.get("password_hash")):
            raise SsoError("Another single sign-on account already opens the account with this email. Ask an admin of this server.", 409)
        body = (f'<p><b>{email}</b> already has an account in {html.escape(self.look.app)}. Enter the password you use there once, and single sign-on opens it from now on.</p>'
                + (f'<p class="wrong" role="alert">{html.escape(wrong)}</p>' if wrong else "")
                + f'<form method="post" action="{self.prefix}/connect"><input type="hidden" name="ticket" value="{ticket}">'
                f'<input type="text" name="username" value="{email}" autocomplete="username" hidden readonly>'
                f'<label>{html.escape(self.look.app)} password<input type="password" name="{PASSWORD_FIELD}" autocomplete="current-password" required autofocus></label>'
                f'{self.hooks.extra(same)}<button class="go">Connect and sign in</button></form>'
                f'<p class="small">Forgot it? An admin of this server can set a new one. <a href="{html.escape(self.home)}">Back</a></p>')
        return self._page("One more step", body, status)

    def _page(self, title: str, body: str, status: int = 200, refresh: str = "") -> HTMLResponse:
        k = self.look
        icon = f'<img src="{html.escape(k.icon, quote=True)}" alt="" width="44" height="44">' if k.icon else ""
        jump = f'<meta http-equiv="refresh" content="0;url={html.escape(refresh, quote=True)}">' if refresh else ""
        return HTMLResponse(
            f'<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">{jump}'
            f'<title>{html.escape(title)} · {html.escape(k.app)}</title><style>'
            f'*{{box-sizing:border-box}}body{{margin:0;min-height:100dvh;display:grid;place-items:center;padding:24px;background:{k.ground};color:{k.ink};'
            'font:16px/1.5 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}'
            f'main{{width:min(400px,100%);background:{k.panel};border-radius:10px;padding:28px}}h1{{font-size:21px;line-height:1.25;margin:14px 0 8px;overflow-wrap:anywhere}}'
            'img{display:block;border-radius:9px}p{margin:0 0 16px;overflow-wrap:anywhere}label{display:block;font-size:14px;margin:0 0 14px}'
            f'input:not([hidden]){{display:block;width:100%;margin-top:6px;padding:11px 12px;font:inherit;color:inherit;background:{k.ground};border:1px solid {k.ink}55;border-radius:7px}}'
            f'.go{{display:block;width:100%;margin-top:18px;padding:12px;border:0;border-radius:7px;background:{k.accent};color:{k.on_accent};font:inherit;font-weight:600;text-align:center;'
            f'text-decoration:none;cursor:pointer}}a{{color:{k.accent}}}.wrong{{border-left:3px solid #e5674f;padding-left:10px}}.small{{font-size:14px;margin:18px 0 0;opacity:.8}}'
            f':focus-visible{{outline:2px solid {k.accent};outline-offset:2px}}</style></head><body><main>{icon}<h1>{html.escape(title)}</h1>{body}</main></body></html>',
            status, headers={"Cache-Control": "no-store", "Referrer-Policy": "no-referrer", "X-Frame-Options": "DENY",
                             "Content-Security-Policy": "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"})

    def _sorry(self, e: Any) -> Response:
        return self._page("That didn't work", f'<p>{html.escape(str(e.detail))}</p>{self._go(self.home, "Back to sign in")}',
                          getattr(e, "status", getattr(e, "status_code", 400)))

    # ------------------------------------------------------------------ the routes

    def router(self) -> APIRouter:
        r = APIRouter(prefix=self.prefix, include_in_schema=False)

        def page(fn: Callable[..., Response], *a: Any) -> Response:
            try:
                return fn(*a)
            except Exception as e:  # noqa: BLE001  (the app's own refusals carry a detail; anything else is a real fault)
                if not hasattr(e, "detail"):
                    raise
                return self._sorry(e)

        @r.get("/start")
        def start(request: Request) -> Response:
            return page(self.start, request)

        @r.get("/callback")
        def callback(request: Request) -> Response:
            return page(self.callback, request)

        @r.post("/connect")
        async def connect(request: Request) -> Response:
            from starlette.concurrency import run_in_threadpool

            body = b""
            async for part in request.stream():
                body += part
                if len(body) > 20_000:
                    return JSONResponse({"detail": "Too long."}, 413)
            form = dict(urllib.parse.parse_qsl(body.decode("utf-8", "replace"), keep_blank_values=True))
            return await run_in_threadpool(page, self.connect, request, form)

        @r.post("/finish")
        def finish(body: Finish, request: Request, response: Response) -> Any:
            try:
                return self.finish(request, response, body.code, body.verifier, body.device)
            except SsoError as e:
                return JSONResponse({"detail": e.detail}, e.status)

        return r

    def open_paths(self) -> tuple[str, ...]:
        """POST paths the app's guard must let through without a session and without its own header."""
        return (f"{self.prefix}/connect", f"{self.prefix}/finish")
