from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Protocol

from skill_review.domain.types import ReviewFindingDraft


@dataclass
class ScannerContext:
    skill_dir: Path
    target_kind: str = "skill"
    """What the target is, as skillhub knows it (``"skill"`` / ``"package"``).

    The caller decides this from its own knowledge of the asset (the
    recorded plugin type), so a scanner never has to guess by looking at
    the files.  Optional: scanners that do not care about the kind keep
    working unchanged, and the default keeps a skill-shaped context.
    """

    archive_path: Path | None = None
    """Original ZIP archive when ``skill_dir`` is an extracted directory."""


@dataclass
class ScannerFinding:
    finding_id: str
    severity: str
    confidence: float
    file_path: str | None
    line_number: int | None
    evidence: str | None
    title: str
    description: str
    extra: dict = field(default_factory=dict)


@dataclass
class ScannerResult:
    scanner_name: str
    success: bool
    findings: list[ScannerFinding]
    metadata: dict = field(default_factory=dict)
    error: str | None = None
    error_type: str | None = None


class ScannerExecutionError(RuntimeError):
    """Raised when an enabled scanner cannot complete its scan.

    A scanner that never ran must not look like a scanner that ran and found
    nothing.  The review pipeline turns this into ``system_failed`` and blocks
    publication, so a security check cannot silently disappear.
    """

    def __init__(
        self,
        message: str,
        *,
        failures: list[dict],
        metadata: dict[str, dict],
    ) -> None:
        super().__init__(message)
        self.failures = failures
        self.metadata = metadata


class SecurityScanner(Protocol):
    """通用安全扫描器协议。skill_review 通过此协议与具体 scanner 解耦。"""

    @property
    def name(self) -> str:
        ...

    @property
    def display_name(self) -> str:
        ...

    @property
    def source_type(self) -> str:
        ...

    def is_available(self) -> bool:
        ...

    async def scan(self, context: ScannerContext) -> ScannerResult:
        ...

    def map_finding_to_review_draft(
        self, finding: ScannerFinding
    ) -> ReviewFindingDraft:
        ...
