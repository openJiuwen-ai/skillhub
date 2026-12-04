from __future__ import annotations

from dataclasses import dataclass

from plugins_market.services.skill_review_scanners.base import (
    ScannerContext,
    ScannerFinding,
    ScannerResult,
)
from plugins_market.services.skill_review_scanners.registry import (
    ScannerRegistry,
    build_default_registry,
)
from skill_review.domain.types import ReviewFindingDraft


# ---------------------------------------------------------------------------
# Mock scanners for testing
# ---------------------------------------------------------------------------


@dataclass
class _AvailableScanner:
    """A mock scanner that is always available."""
    name: str = "available-scanner"
    display_name: str = "Available Scanner"
    source_type: str = "scanner"

    @staticmethod
    def is_available() -> bool:
        return True

    async def scan(self, context: ScannerContext) -> ScannerResult:
        return ScannerResult(
            scanner_name=self.name,
            success=True,
            findings=[],
        )

    def map_finding_to_review_draft(self, finding: ScannerFinding) -> ReviewFindingDraft:
        return ReviewFindingDraft(
            source_type=self.source_type,
            section_key="authorization",
            check_id=f"scanner.{self.name}",
            severity="medium",
            confidence="medium",
            category="security",
            capability=self.name,
            title=finding.title,
            description=finding.description,
            recommendation="",
            gate_recommendation="info",
            evidence=[],
        )


@dataclass
class _UnavailableScanner:
    """A mock scanner that is NOT available."""
    name: str = "unavailable-scanner"
    display_name: str = "Unavailable Scanner"
    source_type: str = "scanner"

    @staticmethod
    def is_available() -> bool:
        return False

    async def scan(self, context: ScannerContext) -> ScannerResult:
        return ScannerResult(
            scanner_name=self.name,
            success=False,
            findings=[],
        )

    def map_finding_to_review_draft(self, finding: ScannerFinding) -> ReviewFindingDraft:
        return ReviewFindingDraft(
            source_type=self.source_type,
            section_key="authorization",
            check_id=f"scanner.{self.name}",
            severity="medium",
            confidence="medium",
            category="security",
            capability=self.name,
            title=finding.title,
            description=finding.description,
            recommendation="",
            gate_recommendation="info",
            evidence=[],
        )


# ---------------------------------------------------------------------------
# Tests
# ---------------------------------------------------------------------------


class TestBuildDefaultRegistry:
    """Verify build_default_registry() behavior."""

    @staticmethod
    def test_does_not_throw() -> None:
        """build_default_registry() should not raise even with no scanners."""
        registry = build_default_registry()
        assert registry is not None
        assert isinstance(registry, ScannerRegistry)

    @staticmethod
    def test_default_registry_contains_agentos_scanner() -> None:
        """Phase 2+: default registry registers the agentos scanner when importable.

        Whether agentos is enabled is governed by configuration
        (``SCANNER_AGENTOS_ENABLED``); the registry should always surface
        the scanner name when its module is importable.  ``get_enabled()``
        is filtered by ``is_available()``, so the assertion is permissive.
        """
        registry = build_default_registry()
        assert "agentos" in registry.all_names()

    @staticmethod
    def test_returns_scanner_registry_instance() -> None:
        """build_default_registry() returns a ScannerRegistry instance."""
        registry = build_default_registry()
        assert isinstance(registry, ScannerRegistry)

    @staticmethod
    def test_constructor_error_is_recorded(monkeypatch) -> None:
        """A scanner constructor failure must be visible, not silently empty."""
        import plugins_market.services.skill_review_scanners.agentos as agentos_module

        class BrokenScanner:
            def __init__(self) -> None:
                raise RuntimeError("bad scanner config")

        monkeypatch.setattr(agentos_module, "AgentosScanner", BrokenScanner)
        registry = build_default_registry()

        assert "agentos" in registry.import_errors
        assert registry.all_names() == []


