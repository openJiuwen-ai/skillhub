"""Security regression tests for OAuth provider enablement enforcement in auth."""

from __future__ import annotations

import asyncio
import os
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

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


def test_auth_me_session_and_legacy_branches_pass_provider_for_admin_check():
    """Both session-cookie and legacy-bearer branches of /auth/me must enforce provider-scoped admins."""
    from plugins_market.core import review_admins
    from plugins_market.core.auth import OAuthIdentity
    from plugins_market.routers import oauth_provider as oauth_router

    req_with_cookie = SimpleNamespace(
        cookies={oauth_router.settings.session_cookie_name: "skhub_sess_demo"},
        headers={},
    )
    req_no_cookie = SimpleNamespace(cookies={}, headers={})

    with patch.object(review_admins.settings, "review_admin_usernames", "gitcode:zhangsan"):
        gc_ident = OAuthIdentity(user_id="gc-1", login="zhangsan", provider="gitcode", is_session=True)
        with patch.object(oauth_router, "resolve_oauth_identity", AsyncMock(return_value=gc_ident)):
            res_gc = asyncio.run(oauth_router.auth_me(req_with_cookie, authorization=None, x_oauth_provider=None))
        assert res_gc.data["provider"] == "gitcode"
        assert res_gc.data["is_market_moderation_admin"] is True

        gh_ident = OAuthIdentity(user_id="gh-1", login="zhangsan", provider="github", is_session=True)
        with patch.object(oauth_router, "resolve_oauth_identity", AsyncMock(return_value=gh_ident)):
            res_gh = asyncio.run(oauth_router.auth_me(req_with_cookie, authorization=None, x_oauth_provider=None))
        assert res_gh.data["provider"] == "github"
        assert res_gh.data["is_market_moderation_admin"] is False

        with (
            patch.object(oauth_router.settings, "legacy_oauth_bearer_enabled", True),
            patch.object(oauth_router.settings, "gitcode_oauth_enabled", True),
            patch.object(oauth_router.settings, "github_oauth_enabled", True),
            patch.object(
                oauth_router,
                "fetch_oauth_user_profile",
                AsyncMock(return_value={"id": "gc-1", "login": "zhangsan"}),
            ),
        ):
            res_legacy = asyncio.run(
                oauth_router.auth_me(
                    req_no_cookie,
                    authorization="Bearer legacy-tok",
                    x_oauth_provider="gitcode",
                )
            )
        assert res_legacy.data["is_market_moderation_admin"] is True


def test_require_auth_populates_oauth_provider():
    """require_auth must store identity.provider on AuthContext for downstream ViewerContext propagation."""
    from plugins_market.core import auth as auth_mod
    from plugins_market.core import review_admins
    from plugins_market.core.viewer_context import ViewerContext

    req = SimpleNamespace(
        cookies={auth_mod.settings.session_cookie_name: "skhub_sess_demo"},
        headers={"user-agent": "pytest"},
        client=SimpleNamespace(host="127.0.0.1"),
    )
    ident = auth_mod.OAuthIdentity(user_id="gc-1", login="zhangsan", provider="gitcode", is_session=True)
    with (
        patch.object(review_admins.settings, "review_admin_usernames", "gitcode:zhangsan"),
        patch.object(auth_mod, "resolve_oauth_identity", AsyncMock(return_value=ident)),
    ):
        ctx = asyncio.run(
            auth_mod.require_auth(
                req,
                authorization=None,
                x_system_token=None,
                x_oauth_provider=None,
            )
        )
        assert ctx.oauth_provider == "gitcode"
        assert ctx.is_market_moderation_admin is True

        viewer = ViewerContext(
            user_id=ctx.acting_user_id,
            user_login=ctx.acting_user_name,
            is_system_admin=ctx.is_admin,
            oauth_provider=ctx.oauth_provider,
        )
        assert viewer.is_market_moderation_admin is True
