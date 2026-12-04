"""Tests for playground version gating."""

from __future__ import annotations

from plugins_market.routers import playground_proxy


class TestSkillVersionIsPlayable:
    """Verify publish/moderation state gating for playground execution."""

    @staticmethod
    def test_legacy_empty_state_is_playable() -> None:
        is_playable = playground_proxy.__dict__["_skill_version_is_playable"]
        assert is_playable(None, None) is True

    @staticmethod
    def test_approved_published_version_is_playable() -> None:
        is_playable = playground_proxy.__dict__["_skill_version_is_playable"]
        assert is_playable("APPROVED", "publish_success") is True

    @staticmethod
    def test_reviewing_version_is_not_playable() -> None:
        is_playable = playground_proxy.__dict__["_skill_version_is_playable"]
        assert is_playable(None, "reviewing") is False

    @staticmethod
    def test_pending_version_is_not_playable() -> None:
        is_playable = playground_proxy.__dict__["_skill_version_is_playable"]
        assert is_playable("PENDING", "publish_success") is False

    @staticmethod
    def test_failed_publish_is_not_playable() -> None:
        is_playable = playground_proxy.__dict__["_skill_version_is_playable"]
        assert is_playable("APPROVED", "publish_failed") is False
