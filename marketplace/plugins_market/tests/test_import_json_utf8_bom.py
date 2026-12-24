# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import json
from pathlib import Path

import pytest

from plugins_market.imports.yaml_util import load_json_object_file


def test_load_json_object_file_accepts_utf8_bom(tmp_path: Path) -> None:
    path = tmp_path / "manifest.json"
    path.write_bytes(b"\xef\xbb\xbf" + json.dumps({"id": "demo", "version": "1.0.0"}).encode("utf-8"))

    assert load_json_object_file(path, label="manifest.json") == {"id": "demo", "version": "1.0.0"}


def test_load_json_object_file_still_rejects_invalid_json(tmp_path: Path) -> None:
    path = tmp_path / "manifest.json"
    path.write_bytes(b"{not json")

    with pytest.raises(ValueError, match="must be valid UTF-8 JSON"):
        load_json_object_file(path, label="manifest.json")
