"""Built-in SVG sticker packs and custom sticker pack management for Pingset."""

from __future__ import annotations

from typing import Any

from pingset.auth import sign_media_url
from pingset.db import Database, new_id, utc_now_iso

# 2 built-in packs, 8 crisp geometric/expressive SVG stickers each (zero external links)
BUILTIN_PACKS: list[dict[str, Any]] = [
    {
        "id": "pack_everyday",
        "name": "Everyday",
        "stickers": [
            {
                "id": "stk_ev_wave",
                "label": "Wave",
                "emoji": "👋",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FEF3C7"/>'
                    '<circle cx="64" cy="66" r="34" fill="#F59E0B"/>'
                    '<circle cx="52" cy="58" r="5" fill="#1F2937"/>'
                    '<circle cx="76" cy="58" r="5" fill="#1F2937"/>'
                    '<path d="M48 76 Q64 90 80 76" fill="none" stroke="#1F2937" stroke-width="5" stroke-linecap="round"/>'
                    '<path d="M22 44 Q16 32 26 24" fill="none" stroke="#D97706" stroke-width="5" stroke-linecap="round"/>'
                    '<path d="M106 44 Q112 32 102 24" fill="none" stroke="#D97706" stroke-width="5" stroke-linecap="round"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_thumbs",
                "label": "Nice",
                "emoji": "👍",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#DCFCE7"/>'
                    '<rect x="30" y="58" width="18" height="40" rx="6" fill="#16A34A"/>'
                    '<path d="M52 58 L66 32 Q72 24 78 30 Q82 36 76 52 L94 52 Q102 52 100 62 L94 90 Q92 98 82 98 L52 98 Z" fill="#22C55E"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_heart",
                "label": "Love",
                "emoji": "❤️",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FFE4E6"/>'
                    '<path d="M64 100 C64 100 26 76 26 48 C26 34 38 26 50 26 C57 26 62 31 64 36 C66 31 71 26 78 26 C90 26 102 34 102 48 C102 76 64 100 64 100 Z" fill="#E11D48"/>'
                    '<circle cx="46" cy="44" r="6" fill="#FDA4AF" opacity="0.7"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_laugh",
                "label": "Haha",
                "emoji": "😄",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FEF9C3"/>'
                    '<circle cx="64" cy="64" r="38" fill="#FACC15"/>'
                    '<path d="M44 54 Q50 46 56 54" fill="none" stroke="#1F2937" stroke-width="5" stroke-linecap="round"/>'
                    '<path d="M72 54 Q78 46 84 54" fill="none" stroke="#1F2937" stroke-width="5" stroke-linecap="round"/>'
                    '<path d="M44 68 Q64 96 84 68 Z" fill="#1F2937"/>'
                    '<path d="M52 78 Q64 88 76 78" fill="#F43F5E"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_sparkle",
                "label": "Sparkle",
                "emoji": "✨",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#EDE9FE"/>'
                    '<path d="M64 18 L74 54 L110 64 L74 74 L64 110 L54 74 L18 64 L54 54 Z" fill="#7C3AED"/>'
                    '<circle cx="96" cy="32" r="7" fill="#A78BFA"/>'
                    '<circle cx="32" cy="96" r="5" fill="#A78BFA"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_coffee",
                "label": "Coffee",
                "emoji": "☕",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FFEDD5"/>'
                    '<rect x="30" y="50" width="54" height="44" rx="10" fill="#9A3412"/>'
                    '<path d="M84 58 H94 Q104 58 104 70 Q104 82 94 82 H84" fill="none" stroke="#9A3412" stroke-width="7"/>'
                    '<path d="M44 40 Q48 30 44 22" fill="none" stroke="#EA580C" stroke-width="4" stroke-linecap="round"/>'
                    '<path d="M62 40 Q66 30 62 22" fill="none" stroke="#EA580C" stroke-width="4" stroke-linecap="round"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_party",
                "label": "Celebrate",
                "emoji": "🎉",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FCE7F3"/>'
                    '<polygon points="30,98 54,42 86,74" fill="#EC4899"/>'
                    '<circle cx="76" cy="34" r="7" fill="#F59E0B"/>'
                    '<circle cx="96" cy="52" r="6" fill="#06B6D4"/>'
                    '<rect x="52" y="24" width="10" height="10" rx="2" fill="#8B5CF6"/>'
                    '<rect x="92" y="76" width="10" height="10" rx="2" fill="#10B981"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_ev_check",
                "label": "Got It",
                "emoji": "✅",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#D1FAE5"/>'
                    '<circle cx="64" cy="64" r="38" fill="#059669"/>'
                    '<path d="M45 65 L58 78 L84 50" fill="none" stroke="#FFFFFF" stroke-width="9" stroke-linecap="round" stroke-linejoin="round"/>'
                    "</svg>"
                ),
            },
        ],
    },
    {
        "id": "pack_signals",
        "name": "Signals",
        "stickers": [
            {
                "id": "stk_sig_ping",
                "label": "Ping",
                "emoji": "📡",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#E0F2FE"/>'
                    '<circle cx="64" cy="64" r="40" fill="none" stroke="#38BDF8" stroke-width="6" opacity="0.5"/>'
                    '<circle cx="64" cy="64" r="26" fill="none" stroke="#0284C7" stroke-width="6" opacity="0.8"/>'
                    '<circle cx="64" cy="64" r="12" fill="#0369A1"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_omw",
                "label": "On My Way",
                "emoji": "🏃",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#DBEAFE"/>'
                    '<path d="M26 64 H92" stroke="#2563EB" stroke-width="10" stroke-linecap="round"/>'
                    '<path d="M72 40 L98 64 L72 88" fill="none" stroke="#2563EB" stroke-width="10" stroke-linecap="round" stroke-linejoin="round"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_locked",
                "label": "Private",
                "emoji": "🔒",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#E2E8F0"/>'
                    '<path d="M44 56 V44 A20 20 0 0 1 84 44 V56" fill="none" stroke="#334155" stroke-width="9" stroke-linecap="round"/>'
                    '<rect x="34" y="56" width="60" height="44" rx="10" fill="#0F172A"/>'
                    '<circle cx="64" cy="76" r="6" fill="#38BDF8"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_call",
                "label": "Call Me",
                "emoji": "📞",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#CCFBF1"/>'
                    '<circle cx="64" cy="64" r="38" fill="#0D9488"/>'
                    '<path d="M48 44 L56 44 L60 56 L53 61 C56 68 60 72 67 75 L72 68 L84 72 L84 80 C84 84 80 86 76 86 C56 84 44 72 42 52 C42 48 44 44 48 44 Z" fill="#FFFFFF"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_idea",
                "label": "Idea",
                "emoji": "💡",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#FEF3C7"/>'
                    '<circle cx="64" cy="54" r="26" fill="#F59E0B"/>'
                    '<rect x="52" y="78" width="24" height="14" rx="4" fill="#78350F"/>'
                    '<rect x="56" y="94" width="16" height="8" rx="3" fill="#92400E"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_rocket",
                "label": "Shipped",
                "emoji": "🚀",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#E0E7FF"/>'
                    '<path d="M64 22 C80 34 86 58 82 82 L64 74 L46 82 C42 58 48 34 64 22 Z" fill="#4F46E5"/>'
                    '<circle cx="64" cy="52" r="8" fill="#E0E7FF"/>'
                    '<path d="M54 84 L64 106 L74 84 Z" fill="#F97316"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_pause",
                "label": "One Sec",
                "emoji": "⏸️",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#F3E8FF"/>'
                    '<circle cx="64" cy="64" r="38" fill="#9333EA"/>'
                    '<rect x="48" y="44" width="11" height="40" rx="4" fill="#FFFFFF"/>'
                    '<rect x="69" y="44" width="11" height="40" rx="4" fill="#FFFFFF"/>'
                    "</svg>"
                ),
            },
            {
                "id": "stk_sig_done",
                "label": "Done",
                "emoji": "🏁",
                "svg": (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">'
                    '<rect width="128" height="128" rx="28" fill="#F1F5F9"/>'
                    '<rect x="34" y="28" width="8" height="72" rx="4" fill="#0F172A"/>'
                    '<rect x="42" y="30" width="52" height="36" rx="4" fill="#0F172A"/>'
                    '<rect x="42" y="30" width="13" height="18" fill="#FFFFFF"/>'
                    '<rect x="68" y="30" width="13" height="18" fill="#FFFFFF"/>'
                    '<rect x="55" y="48" width="13" height="18" fill="#FFFFFF"/>'
                    '<rect x="81" y="48" width="13" height="18" fill="#FFFFFF"/>'
                    "</svg>"
                ),
            },
        ],
    },
]


