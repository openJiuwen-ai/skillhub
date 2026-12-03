# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""POST /plugins/batch-delete: delete multiple assets in one request."""

from __future__ import annotations

import os
from unittest.mock import MagicMock

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

import pytest
from fastapi import HTTPException
from pydantic import ValidationError
from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker

from plugins_market.core.auth import AuthContext
from plugins_market.models.base import Base
from plugins_market.models.market_assets import MarketAssetDB, MarketAssetVersionDB
from plugins_market.repositories.market_assets_repository import MarketAssetRepository
from plugins_market.schemas.plugin import (
    BATCH_DELETE_ASSET_IDS_MAX,
    PluginBatchDeleteRequest,
)
from plugins_market.services.plugin import (
    delete_plugins_batch_service,
    normalize_batch_delete_asset_ids,
)


def _db():
    engine = create_engine("sqlite:///:memory:")
    Base.metadata.create_all(engine)
    return sessionmaker(bind=engine)()


def _storage():
    storage = MagicMock()
    storage.delete_prefix.return_value = {"success": True}
    return storage


def _admin() -> AuthContext:
    return AuthContext(is_admin=True, acting_user_id="admin", acting_user_name="admin")


def _user(user_id: str = "user-1") -> AuthContext:
    return AuthContext(is_admin=False, acting_user_id=user_id, acting_user_name=user_id)


def _asset_with_version(
    session,
    asset_id: str,
    *,
    publisher_id: str = "admin",
    plugin_type: str = "skill",
    version: str = "1.0.0",
) -> None:
    session.add(
        MarketAssetDB(
            asset_id=asset_id,
            asset_type="market",
            name=asset_id,
            display_name=asset_id,
            publisher_id=publisher_id,
            publisher_name=publisher_id,
            plugin_type=plugin_type,
            status="PUBLISHED",
            visibility="public",
            moderation_status="APPROVED",
            public_latest_version=version,
            latest_version=version,
        )
    )
    session.add(
        MarketAssetVersionDB(
            version_id=f"{asset_id}-{version}",
            asset_id=asset_id,
            version=version,
            status="ACTIVE",
            file_path=f"skills/{asset_id}/{version}/pkg.zip",
        )
    )


def test_normalize_batch_delete_asset_ids_dedupes_and_strips():
    assert normalize_batch_delete_asset_ids(["", "  "]) == []
    assert normalize_batch_delete_asset_ids(["a", " a ", "b", "a"]) == ["a", "b"]


def test_request_rejects_empty_and_oversized_id_set():
    with pytest.raises(ValidationError):
        PluginBatchDeleteRequest(asset_ids=[])
    with pytest.raises(ValidationError):
        PluginBatchDeleteRequest(asset_ids=[f"id-{i}" for i in range(BATCH_DELETE_ASSET_IDS_MAX + 1)])


def test_admin_batch_deletes_multiple_assets_and_skips_missing():
    session = _db()
    _asset_with_version(session, "a1")
    _asset_with_version(session, "a2")
    _asset_with_version(session, "a3")
    session.commit()
    repo = MarketAssetRepository(session)

    data = delete_plugins_batch_service(
        asset_ids=["a1", "missing", "a3", "a1"],
        auth=_admin(),
        db=session,
        storage=_storage(),
    )
    assert data.total == 3
    assert data.succeeded == 2
    assert data.failed == 1
    by_id = {item.asset_id: item for item in data.items}
    assert by_id["a1"].ok is True
    assert by_id["a1"].skill_name == "a1"
    assert by_id["a1"].skill_display_name == "a1"
    assert by_id["a3"].ok is True
    assert by_id["missing"].ok is False
    assert by_id["missing"].error == "plugin_not_found"
    assert repo.get_by_asset_id("a1") is None
    assert repo.get_by_asset_id("a3") is None
    assert repo.get_by_asset_id("a2") is not None


def test_owner_can_delete_own_assets_but_not_others():
    session = _db()
    _asset_with_version(session, "mine", publisher_id="user-1")
    _asset_with_version(session, "theirs", publisher_id="user-2")
    session.commit()
    repo = MarketAssetRepository(session)

    data = delete_plugins_batch_service(
        asset_ids=["mine", "theirs"],
        auth=_user("user-1"),
        db=session,
        storage=_storage(),
    )
    assert data.succeeded == 1
    assert data.failed == 1
    by_id = {item.asset_id: item for item in data.items}
    assert by_id["mine"].ok is True
    assert by_id["theirs"].ok is False
    assert by_id["theirs"].error == "permission_denied"
    assert repo.get_by_asset_id("mine") is None
    assert repo.get_by_asset_id("theirs") is not None


def test_storage_failure_does_not_remove_asset_or_stop_the_batch():
    session = _db()
    _asset_with_version(session, "bad")
    _asset_with_version(session, "good")
    session.commit()
    storage = MagicMock()
    storage.delete_prefix.side_effect = [
        {"success": False, "errors": ["boom"]},
        {"success": True},
    ]
    data = delete_plugins_batch_service(
        asset_ids=["bad", "good"],
        auth=_admin(),
        db=session,
        storage=storage,
    )
    by_id = {item.asset_id: item for item in data.items}
    assert by_id["bad"].ok is False
    assert by_id["bad"].error == "storage_error"
    assert by_id["good"].ok is True
    repo = MarketAssetRepository(session)
    assert repo.get_by_asset_id("bad") is not None
    assert repo.get_by_asset_id("good") is None


def test_whitespace_only_ids_are_rejected():
    session = _db()
    with pytest.raises(HTTPException) as exc:
        delete_plugins_batch_service(
            asset_ids=["", "  "],
            auth=_admin(),
            db=session,
            storage=_storage(),
        )
    assert exc.value.status_code == 400
