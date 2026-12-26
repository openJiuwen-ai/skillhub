# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""ClawHub-compatible zip text fingerprint (aligned with clawhub `hashSkillZip`)."""

from __future__ import annotations

import hashlib
import io
import zipfile

from plugins_market.core.errors import PublishError
from plugins_market.validation.constants import MAX_FILE_SIZE
from plugins_market.validation.zip_utils import DecompressCounter, safe_read_zip_member, validate_zip_safety

# Mirrors `packages/clawhub/src/schema/textFiles.ts` `TEXT_FILE_EXTENSION_SET`.
TEXT_FILE_EXTENSION_SET: frozenset[str] = frozenset(
    {
        "md",
        "mdx",
        "txt",
        "json",
        "json5",
        "yaml",
        "yml",
        "toml",
        "js",
        "cjs",
        "mjs",
        "ts",
        "tsx",
        "jsx",
        "py",
        "sh",
        "rb",
        "go",
        "rs",
        "swift",
        "kt",
        "java",
        "cs",
        "cpp",
        "c",
        "h",
        "hpp",
        "sql",
        "csv",
        "ini",
        "cfg",
        "env",
        "xml",
        "html",
        "css",
        "scss",
        "sass",
        "svg",
    }
)


def sanitize_zip_path(raw: str) -> str | None:
    """Match clawhub ``sanitizeRelPath`` / ``sanitizeZipPath``.

    Strip a leading ``./`` together with any slashes glued to it (JS ``/^\\.\\/+/``),
    then strip **all** leading ``/`` (``str.lstrip("/")``, JS ``/^\\/+/``). Convert
    backslashes to slashes so Windows zip members can still match; clawhub
    ``sanitizeRelPath`` would reject ``\\`` instead.

    Do not reuse ``validation.zip_utils._validate_zip_entry_path`` (or the other
    in-tree segment-``..`` helpers): those raise on publish-time zip-slip, while
    this function must return ``None`` and keep the clawhub rule set (strip
    leading slashes rather than reject absolute paths; reject empty / ``.`` /
    ``..`` segments).

    ``str.lstrip("./")`` also deletes dots that belong to the name (``.env``,
    ``.github``), and a substring ``..`` check drops legitimate names such as
    ``v1..2.md``.
    """
    normalized = raw.replace("\\", "/")
    # One leading "./" plus any slashes glued to it (JS /^\.\/+/), not every leading dot.
    if normalized.startswith("./"):
        index = 1
        while index < len(normalized) and normalized[index] == "/":
            index += 1
        normalized = normalized[index:]
    normalized = normalized.lstrip("/")
    # Same early-out as clawhub sanitizeRelPath; a trailing slash also becomes an
    # empty segment in the check below.
    if not normalized or normalized.endswith("/"):
        return None
    segments = normalized.split("/")
    if any(segment in ("", ".", "..") for segment in segments):
        return None
    return normalized


def _fingerprint_path_sort_key(path: str) -> bytes:
    """UTF-16 code units: JS string ``<`` / default ``sort()`` / ``sortSkillFilesByPath``.

    clawhub ``buildSkillFingerprint`` currently sorts with ``localeCompare``
    (locale-dependent). Code-unit order is stable across runtimes and matches
    the emoji vs U+E000–U+FFFF case that otherwise diverges from Python
    code-point order.
    """
    return path.encode("utf-16-be")


def hash_skill_zip(zip_bytes: bytes) -> tuple[list[dict[str, object]], str]:
    """
    Returns (file_rows, fingerprint_hex) where file_rows have path, sha256, size.
    fingerprint_hex matches clawhub `buildSkillFingerprint(hashSkillZip(...).files)`.
    """
    if len(zip_bytes) > MAX_FILE_SIZE:
        raise PublishError(
            code=400,
            error="zip_too_large",
            message=f"artifact exceeds MAX_FILE_SIZE ({MAX_FILE_SIZE} bytes)",
        )

    hashed: list[dict[str, object]] = []
    with zipfile.ZipFile(io.BytesIO(zip_bytes), "r") as zf:
        validate_zip_safety(zf)
        counter = DecompressCounter()
        for info in zf.infolist():
            if info.filename.endswith("/"):
                continue
            safe = sanitize_zip_path(info.filename)
            if not safe:
                continue
            ext = safe.rsplit(".", 1)[-1].lower() if "." in safe else ""
            if not ext or ext not in TEXT_FILE_EXTENSION_SET:
                continue
            b = safe_read_zip_member(zf, info.filename, counter)
            digest = hashlib.sha256(b).hexdigest()
            hashed.append({"path": safe, "sha256": digest, "size": len(b)})

    # Last zip member wins for a sanitized path. fflate unzipSync last-wins
    # identical raw names via object keys; also collapse ./SKILL.md vs SKILL.md
    # so the file list and fingerprint do not depend on zip entry order.
    by_path: dict[str, dict[str, object]] = {}
    for row in hashed:
        by_path[str(row["path"])] = row
    hashed = sorted(by_path.values(), key=lambda r: _fingerprint_path_sort_key(str(r["path"])))
    payload = "\n".join(f'{r["path"]}:{r["sha256"]}' for r in hashed)
    fingerprint = hashlib.sha256(payload.encode("utf-8")).hexdigest()
    return hashed, fingerprint
