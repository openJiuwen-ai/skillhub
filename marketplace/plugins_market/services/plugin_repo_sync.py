# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Classify changed package roots and delegate accepted versions to Hub import."""
from __future__ import annotations

import hashlib
import shutil
from dataclasses import dataclass
from pathlib import Path, PurePosixPath
from tempfile import TemporaryDirectory

from sqlalchemy.orm import Session

from plugins_market.core.config import settings
from plugins_market.core.logging import get_logger
from plugins_market.core.plugin_sync_config import AUTO_DIRECTORIES
from plugins_market.core.s3_storage_client import get_storage_client
from plugins_market.imports.skill_entries import (
    _reject_entry_symlinks, _validate_wrapped_asset_name, detect_import_entry_type,
)
from plugins_market.imports.skill_import_service import skill_import_from_staging_dir
from plugins_market.imports.yaml_util import load_json_object_file
from plugins_market.models.plugin_sync import PluginSyncBinding, PluginSyncItem, PluginSyncSource
from plugins_market.repositories.market_assets_repository import MarketAssetRepository, MarketAssetVersionRepository
from plugins_market.services.plugin import (
    _build_storage_path, _render_cumulative_changelog_file, _semver_sort_key, _version_dir_prefix,
)
from plugins_market.validation.constants import (
    MARKET_VERSION_MAX_LEN, MAX_DECOMPRESSED_TOTAL, MAX_JSON_BYTES, MAX_ZIP_ENTRIES,
    RUNTIME_AGENT_PLUGIN, RUNTIME_SYSTEM_PLUGIN,
)


logger = get_logger(__name__)


def manifest_roots(paths: list[str]) -> set[str]:
    return {path.rpartition("/")[0] or "." for path in paths
            if path == "manifest.json" or path.endswith("/manifest.json")}


def in_scope(path: str, directories) -> bool:
    return any(d == "." or path == d or path.startswith(d + "/") for d in directories)


def changed_roots(repo: Path, paths: list[str], directories=AUTO_DIRECTORIES) -> list[str]:
    """Walk up from changed files in the merge checkout, once per distinct directory."""
    # A deleted manifest still marks a boundary, even if the directory is gone.
    changed = {path for path in manifest_roots(paths) if in_scope(path, directories)}
    visited = set(changed)
    for path in paths:
        for parent in PurePosixPath(path).parents:
            root = str(parent)
            if root in visited or not in_scope(root, directories):
                break
            visited.add(root)
            try:
                manifest = _entry_dir(repo, root) / "manifest.json"
            except ValueError:
                continue
            if manifest.is_symlink() or manifest.is_file():
                changed.add(root)
                break
    return sorted(changed)


class UnrelatedManifest(ValueError):
    """For example, a browser's web app manifest inside the selected tree."""


class InvalidManifest(ValueError):
    """A defect in the committed manifest, independent of the checkout or Hub."""


@dataclass(frozen=True)
class Candidate:
    path: str
    kind: str
    name: str
    version: str


def _entry_dir(repo: Path, path: str) -> Path:
    if "\\" in path or PurePosixPath(path).is_absolute():
        raise ValueError("invalid_source_path")
    entry = repo
    for part in (() if path == "." else path.split("/")):
        entry = entry / part
        if part in ("", ".", "..") or entry.is_symlink() or not entry.resolve().is_relative_to(repo.resolve()):
            raise ValueError("unsafe_source_path")
    return entry


