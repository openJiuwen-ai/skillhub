"""AgentOS scanner — ``SecurityScanner`` protocol implementation.

This package provides the ``AgentosScanner`` class that calls the
``security_skill_scan`` HTTP service as a pluggable security scanner for the
skillhub review pipeline.  skillhub does not import the scanner package.

Exports:
    - ``AgentosScanner`` — the main scanner class.
    - ``AgentosScannerConfig`` — configuration dataclass.
    - ``load_agentos_config`` — config loader.
    - ``map_finding_to_review_draft`` — single-finding mapper.
    - ``map_findings_to_review_drafts`` — batch mapper.
"""

from __future__ import annotations

import logging

from plugins_market.services.skill_review_scanners.agentos.adapter import (
    finding_to_scanner_finding,
    scan_result_to_metadata,
)
from plugins_market.services.skill_review_scanners.agentos.config import (
    AgentosScannerConfig,
    load_agentos_config,
)
from plugins_market.services.skill_review_scanners.agentos.mapper import (
    map_finding_to_review_draft,
    map_findings_to_review_drafts,
)
from plugins_market.services.skill_review_scanners.base import (
    ScannerContext,
    ScannerFinding,
    ScannerResult,
)
from skill_review.domain.types import ReviewFindingDraft

logger = logging.getLogger(__name__)


class AgentosScanner:
    """``SecurityScanner`` protocol implementation calling the agentos service.

    Properties:
        - ``name``: ``"agentos"``
        - ``display_name``: ``"AgentOS 扫描"``
        - ``source_type``: ``"scanner"``

    Usage::

        scanner = AgentosScanner()
        if scanner.is_available():
            result = await scanner.scan(context)
            for draft in scanner.map_finding_to_review_draft(f):
                ...
    """

    def __init__(self, config: AgentosScannerConfig | None = None) -> None:
        self._config = config or load_agentos_config()

    # ── Protocol properties ──────────────────────────────────────────────

    @property
    def name(self) -> str:
        return "agentos"

    @property
    def display_name(self) -> str:
        return "AgentOS 扫描"

    @property
    def source_type(self) -> str:
        return "scanner"

    # ── Availability ─────────────────────────────────────────────────────

    def is_available(self) -> bool:
        """Return ``True`` if the scanner is enabled in configuration.

        The package no longer has to be importable: the scanner talks to the
        agentos HTTP service.  A missing or wrong URL is reported at scan
        time, so an enabled-but-unreachable scanner blocks the review instead
        of being silently skipped.
        """
        return self._config.enabled

    # ── Scan ─────────────────────────────────────────────────────────────

    async def scan(self, context: ScannerContext) -> ScannerResult:
        """Run the agentos scan and return a ``ScannerResult``.

        The method follows the protocol contract: it **never** raises.
        All exceptions are caught and converted to a ``ScannerResult``
        with ``success=False``.

        Implementation steps:
        1. Call ``_run_agentos_scan`` (runner module) with timeout, for
           the kind of target skillhub asked for.
        2. Convert each agentos ``Finding`` → ``ScannerFinding`` (adapter).
        4. Build ``ScannerResult`` with findings, events, and metadata.
        """
        try:
            from plugins_market.services.skill_review_scanners.agentos.runner import (
                FailedScan,
                _run_agentos_scan,
            )

            # Step 1: execute the scan
            archive_path = context.archive_path or context.skill_dir
            if archive_path.is_dir():
                return ScannerResult(
                    scanner_name=self.name,
                    success=False,
                    findings=[],
                        metadata={},
                    error="agentos requires an archive file, got a directory",
                    error_type="invalid_input",
                )
            agentos_result = await _run_agentos_scan(
                skill_dir=archive_path,
                timeout=self._config.timeout_seconds,
                target_kind=context.target_kind,
                base_url=self._config.url,
                auth_token=self._config.auth_token,
                poll_interval_seconds=self._config.poll_interval_seconds,
                connect_timeout_seconds=self._config.connect_timeout_seconds,
            )

            # A scan that never ran is not a scan that found nothing: report
            # the failure instead of an empty, successful result.
            if isinstance(agentos_result, FailedScan):
                return ScannerResult(
                    scanner_name=self.name,
                    success=False,
                    findings=[],
                        metadata={},
                    error=agentos_result.error or None,
                    error_type=agentos_result.error_type or None,
                )

            # Step 2: convert findings
            findings: list[ScannerFinding] = []
            if agentos_result.risks:
                for finding in agentos_result.risks:
                    converted = finding_to_scanner_finding(finding)
                    # The requested kind is authoritative: the mapper and the
                    # aggregation catalog must agree on it.
                    converted.extra["target_kind"] = context.target_kind
                    findings.append(converted)

            # Step 3: build metadata
            metadata = scan_result_to_metadata(agentos_result)

            return ScannerResult(
                scanner_name=self.name,
                success=True,
                findings=findings,
                metadata=metadata,
                error=None,
                error_type=None,
            )

        except Exception as exc:
            logger.exception("AgentosScanner.scan() failed: %s", exc)
            return ScannerResult(
                scanner_name=self.name,
                success=False,
                findings=[],
                metadata={},
                error=f"{type(exc).__name__}: {exc}",
                error_type="exception",
            )

    # ── Mapping ──────────────────────────────────────────────────────────

    def map_finding_to_review_draft(
        self,
        finding: ScannerFinding,
    ) -> "ReviewFindingDraft":
        """Convert a scanner ``ScannerFinding`` to a ``ReviewFindingDraft``.

        Delegates to ``mapper.map_finding_to_review_draft`` with the
        scanner's ``source_type``.
        """
        return map_finding_to_review_draft(
            finding,
            source_type=self.source_type,
        )


__all__ = [
    "AgentosScanner",
    "AgentosScannerConfig",
    "load_agentos_config",
    "map_finding_to_review_draft",
    "map_findings_to_review_drafts",
]
