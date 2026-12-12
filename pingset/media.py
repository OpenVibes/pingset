"""Safe media upload handling, MIME detection, and SVG sanitization for Pingset."""

from __future__ import annotations

import io
import mimetypes
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

from PIL import Image

from pingset.db import new_id

VALID_CATEGORIES = {"image", "video", "audio", "pdf", "file", "avatar", "sticker"}

_SAFE_FILENAME_RE = re.compile(r"[^A-Za-z0-9._-]+")
_DANGEROUS_SVG_TAGS = {
    "script",
    "foreignobject",
    "image",
    "iframe",
    "object",
    "embed",
    "audio",
    "video",
    "applet",
    "meta",
    "link",
}
_DANGEROUS_URI_RE = re.compile(r"^\s*(javascript|vbscript|data\s*:\s*text/html)\s*:", re.IGNORECASE)
_EXTERNAL_URL_RE = re.compile(r"^\s*(https?:|//|ftp:|file:|data:)", re.IGNORECASE)
_STYLE_EXTERNAL_RE = re.compile(r"(url\s*\(\s*['\"]?\s*(https?:|//|javascript:|data:)|@import|expression\s*\()", re.IGNORECASE)


class MediaValidationError(ValueError):
    """Raised when an uploaded media file fails validation."""


@dataclass(slots=True)
class StoredMedia:
    media_id: str
    filename: str
    stored_name: str
    mime_type: str
    category: str
    size_bytes: int
    width: int | None
    height: int | None
    duration_ms: int | None


def sanitize_filename(filename: str | None) -> str:
    """Strip directory components and dangerous characters from a filename."""
    if not filename:
        return "file"
    # Replace Windows backslashes as well as POSIX slashes
    base = filename.replace("\\", "/").split("/")[-1]
    base = base.replace("\x00", "").strip()
    if base in {"", ".", ".."}:
        return "file"
    cleaned = _SAFE_FILENAME_RE.sub("_", base)
    cleaned = re.sub(r"\.{2,}", ".", cleaned).lstrip(".")
    if not cleaned:
        return "file"
    if len(cleaned) > 120:
        stem, dot, ext = cleaned.rpartition(".")
        if dot and ext and len(ext) <= 12:
            cleaned = f"{stem[: 120 - len(ext) - 1]}.{ext}"
        else:
            cleaned = cleaned[:120]
    return cleaned


def detect_mime_type(data: bytes, filename: str, declared_content_type: str | None = None) -> str:
    """Detect MIME type using magic bytes, filename extension, and declared content type."""
    head = data[:512]
    stripped_head = head.lstrip()

    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return "image/png"
    if data.startswith(b"\xff\xd8\xff"):
        return "image/jpeg"
    if data.startswith((b"GIF87a", b"GIF89a")):
        return "image/gif"
    if len(data) >= 12 and data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    if data.startswith(b"%PDF-"):
        return "application/pdf"
    if len(data) >= 12 and data[4:8] == b"ftyp":
        if filename.lower().endswith((".m4a", ".aac")):
            return "audio/mp4"
        return "video/mp4"
    if data.startswith(b"\x1a\x45\xdf\xa3"):
        if filename.lower().endswith(".weba"):
            return "audio/webm"
        return "video/webm"
    if data.startswith(b"OggS"):
        return "audio/ogg"
    if len(data) >= 12 and data[:4] == b"RIFF" and data[8:12] == b"WAVE":
        return "audio/wav"
    if data.startswith((b"ID3", b"\xff\xfb", b"\xff\xf3", b"\xff\xf2")):
        return "audio/mpeg"

    lower_head = stripped_head.lower()
    if (
        lower_head.startswith(b"<svg")
        or (lower_head.startswith(b"<?xml") and b"<svg" in data[:2048].lower())
        or filename.lower().endswith(".svg")
    ):
        if b"<svg" in data[:4096].lower():
            return "image/svg+xml"

    guessed, _ = mimetypes.guess_type(filename)
    if guessed:
        return guessed

    if declared_content_type:
        ct = declared_content_type.split(";")[0].strip().lower()
        if ct and "/" in ct and ct != "application/octet-stream":
            return ct

    return "application/octet-stream"


def classify_category(mime_type: str, requested_category: str | None = None) -> str:
    """Classify a file into Pingset's media categories."""
    if requested_category and requested_category in VALID_CATEGORIES:
        if requested_category in {"avatar", "sticker"}:
            return requested_category
    if mime_type == "application/pdf":
        return "pdf"
    if mime_type.startswith("image/"):
        return "image"
    if mime_type.startswith("video/"):
        return "video"
    if mime_type.startswith("audio/"):
        return "audio"
    return "file"


def _local_tag(tag: str) -> str:
    if "}" in tag:
        return tag.split("}", 1)[1].lower()
    return tag.lower()


