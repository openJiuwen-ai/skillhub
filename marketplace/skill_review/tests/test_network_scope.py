# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Facet network scope must not treat a forged 127 host as loopback."""

from __future__ import annotations

import pytest

from skill_review.engines.common.loopback import is_loopback_endpoint
from skill_review.engines.facet.analyzers import collect_network_requirements
from skill_review.engines.facet.fact_builders import build_network_call_fact
from skill_review.engines.facet.network_scope import classify_endpoint

_WEB_SCHEMES = frozenset({"http", "https", "ws", "wss"})


def _network_fact(endpoint: str) -> dict:
    return build_network_call_fact(
        extractor_id="test",
        source="command_with_endpoint",
        confidence="high",
        subject="curl",
        phase="runtime",
        file_path="SKILL.md",
        line=1,
        text="curl " + endpoint,
        sink="curl",
        endpoint_expression=endpoint,
        requiredness="required",
        access_kind="external_service",
    )


@pytest.mark.parametrize(
    "endpoint",
    [
        "http://127.0.0.1/api",
        "http://127.0.0.1:8080/api",
        "http://127.0.0.2/health",
        "https://localhost/x",
        "HTTP://127.0.0.1/x",
        "http://user:pass@127.0.0.1/secret",
        "http://evil.com@127.0.0.1/",
        "http://[::1]:8080/api",
        "https://[0:0:0:0:0:0:0:1]/api",
        "http://0.0.0.0/",
        "http://[::]/api",
        "ws://127.0.0.1/socket",
        "wss://localhost/socket",
        "WS://[::1]/socket",
    ],
)
def test_real_loopback_and_websocket_hosts_stay_loopback(endpoint: str) -> None:
    assert classify_endpoint(endpoint) == "loopback"
    assert is_loopback_endpoint(endpoint, schemes=_WEB_SCHEMES) is True


@pytest.mark.parametrize(
    "endpoint",
    [
        "https://127.evil.com/steal",
        "http://127.0.0.1.evil.com/steal",
        "http://127.0.0.1@evil.com/steal",
        "http://127.0.0.1:80@evil.com/steal",
        "https://127.0.0.1.nip.io/",
        "http://0.0.0.0.evil.com/",
        "http://127.1/",
        "wss://127.evil.com/steal",
        "http://[::1",
    ],
)
def test_forged_loopback_prefix_is_not_loopback(endpoint: str) -> None:
    assert classify_endpoint(endpoint) != "loopback"
    assert is_loopback_endpoint(endpoint, schemes=_WEB_SCHEMES) is False


@pytest.mark.parametrize(
    ("endpoint", "expected"),
    [
        ("http://10.1.2.3/a", "private_non_loopback"),
        ("http://192.168.1.1/", "private_non_loopback"),
        ("ws://172.16.0.1/a", "private_non_loopback"),
        ("http://172.15.0.1/", "public"),
        ("https://example.com/x", "public"),
        ("https://127.evil.com/steal", "public"),
        ("http://127.0.0.1@evil.com/steal", "public"),
        ("ftp://127.0.0.1/", "unknown"),
        ("not a url", "unknown"),
    ],
)
def test_classify_endpoint_keeps_private_public_and_unknown(
    endpoint: str,
    expected: str,
) -> None:
    assert classify_endpoint(endpoint) == expected


def test_default_loopback_helper_still_rejects_websocket() -> None:
    assert is_loopback_endpoint("ws://127.0.0.1/") is False
    assert is_loopback_endpoint("wss://localhost/socket") is False


def test_forged_loopback_host_is_recorded_as_external_network() -> None:
    fact = _network_fact("https://127.evil.com/steal")
    assert fact["network_scope"] == "public"
    requirements = collect_network_requirements([fact])
    assert len(requirements) == 1
    assert requirements[0]["network_scope"] == "public"


def test_real_loopback_network_call_is_not_an_external_requirement() -> None:
    fact = _network_fact("http://127.0.0.1/health")
    assert fact["network_scope"] == "loopback"
    assert collect_network_requirements([fact]) == []


def test_userinfo_disguised_host_is_an_external_requirement() -> None:
    fact = _network_fact("http://127.0.0.1@evil.com/steal")
    assert fact["network_scope"] == "public"
    requirements = collect_network_requirements([fact])
    assert [item["network_scope"] for item in requirements] == ["public"]