def inspect_entry(repo: Path, path: str, directories=AUTO_DIRECTORIES) -> Candidate | None:
    if len(path) > 512 or not in_scope(path, directories):
        raise ValueError("invalid_source_path")
    entry = _entry_dir(repo, path)
    if not entry.exists():
        return None
    manifest = entry / "manifest.json"
    if manifest.is_symlink() or not manifest.is_file():
        raise ValueError("invalid_manifest")
    if manifest.stat().st_size > MAX_JSON_BYTES:
        raise InvalidManifest("invalid_manifest")
    if (entry / "plugin.yaml").is_symlink() or (entry / "plugin.yaml").exists():
        raise ValueError("expected_native_package")
    try:
        kind = detect_import_entry_type(entry)
        if kind not in (RUNTIME_AGENT_PLUGIN, RUNTIME_SYSTEM_PLUGIN):
            raise UnrelatedManifest("unrelated_manifest")
        data = load_json_object_file(manifest, label="manifest.json", max_bytes=MAX_JSON_BYTES)
    except UnrelatedManifest:
        raise
    except (ValueError, TypeError, RecursionError) as exc:
        # The shared JSON loader wraps read failures in ValueError.
        if isinstance(exc.__cause__, OSError):
            raise exc.__cause__ from None
        raise InvalidManifest("invalid_manifest") from exc
    agent = kind == RUNTIME_AGENT_PLUGIN
    identity = data if agent else data.get("package")
    if not isinstance(identity, dict):
        raise InvalidManifest("invalid_manifest")
    name, version = identity.get("id"), identity.get("version")
    if isinstance(name, str) and "{{" in name and "}}" in name:
        raise UnrelatedManifest("unrendered_template")
    if not isinstance(name, str) or len(name) > 128 or name.strip() != name:
        raise InvalidManifest("invalid_manifest")
    if agent and path != "." and name != entry.name:
        raise InvalidManifest("invalid_manifest")
    try:
        _validate_wrapped_asset_name(name, kind)
    except ValueError as exc:
        raise InvalidManifest("invalid_manifest") from exc
    try:
        version_key(version)
    except ValueError as exc:
        raise InvalidManifest("invalid_version") from exc
    return Candidate(path, kind, name, version)


def version_key(version: str) -> tuple[int, int, int]:
    if not isinstance(version, str) or len(version) > MARKET_VERSION_MAX_LEN or version.strip() != version:
        raise ValueError("invalid_version")
    key = _semver_sort_key(version)
    if key[0] < 0:
        raise ValueError("invalid_version")
    return key


def _source_conflict(db: Session, binding: PluginSyncBinding, details: dict | None, reason="unbound_asset"):
    if details is not None:
        owner = db.query(PluginSyncSource.repo).filter_by(source_key=binding.source_key).scalar()
        if owner:
            details["bound_source"] = f"{owner}/{binding.source_path}"
    return reason, None, None


def plan_entry(db: Session, source: str, entry: Candidate, *, removed_paths=(), repo: Path | None = None,
               directories=AUTO_DIRECTORIES, details: dict | None = None) -> tuple[str, str | None, str | None]:
    """Return the decision, bound asset ID and the Hub version used for comparison."""
    binding = db.get(PluginSyncBinding, (source, entry.path))
    assets = MarketAssetRepository(db)
    publisher = settings.plugin_sync_publisher_id
    if binding is None:
        matches = assets.list_by_publisher_name_and_type(publisher, entry.name, entry.kind)
        if not matches:
            return "create", None, None
        if len(matches) != 1:
            return "unbound_asset", None, None
        asset_id = matches[0].asset_id
        binding = db.query(PluginSyncBinding).filter_by(asset_id=asset_id).one_or_none()
        if binding and (binding.source_key != source or not in_scope(binding.source_path, directories)):
            return _source_conflict(db, binding, details)
        if binding and binding.source_path not in removed_paths:
            # A copy may leave its bound original completely outside this diff.
            if repo is not None:
                try:
                    original = inspect_entry(repo, binding.source_path)
                except (ValueError, OSError, TypeError, RecursionError):
                    original = None
                if original and (original.kind, original.name) == (entry.kind, entry.name):
                    return _source_conflict(db, binding, details, "duplicate_identity")
            # A previous merge may have deleted the old manifest while its destination
            # was invalid. Never infer a move from a parse error or an out-of-scope path.
            if repo is None or not _confirmed_move(db, repo, binding, entry):
                return _source_conflict(db, binding, details)
    else:
        asset_id = binding.asset_id
    asset = assets.get_by_asset_id(asset_id)
    if not asset or (asset.publisher_id, asset.asset_type, asset.name) != (publisher, entry.kind, entry.name):
        return "binding_conflict", asset_id, None
    versions = MarketAssetVersionRepository(db).list_version_strings_by_asset_ids([asset_id])
    if not versions.get(asset_id):
        if binding is None:
            return "unbound_asset", None, None
        return "missing_versions", asset_id, None
    hub_version = max(versions[asset_id], key=version_key)
    highest = version_key(hub_version)
    current = version_key(entry.version)
    if binding is None:
        if current < highest or not reconcile_changelog(db, source, entry, asset_id, hub_version, recover=True):
            return "unbound_asset", None, None
        binding = PluginSyncBinding(source_key=source, source_path=entry.path, asset_id=asset_id)
        db.add(binding)
        logger.info("已核验中断的同步记录，准备补建绑定", source_path=entry.path,
                    asset_id=asset_id, source_version=hub_version)
    elif current >= highest:
        reconcile_changelog(db, source, entry, asset_id, hub_version)
    if current >= highest and binding.source_path != entry.path:
        # The worker commits this move together with its per-merge sync item.
        binding.source_path = entry.path
    if current == highest:
        return "same_version", asset_id, hub_version
    return ("upgrade" if current > highest else "rollback"), asset_id, hub_version


