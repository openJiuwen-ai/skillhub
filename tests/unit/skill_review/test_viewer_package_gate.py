"""Package-scan publish-result gates for list/detail/download visibility."""

from __future__ import annotations

from types import SimpleNamespace

from plugins_market.core.viewer_context import ViewerContext


def _asset(**overrides):
    values = {
        "plugin_type": "tools",
        "publisher_id": "publisher-1",
        "visibility": "public",
        "publish_result": "publish_failed",
        "moderation_status": "APPROVED",
        "public_latest_version": None,
    }
    values.update(overrides)
    return SimpleNamespace(**values)


def _version(**overrides):
    values = {
        "version": "1.0.0",
        "publish_result": "publish_failed",
        "moderation_status": "APPROVED",
    }
    values.update(overrides)
    return SimpleNamespace(**values)


def _public_viewer() -> ViewerContext:
    return ViewerContext(user_id=None, user_login=None, is_system_admin=False)


def test_failed_package_version_is_hidden_from_public() -> None:
    asset = _asset()
    version = _version()
    viewer = _public_viewer()

    assert viewer.can_view_skill_asset(asset) is False
    assert viewer.can_see_skill_version_row(asset, version) is False
    assert viewer.can_download_skill_version_row(asset, version) is False


def test_successful_package_version_is_public() -> None:
    asset = _asset(publish_result="publish_success", public_latest_version="1.0.0")
    version = _version(publish_result="publish_success")
    viewer = _public_viewer()

    assert viewer.can_view_skill_asset(asset) is True
    assert viewer.can_see_skill_version_row(asset, version) is True
    assert viewer.can_download_skill_version_row(asset, version) is True


def test_failed_version_is_hidden_even_when_asset_has_a_public_version() -> None:
    asset = _asset(publish_result="publish_success", public_latest_version="1.0.0")
    failed = _version(version="1.1.0", publish_result="publish_failed")
    viewer = _public_viewer()

    assert viewer.can_see_skill_version_row(asset, failed) is False
    assert viewer.can_download_skill_version_row(asset, failed) is False


def test_owner_can_still_see_failed_package_version() -> None:
    asset = _asset()
    version = _version()
    viewer = ViewerContext(user_id="publisher-1", user_login="publisher", is_system_admin=False)

    assert viewer.can_view_skill_asset(asset) is True
    assert viewer.can_see_skill_version_row(asset, version) is True
    assert viewer.can_download_skill_version_row(asset, version) is True


def test_package_scan_in_progress_asset_is_not_public() -> None:
    asset = _asset(
        publish_result="reviewing",
        moderation_status="PENDING",
        public_latest_version=None,
    )
    version = _version(publish_result="reviewing", moderation_status="PENDING")
    viewer = _public_viewer()

    assert viewer.can_view_skill_asset(asset) is False
    assert viewer.can_see_skill_version_row(asset, version) is False


def test_successful_package_without_asset_publish_result_is_public() -> None:
    asset = _asset(
        publish_result=None,
        moderation_status="APPROVED",
        public_latest_version="1.0.0",
    )
    version = _version(publish_result="publish_success")
    viewer = _public_viewer()

    assert viewer.can_view_skill_asset(asset) is True
    assert viewer.can_see_skill_version_row(asset, version) is True


def test_legacy_non_moderated_asset_without_publish_fields_is_public() -> None:
    asset = _asset(publish_result=None, moderation_status=None, public_latest_version=None)
    version = _version(publish_result=None, moderation_status=None)
    viewer = _public_viewer()

    assert viewer.can_view_skill_asset(asset) is True
    assert viewer.can_see_skill_version_row(asset, version) is True
    assert viewer.can_download_skill_version_row(asset, version) is True
