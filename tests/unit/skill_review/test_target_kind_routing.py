"""Tests for the review flow's scan-target routing.

skillhub knows the type of every asset, so the review flow decides
whether a target is scanned as a skill or as a package — the scanner is
never asked to work it out from the files.
"""

from __future__ import annotations

import pytest

from plugins_market.services.skill_review import _scanner_target_kind


class TestScannerTargetKind:
    """Verify the asset type maps to the kind the scanner is asked for."""

    @pytest.mark.parametrize("plugin_type", ["skill", "swarmskill", "teamskills"])
    def test_skill_like_types_are_scanned_as_skills(self, plugin_type: str) -> None:
        assert _scanner_target_kind(plugin_type) == "skill"

    @pytest.mark.parametrize(
        "plugin_type", ["tools", "mcp-stdio", "restful-api", "plugin"]
    )
    def test_other_types_are_scanned_as_packages(self, plugin_type: str) -> None:
        assert _scanner_target_kind(plugin_type) == "package"

    @pytest.mark.parametrize("plugin_type", [None, "", "  "])
    def test_missing_type_falls_back_to_package(self, plugin_type: str | None) -> None:
        assert _scanner_target_kind(plugin_type) == "package"