def seed_builtin_stickers(db: Database) -> None:
    """Idempotently seed the built-in Everyday and Signals sticker packs."""
    now = utc_now_iso()
    with db.connect() as conn:
        for pack in BUILTIN_PACKS:
            conn.execute(
                """
                INSERT OR IGNORE INTO sticker_packs(id, name, owner_id, built_in, created_at)
                VALUES (?, ?, NULL, 1, ?)
                """,
                (pack["id"], pack["name"], now),
            )
            for item in pack["stickers"]:
                conn.execute(
                    """
                    INSERT OR IGNORE INTO stickers(id, pack_id, label, emoji, media_id, svg_data, created_at)
                    VALUES (?, ?, ?, ?, NULL, ?, ?)
                    """,
                    (item["id"], pack["id"], item["label"], item["emoji"], item["svg"], now),
                )


def serialize_sticker(
    row: Any,
    *,
    secret_key: bytes,
    viewer_media_salt: str,
    viewer_id: str | None = None,
) -> dict[str, Any]:
    if row["media_id"]:
        url = sign_media_url(
            row["media_id"],
            secret_key,
            viewer_media_salt,
            uid=viewer_id,
        )
    else:
        url = f"/api/v1/stickers/items/{row['id']}/asset"
    return {
        "id": row["id"],
        "pack_id": row["pack_id"],
        "label": row["label"],
        "emoji": row["emoji"] or "",
        "url": url,
    }


