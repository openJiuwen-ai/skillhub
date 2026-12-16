"""Security regression tests for OAuth provider enablement enforcement in auth."""

from __future__ import annotations

import os
from unittest.mock import patch

import pytest
from fastapi import HTTPException

os.environ.setdefault("STORE_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/skillhub_test")


def test_normalize_oauth_provider_rejects_disabled_provider():
    """A disabled OAuth provider must be rejected to prevent cross-provider admin takeover."""
    from plugins_market.core import auth as auth_mod

    with (
        patch.object(auth_mod.settings, "gitcode_oauth_enabled", True),
        patch.object(auth_mod.settings, "github_oauth_enabled", False),
        patch.object(auth_mod.settings, "agentos_oauth_enabled", False),
    ):
        assert auth_mod.normalize_oauth_provider_header("gitcode") == "gitcode"
        assert auth_mod.normalize_oauth_provider_header(None) == "gitcode"

        with pytest.raises(HTTPException) as exc_info:
            auth_mod.normalize_oauth_provider_header("github")
        assert exc_info.value.status_code == 403

        with pytest.raises(HTTPException) as exc_info2:
            auth_mod.normalize_oauth_provider_header("agentos")
        assert exc_info2.value.status_code == 403


def test_normalize_oauth_provider_allows_enabled_github():
    from plugins_market.core import auth as auth_mod

    with patch.object(auth_mod.settings, "github_oauth_enabled", True):
        assert auth_mod.normalize_oauth_provider_header("github") == "github"


def test_normalize_oauth_provider_stays_compatible_when_all_flags_default_false():
    from plugins_market.core import auth as auth_mod

    with (
        patch.object(auth_mod.settings, "gitcode_oauth_enabled", False),
        patch.object(auth_mod.settings, "github_oauth_enabled", False),
        patch.object(auth_mod.settings, "agentos_oauth_enabled", False),
    ):
        assert auth_mod.normalize_oauth_provider_header("gitcode") == "gitcode"
        assert auth_mod.normalize_oauth_provider_header("github") == "github"


def test_review_admin_provider_prefix_prevents_cross_oauth_takeover():
    """Provider-prefixed admin entries must only match their own OAuth provider."""
    from plugins_market.core import review_admins
    from plugins_market.core.viewer_context import ViewerContext

    raw_cfg = "gitcode:zhangsan,github:lisi,wangwu"
    with patch.object(review_admins.settings, "review_admin_usernames", raw_cfg):
        assert review_admins.is_market_moderation_username("zhangsan", provider="gitcode") is True
        assert review_admins.is_market_moderation_username("zhangsan", provider="github") is False
        assert review_admins.is_market_moderation_username("zhangsan", provider=None) is False

        assert review_admins.is_market_moderation_username("lisi", provider="github") is True
        assert review_admins.is_market_moderation_username("lisi", provider="gitcode") is False

        # Legacy unprefixed username stays compatible across providers as transition fallback.
        assert review_admins.is_market_moderation_username("wangwu", provider="gitcode") is True
        assert review_admins.is_market_moderation_username("wangwu", provider="github") is True

        gh_attacker = ViewerContext(
            user_id="gh-1",
            user_login="zhangsan",
            is_system_admin=False,
            oauth_provider="github",
        )
        gc_admin = ViewerContext(
            user_id="gc-1",
            user_login="zhangsan",
            is_system_admin=False,
            oauth_provider="gitcode",
        )
        assert gh_attacker.is_market_moderation_admin is False
        assert gc_admin.is_market_moderation_admin is True
