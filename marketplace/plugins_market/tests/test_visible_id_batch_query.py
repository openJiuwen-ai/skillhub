# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""POST /plugins/query-by-visible-ids: filter the market list by a visible asset ID set."""

from __future__ import annotations

import os

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

import pytest
from pydantic import ValidationError
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

from plugins_market.core.viewer_context import ViewerContext
from plugins_market.models.base import Base
from plugins_market.models.market_assets import MarketAssetDB
from plugins_market.repositories.market_assets_repository import MarketAssetRepository
from plugins_market.schemas.plugin import (
    PluginListQuery,
    PluginVisibleIdListRequest,
    VISIBLE_ASSET_IDS_MAX,
)
from plugins_market.services.plugin import list_plugins_service, normalize_visible_asset_ids
from unittest.mock import MagicMock


def _db():
    engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(engine)
    return sessionmaker(bind=engine)()


def _guest() -> ViewerContext:
    return ViewerContext(user_id=None, user_login=None, is_system_admin=False)


def _asset(
    session,
    asset_id: str,
    *,
    status: str = "PUBLISHED",
    visibility: str = "public",
    moderation_status: str | None = "APPROVED",
    plugin_type: str = "skill",
    category_id: str | None = "office-productivity",
    display_name: str | None = None,
    install_count: int = 0,
    name: str | None = None,
    public_latest_version: str | None = "1.0.0",
) -> None:
    session.add(
        MarketAssetDB(
            asset_id=asset_id,
            asset_type="market",
            name=name or asset_id,
            display_name=display_name or asset_id,
            publisher_id="admin",
            publisher_name="admin",
            plugin_type=plugin_type,
            category_id=category_id,
            status=status,
            visibility=visibility,
            moderation_status=moderation_status,
            public_latest_version=public_latest_version,
            install_count=install_count,
        )
    )


def test_normalize_visible_asset_ids_dedupes_and_strips():
    assert normalize_visible_asset_ids(None) is None
    assert normalize_visible_asset_ids([]) == []
    assert normalize_visible_asset_ids(["", "  "]) == []
    assert normalize_visible_asset_ids(["a", " a ", "b", "a"]) == ["a", "b"]


def test_request_rejects_oversized_id_set():
    with pytest.raises(ValidationError):
        PluginVisibleIdListRequest(asset_ids=[f"id-{i}" for i in range(VISIBLE_ASSET_IDS_MAX + 1)])


def test_request_accepts_empty_and_max_set():
    empty = PluginVisibleIdListRequest(asset_ids=[])
    assert empty.asset_ids == []
    body = PluginVisibleIdListRequest(asset_ids=[f"id-{i}" for i in range(VISIBLE_ASSET_IDS_MAX)])
    assert len(body.asset_ids) == VISIBLE_ASSET_IDS_MAX
    assert body.page == 1


def test_list_plugins_intersects_visible_ids_and_keeps_filters():
    session = _db()
    _asset(session, "pub-a", display_name="alpha tool", install_count=30)
    _asset(session, "pub-b", display_name="beta tool", install_count=10)
    _asset(session, "pub-c", display_name="gamma other", install_count=50)
    _asset(session, "off-d", status="OFFLINE", install_count=90)
    _asset(session, "priv-e", visibility="private", install_count=80)
    _asset(session, "pend-f", moderation_status="PENDING", public_latest_version=None, install_count=70)
    session.commit()

    repo = MarketAssetRepository(session)
    query = PluginListQuery(page=1, page_size=20, order_by="install_count", desc=True)
    rows, total = repo.list_plugins(
        query,
        viewer=_guest(),
        asset_ids=["off-d", "pub-c", "missing", "priv-e", "pub-a", "pend-f"],
    )
    ids = [asset.asset_id for asset, _, _ in rows]
    assert total == 2
    assert ids == ["pub-c", "pub-a"]

    rows, total = repo.list_plugins(
        PluginListQuery(page=1, page_size=20, search_keyword="alpha", order_by="install_count"),
        viewer=_guest(),
        asset_ids=["pub-a", "pub-b", "pub-c"],
    )
    assert total == 1
    assert rows[0][0].asset_id == "pub-a"

    _asset(session, "pub-g", category_id="finance-wealth", install_count=5)
    session.commit()
    rows, total = repo.list_plugins(
        PluginListQuery(page=1, page_size=20, category_id="finance-wealth"),
        viewer=_guest(),
        asset_ids=["pub-a", "pub-g", "pub-c"],
    )
    assert total == 1
    assert rows[0][0].asset_id == "pub-g"


def test_list_plugins_paginates_inside_visible_id_set():
    session = _db()
    for i, aid in enumerate(["s1", "s2", "s3", "s4"], start=1):
        _asset(session, aid, install_count=i * 10, display_name=aid)
    session.commit()

    repo = MarketAssetRepository(session)
    query = PluginListQuery(page=2, page_size=2, order_by="install_count", desc=True)
    rows, total = repo.list_plugins(
        query,
        viewer=_guest(),
        asset_ids=["s1", "s2", "s3", "s4", "s-missing"],
    )
    assert total == 4
    assert [asset.asset_id for asset, _, _ in rows] == ["s2", "s1"]


def test_empty_visible_id_set_returns_empty():
    session = _db()
    _asset(session, "pub-a")
    session.commit()
    rows, total = MarketAssetRepository(session).list_plugins(
        PluginListQuery(),
        viewer=_guest(),
        asset_ids=[],
    )
    assert rows == []
    assert total == 0


def test_service_empty_visible_ids_short_circuit():
    data = list_plugins_service(
        query=PluginListQuery(),
        db=MagicMock(),
        storage=MagicMock(),
        viewer=_guest(),
        visible_asset_ids=["", "  "],
    )
    assert data.total == 0
    assert data.items == []