def _sanitize_svg_element(elem: ET.Element) -> None:
    # Remove disallowed child elements
    for child in list(elem):
        tag_name = _local_tag(child.tag)
        if tag_name in _DANGEROUS_SVG_TAGS:
            elem.remove(child)
            continue
        if tag_name == "style":
            text = child.text or ""
            if _STYLE_EXTERNAL_RE.search(text):
                elem.remove(child)
                continue
        _sanitize_svg_element(child)

    # Clean attributes on this element
    for attr_name in list(elem.attrib.keys()):
        local_attr = _local_tag(attr_name)
        val = elem.attrib.get(attr_name, "")
        # Strip all event handler attributes (on*)
        if local_attr.startswith("on"):
            del elem.attrib[attr_name]
            continue
        # Strip javascript:/vbscript:/data:text/html in any attribute
        if _DANGEROUS_URI_RE.search(val) or "javascript:" in val.lower():
            del elem.attrib[attr_name]
            continue
        # Strip external href / xlink:href / src
        if local_attr in {"href", "src"}:
            if not val.strip().startswith("#") or _EXTERNAL_URL_RE.search(val):
                del elem.attrib[attr_name]
                continue
        # Strip dangerous inline styles
        if local_attr == "style" and _STYLE_EXTERNAL_RE.search(val):
            del elem.attrib[attr_name]
            continue


def sanitize_svg(raw_bytes: bytes) -> bytes:
    """Parse and sanitize SVG content, stripping scripts, event handlers, and external refs."""
    try:
        text = raw_bytes.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise MediaValidationError("SVG must be valid UTF-8") from exc

    # Reject XML DOCTYPE / ENTITY declarations to prevent XXE / entity expansion
    if re.search(r"<!\s*(DOCTYPE|ENTITY)", text, re.IGNORECASE):
        raise MediaValidationError("SVG DOCTYPE and ENTITY declarations are not allowed")

    try:
        ET.register_namespace("", "http://www.w3.org/2000/svg")
        root = ET.fromstring(text)
    except ET.ParseError as exc:
        raise MediaValidationError("Malformed SVG document") from exc

    if _local_tag(root.tag) != "svg":
        raise MediaValidationError("Root element must be <svg>")

    _sanitize_svg_element(root)
    return ET.tostring(root, encoding="utf-8", xml_declaration=False)


def extract_image_dimensions(data: bytes, mime_type: str) -> tuple[int | None, int | None]:
    if not mime_type.startswith("image/") or mime_type == "image/svg+xml":
        return None, None
    try:
        with Image.open(io.BytesIO(data)) as img:
            return int(img.width), int(img.height)
    except Exception:
        return None, None


def store_media_bytes(
    *,
    data: bytes,
    filename: str | None,
    declared_content_type: str | None,
    requested_category: str | None,
    media_dir: Path,
    max_upload_bytes: int,
    duration_ms: int | None = None,
) -> StoredMedia:
    """Validate, sanitize if needed, and store uploaded media bytes on disk."""
    if not data:
        raise MediaValidationError("Uploaded file is empty")
    if len(data) > max_upload_bytes:
        raise MediaValidationError(f"File exceeds maximum size of {max_upload_bytes // (1024 * 1024)} MB")

    safe_name = sanitize_filename(filename)
    mime_type = detect_mime_type(data, safe_name, declared_content_type)

    if mime_type == "image/svg+xml":
        data = sanitize_svg(data)
    elif mime_type in {"text/html", "application/xhtml+xml"}:
        # Never serve uploaded HTML inline; treat as plain binary file
        mime_type = "application/octet-stream"

    category = classify_category(mime_type, requested_category)
    width, height = extract_image_dimensions(data, mime_type)

    media_id = new_id("med_")
    ext = Path(safe_name).suffix.lower()
    if not ext or len(ext) > 12 or not re.match(r"^\.[a-z0-9]+$", ext):
        guessed_ext = mimetypes.guess_extension(mime_type) or ""
        ext = guessed_ext if len(guessed_ext) <= 12 else ""

    stored_name = f"{media_id}{ext}"
    media_dir.mkdir(parents=True, exist_ok=True)
    target_path = (media_dir / stored_name).resolve()
    if media_dir.resolve() not in target_path.parents:
        raise MediaValidationError("Invalid storage path")

    target_path.write_bytes(data)

    return StoredMedia(
        media_id=media_id,
        filename=safe_name,
        stored_name=stored_name,
        mime_type=mime_type,
        category=category,
        size_bytes=len(data),
        width=width,
        height=height,
        duration_ms=duration_ms,
    )


def resolve_media_path(media_dir: Path, stored_name: str) -> Path | None:
    """Safely resolve a stored media file path, preventing path traversal."""
    safe_stored = Path(stored_name).name
    if safe_stored != stored_name:
        return None
    target = (media_dir / safe_stored).resolve()
    if media_dir.resolve() not in target.parents:
        return None
    return target if target.is_file() else None
