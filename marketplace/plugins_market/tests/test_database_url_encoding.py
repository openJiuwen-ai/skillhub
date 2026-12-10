# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""DB_PASSWORD 中的 @ 和 % 必须编码进 SQLAlchemy URL。"""

from __future__ import annotations

import pytest
from sqlalchemy.engine import make_url

from common.security.security_utils import SecurityUtils
from plugins_market.core.database import _build_database_url_from_shared_env


def test_password_at_and_percent_are_encoded(monkeypatch) -> None:
    monkeypatch.setenv("DB_TYPE", "mysql")
    monkeypatch.setenv("DB_HOST", "db.internal")
    monkeypatch.setenv("DB_PORT", "3306")
    monkeypatch.setenv("DB_USER", "skillhub")
    monkeypatch.setenv("STORE_DB_NAME", "openjiuwen_market")
    monkeypatch.setattr(
        "plugins_market.core.database.SecurityUtils.get_decrypt_secret",
        staticmethod(lambda env_key, default="": "p@ss%w0rd"),
    )

    url = _build_database_url_from_shared_env()

    assert url == (
        "mysql+pymysql://skillhub:p%40ss%25w0rd@db.internal:3306/openjiuwen_market?charset=utf8mb4"
    )


@pytest.mark.parametrize("line_ending", ["", "\n", "\r\n"])
def test_database_password_file_preserves_spaces(monkeypatch, tmp_path, line_ending) -> None:
    password = " p@ss%w0rd "
    password_file = tmp_path / "password"
    password_file.write_bytes((password + line_ending).encode("utf-8"))
    monkeypatch.setenv("DB_TYPE", "mysql")
    monkeypatch.setenv("DB_PASSWORD_FILE", str(password_file))
    monkeypatch.delenv("DB_PASSWORD", raising=False)

    url = _build_database_url_from_shared_env()
    assert url is not None
    assert make_url(url).password == password


def test_newline_only_database_password_file_is_empty(monkeypatch, tmp_path) -> None:
    password_file = tmp_path / "password"
    password_file.write_bytes(b"\r\n")
    monkeypatch.setenv("DB_PASSWORD_FILE", str(password_file))
    monkeypatch.delenv("DB_PASSWORD", raising=False)
    monkeypatch.delenv("SKILLHUB_MYSQL_MODE", raising=False)

    with pytest.raises(ValueError, match="DB_PASSWORD_FILE points to an empty file"):
        SecurityUtils.get_decrypt_secret("DB_PASSWORD")

    monkeypatch.setenv("SKILLHUB_MYSQL_MODE", "external-url")
    assert SecurityUtils.get_decrypt_secret("DB_PASSWORD", default="") == ""


def _mysql_env(monkeypatch, port: str) -> None:
    monkeypatch.setenv("DB_TYPE", "mysql")
    monkeypatch.setenv("DB_HOST", "db.internal")
    monkeypatch.setenv("DB_PORT", port)
    monkeypatch.setenv("DB_USER", "skillhub")
    monkeypatch.setenv("STORE_DB_NAME", "openjiuwen_market")
    monkeypatch.setattr(
        "plugins_market.core.database.SecurityUtils.get_decrypt_secret",
        staticmethod(lambda env_key, default="": "pw"),
    )


def test_blank_db_port_uses_default(monkeypatch) -> None:
    _mysql_env(monkeypatch, "")
    url = _build_database_url_from_shared_env()
    assert url == (
        "mysql+pymysql://skillhub:pw@db.internal:3306/openjiuwen_market?charset=utf8mb4"
    )


def test_invalid_db_port_names_env(monkeypatch) -> None:
    _mysql_env(monkeypatch, "abc")
    with pytest.raises(ValueError, match="DB_PORT"):
        _build_database_url_from_shared_env()
