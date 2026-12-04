"""Tests for scanner config loading (Phase 1.4).

Tests focus on _load_scanner_configs() and ScannerConfigEntry,
since the module-level Settings instance is created at import time
and reads env vars once.
"""

from __future__ import annotations

import os

from plugins_market.core.config import (
    ScannerConfigEntry,
    _load_scanner_configs,
)


class TestScannerConfigEntry:
    """Verify ScannerConfigEntry dataclass."""

    @staticmethod
    def test_default_values() -> None:
        entry = ScannerConfigEntry()
        assert entry.enabled is False
        assert entry.timeout_seconds == 300
        assert entry.url == ""
        assert entry.auth_token == ""
        assert entry.poll_interval_seconds == 1.0
        assert entry.connect_timeout_seconds == 5.0

    @staticmethod
    def test_custom_values() -> None:
        entry = ScannerConfigEntry(
            enabled=True,
            timeout_seconds=600,
            url="http://scanner.test",
            auth_token="secret",
            poll_interval_seconds=0.5,
            connect_timeout_seconds=2,
        )
        assert entry.enabled is True
        assert entry.timeout_seconds == 600
        assert entry.url == "http://scanner.test"
        assert entry.auth_token == "secret"
        assert entry.poll_interval_seconds == 0.5
        assert entry.connect_timeout_seconds == 2


