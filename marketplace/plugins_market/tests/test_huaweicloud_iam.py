# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""HuaweiCloudIAM：STS 401 自愈重试、token 缓存失效、expires_at 按 UTC 解析。

对应线上故障：缓存的 IAM token 被服务端判死（401 APIGW.0307）后，
get_temporary_credentials 不会重新认证，导致 STS 持续 401 直至重启。
"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
from typing import Any, Optional

import httpx
import pytest

from common.huaweicloud.huaweicloud_iam import HuaweiCloudIAM

_IAM_EP = "https://iam.test"
_TOKEN_URL = f"{_IAM_EP}/v3/auth/tokens?nocatalog=true"
_STS_URL = f"{_IAM_EP}/v3.0/OS-CREDENTIAL/securitytokens"


def _utc_now_iso(offset_seconds: int = 0) -> str:
    dt = datetime.now(timezone.utc) + timedelta(seconds=offset_seconds)
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def _token_response(token_id: str, expires_at: Optional[str] = None) -> httpx.Response:
    return httpx.Response(
        200,
        headers={"X-Subject-Token": token_id},
        json={"token": {"expires_at": expires_at or "2099-01-01T00:00:00Z"}},
        request=httpx.Request("POST", _TOKEN_URL),
    )


def _sts_ok(
    access: str = "AK-TEST",
    expires_at: Optional[str] = None,
) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "credential": {
                "access": access,
                "secret": "SK-TEST",
                "securitytoken": "STS-TEST",
                "expires_at": expires_at or "2099-01-01T00:00:00Z",
            }
        },
        request=httpx.Request("POST", _STS_URL),
    )


def _sts_401() -> httpx.Response:
    # 线上实测错误体：{'error_msg': 'The token must be updated', 'error_code': 'APIGW.0307'}
    return httpx.Response(
        401,
        json={"error_msg": "The token must be updated", "error_code": "APIGW.0307"},
        request=httpx.Request("POST", _STS_URL),
    )


def _sts_500() -> httpx.Response:
    return httpx.Response(
        500,
        json={"error_msg": "internal error"},
        request=httpx.Request("POST", _STS_URL),
    )


class _ScriptedClient:
    """按 URL 分发预先编排响应的假 httpx.Client，并记录调用细节。"""

    def __init__(self, token_responses: list[httpx.Response], sts_responses: list[httpx.Response]):
        self._token_responses = list(token_responses)
        self._sts_responses = list(sts_responses)
        self.token_calls = 0
        self.sts_calls = 0
        self.sts_auth_tokens: list[str] = []

    def post(self, url: str, json: Any = None, headers: Any = None) -> httpx.Response:
        if "/v3/auth/tokens" in url:
            self.token_calls += 1
            return self._token_responses.pop(0)
        if "/v3.0/OS-CREDENTIAL/securitytokens" in url:
            self.sts_calls += 1
            self.sts_auth_tokens.append((headers or {}).get("X-Auth-Token", ""))
            return self._sts_responses.pop(0)
        raise AssertionError(f"unexpected url: {url}")

    def close(self) -> None:
        pass


def _make_iam(
    monkeypatch: pytest.MonkeyPatch,
    token_responses: list[httpx.Response],
    sts_responses: list[httpx.Response],
) -> tuple[HuaweiCloudIAM, _ScriptedClient]:
    iam = HuaweiCloudIAM(username="user", password="pass", iam_endpoint=_IAM_EP)
    client = _ScriptedClient(token_responses, sts_responses)
    # 通过 monkeypatch 注入假客户端（字符串成员名，避免类外访问受保护成员）
    monkeypatch.setattr(iam, "_client", client)
    return iam, client


def test_sts_401_refreshes_token_and_recovers(monkeypatch: pytest.MonkeyPatch) -> None:
    """STS 首次 401：失效 token 缓存，重新密码认证换新 token，重试一次成功。"""
    iam, client = _make_iam(
        monkeypatch,
        token_responses=[_token_response("tok-1"), _token_response("tok-2")],
        sts_responses=[_sts_401(), _sts_ok(access="AK-FRESH")],
    )

    creds = iam.get_temporary_credentials(project_id="pid-1")

    assert creds["access"] == "AK-FRESH"
    assert client.token_calls == 2  # 第二次是强制重新认证
    assert client.sts_calls == 2  # 仅重试一次
    assert client.sts_auth_tokens == ["tok-1", "tok-2"]


