# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""ClawHub zip fingerprints must keep dotfiles and names that merely contain '..'."""

from __future__ import annotations

import io
import zipfile

import pytest

from plugins_market.clawhub_compat.fingerprint import hash_skill_zip, sanitize_zip_path


def _zip_bytes(members: dict[str, bytes]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_STORED) as archive:
        for name, payload in members.items():
            archive.writestr(name, payload)
    return buffer.getvalue()


def test_fingerprint_keeps_dotfiles_and_embedded_double_dots() -> None:
    """Dotfiles and names like v1..2.md stay in the fingerprint under their real paths."""
    payload = _zip_bytes(
        {
            "SKILL.md": b"hello",
            ".env": b"TOKEN=a",
            ".github/workflows/ci.yml": b"name: ci\n",
            "notes/v1..2.md": b"notes",
            "..hidden.md": b"hidden",
        }
    )

    rows, _fingerprint = hash_skill_zip(payload)

    assert [row["path"] for row in rows] == [
        "..hidden.md",
        ".env",
        ".github/workflows/ci.yml",
        "SKILL.md",
        "notes/v1..2.md",
    ]


def test_dotfile_bytes_change_the_fingerprint() -> None:
    """Two bundles that differ only in .env must not share a fingerprint."""
    shared = {"SKILL.md": b"---\nname: demo\n---\n"}
    _, fingerprint_a = hash_skill_zip(_zip_bytes({**shared, ".env": b"TOKEN=a"}))
    _, fingerprint_b = hash_skill_zip(_zip_bytes({**shared, ".env": b"TOKEN=b"}))

    assert fingerprint_a != fingerprint_b


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("./SKILL.md", "SKILL.md"),
        ("/SKILL.md", "SKILL.md"),
        (".env", ".env"),
        (".github/workflows/ci.yml", ".github/workflows/ci.yml"),
        ("notes/v1..2.md", "notes/v1..2.md"),
        ("..hidden.md", "..hidden.md"),
        ("dir\\file.md", "dir/file.md"),
    ],
)
def test_sanitize_zip_path_preserves_filename_dots(raw: str, expected: str) -> None:
    """A leading ./ or slash is removed without eating dots inside the filename."""
    assert sanitize_zip_path(raw) == expected


@pytest.mark.parametrize(
    "raw",
    [
        "",
        "/",
        "../secret.md",
        "/../secret.md",
        "foo/../../secret.md",
        "foo/./bar.md",
        "foo//bar.md",
        "././SKILL.md",
        "dir/",
    ],
)
def test_sanitize_zip_path_rejects_traversal_and_ambiguous_segments(raw: str) -> None:
    """Traversal, empty segments, and a leftover dot segment are left out of the fingerprint."""
    assert sanitize_zip_path(raw) is None
