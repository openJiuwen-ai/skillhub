"""Tests for the agentos scan entry point."""

from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

import pytest

from plugins_market.services.skill_review_scanners import agentos as agentos_module
from plugins_market.services.skill_review_scanners.agentos import (
    SCANNER_NAME,
    run_agentos_scan,
)
from plugins_market.services.skill_review_scanners.agentos_runner import (
    FailedScan,
)

_RUNNER_TARGET = (
    "plugins_market.services.skill_review_scanners.agentos_runner._run_agentos_scan"
)


@pytest.fixture
def patched_settings(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(agentos_module.settings, "agentos_scan_url", "http://scanner.test")
    monkeypatch.setattr(agentos_module.settings, "agentos_scan_auth_token", "secret")


def _scan_result(risks, target_kind: str = "skill") -> SimpleNamespace:
    return SimpleNamespace(
        risks=risks,
        target_kind=target_kind,
        success=True,
        error="",
        error_type="",
    )


class TestRunAgentosScan:
    @staticmethod
    @pytest.mark.asyncio
    async def test_scanner_name_constant() -> None:
        assert SCANNER_NAME == "agentos"

    @staticmethod
    @pytest.mark.asyncio
    @patch(_RUNNER_TARGET, new_callable=AsyncMock)
    async def test_success_converts_risks(
        runner_mock: AsyncMock, sample_finding, patched_settings
    ) -> None:
        runner_mock.return_value = _scan_result([sample_finding])

        result = await run_agentos_scan(Path("demo.zip"), "package")

        assert result.success is True
        assert result.scanner_name == "agentos"
        assert len(result.findings) == 1
        converted = result.findings[0]
        assert converted.extra["target_kind"] == "package"
        assert converted.extra["rule_id"] == sample_finding.rule_id
        assert converted.extra["category"] == sample_finding.category
        assert converted.description == sample_finding.risk_point

    @staticmethod
    @pytest.mark.asyncio
    @patch(_RUNNER_TARGET, new_callable=AsyncMock)
    async def test_empty_findings_is_success(
        runner_mock: AsyncMock, patched_settings
    ) -> None:
        runner_mock.return_value = _scan_result([])

        result = await run_agentos_scan(Path("demo.zip"))

        assert result.success is True
        assert result.findings == []

    @staticmethod
    @pytest.mark.asyncio
    @patch(_RUNNER_TARGET, new_callable=AsyncMock)
    async def test_passes_settings_to_runner(
        runner_mock: AsyncMock, patched_settings
    ) -> None:
        runner_mock.return_value = _scan_result([])
        archive = Path("demo.zip")

        await run_agentos_scan(archive, "package")

        kwargs = runner_mock.await_args.kwargs
        assert runner_mock.await_args.args == ()
        assert kwargs["skill_dir"] == archive
        assert kwargs["target_kind"] == "package"
        assert kwargs["base_url"] == "http://scanner.test"
        assert kwargs["auth_token"] == "secret"

    @staticmethod
    @pytest.mark.asyncio
    async def test_missing_url_is_config_error(
        monkeypatch: pytest.MonkeyPatch,
    ) -> None:
        monkeypatch.setattr(agentos_module.settings, "agentos_scan_url", "")

        result = await run_agentos_scan(Path("demo.zip"))

        assert result.success is False
        assert result.error_type == "config_error"

    @staticmethod
    @pytest.mark.asyncio
    @patch(_RUNNER_TARGET, new_callable=AsyncMock)
    async def test_failed_scan_passthrough(
        runner_mock: AsyncMock, patched_settings
    ) -> None:
        runner_mock.return_value = FailedScan(
            skill_dir="demo.zip",
            error="service unavailable",
            error_type="connect_error",
            target_kind="skill",
        )

        result = await run_agentos_scan(Path("demo.zip"))

        assert result.success is False
        assert result.error == "service unavailable"
        assert result.error_type == "connect_error"
        assert result.findings == []

    @staticmethod
    @pytest.mark.asyncio
    @patch(_RUNNER_TARGET, new_callable=AsyncMock)
    async def test_unexpected_exception_becomes_failure(
        runner_mock: AsyncMock, patched_settings
    ) -> None:
        runner_mock.side_effect = RuntimeError("boom")

        result = await run_agentos_scan(Path("demo.zip"))

        assert result.success is False
        assert result.error_type == "exception"
        assert "boom" in (result.error or "")