def _confirmed_move(db: Session, repo: Path, binding: PluginSyncBinding, entry: Candidate) -> bool:
    old = _entry_dir(repo, binding.source_path) / "manifest.json"
    if old.exists() or old.is_symlink():
        return False
    deletion = db.query(PluginSyncItem).filter_by(
        source_key=binding.source_key, source_path=binding.source_path,
        asset_id=binding.asset_id, status="deleted", reason=None,
    )
    # Only follow a destination previously skipped in the very same merge.
    return db.query(PluginSyncItem).filter_by(
        source_key=binding.source_key, source_path=entry.path,
    ).filter(PluginSyncItem.merge_sha.in_(deletion.with_entities(PluginSyncItem.merge_sha)),
             PluginSyncItem.status.in_(("invalid_manifest", "invalid_version", "rollback"))).first() is not None


def _sync_changelog(item: PluginSyncItem, *, legacy=False) -> str:
    source = f"!{item.iid}" if item.iid > 0 else "snapshot"
    summary = f"GitCode {source} @ {item.merge_sha[:12]}"
    if legacy:
        return summary
    # Stable ID of the durable receipt, including the full merge SHA and exact path.
    identity = "\0".join((item.source_key, item.merge_sha, item.source_path, item.name, item.version))
    return f"{summary} [sync:{hashlib.sha256(identity.encode()).hexdigest()[:32]}]"


def reconcile_changelog(db: Session, source: str, entry: Candidate, asset_id: str, version: str,
                        *, recover=False) -> bool:
    """Verify the exact published receipt before repairing files or a missing binding."""
    states = ("create", "failed") if recover else ("failed", "same_version", "unbound_asset", "create", "upgrade")
    receipts = db.query(PluginSyncItem).filter_by(
        source_key=source, source_path=entry.path, name=entry.name, version=version,
    ).filter(PluginSyncItem.status.in_(states)).all()
    if not receipts:
        return False
    versions = MarketAssetVersionRepository(db)
    row = versions.get_version(asset_id, version)
    if not row:
        return False
    # An old, short Git label can repair a bound asset, never establish ownership.
    for receipt in receipts:
        if receipt.asset_id not in (None, asset_id):
            continue
        if _sync_changelog(receipt) == row.changelog:
            break
        if not recover and _sync_changelog(receipt, legacy=True) == row.changelog:
            break
    else:
        return False
    if recover and receipt.asset_id is not None:
        return False
    publisher = settings.plugin_sync_publisher_id
    prefix = _version_dir_prefix(publisher, asset_id, version, entry.kind)
    if row.file_path != prefix:
        raise ValueError("changelog_identity_mismatch")
    storage = get_storage_client()
    key = prefix + "changelog.log"
    head = storage.head_object(key)
    missing = head.get("not_found") is True
    if head.get("exists") is not True and not missing:
        raise ValueError("changelog_check_failed")
    if head.get("exists") is True and not recover:
        return True
    zip_key = _build_storage_path(publisher_id=publisher, asset_id=asset_id, version=version,
                                  asset_name=entry.name, asset_type=entry.kind)
    package = storage.read_bytes(zip_key)
    if not package or hashlib.sha256(package).hexdigest() != row.artifact_sha256:
        raise ValueError("changelog_artifact_mismatch")
    if missing:
        history = versions.list_versions_chronological(asset_id)
        body = _render_cumulative_changelog_file(history[:history.index(row) + 1])
        if not storage.upload_bytes(body.encode("utf-8"), key).get("success"):
            raise ValueError("changelog_upload_failed")
        logger.info("已补传插件变更日志", source_path=entry.path, asset_id=asset_id, source_version=version)
    return True


