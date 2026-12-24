# coding: utf-8
"""UTF-8 BOM tolerance for skillhub import loaders and CLI validate helpers."""

from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
for part in (ROOT / "marketplace", ROOT / "cli"):
    entry = str(part)
    if entry not in sys.path:
        sys.path.append(entry)

from cli_core.plugin import _load_json, _load_yaml  # noqa: E402
from plugins_market.imports.yaml_util import load_json_object_file  # noqa: E402


def test_load_json_object_file_accepts_utf8_bom(tmp_path):
    path = tmp_path / "manifest.json"
    payload = {"id": "demo", "version": "1.0.0"}
    path.write_bytes(b"\xef\xbb\xbf" + json.dumps(payload).encode("utf-8"))

    assert load_json_object_file(path, label="manifest.json") == payload


def test_cli_load_json_accepts_utf8_bom(tmp_path):
    path = tmp_path / "manifest.json"
    payload = {"id": "demo", "version": "1.0.0"}
    path.write_bytes(b"\xef\xbb\xbf" + json.dumps(payload).encode("utf-8"))
    errors: list[str] = []

    assert _load_json(path, errors) == payload
    assert errors == []


def test_cli_load_yaml_accepts_utf8_bom(tmp_path):
    path = tmp_path / "plugin.yaml"
    path.write_bytes(b"\xef\xbb\xbfname: demo\nversion: 1.0.0\n")
    errors: list[str] = []

    assert _load_yaml(path, errors) == {"name": "demo", "version": "1.0.0"}
    assert errors == []


def test_legacy_skill_manifest_accepts_utf8_bom(tmp_path):
    from plugins_market.imports.skill_import_service import _read_legacy_skill_manifest

    path = tmp_path / "manifest.json"
    payload = {"name": "demo-skill", "version": "1.0.0"}
    path.write_bytes(b"\xef\xbb\xbf" + json.dumps(payload).encode("utf-8"))

    assert _read_legacy_skill_manifest(path) == payload

