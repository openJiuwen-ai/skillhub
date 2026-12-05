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
