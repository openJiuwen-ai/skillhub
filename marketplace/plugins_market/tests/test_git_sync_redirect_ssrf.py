# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.
"""Unit tests verifying git_skill_sync prevents HTTP redirect SSRF during git fetch."""

from __future__ import annotations

import subprocess
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest

from plugins_market.core.errors import PublishError
from plugins_market.services import git_skill_sync


def test_default_branch_uses_resolved_git_path(tmp_path):
    url = "https://example.com/org/skills.git"
    executable = str(tmp_path / "git")
    with (
        patch("plugins_market.utils.git_url_safety.socket.getaddrinfo",
              return_value=[(2, 1, 6, "", ("93.184.216.34", 443))]),
        patch.object(git_skill_sync.shutil, "which", return_value=executable) as lookup,
        patch.object(git_skill_sync.subprocess, "run") as run,
    ):
        run.return_value.stdout = "ref: refs/heads/trunk\tHEAD\n"
        assert git_skill_sync.git_default_branch(url) == "trunk"
        assert run.call_args.args[0] == [
            executable, "-c", "http.followRedirects=false", "ls-remote", "--symref", "--", url, "HEAD",
        ]
        lookup.return_value = None
        with pytest.raises(FileNotFoundError):
            git_skill_sync.git_default_branch(url)
        run.assert_called_once()


def test_git_sync_disables_http_redirects_and_restricts_protocol() -> None:
    calls: list[tuple[list[str], dict]] = []

    def fake_run(cmd, **kwargs):
        calls.append((list(cmd), dict(kwargs)))
        if "rev-parse" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout="a1b2c3d4e5f60708090a0b0c0d0e0f1011121314\n", stderr="")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    source = SimpleNamespace(
        id="test-source", repo_url="https://example.com/org/skills.git", ref="main", skills_subpath=None,
    )
    with (
        patch("plugins_market.utils.git_url_safety.socket.getaddrinfo",
              return_value=[(2, 1, 6, "", ("93.184.216.34", 443))]),
        patch.object(git_skill_sync.subprocess, "run", side_effect=fake_run),
        patch.object(git_skill_sync, "_finalize_git_source_sync_status"),
        patch.object(git_skill_sync, "_audit_git_sync_event"),
        pytest.raises(PublishError, match="未在指定目录下找到有效 skill 条目"),
    ):
        git_skill_sync.run_git_source_sync(db=MagicMock(), storage=MagicMock(), user_id="tester", source=source)

    fetch_calls = [(cmd, kw) for cmd, kw in calls if "fetch" in cmd]
    assert len(fetch_calls) == 1
    fetch_cmd, fetch_kw = fetch_calls[0]
    assert "-c" in fetch_cmd
    idx = fetch_cmd.index("-c")
    assert fetch_cmd[idx + 1] == "http.followRedirects=false"
    assert fetch_cmd[fetch_cmd.index("--depth") + 1] == "1"
    assert fetch_kw["env"]["GIT_ALLOW_PROTOCOL"] == "http:https"
    assert fetch_kw["env"]["GIT_TERMINAL_PROMPT"] == "0"


@pytest.mark.parametrize("url", ["file:///workspace/repo", "ssh://example.com/repo.git"])
def test_git_sync_rejects_unsupported_protocol_before_invoking_git(url: str) -> None:
    source = SimpleNamespace(id="test-source", repo_url=url, ref="main", skills_subpath=None)
    with patch.object(git_skill_sync.subprocess, "run") as mock_run:
        with pytest.raises(PublishError):
            git_skill_sync.run_git_source_sync(db=MagicMock(), storage=MagicMock(), user_id="tester", source=source)
    mock_run.assert_not_called()
