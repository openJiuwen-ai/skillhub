# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""一键标星目标组织/仓库从配置读取，缺失时回退硬编码默认值。"""

from __future__ import annotations

from types import SimpleNamespace
from unittest.mock import patch

from plugins_market.routers.github_watch import (
    DEFAULT_STAR_REPO_NAMES,
    DEFAULT_WATCH_ORG,
    _get_star_repo_names,
    _get_watch_org,
    watch_provider,
)


def test_star_repo_names_fallback_when_config_blank() -> None:
    with patch("plugins_market.routers.github_watch.settings") as settings:
        settings.github_star_repos = "  "
        assert _get_star_repo_names() == DEFAULT_STAR_REPO_NAMES


def test_star_repo_names_from_comma_separated_config() -> None:
    with patch("plugins_market.routers.github_watch.settings") as settings:
        settings.github_star_repos = "jiuwenswarm, agent-core, "
        assert _get_star_repo_names() == ("jiuwenswarm", "agent-core")


def test_watch_org_from_config_and_fallback() -> None:
    with patch("plugins_market.routers.github_watch.settings") as settings:
        settings.github_star_org = "my-org"
        assert _get_watch_org() == "my-org"
        settings.github_star_org = ""
        assert _get_watch_org() == DEFAULT_WATCH_ORG


def test_watch_provider_session_mode_uses_session_provider() -> None:
    identity = SimpleNamespace(is_session=True, provider="agentos")
    assert watch_provider(identity, None) == "agentos"


def test_watch_provider_legacy_mode_falls_back_to_github() -> None:
    """legacy Bearer 的缺省 provider 是 gitcode，本端点必须回退 github。"""
    identity = SimpleNamespace(is_session=False, provider="gitcode")
    assert watch_provider(identity, None) == "github"
    assert watch_provider(identity, "  ") == "github"
    assert watch_provider(identity, "gitlab") == "github"
    assert watch_provider(identity, "github") == "github"
