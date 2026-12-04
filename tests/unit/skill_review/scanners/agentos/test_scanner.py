"""Tests for the AgentosScanner protocol implementation.

Uses monkeypatch/mock to simulate the agentos_skill_scan package so the
scanner can be tested without a real installation.
"""

from __future__ import annotations

from pathlib import Path
from typing import Any
from unittest.mock import AsyncMock, patch

import pytest

from plugins_market.services.skill_review_scanners.agentos import (
    AgentosScanner,
    AgentosScannerConfig,
)
from plugins_market.services.skill_review_scanners.base import (
    ScannerContext,
    ScannerFinding,
    ScannerResult,
)


# ─── Helpers ──────────────────────────────────────────────────────────────


def _make_context(overrides: dict[str, Any] | None = None) -> ScannerContext:
    kwargs: dict[str, Any] = {
        "skill_dir": Path("/tmp/test-skill"),
    }
    if overrides:
        kwargs.update(overrides)
    return ScannerContext(**kwargs)


# ─── AgentosScanner: protocol compliance ─────────────────────────────────


class TestAgentosScannerProtocol:
    """Verify AgentosScanner implements the SecurityScanner Protocol."""

    @staticmethod
    def test_required_properties() -> None:
        scanner = AgentosScanner(config=AgentosScannerConfig(enabled=False))
        assert scanner.name == "agentos"
        assert scanner.display_name == "AgentOS 扫描"
        assert scanner.source_type == "scanner"

    @staticmethod
    def test_is_available_when_disabled() -> None:
        scanner = AgentosScanner(config=AgentosScannerConfig(enabled=False))
        assert scanner.is_available() is False

    @staticmethod
    def test_is_available_when_enabled_without_url() -> None:
        # Enabled is enough to register; a missing URL fails at scan time and
        # blocks the review instead of being silently skipped.
        scanner = AgentosScanner(config=AgentosScannerConfig(enabled=True))
        assert scanner.is_available() is True

    @staticmethod
    def test_is_available_when_enabled_and_configured() -> None:
        scanner = AgentosScanner(
            config=AgentosScannerConfig(enabled=True, url="http://scanner.test")
        )
        assert scanner.is_available() is True

    @staticmethod
    def test_map_finding_to_review_draft_returns_draft() -> None:
        scanner = AgentosScanner(config=AgentosScannerConfig(enabled=False))
        finding = ScannerFinding(
            finding_id="regex-rce-test",
            severity="high",
            confidence=0.8,
            file_path="test.py",
            line_number=1,
            evidence="test",
            title="Test",
            description="Test finding",
            extra={"rule_id": "regex-rce-test", "stage": "regex_code", "refers_to": ""},
        )
        draft = scanner.map_finding_to_review_draft(finding)
        assert draft.source_type == "scanner"
        assert draft.check_id is not None

    @staticmethod
    def test_protocol_structural_compatibility() -> None:
        """AgentosScanner should pass structural type check for SecurityScanner."""
        scanner: Any = AgentosScanner(config=AgentosScannerConfig(enabled=False))
        required_attrs = [
            "name",
            "display_name",
            "source_type",
            "is_available",
            "scan",
            "map_finding_to_review_draft",
        ]
        for attr in required_attrs:
            assert hasattr(scanner, attr), f"Missing Protocol attribute: {attr}"

    @staticmethod
    def test_scan_is_async() -> None:
        import inspect

        assert inspect.iscoroutinefunction(AgentosScanner.scan), "scan() must be async"

    @staticmethod
    def test_config_passed_to_constructor() -> None:
        config = AgentosScannerConfig(enabled=True, timeout_seconds=600)
        scanner = AgentosScanner(config=config)
        assert scanner.__dict__["_config"] is config
        assert scanner.__dict__["_config"].timeout_seconds == 600


# ─── AgentosScanner: scan() behaviour (mocked runner) ────────────────────


