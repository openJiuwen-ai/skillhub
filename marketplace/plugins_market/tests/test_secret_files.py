# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Compose file-mounted secrets must work without putting values in process env."""

from __future__ import annotations

import importlib.util
from pathlib import Path

from common.huaweicloud.huaweicloud_iam import HuaweiCloudIAM
from common.security.security_utils import SecurityUtils, read_raw_secret
from plugins_market.core.config import Settings


def _isolate_secret_env(monkeypatch) -> None:
    for name in (
        "SYSTEM_ADMIN_TOKEN",
        "SYSTEM_ADMIN_TOKEN_FILE",
        "SERVER_AES_MASTER_KEY",
        "SERVER_AES_MASTER_KEY_FILE",
        "HUAWEICLOUD_KMS_ENABLED",
        "HUAWEICLOUD_PASSWORD",
        "HUAWEICLOUD_PASSWORD_FILE",
        "MARKET_REDIS_PASSWORD",
        "MARKET_REDIS_PASSWORD_FILE",
        "MARKET_GITCODE_OAUTH_CLIENT_SECRET",
        "MARKET_GITCODE_OAUTH_CLIENT_SECRET_FILE",
        "GITCODE_OAUTH_CLIENT_SECRET",
        "GITCODE_OAUTH_CLIENT_SECRET_FILE",
        "SKILL_RUNNER_CONTROL_API_TOKEN",
        "SKILL_RUNNER_CONTROL_API_TOKEN_FILE",
        "MARKET_SKILL_RUNNER_CONTROL_API_TOKEN",
        "MARKET_SKILL_RUNNER_CONTROL_API_TOKEN_FILE",
    ):
        monkeypatch.delenv(name, raising=False)


def test_env_secret_still_works_without_file(monkeypatch) -> None:
    _isolate_secret_env(monkeypatch)
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN", "prod-token")

    assert read_raw_secret("SYSTEM_ADMIN_TOKEN") == "prod-token"
    assert SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN") == "prod-token"


