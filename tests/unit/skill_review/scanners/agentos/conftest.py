"""Shared stubs for the agentos scanner tests."""

from __future__ import annotations

from dataclasses import dataclass

import pytest


@dataclass
class MockFinding:
    """Stub for the agentos risk entry returned by the HTTP service."""

    rule_id: str = "regex-test"
    severity: str = "medium"
    file_path: str | None = "main.py"
    line_number: int | None = 1
    evidence: str | None = "some evidence"
    risk_point: str = "test risk point"
    category: str = ""


@pytest.fixture
def sample_finding() -> MockFinding:
    return MockFinding(
        rule_id="regex-rce-subprocess-shell-true",
        severity="critical",
        file_path="src/commands.py",
        line_number=42,
        evidence="subprocess.run(cmd, shell=True)",
        risk_point="Executes shell command with unsanitized input",
        category="rce",
    )


@pytest.fixture
def sample_finding_minimal() -> MockFinding:
    return MockFinding(
        rule_id="test-rule",
        severity="low",
        file_path=None,
        line_number=None,
        evidence=None,
        risk_point="",
    )
