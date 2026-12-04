from __future__ import annotations

import logging
from dataclasses import dataclass

from plugins_market.core.config import ScannerConfigEntry, settings

logger = logging.getLogger(__name__)


@dataclass
class AgentosScannerConfig:
    """Configuration for the agentos scanner.

    Fields are read from ``Settings.skill_review_scanners["agentos"]``,
    which is populated from ``SCANNER_AGENTOS_*`` environment variables.
    """

    enabled: bool = False
    """Whether the agentos scanner is enabled.  Default: ``False``."""

    timeout_seconds: int = 300
    """Timeout in seconds for a single scan.  Default: ``300`` (5 minutes)."""

    url: str = ""
    """Base URL of the agentos scan service (``http://127.0.0.1:8000``)."""

    auth_token: str = ""
    """Optional bearer token sent to the scan service."""

    poll_interval_seconds: float = 1.0
    """Delay between result polls.  Default: ``1.0``."""

    connect_timeout_seconds: float = 5.0
    """Connection timeout for HTTP calls.  Default: ``5.0``."""


def load_agentos_config() -> AgentosScannerConfig:
    """Load the agentos scanner configuration from global settings.

    Reads ``settings.skill_review_scanners.get("agentos", ...)``, falling
    back to a default ``AgentosScannerConfig()`` when the key is absent.
    """
    entry: ScannerConfigEntry | None = settings.skill_review_scanners.get("agentos")
    if entry is None:
        logger.warning("agentos scanner config is missing; scanner will be skipped")
        return AgentosScannerConfig()
    if not entry.enabled:
        logger.warning("agentos scanner is disabled; scanner will be skipped")
    return AgentosScannerConfig(
        enabled=entry.enabled,
        timeout_seconds=entry.timeout_seconds,
        url=entry.url,
        auth_token=entry.auth_token,
        poll_interval_seconds=entry.poll_interval_seconds,
        connect_timeout_seconds=entry.connect_timeout_seconds,
    )
