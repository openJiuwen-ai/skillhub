# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Project lookup must distinguish forks and never block Git-only discovery."""
import json
from contextlib import nullcontext
from unittest.mock import Mock

import httpx
import pytest

from plugins_market.core import gitcode_project as project

URL = "https://gitcode.com/Team/Tools.git"


def _page(*records):
    table = [None]
    for repo, project_id in records:
        index = len(table)
        table.extend([repo, project_id, f"https://gitcode.com/{repo}", {
            "id": index + 1, "path_with_namespace": index, "web_url": index + 2,
        }])
    return f'<script type="application/json" id="__NUXT_DATA__">{json.dumps(table)}</script>'.encode()


def _response(monkeypatch, content, status=200):
    stream = Mock(return_value=nullcontext(httpx.Response(status, content=content)))
    monkeypatch.setattr(project.httpx, "stream", stream)
    monkeypatch.setattr("plugins_market.utils.git_url_safety.socket.getaddrinfo",
                        lambda *args, **kwargs: [(2, 1, 6, "", ("93.184.216.34", 443))])
    return stream


def test_project_id_matches_the_full_fork_path(monkeypatch):
    content = _page(("upstream/tools", 77), ("Team/Tools", 9876543210123456789), ("Team/Tools", "9876543210123456789"))
    stream = _response(monkeypatch, content)
    assert project.fetch_gitcode_project_id(URL) == "9876543210123456789"
    assert stream.call_args.args == ("GET", "https://gitcode.com/Team/Tools")
    assert stream.call_args.kwargs["follow_redirects"] is False


@pytest.mark.parametrize("content", [
    _page(("other/tools", 1)),
    _page(("team/tools", 1), ("team/tools", 2)),
    _page(("team/tools", 0)),
    _page(("team/tools", True)),
    _page(("team/tools", 12)).replace(b"https://gitcode.com/team", b"https://gitcode.com/other"),
    b'<script id="__NUXT_DATA__">[{"id":-1,"path_with_namespace":90}]</script>',
    b'<script id="__NUXT_DATA__">{</script>',
    b"<html>login required</html>",
])
def test_unusable_metadata_returns_no_id(monkeypatch, content):
    _response(monkeypatch, content)
    warning = Mock()
    monkeypatch.setattr(project.logger, "warning", warning)
    assert project.fetch_gitcode_project_id(URL) == ""
    warning.assert_called_once()
    assert warning.call_args.kwargs["repo"] == "team/tools"
    assert warning.call_args.kwargs["reason"]


def test_lookup_is_optional_and_restricted(monkeypatch):
    warning = Mock()
    monkeypatch.setattr(project.logger, "warning", warning)
    stream = _response(monkeypatch, _page(("team/tools", 123)), status=302)
    assert project.fetch_gitcode_project_id("https://example.com/team/tools") == ""
    stream.assert_not_called()
    assert project.fetch_gitcode_project_id(URL) == ""
    assert warning.call_args.kwargs["reason"] == "http_302"
    stream.side_effect = httpx.ReadTimeout("timeout")
    assert project.fetch_gitcode_project_id(URL) == ""
    assert warning.call_args.kwargs["reason"] == "ReadTimeout"
    monkeypatch.setattr(project, "_MAX_PAGE_BYTES", 32)
    _response(monkeypatch, _page(("team/tools", 123)))
    assert project.fetch_gitcode_project_id(URL) == ""
    assert warning.call_args.kwargs["reason"] == "page_too_large"
