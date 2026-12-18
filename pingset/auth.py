"""Authentication, scrypt password hashing, tokens, and signed media URLs."""

from __future__ import annotations

import hashlib
import hmac
import secrets
import time
from datetime import datetime, timedelta, timezone
from urllib.parse import urlencode

SESSION_PREFIX = "pss_"
API_KEY_PREFIX = "psk_"
BOT_KEY_PREFIX = "psb_"
SESSION_TTL_DAYS = 30
DEFAULT_MEDIA_URL_TTL = 86400  # 24 hours

SCRYPT_N = 2**14
SCRYPT_R = 8
SCRYPT_P = 1
SCRYPT_DKLEN = 32


def hash_password(password: str) -> str:
    """Hash a password using hashlib.scrypt with a random 16-byte salt."""
    salt = secrets.token_bytes(16)
    dk = hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt,
        n=SCRYPT_N,
        r=SCRYPT_R,
        p=SCRYPT_P,
        dklen=SCRYPT_DKLEN,
    )
    return f"scrypt${SCRYPT_N}${SCRYPT_R}${SCRYPT_P}${salt.hex()}${dk.hex()}"


def verify_password(password: str, stored_hash: str) -> bool:
    """Verify a password against a stored scrypt hash in constant time."""
    try:
        parts = stored_hash.split("$")
        if len(parts) != 6 or parts[0] != "scrypt":
            return False
        n = int(parts[1])
        r = int(parts[2])
        p = int(parts[3])
        salt = bytes.fromhex(parts[4])
        expected = bytes.fromhex(parts[5])
        derived = hashlib.scrypt(
            password.encode("utf-8"),
            salt=salt,
            n=n,
            r=r,
            p=p,
            dklen=len(expected),
        )
        return hmac.compare_digest(derived, expected)
    except Exception:
        return False


def hash_token(token: str) -> str:
    """Return hex SHA-256 hash of a session token or API key."""
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def generate_session_token() -> str:
    return f"{SESSION_PREFIX}{secrets.token_urlsafe(32)}"


def generate_api_key() -> str:
    return f"{API_KEY_PREFIX}{secrets.token_urlsafe(32)}"


def generate_bot_key() -> str:
    return f"{BOT_KEY_PREFIX}{secrets.token_urlsafe(32)}"


def generate_media_salt() -> str:
    return secrets.token_hex(16)


def generate_invite_code() -> str:
    return secrets.token_urlsafe(9).replace("-", "").replace("_", "")[:12].upper()


def session_expiry_iso(days: int = SESSION_TTL_DAYS) -> str:
    return (datetime.now(timezone.utc) + timedelta(days=days)).strftime("%Y-%m-%dT%H:%M:%S.%fZ")


def is_expired_iso(iso_ts: str | None) -> bool:
    if not iso_ts:
        return False
    try:
        dt = datetime.fromisoformat(iso_ts.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt <= datetime.now(timezone.utc)
    except ValueError:
        return True


def compute_media_signature(
    media_id: str,
    exp: int,
    secret_key: bytes,
    media_salt: str,
    uid: str | None = None,
) -> str:
    """Compute HMAC-SHA256 signature for a media URL using secret_key + user.media_salt."""
    signing_key = secret_key + media_salt.encode("utf-8")
    message = f"{media_id}:{exp}:{uid}" if uid else f"{media_id}:{exp}"
    return hmac.new(signing_key, message.encode("utf-8"), hashlib.sha256).hexdigest()


def sign_media_url(
    media_id: str,
    secret_key: bytes,
    media_salt: str,
    *,
    uid: str | None = None,
    ttl_seconds: int = DEFAULT_MEDIA_URL_TTL,
    download: bool = False,
) -> str:
    """Build a signed relative URL for GET /api/v1/media/{media_id}."""
    exp = int(time.time()) + ttl_seconds
    sig = compute_media_signature(media_id, exp, secret_key, media_salt, uid=uid)
    params: dict[str, str | int] = {"exp": exp, "sig": sig}
    if uid:
        params["uid"] = uid
    if download:
        params["download"] = 1
    return f"/api/v1/media/{media_id}?{urlencode(params)}"


def verify_media_signature(
    media_id: str,
    exp: int,
    sig: str,
    secret_key: bytes,
    media_salt: str,
    uid: str | None = None,
) -> bool:
    """Verify an expiring media URL signature in constant time."""
    if exp < int(time.time()):
        return False
    expected = compute_media_signature(media_id, exp, secret_key, media_salt, uid=uid)
    return hmac.compare_digest(expected, sig)
