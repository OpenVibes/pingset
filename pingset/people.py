"""Who has an account here, and what each person may do. Accounts kit 1: the same file in every app, don't change it here.

The first account owns the server and may do everything. The owner can make others admins. Everybody else signs up
themselves, never with admin rights, and may use the features an admin switched on for them under Settings, People.
The apps hide what is off, but that is only looks: the server asks `need()` on every route, live connection and agent key.

What the app hands over: its `DB` (q, one, val, x, tx), its error classes, and its own list of features. Rights live in
tables of their own, so an older build of the app still opens the same database.
"""

from __future__ import annotations

import json
import secrets
import sys
import time
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Callable, Iterable

ADMINS = ("owner", "admin")
WAITING_MAX = 50                       # sign-ups nobody has answered yet
NO_ACCESS = "Your account may not do that. An admin can switch it on for you."
WAITS = "Your account waits for an admin to let you in."


@dataclass(frozen=True)
class Feature:
    id: str
    name: str
    about: str
    needs: str | None = None           # makes no sense without this other feature


def _iso(ts: Any) -> str | None:
    if isinstance(ts, str):
        return ts
    return datetime.fromtimestamp(ts, timezone.utc).isoformat(timespec="seconds") if ts else None


class People:
    """Roles, rights and single sign-on links of the accounts in one database.

    errors      the module or class that holds the app's Forbidden, Invalid, NotFound and Conflict
    features    what can be switched on and off for a person, in the order the apps show it
    newcomers   feature ids a new account starts with, until an admin chooses others
    approve     whether new accounts wait for an admin, until an admin chooses otherwise
    sessions    the value of tokens.kind that means "signed in on a device"
    before      the features an account had that was here before this file: before(user). Without it: all of them
    on_change   called with the user id after somebody's rights changed: close their live connections there

    An app that keeps sessions and keys elsewhere than in one table `tokens` makes a subclass with its own devices, keys_of and sign_out.
    """

    def __init__(self, db: Any, errors: Any, features: Iterable[Feature], newcomers: Iterable[str] = (), approve: bool = False,
                 sessions: str = "session", on_change: Callable[[Any], None] | None = None,
                 before: Callable[[dict[str, Any]], Iterable[str]] | None = None) -> None:
        self.db, self.errors, self.features, self.sessions = db, errors, tuple(features), sessions
        self.ids = tuple(f.id for f in self.features)
        self.default = {"approve": approve, "features": self.tidy(newcomers)}
        self.on_change = on_change or (lambda user_id: None)
        self.before = before or (lambda user: self.ids)
        self._prepare()

    # ------------------------------------------------------------------ tables

    def _columns(self, table: str) -> set[str]:
        return {r["name"] for r in self.db.q(f"PRAGMA table_info({table})")}

    def _prepare(self) -> None:
        with self.db.tx():
            users = self._columns("users")
            if "role" not in users:
                self.db.x("ALTER TABLE users ADD COLUMN role TEXT NOT NULL DEFAULT 'member'")
            self.disabled = "disabled" in users
            self.since = "created_at" if "created_at" in users else "created"
            if not self.db.val("SELECT 1 FROM users WHERE role='owner'"):
                self.db.x(f"UPDATE users SET role='owner' WHERE id=(SELECT id FROM users ORDER BY {self.since}, id LIMIT 1)")
            new = not self.db.val("SELECT 1 FROM sqlite_master WHERE type='table' AND name='people'")
            self.db.x("CREATE TABLE IF NOT EXISTS people(user_id PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE, "
                      "status TEXT NOT NULL DEFAULT 'active', features TEXT NOT NULL DEFAULT '', last_seen_at REAL)")
            self.db.x("CREATE TABLE IF NOT EXISTS people_settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            self.db.x("CREATE TABLE IF NOT EXISTS sso_links(issuer TEXT NOT NULL, sub TEXT NOT NULL, user_id NOT NULL REFERENCES users(id) "
                      "ON DELETE CASCADE, email TEXT NOT NULL DEFAULT '', created_at REAL NOT NULL, PRIMARY KEY(issuer, sub))")
            if new:                     # whoever had an account before keeps everything they could do
                for u in self.db.q("SELECT * FROM users"):
                    status = u["status"] if u.get("status") in ("waiting", "blocked") else "active"
                    self.db.x("INSERT INTO people(user_id, status, features) VALUES(?,?,?)", (u["id"], status, ",".join(self.tidy(self.before(u)))))

    def _row(self, user_id: Any) -> dict[str, Any]:
        return self.db.one("SELECT * FROM people WHERE user_id=?", (user_id,)) or {"status": "active", "features": "", "last_seen_at": None}

    # ------------------------------------------------------------------ rights

    def tidy(self, wanted: Iterable[Any]) -> list[str]:
        """Known features only, in our order, together with what they need."""
        got = {str(w) for w in wanted}
        unknown = got - set(self.ids)
        if unknown:
            raise self.errors.Invalid(f"There is no feature called {sorted(unknown)[0]}.")
        for _ in self.features:         # a feature that is needed may need another one itself
            got |= {f.needs for f in self.features if f.id in got and f.needs}
        return [i for i in self.ids if i in got]

    def status(self, user: dict[str, Any]) -> str:
        """active, waiting or blocked. Blocked people can't sign in, and their sessions and keys do nothing."""
        if self.disabled and user.get("disabled"):
            return "blocked"
        return self._row(user["id"])["status"]

    def blocked(self, user: dict[str, Any]) -> bool:
        return self.status(user) == "blocked"

    def is_admin(self, user: dict[str, Any]) -> bool:
        return user.get("role") in ADMINS and self.status(user) == "active"

    def may(self, user: dict[str, Any]) -> frozenset[str]:
        """The features of this person. An agent key may do what its owner may, never more."""
        if self.status(user) != "active":
            return frozenset()
        if user.get("role") in ADMINS:
            return frozenset(self.ids)
        return frozenset(f for f in self._row(user["id"])["features"].split(",") if f in self.ids)

    def can(self, user: dict[str, Any], *features: str) -> bool:
        """Whether any of these is switched on for this person."""
        unknown = set(features) - set(self.ids)
        if unknown:
            raise KeyError(f"no such feature: {sorted(unknown)[0]}")      # a typing mistake in the app, not in the request
        return bool(self.may(user).intersection(features))

    def need(self, user: dict[str, Any], *features: str) -> None:
        if not self.can(user, *features):
            raise self.errors.Forbidden(WAITS if self.status(user) == "waiting" else NO_ACCESS)

    def need_admin(self, user: dict[str, Any]) -> None:
        if not self.is_admin(user):
            raise self.errors.Forbidden("Only an admin can do that.")

    def described(self) -> list[dict[str, Any]]:
        return [{"id": f.id, "name": f.name, "about": f.about, "needs": f.needs} for f in self.features]

    def facts(self, user: dict[str, Any]) -> dict[str, Any]:
        """What the app adds to a user wherever it sends one: `user_out(u) | people.facts(u)`."""
        may = self.may(user)
        return {"role": user.get("role") or "member", "admin": self.is_admin(user), "status": self.status(user),
                "features": [i for i in self.ids if i in may], "sso": bool(self.links_of(user["id"])),
                "has_password": bool(user.get("password") or user.get("password_hash"))}

    # ------------------------------------------------------------------ signing up

    @property
    def signup(self) -> dict[str, Any]:
        """What new people get. Sign-up itself is always open."""
        raw = self.db.val("SELECT value FROM people_settings WHERE key='signup'")
        got = self.default | (json.loads(raw) if raw else {})
        return {"approve": bool(got["approve"]), "features": [f for f in got["features"] if f in self.ids]}

    def set_signup(self, approve: bool | None = None, features: Iterable[str] | None = None) -> dict[str, Any]:
        got = self.signup
        if approve is not None:
            got["approve"] = bool(approve)
        if features is not None:
            got["features"] = self.tidy(features)
        self.db.x("INSERT INTO people_settings(key, value) VALUES('signup', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", (json.dumps(got),))
        return got

    def joined(self, user_id: Any, first: bool = False, features: Iterable[str] | None = None, status: str | None = None) -> None:
        """Call in the transaction that made the account. `first`: the owner. An invitation may name features of its own."""
        s = self.signup
        waits = not first and (status == "waiting" or (status is None and features is None and s["approve"]))
        if waits and self.db.val("SELECT COUNT(*) FROM people WHERE status='waiting'", default=0) >= WAITING_MAX:
            raise self.errors.Forbidden("Too many people are waiting already. Ask an admin of this server.")
        mine = [] if first else s["features"] if features is None else self.tidy(features)
        self.db.x("INSERT OR REPLACE INTO people(user_id, status, features, last_seen_at) VALUES(?,?,?,?)",
                  (user_id, "waiting" if waits else "active", ",".join(mine), time.time()))

    def seen(self, user_id: Any) -> None:
        """Call now and then while a session is used (where the app moves its expiry), not on every request."""
        self.db.x("UPDATE people SET last_seen_at=? WHERE user_id=?", (time.time(), user_id))

    # ------------------------------------------------------------------ what admins do with accounts

    def user(self, user_id: Any) -> dict[str, Any]:
        u = self.db.one("SELECT * FROM users WHERE CAST(id AS TEXT)=?", (str(user_id),))
        if not u:
            raise self.errors.NotFound("No such account.")
        return u

    def by_email(self, email: str) -> dict[str, Any]:
        u = self.db.one("SELECT * FROM users WHERE lower(email)=?", ((email or "").strip().lower(),))
        if not u:
            raise self.errors.NotFound(f"No account with the email {email}.")
        return u

    def devices(self, user_id: Any) -> list[dict[str, Any]]:
        cols = self._columns("tokens")
        made, used, ends = ("created_at" if "created_at" in cols else "created", "last_used_at" if "last_used_at" in cols else "last_used",
                            "expires_at" if "expires_at" in cols else "expires")
        return [{"id": t["id"], "name": t.get("name") or "Browser", "signed_in_at": _iso(t[made]), "last_used_at": _iso(t[used])}
                for t in self.db.q(f"SELECT * FROM tokens WHERE user_id=? AND kind=? AND ({ends} IS NULL OR {ends}>?) ORDER BY {used} DESC",
                                   (user_id, self.sessions, time.time()))]

    def keys_of(self, user_id: Any) -> int:
        """How many agent keys this person has."""
        return self.db.val("SELECT COUNT(*) FROM tokens WHERE user_id=? AND kind!=?", (user_id, self.sessions), 0)

    def everybody(self) -> dict[str, Any]:
        """What the People page shows. For admins only."""
        out = []
        for u in self.db.q(f"SELECT * FROM users ORDER BY role!='owner', role!='admin', {self.since}"):
            row = self._row(u["id"])
            has = self.ids if u.get("role") in ADMINS else [i for i in self.ids if i in row["features"].split(",")]   # also of people who wait
            out.append({"id": u["id"], "email": u["email"], "name": u.get("name") or u["email"].split("@")[0], "created_at": _iso(u[self.since])}
                       | self.facts(u) | {"features": list(has), "devices": self.devices(u["id"]), "keys": self.keys_of(u["id"]), "last_seen_at": _iso(row["last_seen_at"])})
        out.sort(key=lambda p: p["status"] != "waiting")
        return {"users": out, "features": self.described(), "signup": self.signup}

    def may_change(self, by: dict[str, Any], u: dict[str, Any]) -> None:
        self.need_admin(by)
        if u["id"] == by["id"]:
            raise self.errors.Conflict("You can't change your own access.")
        if u["role"] == "owner":
            raise self.errors.Forbidden("Nobody can change the owner's account.")
        if u["role"] == "admin" and by["role"] != "owner":
            raise self.errors.Forbidden("Only the owner can change another admin.")

    def update(self, by: dict[str, Any], user_id: Any, role: str | None = None, status: str | None = None,
               features: Iterable[str] | None = None) -> dict[str, Any]:
        with self.db.tx():
            u = self.user(user_id)
            self.may_change(by, u)
            if role is not None and role != u["role"]:
                if by["role"] != "owner":
                    raise self.errors.Forbidden("Only the owner makes somebody an admin.")
                if role not in ("admin", "member"):
                    raise self.errors.Invalid("role is admin or member.")
                self.db.x("UPDATE users SET role=? WHERE id=?", (role, u["id"]))
            if features is not None:
                self._set(u["id"], features=",".join(self.tidy(features)))
            if status is not None:
                if status not in ("active", "blocked"):
                    raise self.errors.Invalid("status is active or blocked.")
                self._set(u["id"], status=status)
                if self.disabled:
                    self.db.x("UPDATE users SET disabled=? WHERE id=?", (int(status == "blocked"), u["id"]))
                if status == "blocked":
                    self.sign_out(u["id"])
        self.on_change(u["id"])
        return self.user(u["id"])

    def _set(self, user_id: Any, **what: str) -> None:
        self.db.x("INSERT OR IGNORE INTO people(user_id) VALUES(?)", (user_id,))
        for k, v in what.items():
            self.db.x(f"UPDATE people SET {k}=? WHERE user_id=?", (v, user_id))

    def remove(self, by: dict[str, Any], user_id: Any) -> dict[str, Any]:
        """Deletes the account with its sessions and keys. Files the app keeps outside the database are the app's own business."""
        with self.db.tx():
            u = self.user(user_id)
            self.may_change(by, u)
            self.db.x("DELETE FROM users WHERE id=?", (u["id"],))
        self.on_change(u["id"])
        return u

    def fresh_password(self, user_id: Any, set_password: Callable[[Any, str], Any]) -> str:
        """For somebody who forgot theirs: a random one to hand over, shown once. `set_password` is the app's own."""
        new = "-".join(secrets.token_hex(2) for _ in range(5))
        set_password(user_id, new)
        self.on_change(user_id)
        return new

    def sign_out(self, user_id: Any, device: Any = None) -> int:
        n = self.db.x("DELETE FROM tokens WHERE user_id=? AND kind=? AND (? IS NULL OR CAST(id AS TEXT)=?)",
                      (user_id, self.sessions, device, str(device))).rowcount
        self.on_change(user_id)
        return n

    # ------------------------------------------------------------------ single sign-on links

    def linked(self, issuer: str, sub: str) -> dict[str, Any] | None:
        return self.db.one("SELECT users.* FROM sso_links JOIN users ON users.id=sso_links.user_id WHERE issuer=? AND sub=?", (issuer, sub))

    def links_of(self, user_id: Any) -> list[dict[str, Any]]:
        return self.db.q("SELECT issuer, sub, email, created_at FROM sso_links WHERE user_id=?", (user_id,))

    def link(self, issuer: str, sub: str, user_id: Any, email: str = "") -> None:
        """From now on this single sign-on account opens this account. Each account has at most one per issuer."""
        with self.db.tx():
            self.db.x("DELETE FROM sso_links WHERE issuer=? AND (sub=? OR user_id=?)", (issuer, sub, user_id))
            self.db.x("INSERT INTO sso_links(issuer, sub, user_id, email, created_at) VALUES(?,?,?,?,?)", (issuer, sub, user_id, email, time.time()))

    def unlink(self, user: dict[str, Any]) -> None:
        if not (user.get("password") or user.get("password_hash")):
            raise self.errors.Conflict("Set a password first. Without single sign-on it is the only way in.")
        self.db.x("DELETE FROM sso_links WHERE user_id=?", (user["id"],))

    # ------------------------------------------------------------------ the owner, by command

    def give_server_to(self, user_id: Any, old: str = "admin") -> None:
        """Makes this account the owner. The one before becomes an admin, or a member with everything switched on."""
        with self.db.tx():
            u = self.user(user_id)
            for before in self.db.q("SELECT id FROM users WHERE role='owner' AND id!=?", (u["id"],)):
                self._set(before["id"], features=",".join(self.ids))
                self.db.x("UPDATE users SET role=? WHERE id=?", (old, before["id"]))
            self.db.x("UPDATE users SET role='owner' WHERE id=?", (u["id"],))
            self._set(u["id"], status="active", features=",".join(self.ids))
            if self.disabled:
                self.db.x("UPDATE users SET disabled=0 WHERE id=?", (u["id"],))
        self.on_change(u["id"])

    def change_email(self, user_id: Any, email: str) -> None:
        email = (email or "").strip().lower()
        if "@" not in email or "." not in email.split("@")[-1] or " " in email or len(email) > 320:
            raise self.errors.Invalid("That isn't an email address.")
        if self.db.val("SELECT 1 FROM users WHERE lower(email)=? AND id!=?", (email, user_id)):
            raise self.errors.Conflict("Another account has this email.")
        self.db.x("UPDATE users SET email=? WHERE id=?", (email, user_id))


# ---------------------------------------------------------------------- the command on the server

def add_command(sub: Any) -> None:
    """`<app> admin …` for whoever has the server itself. `sub` is the app's argparse subparsers object."""
    p = sub.add_parser("admin", help="accounts: who owns this server, and what each person may do")
    c = p.add_subparsers(dest="admin_cmd", required=True)
    c.add_parser("list", help="every account with its role and rights")
    g = c.add_parser("give", help="make an account the owner of this server")
    g.add_argument("email")
    g.add_argument("--old", choices=("admin", "member"), default="admin", help="what the owner before becomes")
    for name, about in (("promote", "make an account an admin"), ("demote", "take admin rights away"), ("block", "switch an account off"),
                        ("unblock", "switch it on again"), ("password", "set a new random password and print it")):
        c.add_parser(name, help=about).add_argument("email")
    n = c.add_parser("email", help="change an account's email address")
    n.add_argument("email")
    n.add_argument("new")
    f = c.add_parser("allow", help="set what an account may do: feature ids, or all, or none")
    f.add_argument("email")
    f.add_argument("features", nargs="+")
    s = c.add_parser("sso", help="let a single sign-on account open this account")
    s.add_argument("email", help="the account here; `owner` means the owner")
    s.add_argument("--issuer", required=True)
    s.add_argument("--sub", required=True)
    s.add_argument("--sso-email", default="")


def run_command(a: Any, people: People, set_password: Callable[[Any, str], Any]) -> int:
    """Runs `admin …`. `set_password(user_id, new)` is the app's own, which also signs other devices out."""
    try:
        return _run(a, people, set_password)
    except Exception as e:  # noqa: BLE001  (only the app's own refusals have a detail)
        if not hasattr(e, "detail"):
            raise
        print(e.detail, file=sys.stderr)
        return 1


def _run(a: Any, people: People, set_password: Callable[[Any, str], Any]) -> int:
    if a.admin_cmd == "list":
        for u in people.everybody()["users"]:
            marks = [m for m in (u["status"] if u["status"] != "active" else "", "single sign-on" if u["sso"] else "") if m]
            may = "may do everything" if u["admin"] else ("may: " + (", ".join(u["features"]) or "nothing yet")) if people.ids else ""
            print("  ".join(x for x in (f"{u['role']:6}", u["email"], may, f"({', '.join(marks)})" if marks else "") if x))
        return 0
    if a.admin_cmd == "sso" and a.email == "owner":
        u = people.db.one("SELECT * FROM users WHERE role='owner'")
        if not u:
            raise people.errors.NotFound("This server has no owner yet.")
    else:
        u = people.by_email(a.email)
    if a.admin_cmd == "give":
        people.give_server_to(u["id"], a.old)
        print(f"{u['email']} owns this server now. The owner before is {'an admin' if a.old == 'admin' else 'a member'}.")
    elif a.admin_cmd == "password":
        new = people.fresh_password(u["id"], set_password)
        print(f"New password for {u['email']}: {new}\nOther devices were signed out. Change it after signing in.")
    elif a.admin_cmd == "email":
        people.change_email(u["id"], a.new)
        print(f"{u['email']} is {a.new.strip().lower()} now.")
    elif a.admin_cmd == "sso":
        people.link(a.issuer.rstrip("/"), a.sub, u["id"], a.sso_email)
        print(f"Single sign-on opens {u['email']} now.")
    else:
        if u["role"] == "owner":
            raise people.errors.Conflict("This account owns the server. Use `admin give` to give it to somebody else first.")
        if a.admin_cmd in ("promote", "demote"):
            people.db.x("UPDATE users SET role=? WHERE id=?", ("admin" if a.admin_cmd == "promote" else "member", u["id"]))
            people.on_change(u["id"])
        elif a.admin_cmd == "allow":
            wanted = people.ids if a.features == ["all"] else () if a.features == ["none"] else [f for x in a.features for f in x.split(",") if f]
            people._set(u["id"], features=",".join(people.tidy(wanted)))
            people.on_change(u["id"])
        else:
            people.update({"id": None, "role": "owner", "disabled": 0}, u["id"], status="blocked" if a.admin_cmd == "block" else "active")
        print(f"Done: {u['email']}.")
    return 0
