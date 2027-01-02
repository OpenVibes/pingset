"""The server's log, without anything in it that would let its reader in.

Some addresses carry a secret: the live connection its session (`/api/v1/ws?token=…`), a file's link its signature, the way
back from single sign-on its code. Uvicorn writes whole addresses, so every finished line goes through `clean` first.
"""

from __future__ import annotations

import copy
import logging
import re
from typing import Any
from urllib.parse import unquote_plus

from uvicorn.config import LOGGING_CONFIG
from uvicorn.logging import AccessFormatter, DefaultFormatter

from pingset.auth import API_KEY_PREFIX, BOT_KEY_PREFIX, SESSION_PREFIX

SECRET = {"token", "sig", "code", "state"}         # names in an address whose value stays out of the log
HIDDEN = "***"
_IN_ADDRESS = re.compile(r'([?&])([^=&\s"]+)=[^&\s"]*')
_OURS = re.compile(f"({SESSION_PREFIX}|{API_KEY_PREFIX}|{BOT_KEY_PREFIX})" + r"[\w\-]{8,}")      # wherever one stands, as in a header


def clean(text: str) -> str:
    text = _IN_ADDRESS.sub(lambda m: f"{m[1]}{m[2]}={HIDDEN}" if unquote_plus(m[2]).lower() in SECRET else m[0], text)
    return _OURS.sub(lambda m: m[1] + HIDDEN, text)


class Clean(logging.Formatter):
    """Writes a line the way another formatter does, then cleans it."""

    def __init__(self, inner: logging.Formatter) -> None:
        super().__init__()
        self.inner = inner

    def format(self, record: logging.LogRecord) -> str:
        return clean(self.inner.format(record))


def log_config() -> dict[str, Any]:
    """Uvicorn's own log settings with clean lines. Call it after the app was made: the MCP library logs through a handler of its own."""
    for handler in logging.getLogger().handlers:
        if not isinstance(handler.formatter, Clean):
            handler.setFormatter(Clean(handler.formatter or logging.Formatter()))
    config = copy.deepcopy(LOGGING_CONFIG)
    config["formatters"]["default"]["()"] = lambda **how: Clean(DefaultFormatter(**how))
    config["formatters"]["access"]["()"] = lambda **how: Clean(AccessFormatter(**how))
    return config
