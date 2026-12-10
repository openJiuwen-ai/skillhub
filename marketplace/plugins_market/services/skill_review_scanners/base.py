from __future__ import annotations

from dataclasses import dataclass, field


@dataclass
class ScannerFinding:
    finding_id: str
    severity: str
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
    error: str | None = None
    error_type: str | None = None


class ScannerExecutionError(RuntimeError):
    """Raised when an enabled scanner cannot complete its scan.

    A scanner that never ran must not look like a scanner that ran and found
    nothing.  The review pipeline turns this into ``system_failed`` and blocks
    publication, so a security check cannot silently disappear.
    """

    def __init__(self, message: str, *, failures: list[dict]) -> None:
        super().__init__(message)
        self.failures = failures
