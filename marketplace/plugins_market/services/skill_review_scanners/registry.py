from __future__ import annotations

import logging

from plugins_market.services.skill_review_scanners.base import SecurityScanner

logger = logging.getLogger(__name__)


class ScannerRegistry:
    """Registry of available security scanners.

    Maintains a mapping of scanner name → SecurityScanner instance and
    provides query methods for enabled scanners and name lookups.
    """

    def __init__(self, scanners: list[SecurityScanner]) -> None:
        self._scanners: dict[str, SecurityScanner] = {s.name: s for s in scanners}
        self.import_errors: dict[str, str] = {}

    def get_enabled(self) -> list[SecurityScanner]:
        """Return scanners where is_available() returns True."""
        return [s for s in self._scanners.values() if s.is_available()]

    def get_scanner(self, name: str) -> SecurityScanner | None:
        """Get a specific scanner by name, or None if not registered."""
        return self._scanners.get(name)

    def all_names(self) -> list[str]:
        """Return all registered scanner names (regardless of availability)."""
        return list(self._scanners.keys())


def build_default_registry() -> ScannerRegistry:
    """Build the default scanner registry.

    The built-in scanners live in this package, so the import cannot fail for
    a missing third-party extra.  Availability (enabled + reachable) is
    decided by each scanner at runtime.
    """
    scanner: SecurityScanner | None = None
    import_error: Exception | None = None
    try:
        from plugins_market.services.skill_review_scanners.agentos import AgentosScanner

        scanner = AgentosScanner()
    except Exception as exc:  # noqa: BLE001 - built-in scanner must not fail open
        logger.exception("failed to initialize built-in agentos scanner")
        import_error = exc

    registry = ScannerRegistry([scanner] if scanner is not None else [])
    if import_error is not None:
        registry.import_errors["agentos"] = str(import_error)
    return registry
