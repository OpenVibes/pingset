"""Environment-driven configuration for Pingset."""

from __future__ import annotations

import json
import os
import secrets
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .sso import SsoSettings


def _parse_bool(value: str | None, default: bool = False) -> bool:
    if value is None:
        return default
    return value.strip().lower() in {"1", "true", "yes", "on"}


def _parse_ice_servers(raw: str | None) -> list[dict[str, Any]]:
    default_servers: list[dict[str, Any]] = [
        {"urls": "stun:stun.l.google.com:19302"},
    ]
    if not raw or not raw.strip():
        return default_servers
    raw = raw.strip()
    if raw.startswith("["):
        try:
            parsed = json.loads(raw)
            if isinstance(parsed, list):
                return parsed
        except json.JSONDecodeError:
            pass
    urls = [part.strip() for part in raw.split(",") if part.strip()]
    if not urls:
        return default_servers
    return [{"urls": u} for u in urls]


def _load_or_create_secret_key(path: Path) -> bytes:
    if path.exists():
        data = path.read_bytes().strip()
        if len(data) >= 32:
            try:
                os.chmod(path, 0o600)
            except OSError:
                pass
            return data
    key = secrets.token_bytes(32)
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(str(path), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    try:
        os.write(fd, key)
    finally:
        os.close(fd)
    try:
        os.chmod(path, 0o600)
    except OSError:
        pass
    return key


@dataclass(slots=True)
class Settings:
    data_dir: Path
    bind: str = "0.0.0.0"
    port: int = 8850
    registration: str = "open"                      # closed: nobody new without an invitation, not even by single sign-on
    open_registration: bool = True                  # until an admin sets it in the app
    max_upload_mb: int = 100
    ollama_url: str = ""
    ollama_model: str = "qwen2.5:7b"
    ice_servers: list[dict[str, Any]] = field(default_factory=list)
    secret_key: bytes = b""
    tz: str = "UTC"
    notify_url: str = ""
    notify_key: str = ""
    run_background: bool = True
    sso: SsoSettings = field(default_factory=SsoSettings)

    @property
    def db_path(self) -> Path:
        return self.data_dir / "pingset.db"

    @property
    def media_dir(self) -> Path:
        return self.data_dir / "media"

    @property
    def stickers_dir(self) -> Path:
        return self.data_dir / "stickers"

    @property
    def secret_key_path(self) -> Path:
        return self.data_dir / "secret.key"

    @property
    def max_upload_bytes(self) -> int:
        return max(1, self.max_upload_mb) * 1024 * 1024


def load_settings(data_dir_override: str | Path | None = None) -> Settings:
    """Load Pingset settings from environment variables and ensure data directories exist."""
    raw_data = data_dir_override or os.environ.get("PINGSET_DATA")
    if raw_data:
        data_dir = Path(raw_data).expanduser().resolve()
    else:
        data_dir = (Path.home() / ".local" / "share" / "pingset").resolve()

    data_dir.mkdir(parents=True, exist_ok=True)
    (data_dir / "media").mkdir(parents=True, exist_ok=True)
    (data_dir / "stickers").mkdir(parents=True, exist_ok=True)

    secret_key = _load_or_create_secret_key(data_dir / "secret.key")

    port_str = os.environ.get("PINGSET_PORT", "8850").strip()
    try:
        port = int(port_str)
    except ValueError:
        port = 8850

    max_mb_str = os.environ.get("PINGSET_MAX_UPLOAD_MB", "100").strip()
    try:
        max_upload_mb = max(1, int(max_mb_str))
    except ValueError:
        max_upload_mb = 100

    return Settings(
        data_dir=data_dir,
        bind=os.environ.get("PINGSET_BIND", "0.0.0.0").strip() or "0.0.0.0",
        port=port,
        registration=os.environ.get("PINGSET_REGISTRATION", "open").strip().lower(),
        open_registration=_parse_bool(os.environ.get("PINGSET_OPEN_REGISTRATION", "").strip() or None, True),
        max_upload_mb=max_upload_mb,
        ollama_url=os.environ.get("PINGSET_OLLAMA_URL", "").strip().rstrip("/"),
        ollama_model=os.environ.get("PINGSET_OLLAMA_MODEL", "qwen2.5:7b").strip() or "qwen2.5:7b",
        ice_servers=_parse_ice_servers(os.environ.get("PINGSET_ICE_SERVERS")),
        secret_key=secret_key,
        tz=os.environ.get("PINGSET_TZ", "UTC").strip() or "UTC",
        notify_url=os.environ.get("NOTIFY_URL", "").strip().rstrip("/"),
        notify_key=os.environ.get("NOTIFY_KEY", "").strip(),
        sso=SsoSettings.from_env("PINGSET", "pingset"),
    )
