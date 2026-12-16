# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import requests
from cli_core.market import MARKET_HTTP_LONG_TRANSFER_TIMEOUT_SEC, PublishError, plugin_upload
from cli_core.schemas import PublishRequest

_ZIP_BYTES = b"PK\x03\x04private-skill-payload"
_IMMUTABLE_MESSAGE = "发布新版本时不能修改 Skill 可见性，请沿用现有设置"


class _FakeResponse:
    """Minimal market response: status, headers, text and json()."""

    def __init__(self, status: int, body: dict | str | bytes, content_type: str = "application/json") -> None:
        self.status_code = status
        self.ok = 200 <= status < 400
        if isinstance(body, dict):
            raw = json.dumps(body).encode("utf-8")
            self._parsed: dict | None = body
        else:
            raw = body.encode("utf-8") if isinstance(body, str) else body
            self._parsed = None
        self.text = raw.decode("utf-8")
        self.headers = requests.structures.CaseInsensitiveDict({"Content-Type": content_type})

    def json(self) -> dict:
        """Return the parsed body, or raise ValueError when the body is not JSON."""
        if self._parsed is None:
            raise ValueError("response body is not JSON")
        return self._parsed


def _response(status: int, body: dict | str | bytes, content_type: str = "application/json") -> _FakeResponse:
    return _FakeResponse(status, body, content_type)


def _ok() -> _FakeResponse:
    return _response(
        200,
        {
            "code": 200,
            "message": "Success",
            "data": {
                "plugin_id": "demo-skill",
                "name": "demo",
                "version": "1.2.3",
                "status": "published",
                "published_at": "2026-01-01T00:00:00Z",
                "storage_url": "s3://bucket/demo",
            },
        },
    )


def _conflict(detail: dict | str) -> _FakeResponse:
    return _response(409, {"detail": detail})


def _immutable(current_visibility: str | None = "private", *, include_data: bool = True) -> _FakeResponse:
    detail: dict = {
        "code": 409,
        "error": "visibility_immutable",
        "message": _IMMUTABLE_MESSAGE,
        "data": {"current_visibility": current_visibility},
    }
    if not include_data:
        detail.pop("data")
    return _conflict(detail)


class PublishPrivateNewVersionTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        zip_path = Path(self._tmp.name) / "skill.zip"
        zip_path.write_bytes(_ZIP_BYTES)
        self.req = PublishRequest(
            zip_path=zip_path,
            checksum_sha256="ab" * 32,
            plugin_id="demo-skill",
            plugin_version="1.2.3",
            version_desc="note",
            force=False,
        )

    def _run(self, responses: list[_FakeResponse]):
        captured: list[dict] = []

        def fake_post(url, data=None, files=None, headers=None, timeout=None, allow_redirects=None):
            filename, handle, mime = files["file"]
            captured.append(
                {
                    "url": url,
                    "data": dict(data),
                    "content": handle.read(),
                    "handle": handle,
                    "filename": filename,
                    "mime": mime,
                    "headers": dict(headers),
                    "timeout": timeout,
                    "allow_redirects": allow_redirects,
                }
            )
            return responses[len(captured) - 1]

        with patch("cli_core.market.requests.post", side_effect=fake_post):
            try:
                result = plugin_upload("http://market.example", "user-token", None, self.req)
            except PublishError as exc:
                return exc, captured
        return result, captured

    def test_private_new_version_retries_once_with_current_visibility(self) -> None:
        result, captured = self._run([_immutable("private"), _ok()])

        self.assertNotIsInstance(result, PublishError)
        self.assertEqual(result.plugin_id, "demo-skill")
        self.assertEqual(result.version, "1.2.3")
        self.assertEqual(len(captured), 2)
        first, second = captured
        self.assertNotIn("visibility", first["data"])
        self.assertEqual(second["data"]["visibility"], "private")
        self.assertEqual(second["data"]["force"], first["data"]["force"])
        self.assertEqual(second["data"]["version_desc"], "note")
        self.assertEqual(second["data"]["plugin_id"], "demo-skill")
        self.assertEqual(second["data"]["plugin_version"], "1.2.3")
        self.assertEqual(second["headers"], first["headers"])
        self.assertEqual(second["headers"]["Authorization"], "Bearer user-token")
        self.assertEqual(second["timeout"], MARKET_HTTP_LONG_TRANSFER_TIMEOUT_SEC)
        self.assertEqual(first["timeout"], second["timeout"])
        self.assertIs(second["allow_redirects"], False)
        self.assertEqual(first["allow_redirects"], second["allow_redirects"])
        self.assertEqual(first["content"], _ZIP_BYTES)
        self.assertEqual(second["content"], _ZIP_BYTES)
        self.assertIsNot(first["handle"], second["handle"])
        self.assertEqual(second["filename"], "skill.zip")
        self.assertEqual(second["mime"], "application/zip")
        self.assertEqual(first["url"], "http://market.example/api/v1/plugins")
        self.assertEqual(second["url"], first["url"])

    def test_success_posts_once_without_visibility(self) -> None:
        result, captured = self._run([_ok()])

        self.assertNotIsInstance(result, PublishError)
        self.assertEqual(len(captured), 1)
        self.assertNotIn("visibility", captured[0]["data"])
        self.assertEqual(captured[0]["content"], _ZIP_BYTES)

    def test_other_409_does_not_retry(self) -> None:
        conflict = _conflict(
            {"code": 409, "error": "version_exists", "message": "version exists", "data": {}}
        )
        result, captured = self._run([conflict])

        self.assertIsInstance(result, PublishError)
        self.assertEqual(result.status_code, 409)
        self.assertEqual(len(captured), 1)
        self.assertNotIn("visibility", captured[0]["data"])

    def test_non_json_409_does_not_retry(self) -> None:
        result, captured = self._run([_response(409, "not-json", content_type="text/plain")])

        self.assertIsInstance(result, PublishError)
        self.assertEqual(result.status_code, 409)
        self.assertIn("not-json", result.detail)
        self.assertEqual(len(captured), 1)

    def test_visibility_immutable_without_data_does_not_retry(self) -> None:
        result, captured = self._run([_immutable(include_data=False)])

        self.assertIsInstance(result, PublishError)
        self.assertEqual(result.status_code, 409)
        self.assertEqual(len(captured), 1)

    def test_string_detail_and_non_string_visibility_do_not_retry(self) -> None:
        string_detail, captured = self._run([_conflict("visibility_immutable")])
        self.assertIsInstance(string_detail, PublishError)
        self.assertEqual(string_detail.status_code, 409)
        self.assertEqual(len(captured), 1)

        missing_type, captured = self._run([_immutable(None)])
        self.assertIsInstance(missing_type, PublishError)
        self.assertEqual(missing_type.status_code, 409)
        self.assertEqual(len(captured), 1)

        public_asset, captured = self._run([_immutable("public")])
        self.assertIsInstance(public_asset, PublishError)
        self.assertEqual(public_asset.status_code, 409)
        self.assertEqual(len(captured), 1)
        self.assertNotIn("visibility", captured[0]["data"])

    def test_retry_failure_raises_after_two_posts(self) -> None:
        failed = _response(500, {"detail": {"code": 500, "error": "internal_error", "message": "still failed"}})
        result, captured = self._run([_immutable("private"), failed])

        self.assertIsInstance(result, PublishError)
        self.assertEqual(result.status_code, 500)
        self.assertIn("still failed", result.detail)
        self.assertEqual(len(captured), 2)
        self.assertNotIn("visibility", captured[0]["data"])
        self.assertEqual(captured[1]["data"]["visibility"], "private")
        self.assertEqual(captured[1]["content"], _ZIP_BYTES)
