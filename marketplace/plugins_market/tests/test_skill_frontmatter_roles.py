# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Server-side SKILL.md roles validation must reject duplicate role ids like the CLI does."""

from __future__ import annotations

import pytest

from plugins_market.core.errors import PublishError
from plugins_market.validation.types.skill import validate_skill_frontmatter


def _fm(kind: str, *ids: object) -> dict:
    return {
        "kind": kind,
        "name": "demo-check",
        "description": "Compare",
        "roles": [{"id": role_id} for role_id in ids],
    }


@pytest.mark.parametrize("kind", ["swarm-skill", "team-skill"])
def test_accepts_distinct_role_ids(kind: str) -> None:
    assert (
        validate_skill_frontmatter(_fm(kind, "a", "b"), dir_name="demo-check", yaml_name="demo-check")
        == "Compare"
    )


@pytest.mark.parametrize("kind", ["swarm-skill", "team-skill"])
@pytest.mark.parametrize("ids", [("a", "a"), ("a", " a "), (" a", "a ")])
def test_rejects_duplicate_role_ids_after_trimming(kind: str, ids: tuple[str, ...]) -> None:
    with pytest.raises(PublishError) as exc_info:
        validate_skill_frontmatter(_fm(kind, *ids), dir_name="demo-check", yaml_name="demo-check")
    err = exc_info.value
    assert err.error == "invalid_skill_md"
    assert "roles[1]" in err.message and "roles[0]" in err.message


def test_role_ids_compare_case_sensitively_and_plain_skill_is_untouched() -> None:
    assert (
        validate_skill_frontmatter(_fm("swarm-skill", "A", "a"), dir_name="demo-check", yaml_name="demo-check")
        == "Compare"
    )
    plain = {"name": "demo-check", "description": "Compare"}
    assert validate_skill_frontmatter(plain, dir_name="demo-check", yaml_name="demo-check") == "Compare"