class TestScannerRegistry:
    """Verify ScannerRegistry query methods."""

    @staticmethod
    def test_get_enabled_filters_available_only() -> None:
        """get_enabled() should only return scanners where is_available()=True."""
        available = _AvailableScanner()
        unavailable = _UnavailableScanner()
        registry = ScannerRegistry([available, unavailable])

        enabled = registry.get_enabled()
        assert len(enabled) == 1
        assert enabled[0].name == "available-scanner"

    @staticmethod
    def test_get_enabled_all_available() -> None:
        """get_enabled() returns all scanners when all are available."""
        s1 = _AvailableScanner(name="scanner-a")
        s2 = _AvailableScanner(name="scanner-b")
        registry = ScannerRegistry([s1, s2])

        enabled = registry.get_enabled()
        assert len(enabled) == 2
        names = {s.name for s in enabled}
        assert names == {"scanner-a", "scanner-b"}

    @staticmethod
    def test_get_enabled_none_available() -> None:
        """get_enabled() returns empty list when no scanners are available."""
        s1 = _UnavailableScanner(name="s1")
        s2 = _UnavailableScanner(name="s2")
        registry = ScannerRegistry([s1, s2])

        assert registry.get_enabled() == []

    @staticmethod
    def test_get_enabled_empty_registry() -> None:
        """get_enabled() returns empty list for empty registry."""
        registry = ScannerRegistry([])
        assert registry.get_enabled() == []

    @staticmethod
    def test_all_names_includes_all() -> None:
        """all_names() returns all registered names regardless of availability."""
        available = _AvailableScanner(name="scanner-a")
        unavailable = _UnavailableScanner(name="scanner-b")
        registry = ScannerRegistry([available, unavailable])

        names = registry.all_names()
        assert sorted(names) == ["scanner-a", "scanner-b"]

    @staticmethod
    def test_all_names_empty() -> None:
        """all_names() returns empty list for empty registry."""
        registry = ScannerRegistry([])
        assert registry.all_names() == []

    @staticmethod
    def test_get_scanner_found() -> None:
        """get_scanner() returns the scanner by name."""
        scanner = _AvailableScanner(name="my-scanner")
        registry = ScannerRegistry([scanner])

        result = registry.get_scanner("my-scanner")
        assert result is scanner
        assert result.name == "my-scanner"

    @staticmethod
    def test_get_scanner_not_found() -> None:
        """get_scanner() returns None for unknown name."""
        registry = ScannerRegistry([])
        assert registry.get_scanner("nonexistent") is None

    @staticmethod
    def test_get_scanner_case_sensitive() -> None:
        """get_scanner() is case-sensitive."""
        scanner = _AvailableScanner(name="MyScanner")
        registry = ScannerRegistry([scanner])

        assert registry.get_scanner("MyScanner") is scanner
        assert registry.get_scanner("myscanner") is None

    @staticmethod
    def test_get_enabled_mixed_availability() -> None:
        """get_enabled() correctly filters when some scanners are available."""
        s1 = _AvailableScanner(name="alpha")
        s2 = _UnavailableScanner(name="beta")
        s3 = _AvailableScanner(name="gamma")
        registry = ScannerRegistry([s1, s2, s3])

        enabled = registry.get_enabled()
        assert len(enabled) == 2
        names = {s.name for s in enabled}
        assert names == {"alpha", "gamma"}

    @staticmethod
    def test_all_names_does_not_affect_get_enabled() -> None:
        """all_names() and get_enabled() are independent operations."""
        s1 = _AvailableScanner(name="a")
        s2 = _UnavailableScanner(name="b")
        registry = ScannerRegistry([s1, s2])

        # all_names returns all
        assert sorted(registry.all_names()) == ["a", "b"]
        # get_enabled still filters
        assert len(registry.get_enabled()) == 1
        assert registry.get_enabled()[0].name == "a"