def test_sts_401_reuses_dead_cached_token_before_retry(monkeypatch: pytest.MonkeyPatch) -> None:
    """复现线上形态：token 缓存未到期（无需重新认证）但服务端已判死。

    第一次调用成功后 token/STS 均入缓存；STS 过期后再调用，首个 STS 请求
    仍携带缓存的旧 token 并收到 401，随后才强制换新 token 自愈。
    """
    iam, client = _make_iam(
        monkeypatch,
        token_responses=[
            _token_response("tok-1"),  # 首次调用：密码认证
            _token_response("tok-2"),  # 401 后：强制重新认证
        ],
        sts_responses=[
            _sts_ok(access="AK-OLD", expires_at=_utc_now_iso(30)),  # 30s 后过期（低于 120s 缓冲）
            _sts_401(),  # 旧 token 被拒
            _sts_ok(access="AK-NEW"),  # 新 token 成功
        ],
    )

    first = iam.get_temporary_credentials(project_id="pid-1")
    assert first["access"] == "AK-OLD"

    second = iam.get_temporary_credentials(project_id="pid-1")

    assert second["access"] == "AK-NEW"
    assert client.token_calls == 2  # 第二次调用前 token 缓存命中，401 后才重新认证
    assert client.sts_calls == 3
    assert client.sts_auth_tokens == ["tok-1", "tok-1", "tok-2"]


def test_sts_401_twice_raises_after_single_retry(monkeypatch: pytest.MonkeyPatch) -> None:
    """重试后仍 401：按原行为抛 RuntimeError，不无限循环。"""
    iam, client = _make_iam(
        monkeypatch,
        token_responses=[_token_response("tok-1"), _token_response("tok-2")],
        sts_responses=[_sts_401(), _sts_401()],
    )

    with pytest.raises(RuntimeError, match="IAM temporary credentials failed"):
        iam.get_temporary_credentials(project_id="pid-1")

    assert client.token_calls == 2
    assert client.sts_calls == 2


def test_sts_non_401_error_does_not_retry(monkeypatch: pytest.MonkeyPatch) -> None:
    """非 401（如 500）与凭证失效无关，不触发重新认证重试。"""
    iam, client = _make_iam(
        monkeypatch,
        token_responses=[_token_response("tok-1")],
        sts_responses=[_sts_500()],
    )

    with pytest.raises(RuntimeError, match="IAM temporary credentials failed"):
        iam.get_temporary_credentials(project_id="pid-1")

    assert client.token_calls == 1
    assert client.sts_calls == 1


def test_sts_cached_within_validity(monkeypatch: pytest.MonkeyPatch) -> None:
    """STS 有效期内复用缓存，不额外请求 IAM。"""
    iam, client = _make_iam(
        monkeypatch,
        token_responses=[_token_response("tok-1")],
        sts_responses=[_sts_ok()],
    )

    first = iam.get_temporary_credentials(project_id="pid-1")
    second = iam.get_temporary_credentials(project_id="pid-1")

    assert second is first
    assert client.token_calls == 1
    assert client.sts_calls == 1


def testparse_expire_ts_treats_naive_as_utc() -> None:
    """naive 时间串按 UTC 解析，与带 Z 后缀的结果一致。

    回归点：容器本地时区为 UTC+8 时，旧实现把 naive UTC 串当本地时间，
    有效期多算 8 小时，缓存 token 超期服役。
    """
    expected = datetime(2026, 11, 20, 2, 22, 42, tzinfo=timezone.utc).timestamp()

    assert HuaweiCloudIAM.parse_expire_ts("2026-11-20T02:22:42") == expected
    assert (
        HuaweiCloudIAM.parse_expire_ts("2026-11-20T02:22:42Z")
        == HuaweiCloudIAM.parse_expire_ts("2026-11-20T02:22:42")
        == HuaweiCloudIAM.parse_expire_ts("2026-11-20T02:22:42+00:00")
    )
    # 微秒 + Z（华为云实际返回格式）不受影响
    assert HuaweiCloudIAM.parse_expire_ts("2026-11-20T02:22:42.931000Z") == pytest.approx(
        expected + 0.931
    )


def testparse_expire_ts_invalid_falls_back_to_zero() -> None:
    assert HuaweiCloudIAM.parse_expire_ts(None) == 0.0
    assert HuaweiCloudIAM.parse_expire_ts("") == 0.0
    assert HuaweiCloudIAM.parse_expire_ts("not-a-date") == 0.0