class TestLoadScannerConfigs:
    """Verify _load_scanner_configs() env parsing."""

    @staticmethod
    def test_default_empty(monkeypatch) -> None:
        """No SCANNER_* env vars → empty dict."""
        # Remove all SCANNER_ env vars for isolation
        for key in list(os.environ.keys()):
            if key.startswith(("SCANNER_", "MARKET_SCANNER_")):
                monkeypatch.delenv(key, raising=False)

        configs = _load_scanner_configs()
        assert configs == {}

    @staticmethod
    def test_scanner_keys_from_env_file(monkeypatch, tmp_path) -> None:
        """SCANNER_* in .env should work as documented."""
        for key in list(os.environ.keys()):
            if key.startswith(("SCANNER_", "MARKET_SCANNER_")):
                monkeypatch.delenv(key, raising=False)
        (tmp_path / ".env").write_text(
            "SCANNER_DOTENV_ENABLED=true\nSCANNER_DOTENV_URL=http://dotenv.test\n",
            encoding="utf-8",
        )
        monkeypatch.chdir(tmp_path)

        configs = _load_scanner_configs()

        assert configs["dotenv"].enabled is True
        assert configs["dotenv"].url == "http://dotenv.test"

    @staticmethod
    def test_market_prefix_and_lowercase(monkeypatch) -> None:
        """MARKET_SCANNER_* and lowercase keys work like SCANNER_*."""
        monkeypatch.setenv("market_scanner_agentos_enabled", "true")
        monkeypatch.setenv("MARKET_SCANNER_AGENTOS_URL", "http://market.test")
        monkeypatch.setenv("MARKET_SCANNER_AGENTOS_TIMEOUT_SECONDS", "120")

        configs = _load_scanner_configs()

        entry = configs["agentos"]
        assert entry.enabled is True
        assert entry.url == "http://market.test"
        assert entry.timeout_seconds == 120

    @staticmethod
    def test_market_enabled_takes_precedence(monkeypatch) -> None:
        """MARKET_SCANNER_* wins over SCANNER_* regardless of env order."""
        monkeypatch.setenv("MARKET_SCANNER_AGENTOS_ENABLED", "true")
        monkeypatch.setenv("SCANNER_AGENTOS_ENABLED", "false")

        configs = _load_scanner_configs()

        assert configs["agentos"].enabled is True

    @staticmethod
    def test_single_scanner_enabled(monkeypatch) -> None:
        """SCANNER_AGENTOS_ENABLED=true → agentos.enabled=True."""
        monkeypatch.setenv("SCANNER_AGENTOS_ENABLED", "true")
        configs = _load_scanner_configs()
        assert "agentos" in configs
        assert configs["agentos"].enabled is True
        assert configs["agentos"].timeout_seconds == 300  # default

    @staticmethod
    def test_single_scanner_disabled(monkeypatch) -> None:
        """SCANNER_AGENTOS_ENABLED=false → agentos.enabled=False."""
        monkeypatch.setenv("SCANNER_AGENTOS_ENABLED", "false")
        configs = _load_scanner_configs()
        assert "agentos" in configs
        assert configs["agentos"].enabled is False

    @staticmethod
    def test_multiple_scanners(monkeypatch) -> None:
        """Multiple SCANNER_*_ENABLED vars → multiple entries."""
        monkeypatch.setenv("SCANNER_FOO_ENABLED", "true")
        monkeypatch.setenv("SCANNER_BAR_ENABLED", "true")
        configs = _load_scanner_configs()
        assert "foo" in configs
        assert "bar" in configs
        assert configs["foo"].enabled is True
        assert configs["bar"].enabled is True

    @staticmethod
    def test_timeout_override(monkeypatch) -> None:
        """SCANNER_FOO_ENABLED + SCANNER_FOO_TIMEOUT_SECONDS → timeout override."""
        monkeypatch.setenv("SCANNER_FOO_ENABLED", "true")
        monkeypatch.setenv("SCANNER_FOO_TIMEOUT_SECONDS", "600")
        configs = _load_scanner_configs()
        assert configs["foo"].timeout_seconds == 600

    @staticmethod
    def test_default_timeout(monkeypatch) -> None:
        """SCANNER_*_ENABLED without timeout → default timeout 300."""
        monkeypatch.setenv("SCANNER_AGENTOS_ENABLED", "1")
        configs = _load_scanner_configs()
        assert configs["agentos"].timeout_seconds == 300

    @staticmethod
    def test_http_settings(monkeypatch) -> None:
        """URL, token, poll and connect timeout are read from env."""
        monkeypatch.setenv("SCANNER_AGENTOS_ENABLED", "true")
        monkeypatch.setenv("SCANNER_AGENTOS_URL", "http://scanner.test")
        monkeypatch.setenv("SCANNER_AGENTOS_AUTH_TOKEN", "secret")
        monkeypatch.setenv("SCANNER_AGENTOS_POLL_INTERVAL_SECONDS", "0.5")
        monkeypatch.setenv("SCANNER_AGENTOS_CONNECT_TIMEOUT_SECONDS", "2")

        configs = _load_scanner_configs()

        entry = configs["agentos"]
        assert entry.url == "http://scanner.test"
        assert entry.auth_token == "secret"
        assert entry.poll_interval_seconds == 0.5
        assert entry.connect_timeout_seconds == 2

    @staticmethod
    def test_name_lowercased(monkeypatch) -> None:
        """Scanner name is lowercased from env var."""
        monkeypatch.setenv("SCANNER_MY_SCANNER_ENABLED", "true")
        configs = _load_scanner_configs()
        assert "my_scanner" in configs
        assert "MY_SCANNER" not in configs

    @staticmethod
    def test_truthy_values(monkeypatch) -> None:
        """'1' and 'yes' also enable scanners."""
        monkeypatch.setenv("SCANNER_FOO_ENABLED", "1")
        monkeypatch.setenv("SCANNER_BAR_ENABLED", "yes")
        monkeypatch.setenv("SCANNER_BAZ_ENABLED", "TRUE")
        configs = _load_scanner_configs()
        assert configs["foo"].enabled is True
        assert configs["bar"].enabled is True
        assert configs["baz"].enabled is True

    @staticmethod
    def test_settings_default_empty(monkeypatch) -> None:
        """Settings.skill_review_scanners is empty dict when no SCANNER vars."""
        # Remove all SCANNER_ env vars for isolation
        for key in list(os.environ.keys()):
            if key.startswith(("SCANNER_", "MARKET_SCANNER_")):
                monkeypatch.delenv(key, raising=False)

        from plugins_market.core.config import Settings

        settings = Settings()
        assert settings.skill_review_scanners == {}


class TestPackageScanConfig:
    """Package review defaults."""

    @staticmethod
    def test_defaults(monkeypatch) -> None:
        monkeypatch.delenv("MARKET_PACKAGE_REVIEW_ENGINE", raising=False)
        from plugins_market.core.config import Settings

        settings = Settings()
        assert settings.package_review_engine == "off"
        assert settings.package_scan_enabled is False
