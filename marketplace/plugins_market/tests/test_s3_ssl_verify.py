# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""OBS HTTPS 可单独关闭证书校验，默认仍校验。"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path
from unittest.mock import patch

from plugins_market.core.config import Settings, settings
from plugins_market.core.s3_storage_client import S3StorageClient, S3StorageConfig


def _obs_config(monkeypatch, ssl_verify: str | None) -> S3StorageConfig:
    monkeypatch.setenv("MARKET_S3_ENDPOINT", "https://obs.internal.example")
    monkeypatch.setenv("MARKET_CREDENTIALS_MODE", "dynamic")
    monkeypatch.delenv("MARKET_S3_USE_SSL", raising=False)
    if ssl_verify is None:
        monkeypatch.delenv("MARKET_S3_SSL_VERIFY", raising=False)
    else:
        monkeypatch.setenv("MARKET_S3_SSL_VERIFY", ssl_verify)
    return S3StorageConfig("OBS")


def test_obs_https_keeps_ssl_and_skips_cert_verify_when_disabled(monkeypatch) -> None:
    config = _obs_config(monkeypatch, "false")
    assert config.use_ssl is True
    assert config.verify_ssl is False

    # dynamic 构造会去换 IAM 临时凭证。ssl/verify 与凭证模式无关，这里改走 static 公开构造。
    config.credentials_mode = "static"
    config.access_key = "ak"
    config.secret_key = "sk"
    with patch("plugins_market.core.s3_storage_client.boto3.client") as client:
        S3StorageClient(config)

    kwargs = client.call_args.kwargs
    assert kwargs["endpoint_url"] == "https://obs.internal.example"
    assert kwargs["use_ssl"] is True
    assert kwargs["verify"] is False


def test_ssl_verify_defaults_true(monkeypatch) -> None:
    config = _obs_config(monkeypatch, None)
    assert config.use_ssl is True
    assert config.verify_ssl is True


def test_ssl_verify_off_aliases(monkeypatch) -> None:
    for raw in ("0", "off", "no", "FALSE"):
        config = _obs_config(monkeypatch, raw)
        assert config.verify_ssl is False


def test_private_ca_reaches_boto_even_with_legacy_disable(monkeypatch) -> None:
    monkeypatch.setenv("MARKET_S3_CA_BUNDLE", " /tmp/manager-ca.crt ")
    monkeypatch.setattr(settings, "s3_ca_bundle", Settings().s3_ca_bundle)
    config = _obs_config(monkeypatch, "false")
    config.credentials_mode = "static"
    config.access_key, config.secret_key = "ak", "sk"
    with patch("plugins_market.core.s3_storage_client.boto3.client") as client:
        S3StorageClient(config)
    assert client.call_args.kwargs["verify"] == "/tmp/manager-ca.crt"


def test_background_storage_clients_use_the_same_ca() -> None:
    # dispatch 和 retrieval 各有自己的顶层 shared 包，按各自的工作目录独立加载。
    root = Path(__file__).resolve().parents[2]
    storage = "from shared.storage import _resolve_s3_ssl_verify as verify"
    sync = "from recommender.shared.config import _resolve_storage_ssl_verify as verify"
    checks = """
import os
os.environ["MARKET_S3_CA_BUNDLE"] = " /tmp/manager-ca.crt "
os.environ["MARKET_S3_SSL_VERIFY"] = "false"
assert verify() == "/tmp/manager-ca.crt"
del os.environ["MARKET_S3_CA_BUNDLE"]
assert verify() is False
del os.environ["MARKET_S3_SSL_VERIFY"]
assert verify() is True
"""
    for package, entry in (("dispatch", storage), ("retrieval", storage), ("recommender", sync)):
        subprocess.run(
            [sys.executable, "-B", "-c", entry + checks], cwd=root / package,
            env={**os.environ, "PYTHONPATH": str(root)}, check=True, timeout=30,
        )