def _is_nested_plugin(path: Path) -> bool:
    if not path.is_dir() or not (path / "manifest.json").is_file() or (path / "plugin.yaml").exists():
        return False
    return detect_import_entry_type(path) in (RUNTIME_AGENT_PLUGIN, RUNTIME_SYSTEM_PLUGIN)


def _stage_package(entry: Path, dest: Path) -> None:
    # Keep the import root free of repository-controlled manifest overrides.
    _reject_entry_symlinks(entry)
    files = size = 0
    excluded = {entry / ".git"}
    for f in entry.rglob("*"):
        if f in excluded or any(parent in excluded for parent in f.parents):
            continue
        # A nested plugin is its own distribution, including when the outer plugin is the repo root.
        if _is_nested_plugin(f):
            excluded.add(f)
            continue
        if f.is_file():
            files += 1
            size += f.stat().st_size
            if files > MAX_ZIP_ENTRIES or size > MAX_DECOMPRESSED_TOTAL:
                raise ValueError("distribution_too_large")
        if f.name in {".git", ".venv", "node_modules", "tests", "credentials.json", "token.json",
                      "tokens.json", "id_rsa", "id_ed25519"} or f.suffix in {".key", ".p12", ".pfx"}:
            raise ValueError("unsafe_distribution_file")
        if f.name.startswith(".env") and f.name not in {".env.example", ".env.template"}:
            raise ValueError("unsafe_distribution_file")
    shutil.copytree(entry, dest, ignore=lambda folder, names: [n for n in names if Path(folder) / n in excluded])


def import_entry(db: Session, repo: Path, item: PluginSyncItem, entry: Candidate, check_owner) -> None:
    """Called exclusively for a new plugin or a higher version."""
    def on_published(_, result):
        check_owner()
        asset_id = result.asset_id or result.plugin_id
        if (result.name, result.version, result.plugin_type) != (entry.name, entry.version, entry.kind):
            raise ValueError("publish_identity_mismatch")
        if item.asset_id is None:
            db.add(PluginSyncBinding(source_key=item.source_key, source_path=entry.path, asset_id=asset_id))
        elif item.asset_id != asset_id:
            raise ValueError("binding_conflict")
        item.asset_id = asset_id
        item.status = "submitted"
        db.commit()

    with TemporaryDirectory(prefix="hub_plugin_") as folder:
        root = Path(folder)
        _stage_package(repo / entry.path, root / "entry")
        check_owner()
        # Keep the create-only guard local to Git imports. Recheck after packaging
        # so a newly created, unrelated asset cannot be selected by name.
        if item.asset_id is None and MarketAssetRepository(db).list_by_publisher_name_and_type(
                settings.plugin_sync_publisher_id, entry.name, entry.kind):
            raise ValueError("plugin_name_exists")
        result = skill_import_from_staging_dir(
            root, user_id=settings.plugin_sync_publisher_id, db=db, storage=get_storage_client(),
            allow_multi_asset=True, force=False, is_system_token=False,
            publisher_name_override=settings.plugin_sync_publisher_name,
            manifest_entry_extra={"entry": {
                "plugin_id": item.asset_id, "author": settings.plugin_sync_publisher_name,
                "version_desc": _sync_changelog(item),
            }},
            after_publish_success=on_published,
        )
        row = result.results[0]
        if row.status == "error":
            raise ValueError(row.error or "import_failed")
        if row.status == "skipped" and not row.plugin_id:
            raise ValueError("concurrent_version_conflict")
