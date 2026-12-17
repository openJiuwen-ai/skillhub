# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.
"""Unit tests verifying git_skill_sync prevents HTTP redirect SSRF during git fetch."""

from __future__ import annotations

import importlib.util
import os
import subprocess
import sys
import types
from pathlib import Path
from unittest.mock import patch

import pytest

os.environ.setdefault("MARKET_DB_URL", "mysql+pymysql://test:test@127.0.0.1:3306/test")

try:
    from plugins_market.core.errors import PublishError
    from plugins_market.services import git_skill_sync
except ModuleNotFoundError:
    # Minimal loader when optional logging/ORM runtime deps (e.g. structlog) are absent.
    _market_root = Path(__file__).resolve().parents[2]
    if str(_market_root) not in sys.path:
        sys.path.insert(0, str(_market_root))

    if "structlog" not in sys.modules:
        _sl = types.ModuleType("structlog")
        _sl.get_logger = lambda *a, **kw: types.SimpleNamespace(
            info=lambda *x, **y: None,
            warning=lambda *x, **y: None,
            error=lambda *x, **y: None,
            debug=lambda *x, **y: None,
        )
        _sl.configure = lambda *a, **kw: None
        _sl.stdlib = types.SimpleNamespace(
            LoggerFactory=lambda *a, **kw: None,
            BoundLogger=object,
            add_log_level=lambda *a, **kw: None,
            add_logger_name=lambda *a, **kw: None,
            ProcessorFormatter=types.SimpleNamespace(wrap_for_formatter=lambda *a, **kw: None),
        )
        _sl.processors = types.SimpleNamespace(
            TimeStamper=lambda *a, **kw: None,
            StackInfoRenderer=lambda *a, **kw: None,
            format_exc_info=lambda *a, **kw: None,
            JSONRenderer=lambda *a, **kw: None,
            UnicodeDecoder=lambda *a, **kw: None,
            CallsiteParameterAdder=lambda *a, **kw: None,
            CallsiteParameter=types.SimpleNamespace(FILENAME=1, LINENO=2, FUNC_NAME=3),
        )
        _sl_cv = types.ModuleType("structlog.contextvars")
        _sl_cv.merge_contextvars = lambda *a, **kw: None
        _sl_cv.bind_contextvars = lambda *a, **kw: None
        _sl_cv.clear_contextvars = lambda *a, **kw: None
        _sl_cv.unbind_contextvars = lambda *a, **kw: None
        _sl.contextvars = _sl_cv
        _sl.dev = types.SimpleNamespace(ConsoleRenderer=lambda *a, **kw: None)
        _sl.__path__ = []
        sys.modules["structlog"] = _sl
        sys.modules["structlog.contextvars"] = _sl_cv

    if "boto3" not in sys.modules:
        _b3 = types.ModuleType("boto3")
        _b3.client = lambda *a, **kw: None
        sys.modules["boto3"] = _b3
    if "botocore" not in sys.modules:
        _bc = types.ModuleType("botocore")
        _bc.__path__ = []
        _bc_exc = types.ModuleType("botocore.exceptions")
        _bc_exc.BotoCoreError = Exception
        _bc_exc.ClientError = Exception
        _bc_cfg = types.ModuleType("botocore.config")
        _bc_cfg.Config = lambda *a, **kw: None
        sys.modules["botocore"] = _bc
        sys.modules["botocore.exceptions"] = _bc_exc
        sys.modules["botocore.config"] = _bc_cfg

    from plugins_market.core.errors import PublishError
    from plugins_market.services import git_skill_sync


def test_git_clone_at_ref_disables_http_redirects_and_restricts_protocol(tmp_path: Path) -> None:
    calls: list[tuple[list[str], dict]] = []

    def fake_run(cmd, **kwargs):
        calls.append((list(cmd), dict(kwargs)))
        if "rev-parse" in cmd:
            return subprocess.CompletedProcess(cmd, 0, stdout="a1b2c3d4e5f60708090a0b0c0d0e0f1011121314\n", stderr="")
        return subprocess.CompletedProcess(cmd, 0, stdout="", stderr="")

    with (
        patch.object(git_skill_sync, "assert_public_git_clone_url", side_effect=lambda u: u),
        patch.object(git_skill_sync, "assert_resolved_git_host_allowed", return_value=None),
        patch.object(git_skill_sync.subprocess, "run", side_effect=fake_run),
    ):
        sha = git_skill_sync._git_clone_at_ref(
            repo_url="https://example.com/org/skills.git",
            ref="main",
            dest=tmp_path / "clone",
        )

    assert sha.startswith("a1b2c3d")
    fetch_calls = [(cmd, kw) for cmd, kw in calls if "fetch" in cmd]
    assert len(fetch_calls) == 1
    fetch_cmd, fetch_kw = fetch_calls[0]
    assert "-c" in fetch_cmd
    idx = fetch_cmd.index("-c")
    assert fetch_cmd[idx + 1] == "http.followRedirects=false"
    assert fetch_kw["env"]["GIT_ALLOW_PROTOCOL"] == "http:https"
    assert fetch_kw["env"]["GIT_TERMINAL_PROMPT"] == "0"


@pytest.mark.parametrize(
    "bad_url",
    [
        "http://127.0.0.1/repo.git",
        "http://169.254.169.254/latest/meta-data/",
        "file:///etc/passwd",
        "ssh://git@internal.local/repo.git",
    ],
)
def test_git_clone_at_ref_rejects_unsafe_url_before_invoking_git(tmp_path: Path, bad_url: str) -> None:
    with patch.object(git_skill_sync.subprocess, "run") as mock_run:
        with pytest.raises(PublishError):
            git_skill_sync._git_clone_at_ref(
                repo_url=bad_url,
                ref="main",
                dest=tmp_path / "clone",
            )
    mock_run.assert_not_called()