def test_file_secret_used_when_env_is_empty(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    secret_file = tmp_path / "SYSTEM_ADMIN_TOKEN"
    secret_file.write_text("file-token\n", encoding="utf-8")
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN", "")
    monkeypatch.setenv("SYSTEM_ADMIN_TOKEN_FILE", str(secret_file))

    assert SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN", default="") == "file-token"


def test_optional_empty_secret_file_returns_default(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    secret_file = tmp_path / "MARKET_REDIS_PASSWORD"
    secret_file.write_text("", encoding="utf-8")
    monkeypatch.setenv("MARKET_REDIS_PASSWORD_FILE", str(secret_file))

    assert SecurityUtils.get_decrypt_secret("MARKET_REDIS_PASSWORD", default="") == ""


def test_settings_reads_oauth_secret_from_file(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    secret_file = tmp_path / "oauth-secret"
    secret_file.write_text("gitcode-secret\n", encoding="utf-8")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET", "")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET_FILE", str(secret_file))

    loaded = Settings(_env_file=None)

    assert loaded.gitcode_oauth_client_secret == "gitcode-secret"


def test_settings_falls_back_to_alias_secret_file(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    empty_primary = tmp_path / "primary"
    alias_file = tmp_path / "alias"
    empty_primary.write_text("", encoding="utf-8")
    alias_file.write_text("legacy-secret\n", encoding="utf-8")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET", "")
    monkeypatch.setenv("MARKET_GITCODE_OAUTH_CLIENT_SECRET_FILE", str(empty_primary))
    monkeypatch.setenv("GITCODE_OAUTH_CLIENT_SECRET", "")
    monkeypatch.setenv("GITCODE_OAUTH_CLIENT_SECRET_FILE", str(alias_file))

    loaded = Settings(_env_file=None)

    assert loaded.gitcode_oauth_client_secret == "legacy-secret"


def test_settings_reads_skill_runner_token_from_file(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    secret_file = tmp_path / "runner-token"
    secret_file.write_text("runner-secret\n", encoding="utf-8")
    monkeypatch.setenv("SKILL_RUNNER_CONTROL_API_TOKEN", "")
    monkeypatch.setenv("SKILL_RUNNER_CONTROL_API_TOKEN_FILE", str(secret_file))

    loaded = Settings(_env_file=None)

    assert loaded.skill_runner_control_api_token == "runner-secret"


def test_huawei_iam_reads_password_from_file(monkeypatch, tmp_path) -> None:
    _isolate_secret_env(monkeypatch)
    secret_file = tmp_path / "iam-password"
    secret_file.write_text("iam-secret\n", encoding="utf-8")
    monkeypatch.setenv("HUAWEICLOUD_USERNAME", "iam-user")
    monkeypatch.setenv("HUAWEICLOUD_PASSWORD", "")
    monkeypatch.setenv("HUAWEICLOUD_PASSWORD_FILE", str(secret_file))
    monkeypatch.setenv("HUAWEICLOUD_DOMAIN_NAME", "domain")
    monkeypatch.setenv("HUAWEICLOUD_PROJECT_ID", "project")

    client = HuaweiCloudIAM.from_env()

    assert client.password == "iam-secret"


def _load_compose_credentials():
    parser_path = Path(__file__).resolve().parents[3] / "docker" / "compose_credentials.py"
    spec = importlib.util.spec_from_file_location("compose_credentials", parser_path)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def test_parse_compose_env_matches_dotenv_comments_and_quotes(tmp_path) -> None:
    env_path = tmp_path / ".env"
    env_path.write_text(
        "\n".join(
            [
                "MARKET_GITCODE_OAUTH_CLIENT_SECRET=plain-secret  # inline comment",
                'SYSTEM_ADMIN_TOKEN=" token with spaces "',
                "export MARKET_REDIS_PASSWORD=redis-secret",
            ]
        )
        + "\n",
        encoding="utf-8",
    )
    values = _load_compose_credentials().parse_compose_env(env_path)

    assert values["MARKET_GITCODE_OAUTH_CLIENT_SECRET"] == "plain-secret"
    assert values["SYSTEM_ADMIN_TOKEN"] == " token with spaces "
    assert values["MARKET_REDIS_PASSWORD"] == "redis-secret"


def test_publish_backend_secrets_mapping_replaces_compose_env(tmp_path, monkeypatch) -> None:
    publisher = _load_compose_credentials()
    publisher.READY = tmp_path / "ready"
    publisher.COMPOSE_ENV = tmp_path / ".env"
    publisher.COMPOSE_ENV.write_text("SYSTEM_ADMIN_TOKEN=from-file", encoding="utf-8")
    mountinfo = tmp_path / "mountinfo"
    monkeypatch.chdir(tmp_path)
    mounts = []
    for name in ("MYSQL_ROOT", "MYSQL_APP", "S3", "BACKEND"):
        directory = Path(name)
        directory.mkdir()
        setattr(publisher, name, directory)
        mounts.append(f"1 0 0:1 / {directory} rw - tmpfs none rw")
    mountinfo.write_text("\n".join(mounts), encoding="utf-8")
    monkeypatch.setattr(publisher, "Path", lambda path: mountinfo if path == "/proc/self/mountinfo" else Path(path))
    monkeypatch.setattr(publisher.os, "getuid", lambda: 1000, raising=False)
    monkeypatch.setattr(publisher, "load_bundle", lambda *args: {"MYSQL_ROOT_PASSWORD": "test"})

    admin = publisher.BACKEND / "SYSTEM_ADMIN_TOKEN"
    publisher.publish(None, None)
    assert admin.read_bytes() == b"from-file"

    value = " ${HOME} # '密钥'\n"
    publisher.publish(None, None, backend_secrets={"SYSTEM_ADMIN_TOKEN": value, "OTHER": "ignored"})
    assert admin.read_bytes() == value.encode("utf-8")
    assert {p.name for p in publisher.BACKEND.iterdir()} == set(publisher.BACKEND_SECRET_KEYS)

    publisher.publish(None, None, backend_secrets={})
    assert admin.read_bytes() == b""
