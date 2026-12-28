# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Best-effort project identification from GitCode's public repository page."""
from __future__ import annotations

import json
import re

import httpx

from plugins_market.core.errors import PublishError
from plugins_market.core.logging import get_logger
from plugins_market.core.plugin_sync_config import RepositoryAddress
from plugins_market.utils.git_url_safety import assert_public_git_clone_url

logger = get_logger(__name__)
_MAX_PAGE_BYTES = 4 * 1024 * 1024
_PAGE_DATA = re.compile(r"""<script\b[^>]*\bid=["']__NUXT_DATA__["'][^>]*>(.*?)</script>""", re.S)


def _project_id(page: str, repo: str) -> str:
    match = _PAGE_DATA.search(page)
    if not match:
        return ""
    data = json.loads(match.group(1))
    if not isinstance(data, list):
        return ""

    # Nuxt serializes fields as indexes into one shared table. Fork pages also
    # contain the upstream project, so neither the first ID nor the slug suffices.
    def field(row, key):
        index = row.get(key)
        return data[index] if type(index) is int and 0 <= index < len(data) else None

    ids = set()
    for row in data:
        if not isinstance(row, dict) or "path_with_namespace" not in row:
            continue
        path, url = field(row, "path_with_namespace"), field(row, "web_url")
        if not isinstance(path, str) or path.lower() != repo:
            continue
        if not isinstance(url, str) or url.rstrip("/").lower() != f"https://gitcode.com/{repo}":
            continue
        value = field(row, "id")
        if type(value) in (int, str) and re.fullmatch(r"[1-9][0-9]{0,18}", str(value)):
            ids.add(str(value))
    return ids.pop() if len(ids) == 1 else ""


def _unavailable(repo: str, reason: str) -> str:
    logger.warning("GitCode project ID unavailable", repo=repo, reason=reason)
    return ""


def fetch_gitcode_project_id(repo_url: str) -> str:
    """No Git credentials, redirects or browser session are used for this lookup."""
    repo = ""
    try:
        address = RepositoryAddress(repo_url=repo_url)
        repo = address.repo
        url = assert_public_git_clone_url(address.repo_url.rstrip("/").removesuffix(".git"))
        with httpx.stream("GET", url, timeout=5, follow_redirects=False, trust_env=False) as response:
            if response.status_code != 200:
                return _unavailable(repo, f"http_{response.status_code}")
            page = bytearray()
            for chunk in response.iter_bytes(chunk_size=65536):
                if len(page) + len(chunk) > _MAX_PAGE_BYTES:
                    return _unavailable(repo, "page_too_large")
                page.extend(chunk)
        return _project_id(page.decode("utf-8"), repo) or _unavailable(repo, "missing_or_ambiguous_metadata")
    except (httpx.HTTPError, PublishError, OSError, ValueError, RecursionError) as exc:
        return _unavailable(repo, type(exc).__name__)
