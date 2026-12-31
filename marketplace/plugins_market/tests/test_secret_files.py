# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Compose file-mounted secrets must work without putting values in process env."""

from __future__ import annotations

from common.security.security_utils import SecurityUtils, read_raw_secret
from plugins_market.core.config import Settings


def test_env_secret_still_works_without_file(monkeypatch) -> None:
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN", "prod-token")
    monkeypatch.delenv("SYSTEM_ADMIN_TOKEN_FILE", raising=False)

    assert read_raw_secret("SYSTEM_ADMIN_TOKEN") == "prod-token"
    assert SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN") == "prod-token"


def test_file_secret_used_when_env_is_empty(monkeypatch, tmp_path) -> None:
    secret_file = tmp_path / "SYSTEM_ADMIN_TOKEN"
    secret_file.write_text("file-token\n", encoding="utf-8")
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN", "")
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN_FILE", str(secret_file))

    assert SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN", default="") == "file-token"


def test_optional_empty_secret_file_returns_default(monkeypatch, tmp_path) -> None:
    secret_file = tmp_path / "MARKET_REDIS_PASSWORD"
    secret_file.write_text("", encoding="utf-8")
    monkeypatch.delenv("MARKET_REDIS_PASSWORD", raising=False)
    monkeypatch.setenv("MARKET_REDIS_PASSWORD_FILE", str(secret_file))

    assert SecurityUtils.get_decrypt_secret("MARKET_REDIS_PASSWORD", default="") == ""


def test_settings_reads_oauth_secret_from_file(monkeypatch, tmp_path) -> None:
    secret_file = tmp_path / "oauth-secret"
    secret_file.write_text("gitcode-secret\n", encoding="utf-8")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET", "")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET_FILE", str(secret_file))
    monkeypatch.delenv("GITCODE_OAUTH_CLIENT_SECRET", raising=False)
    monkeypatch.delenv("GITCODE_OAUTH_CLIENT_SECRET_FILE", raising=False)

    loaded = Settings(_env_file=None)

    assert loaded.gitcode_oauth_client_secret == "gitcode-secret"
