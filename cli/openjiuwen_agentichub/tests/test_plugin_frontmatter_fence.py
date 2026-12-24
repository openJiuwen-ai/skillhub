# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import tempfile
import unittest
from pathlib import Path

from cli_core.plugin import _parse_skill_frontmatter


def _parse(content: str):
    with tempfile.TemporaryDirectory() as tmp:
        skill_md = Path(tmp) / "SKILL.md"
        skill_md.write_text(content, encoding="utf-8")
        return _parse_skill_frontmatter(skill_md)


class PluginFrontmatterFenceTest(unittest.TestCase):
    def test_accepts_real_closing_fence_with_trailing_spaces(self) -> None:
        fm, err = _parse("---\nname: demo-skill\ndescription: x\n---   \nbody\n")
        self.assertIsNone(err)
        self.assertEqual(fm, {"name": "demo-skill", "description": "x"})

    def test_rejects_overlong_closing_fence(self) -> None:
        fm, err = _parse("---\nname: demo-skill\ndescription: x\n----\nbody\n")
        self.assertIsNone(fm)
        self.assertIn("not closed", err)

    def test_rejects_closing_fence_with_trailing_text(self) -> None:
        fm, err = _parse("---\nname: demo-skill\ndescription: x\n--- trailing\nbody\n")
        self.assertIsNone(fm)
        self.assertIn("not closed", err)

    def test_rejects_opening_fence_with_inline_text(self) -> None:
        fm, err = _parse("---name: demo-skill\ndescription: x\n---\nbody\n")
        self.assertIsNone(fm)
        self.assertIn("must start with YAML frontmatter", err)

    def test_indented_dashes_inside_block_scalar_do_not_close_frontmatter(self) -> None:
        content = (
            "---\nname: demo-skill\ndescription: |\n  line1\n  ---\n  line2\n---\nbody\n"
        )
        fm, err = _parse(content)
        self.assertIsNone(err)
        self.assertEqual(fm["description"], "line1\n---\nline2")

    def test_accepts_bom_prefixed_frontmatter(self) -> None:
        fm, err = _parse("﻿---\nname: demo-skill\ndescription: x\n---\nbody\n")
        self.assertIsNone(err)
        self.assertEqual(fm["name"], "demo-skill")
