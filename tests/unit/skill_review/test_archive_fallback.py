"""Tests for archive download fallback behaviour."""

from __future__ import annotations

from pathlib import Path

import pytest

from plugins_market.services.skill_review_runtime import (
    _is_missing_archive_error,
    download_archive_with_fallback,
)


class _Body:
    def __init__(self, data: bytes) -> None:
        self._data = data

    def read(self) -> bytes:
        return self._data


class _ObjectStoreError(Exception):
    def __init__(self, code: str) -> None:
        super().__init__(code)
        self.response = {"Error": {"Code": code}}


class _Storage:
    class Config:
        bucket_name = "bucket"

    class S3Client:
        calls: list[str] = []

        @classmethod
        def get_object(cls, *, Bucket, Key):
            del Bucket
            cls.calls.append(Key)
            if Key.endswith("/new.zip"):
                raise _ObjectStoreError("NoSuchKey")
            return {"Body": _Body(b"legacy")}

    config = Config
    s3_client = S3Client


def test_structured_missing_key_falls_back_to_legacy_object(tmp_path: Path) -> None:
    _Storage.S3Client.calls = []
    target = tmp_path / "archive.zip"

    key = download_archive_with_fallback(
        storage=_Storage,
        file_path="skills/demo/",
        package_name="new.zip",
        legacy_package_name="old.zip",
        target=target,
    )

    assert key == "skills/demo/old.zip"
    assert target.read_bytes() == b"legacy"
    assert _Storage.S3Client.calls == ["skills/demo/new.zip", "skills/demo/old.zip"]


def test_transient_error_does_not_fall_back(tmp_path: Path) -> None:
    _Storage.S3Client.calls = []

    class TransientStorage(_Storage):
        class S3Client:
            calls: list[str] = []

            @classmethod
            def get_object(cls, *, Bucket, Key):
                del Bucket, Key
                raise RuntimeError("gateway returned 404 while timing out")

        s3_client = S3Client

    target = tmp_path / "archive.zip"
    with pytest.raises(RuntimeError):
        download_archive_with_fallback(
            storage=TransientStorage,
            file_path="skills/demo/",
            package_name="new.zip",
            legacy_package_name="old.zip",
            target=target,
        )

    assert not target.exists()


def test_only_structured_error_codes_count_as_missing() -> None:
    assert _is_missing_archive_error(_ObjectStoreError("NoSuchKey")) is True
    assert _is_missing_archive_error(RuntimeError("404 not found")) is False
