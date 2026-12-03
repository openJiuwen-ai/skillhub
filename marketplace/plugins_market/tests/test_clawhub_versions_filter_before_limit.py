# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""ClawHub versions/resolve must filter public visibility before applying the cap."""

from __future__ import annotations

import asyncio
from types import SimpleNamespace

import importlib

clawhub_router = importlib.import_module("plugins_market.clawhub_compat.router")
from plugins_market.core.publish_result import (
    PUBLISH_RESULT_PENDING_MODERATION,
    PUBLISH_RESULT_SUCCESS,
)


def _row(version: str, *, visible: bool, create_time: int, changelog: str | None = None):
    return SimpleNamespace(
        version=version,
        publish_result=PUBLISH_RESULT_SUCCESS if visible else PUBLISH_RESULT_PENDING_MODERATION,
        moderation_status=None,
        create_time=create_time,
        changelog=changelog,
    )


def _item():
    return SimpleNamespace(
        publish_result=PUBLISH_RESULT_SUCCESS,
        public_latest_version="3.0.0",
        asset_id="skill-old",
    )


class _FakeVersionRepo:
    last_limit = None

    def __init__(self, db, rows):
        self._rows = list(rows)
        self.db = db

    def list_versions(self, asset_id, *, limit=None):
        _FakeVersionRepo.last_limit = limit
        rows = list(self._rows)
        if limit is not None and limit > 0:
            return rows[: int(limit)]
        return rows


def _patch_repo(monkeypatch, rows):
    def _factory(db):
        return _FakeVersionRepo(db, rows)

    monkeypatch.setattr(clawhub_router, "MarketAssetVersionRepository", _factory)
    monkeypatch.setattr(clawhub_router, "_find_list_item", lambda slug, db=None, storage=None: _item())
    monkeypatch.setattr(clawhub_router, "_enforce_clawhub_rate_limit", lambda request: None)
    _FakeVersionRepo.last_limit = None


def test_skill_versions_fills_limit_from_older_visible_rows(monkeypatch):
    """Newest unpublished rows must not shrink the page or hide older approved versions."""
    rows = [
        _row("3.0.0", visible=False, create_time=300),
        _row("2.0.0", visible=False, create_time=200),
        _row("1.1.0", visible=True, create_time=110, changelog="approved older"),
        _row("1.0.0", visible=True, create_time=100, changelog="oldest approved"),
    ]
    _patch_repo(monkeypatch, rows)

    result = clawhub_router.clawhub_skill_versions(
        slug="skill-old",
        limit=2,
        db=None,
        storage=None,
    )

    assert [item["version"] for item in result["items"]] == ["1.1.0", "1.0.0"]
    assert _FakeVersionRepo.last_limit is None


def test_skill_versions_still_caps_when_all_rows_are_visible(monkeypatch):
    rows = [_row(f"1.{i}.0", visible=True, create_time=100 - i) for i in range(5)]
    _patch_repo(monkeypatch, rows)

    result = clawhub_router.clawhub_skill_versions(
        slug="skill-old",
        limit=2,
        db=None,
        storage=None,
    )
    assert [item["version"] for item in result["items"]] == ["1.0.0", "1.1.0"]
    assert len(result["items"]) == 2


def test_resolve_matches_visible_version_pushed_out_of_raw_window(monkeypatch):
    """Fingerprint of an older approved version must match even if 25 newer rows are unpublished."""
    hidden = [
        _row(f"2.{i}.0", visible=False, create_time=2000 - i)
        for i in range(clawhub_router.CLAWHUB_RESOLVE_MAX_VERSIONS)
    ]
    target = _row("1.0.0", visible=True, create_time=100)
    _patch_repo(monkeypatch, hidden + [target])

    monkeypatch.setattr(
        clawhub_router,
        "get_download_info",
        lambda **kwargs: SimpleNamespace(download_url="https://example.invalid/skill.zip"),
    )
    monkeypatch.setattr(clawhub_router, "_sync_fetch_bytes", lambda url: b"zip")
    monkeypatch.setattr(clawhub_router, "hash_skill_zip", lambda zip_bytes: ([], "fp-1.0.0"))

    result = asyncio.run(
        clawhub_router.clawhub_resolve(
            request=SimpleNamespace(),
            slug="skill-old",
            fingerprint="fp-1.0.0",
            db=None,
            storage=None,
        )
    )
    assert result["match"] == {"version": "1.0.0"}
    assert result["latestVersion"] == {"version": "1.0.0"}
    assert _FakeVersionRepo.last_limit is None
