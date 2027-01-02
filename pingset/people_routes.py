"""The People page's REST routes. Accounts kit 1: the same file in every app, don't change it here.

    app.include_router(people_routes.router(people, person, set_password))

person(request)              the signed-in person's account; refuses agent keys, and writes that lack the app's own header
set_password(user_id, new)   the app's own, which also signs other devices out
note(request, what, user)    optional: writes "created", "changed", "removed" … into the app's history
"""

from __future__ import annotations

from typing import Any, Callable

from fastapi import APIRouter, Request
from pydantic import BaseModel

from .people import People


class PersonIn(BaseModel):
    role: str | None = None
    status: str | None = None
    features: list[str] | None = None


class SignupIn(BaseModel):
    approve: bool | None = None
    features: list[str] | None = None


class DeviceIn(BaseModel):
    device: int | str | None = None


def router(people: People, person: Callable[[Request], dict[str, Any]], set_password: Callable[[Any, str], Any], prefix: str = "/api/v1",
           note: Callable[[Request, str, dict[str, Any]], None] = lambda request, what, user: None,
           removed: Callable[[dict[str, Any]], None] = lambda user: None) -> APIRouter:
    r = APIRouter(prefix=prefix, tags=["people"])

    def admin(request: Request) -> dict[str, Any]:
        by = person(request)
        people.need_admin(by)
        return by

    @r.get("/users")
    def everybody(request: Request) -> dict[str, Any]:
        """Everybody with an account, what can be switched on for them, and what new people get."""
        admin(request)
        return people.everybody()

    @r.patch("/users/{user_id}")
    def change(user_id: str, body: PersonIn, request: Request) -> dict[str, Any]:
        """role: admin or member (owner only). status: active or blocked. features: the whole new list."""
        u = people.update(admin(request), user_id, body.role, body.status, body.features)
        note(request, "changed", u)
        return people.everybody()

    @r.delete("/users/{user_id}")
    def remove(user_id: str, request: Request) -> dict[str, Any]:
        u = people.remove(admin(request), user_id)
        removed(u)
        note(request, "removed", u)
        return people.everybody()

    @r.post("/users/{user_id}/sign-out")
    def sign_out(user_id: str, body: DeviceIn, request: Request) -> dict[str, Any]:
        """One device, or all of them without `device`."""
        by, u = admin(request), people.user(user_id)
        if u["id"] != by["id"]:
            people.may_change(by, u)
        people.sign_out(u["id"], body.device)
        return people.everybody()

    @r.post("/users/{user_id}/password")
    def password(user_id: str, request: Request) -> dict[str, Any]:
        """For somebody who forgot theirs: a new random one, shown this once."""
        by, u = admin(request), people.user(user_id)
        people.may_change(by, u)
        new = people.fresh_password(u["id"], set_password)
        note(request, "password", u)
        return {"password": new}

    @r.put("/signup")
    def signup(body: SignupIn, request: Request) -> dict[str, Any]:
        """What people who sign up from now on get, and whether they wait for an admin first."""
        admin(request)
        people.set_signup(body.approve, body.features)
        return people.everybody()

    @r.delete("/auth/sso")
    def disconnect(request: Request) -> dict[str, Any]:
        """Single sign-on no longer opens my account. Needs a password, or there would be no way in."""
        u = person(request)
        people.unlink(u)
        return {"ok": True}

    return r
