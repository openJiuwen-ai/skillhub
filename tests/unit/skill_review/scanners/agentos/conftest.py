"""Pytest fixtures and mocks for agentos scanner tests.

We mock ``agentos_skill_scan`` at the import level so that the agentos
scanner module can be imported and tested without the real package.
"""

from __future__ import annotations

from dataclasses import dataclass, field

import pytest


# ─── Agentos type stubs ──────────────────────────────────────────────────

@dataclass(frozen=True)
class MockFinding:
    """Mirrors ``agentos_skill_scan.core.types.Finding``."""
    rule_id: str
    severity: str
    confidence: float
    file_path: str | None = None
    line_number: int | None = None
    evidence: str | None = None
    refers_to: tuple[str, ...] = ()
    verdict: str | None = None
    risk_point: str = ""
    stage: str = ""
    category: str = ""


@dataclass(frozen=True)
class MockAuditEvent:
    """Mirrors ``agentos_skill_scan.core.types.AuditEvent``."""
    timestamp: float
    event_type: str
    scan_id: str
    skill_dir_hash: str
    stage_name: str | None = None
    payload: dict = field(default_factory=dict)


@dataclass
class MockScanResult:
    """Mirrors ``agentos_skill_scan.core.types.ScanResult``."""

    skill_dir: str
    dir_hash: str
    risks: list
    overall_risk_level: str
    overall_confidence: float
    audit_log: list
    stage_durations: dict
    flow_used: str
    stage_backends: dict = field(default_factory=dict)
    target_kind: str = "skill"


# ─── Pytest fixtures ─────────────────────────────────────────────────────


@pytest.fixture
def sample_finding() -> MockFinding:
    return MockFinding(
        rule_id="regex-rce-subprocess-shell-true",
        severity="critical",
        confidence=0.95,
        file_path="src/commands.py",
        line_number=42,
        evidence="subprocess.run(cmd, shell=True)",
        risk_point="Executes shell command with unsanitized input",
        stage="regex_code",
    )


@pytest.fixture
def sample_finding_low_confidence() -> MockFinding:
    return MockFinding(
        rule_id="regex-supply-chain-cve-version",
        severity="medium",
        confidence=0.35,
        file_path="requirements.txt",
        line_number=10,
        evidence="django==3.2.0",
        risk_point="Pinned dependency may contain known CVEs",
        stage="regex_txt",
    )


@pytest.fixture
def sample_scan_result(sample_finding: MockFinding) -> MockScanResult:
    return MockScanResult(
        skill_dir="/tmp/test-skill",
        dir_hash="abc123",
        risks=[sample_finding],
        overall_risk_level="critical",
        overall_confidence=0.95,
        audit_log=[
            MockAuditEvent(
                timestamp=1000.0,
                event_type="scan_started",
                scan_id="scan-001",
                skill_dir_hash="abc123",
            ),
            MockAuditEvent(
                timestamp=1001.0,
                event_type="scan_completed",
                scan_id="scan-001",
                skill_dir_hash="abc123",
                stage_name="summary",
                payload={"count": 1},
            ),
        ],
        stage_durations={"regex_code": 0.5, "summary": 0.1},
        flow_used="default",
    )