def list_sticker_packs(
    db: Database,
    *,
    secret_key: bytes,
    viewer_media_salt: str,
    viewer_id: str | None = None,
    everybody: bool = True,
) -> list[dict[str, Any]]:
    """The built-in packs and people's own; without `everybody` only the viewer's own."""
    packs = db.fetchall(
        "SELECT * FROM sticker_packs WHERE built_in = 1 OR ? OR owner_id = ? ORDER BY built_in DESC, created_at ASC",
        (int(everybody), viewer_id),
    )
    stickers = db.fetchall("SELECT * FROM stickers ORDER BY created_at ASC, id ASC")
    by_pack: dict[str, list[dict[str, Any]]] = {}
    for st in stickers:
        by_pack.setdefault(st["pack_id"], []).append(
            serialize_sticker(
                st,
                secret_key=secret_key,
                viewer_media_salt=viewer_media_salt,
                viewer_id=viewer_id,
            )
        )
    return [
        {
            "id": p["id"],
            "name": p["name"],
            "built_in": bool(p["built_in"]),
            "stickers": by_pack.get(p["id"], []),
        }
        for p in packs
    ]


def create_sticker_pack(db: Database, *, name: str, owner_id: str) -> dict[str, Any]:
    pack_id = new_id("pack_")
    now = utc_now_iso()
    db.execute(
        "INSERT INTO sticker_packs(id, name, owner_id, built_in, created_at) VALUES (?, ?, ?, 0, ?)",
        (pack_id, name.strip(), owner_id, now),
    )
    return {
        "id": pack_id,
        "name": name.strip(),
        "built_in": False,
        "stickers": [],
    }
