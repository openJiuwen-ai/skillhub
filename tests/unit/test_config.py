"""Tests for scanner/review engine configuration.

The module-level Settings instance reads env vars once at import time,
so engine tests construct a fresh Settings with the env patched.
"""

from __future__ import annotations

import os

from plugins_market.core.config import Settings


def _clear_scanner_env(monkeypatch) -> None:
    for key in list(os.environ.keys()):
        if key.startswith(("SCANNER_", "MARKET_SCANNER_")):
            monkeypatch.delenv(key, raising=False)


class TestAgentosScanFields:
    """The scanner keeps only two env-driven fields: URL and auth token."""

    @staticmethod
    def test_defaults_empty(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        settings = Settings(_env_file=None)
        assert settings.agentos_scan_url == ""
        assert settings.agentos_scan_auth_token == ""

    @staticmethod
    def test_reads_scanner_env(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        monkeypatch.setenv("SCANNER_AGENTOS_URL", "http://agentos.test")
        monkeypatch.setenv("SCANNER_AGENTOS_AUTH_TOKEN", "secret")
        settings = Settings(_env_file=None)
        assert settings.agentos_scan_url == "http://agentos.test"
        assert settings.agentos_scan_auth_token == "secret"


class TestReviewEngines:
    """Master switches gate review; the engine selects the scanner underneath."""

    @staticmethod
    def test_defaults(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        for key in (
            "MARKET_SKILL_REVIEW_ENABLED",
            "SKILL_REVIEW_ENABLED",
            "MARKET_SKILL_REVIEW_ENGINE",
            "SKILL_REVIEW_ENGINE",
            "MARKET_PACKAGE_SCAN_ENABLED",
            "PACKAGE_SCAN_ENABLED",
        ):
            monkeypatch.delenv(key, raising=False)
        settings = Settings(_env_file=None)
        assert settings.skill_review_enabled is False
        assert settings.skill_review_engine == "legacy"
        assert settings.package_scan_enabled is False

    @staticmethod
    def test_switch_and_engine_env_aliases(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        monkeypatch.setenv("SKILL_REVIEW_ENABLED", "true")
        monkeypatch.setenv("SKILL_REVIEW_ENGINE", "agentos")
        monkeypatch.setenv("PACKAGE_SCAN_ENABLED", "true")
        settings = Settings(_env_file=None)
        assert settings.skill_review_enabled is True
        assert settings.skill_review_engine == "agentos"
        assert settings.package_scan_enabled is True

    @staticmethod
    def test_unknown_engine_falls_back_to_legacy(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        monkeypatch.setenv("SKILL_REVIEW_ENGINE", "agentss")
        settings = Settings(_env_file=None)
        assert settings.skill_review_engine == "legacy"

    @staticmethod
    def test_engine_case_normalized(monkeypatch) -> None:
        _clear_scanner_env(monkeypatch)
        monkeypatch.setenv("SKILL_REVIEW_ENGINE", "AGENTOS")
        settings = Settings(_env_file=None)
        assert settings.skill_review_engine == "agentos"