class TestAgentosScannerScan:
    """Verify AgentosScanner.scan() with a mocked _run_agentos_scan."""

    @pytest.fixture
    def scanner(self) -> AgentosScanner:
        return AgentosScanner(config=AgentosScannerConfig(enabled=True))

    @pytest.mark.asyncio
    async def test_scan_success(self, scanner: AgentosScanner) -> None:
        """Successful scan should return ScannerResult with findings."""
        from tests.unit.skill_review.scanners.agentos.conftest import (
            MockAuditEvent,
            MockFinding,
            MockScanResult,
        )

        mock_result = MockScanResult(
            skill_dir="/tmp/test-skill",
            dir_hash="abc123",
            risks=[
                MockFinding(
                    rule_id="regex-rce-subprocess-shell-true",
                    severity="critical",
                    confidence=0.95,
                    file_path="src/main.py",
                    line_number=42,
                    evidence="shell=True",
                    risk_point="RCE via shell=True",
                    stage="regex_code",
                ),
            ],
            overall_risk_level="critical",
            overall_confidence=0.95,
            audit_log=[
                MockAuditEvent(
                    timestamp=1000.0,
                    event_type="scan_started",
                    scan_id="scan-001",
                    skill_dir_hash="abc123",
                ),
            ],
            stage_durations={"regex_code": 0.5},
            flow_used="default",
            target_kind="skill",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert isinstance(result, ScannerResult)
        assert result.scanner_name == "agentos"
        assert result.success is True
        assert len(result.findings) == 1
        assert result.findings[0].finding_id.startswith("regex-rce-subprocess-shell-true:")
        assert result.metadata["skill_dir"] == "/tmp/test-skill"
        assert result.metadata["target_kind"] == "skill"
        assert result.error is None
        assert result.error_type is None

    @pytest.mark.asyncio
    async def test_scan_uses_the_kind_of_the_context(
        self, scanner: AgentosScanner
    ) -> None:
        """The kind skillhub asked for is the kind the scanner is asked to scan."""
        from tests.unit.skill_review.scanners.agentos.conftest import (
            MockScanResult,
        )

        mock_result = MockScanResult(
            skill_dir="/tmp/test-pkg",
            dir_hash="abc123",
            risks=[],
            overall_risk_level="none",
            overall_confidence=0.0,
            audit_log=[],
            stage_durations={},
            flow_used="package",
            target_kind="package",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ) as run:
            context = _make_context(
                {
                    "skill_dir": Path("/tmp/test-pkg"),
                    "target_kind": "package",
                }
            )
            result = await scanner.scan(context)

        assert run.await_args is not None
        assert run.await_args.kwargs["target_kind"] == "package"
        assert result.success is True
        assert result.metadata["target_kind"] == "package"

    @pytest.mark.asyncio
    async def test_scan_defaults_to_the_skill_kind(self, scanner: AgentosScanner) -> None:
        """Without an explicit kind, the scanner is asked to scan a skill."""
        from tests.unit.skill_review.scanners.agentos.conftest import (
            MockScanResult,
        )

        mock_result = MockScanResult(
            skill_dir="/tmp/test-skill",
            dir_hash="abc123",
            risks=[],
            overall_risk_level="none",
            overall_confidence=0.0,
            audit_log=[],
            stage_durations={},
            flow_used="default",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ) as run:
            await scanner.scan(_make_context())

        assert run.await_args is not None
        assert run.await_args.kwargs["target_kind"] == "skill"

    @pytest.mark.asyncio
    async def test_scan_passes_the_http_configuration(self) -> None:
        from tests.unit.skill_review.scanners.agentos.conftest import MockScanResult

        scanner = AgentosScanner(
            config=AgentosScannerConfig(
                enabled=True,
                url="http://scanner.test",
                auth_token="secret",
                timeout_seconds=42,
                poll_interval_seconds=0.5,
                connect_timeout_seconds=2,
            )
        )
        mock_result = MockScanResult(
            skill_dir="/tmp/test-skill",
            dir_hash="abc123",
            risks=[],
            overall_risk_level="none",
            overall_confidence=0.0,
            audit_log=[],
            stage_durations={},
            flow_used="default",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ) as run:
            await scanner.scan(_make_context())

        assert run.await_args is not None
        kwargs = run.await_args.kwargs
        assert kwargs["base_url"] == "http://scanner.test"
        assert kwargs["auth_token"] == "secret"
        assert kwargs["timeout"] == 42
        assert kwargs["poll_interval_seconds"] == 0.5
        assert kwargs["connect_timeout_seconds"] == 2

    @pytest.mark.asyncio
    async def test_scan_no_findings(self, scanner: AgentosScanner) -> None:
        """Scan with no risks should still succeed with empty findings."""
        from tests.unit.skill_review.scanners.agentos.conftest import (
            MockScanResult,
        )

        mock_result = MockScanResult(
            skill_dir="/tmp/test-skill",
            dir_hash="abc123",
            risks=[],
            overall_risk_level="none",
            overall_confidence=0.0,
            audit_log=[],
            stage_durations={},
            flow_used="default",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert result.success is True
        assert result.findings == []

    @pytest.mark.asyncio
    async def test_scan_runner_exception(self, scanner: AgentosScanner) -> None:
        """If _run_agentos_scan raises, scan() should catch and return error."""
        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            side_effect=RuntimeError("Unexpected crash"),
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert result.success is False
        assert result.findings == []
        assert result.error is not None
        assert "RuntimeError" in result.error
        assert result.error_type == "exception"

    @pytest.mark.asyncio
    async def test_scan_runner_timeout(self, scanner: AgentosScanner) -> None:
        """A timeout means the scan never finished — it must not read as clean."""
        from plugins_market.services.skill_review_scanners.agentos.runner import (
            FailedScan,
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=FailedScan(
                skill_dir="/tmp/test-skill",
                error="Scan timed out after 300s",
                error_type="timeout",
            ),
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert result.success is False
        assert result.findings == []
        assert result.error is not None
        assert result.error_type == "timeout"

    @pytest.mark.asyncio
    async def test_scan_propagates_agentos_timeout_result(self, scanner: AgentosScanner) -> None:
        """A synthetic error result must surface as a failure, not as success."""
        from plugins_market.services.skill_review_scanners.agentos.runner import (
            FailedScan,
        )

        mock_result = FailedScan(
            skill_dir="/tmp/test-skill",
            error="Scan timed out after 300s",
            error_type="timeout",
            target_kind="skill",
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=mock_result,
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert result.success is False
        assert result.findings == []
        assert result.error_type == "timeout"

    @pytest.mark.asyncio
    async def test_scan_of_a_missing_directory_is_a_failure(
        self, scanner: AgentosScanner
    ) -> None:
        """A target that was never scanned must not look like a clean scan."""
        from plugins_market.services.skill_review_scanners.agentos.runner import (
            FailedScan,
        )

        with patch(
            "plugins_market.services.skill_review_scanners.agentos.runner._run_agentos_scan",
            new_callable=AsyncMock,
            return_value=FailedScan(
                skill_dir="/tmp/does-not-exist",
                error="Skill directory does not exist: /tmp/does-not-exist",
                error_type="invalid_input",
            ),
        ):
            context = _make_context()
            result = await scanner.scan(context)

        assert result.success is False
        assert result.findings == []
        assert result.error_type == "invalid_input"


# ─── AgentosScannerConfig ────────────────────────────────────────────────


class TestAgentosScannerConfig:
    """Verify config creation and defaults."""

    @staticmethod
    def test_default_config() -> None:
        config = AgentosScannerConfig()
        assert config.enabled is False
        assert config.timeout_seconds == 300
        assert config.url == ""
        assert config.poll_interval_seconds == 1.0
        assert config.connect_timeout_seconds == 5.0

    @staticmethod
    def test_custom_config() -> None:
        config = AgentosScannerConfig(enabled=True, timeout_seconds=600)
        assert config.enabled is True
        assert config.timeout_seconds == 600