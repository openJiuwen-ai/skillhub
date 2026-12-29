# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""Reconcile an admin-selected branch snapshot or process GitCode merges incrementally."""
from __future__ import annotations

import re
import subprocess
import threading
import time
import uuid
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path
from tempfile import TemporaryDirectory

from apscheduler.triggers.cron import CronTrigger
from sqlalchemy import inspect
from sqlalchemy.exc import IntegrityError

from plugins_market.core.audit import audit_log
from plugins_market.core.audit_events import Action, EventType, ResourceType, Result
from plugins_market.core.config import settings
from plugins_market.core.database import SessionLocal
from plugins_market.core.gitcode_project import fetch_gitcode_project_id
from plugins_market.core.logging import get_logger
from plugins_market.core.operation_log import operation_context
from plugins_market.core.plugin_sync_config import (
    PluginSource, PluginSyncMigrationRequired, SaveSource, validate_branch,
)
from plugins_market.core.review_admins import is_market_moderation_username
from plugins_market.core.session_crypto import encrypt_session_value
from plugins_market.models.plugin_sync import PluginSyncBinding, PluginSyncItem, PluginSyncPR, PluginSyncSource
from plugins_market.services.git_skill_sync import _git_clone_at_ref, git_default_branch
from plugins_market.services.plugin_repo_sync import (
    InvalidManifest, UnrelatedManifest, changed_roots, import_entry, in_scope, inspect_entry, manifest_roots,
    plan_entry,
)

logger = get_logger(__name__)
LEASE = 600
SHA = re.compile("[0-9a-f]{40}")
# A new commit is required to correct these inputs. Keep the warning and finish the receipt.
SKIPPED_WITH_WARNING = {"invalid_version", "invalid_manifest", "rollback"}
FINISHED_ITEMS = {"submitted", "same_version", "deleted", *SKIPPED_WITH_WARNING}
NON_RETRY_RESULTS = FINISHED_ITEMS | {"no_changes", "unverified_commit", "unbound_asset_skipped"}


class LeaseLost(RuntimeError):
    """Another worker may now own this repository."""


def _stored_source(row: PluginSyncSource) -> PluginSource:
    return PluginSource(
        key=row.source_key, repo_url=row.repo_url, branch=row.branch, project_id=row.project_id or "",
        initial_sha=row.initial_sha, directories=row.directories, encrypted_secret=row.encrypted_secret,
    )


def sources() -> tuple[PluginSource, ...]:
    """Read administrator selections on every poll, also across replicas."""
    with SessionLocal() as db:
        return tuple(_stored_source(row) for row in db.query(PluginSyncSource).order_by(PluginSyncSource.repo))


def next_daily():
    cron = CronTrigger.from_crontab(settings.plugin_sync_cron, timezone=settings.plugin_sync_timezone)
    return int(cron.get_next_fire_time(None, datetime.now(timezone.utc)).timestamp())


def initialize():
    cfg = settings
    if not (
        0 < len(cfg.plugin_sync_publisher_id.strip()) <= 64
        and 0 < len(cfg.plugin_sync_publisher_name.strip()) <= 128
        and not is_market_moderation_username(cfg.plugin_sync_publisher_name)
        and cfg.plugin_sync_publisher_id.strip().casefold() != cfg.system_admin_user.strip().casefold()
    ):
        raise ValueError("Invalid official plugin sync publisher")
    next_daily()  # Validate the schedule even before the first repository is added.
    with SessionLocal() as db:
        schema = inspect(db.connection())
        columns = {column["name"] for column in schema.get_columns(PluginSyncSource.__tablename__)}
        if "cursor" not in columns and schema.has_table("plugin_sync_state"):
            raise PluginSyncMigrationRequired(
                "检测到旧版五表结构，plugin_sync_source 缺少 cursor 列。"
                "请按《官方插件自动同步方案》第 8 节执行一次性迁移后重启。"
            )
        for row in db.query(PluginSyncSource):
            source = _stored_source(row)
            if row.repo != source.repo:
                raise ValueError("Configured repository does not match its URL")
            if not row.cursor and not source.initial_sha:
                raise ValueError(f"Missing initial_sha for {source.repo}")


def _lock(db, key):
    return db.get(PluginSyncSource, key, with_for_update=True, populate_existing=True)


def _queue(state, trigger, actor):
    if state.status == "running":
        if trigger == "webhook":
            state.pending = 1
    elif state.status != "queued" or (trigger == "manual" and state.trigger == "webhook"):
        state.status = "queued"
        state.trigger = trigger
        state.requested_by = actor
        state.operation_id = uuid.uuid4().hex


def enqueue(trigger, actor=None, *, source_key: str, iid=None, head=None, delivery=None):
    with SessionLocal() as db:
        state = _lock(db, source_key)
        if not state:
            return None
        if trigger == "manual" and state.status == "running" and state.trigger == "webhook":
            raise SourceConflict("Wait for the current automatic sync to finish")
        if iid is not None:
            if db.get(PluginSyncPR, (state.source_key, iid)):
                return None
            db.add(PluginSyncPR(source_key=state.source_key, iid=iid, head=head, delivery=delivery))
        _queue(state, trigger, actor)
        operation = state.operation_id
        db.commit()
        return operation


def get_status():
    if not settings.plugin_sync_enabled:
        return {"enabled": False, "repositories": []}
    statuses = []
    with SessionLocal() as db:
        for row in db.query(PluginSyncSource).order_by(PluginSyncSource.repo):
            source = _stored_source(row)
            statuses.append(dict(source_key=source.key, project_id=source.project_id, repo=source.repo,
                                 repo_url=source.repo_url, branch=source.branch, directories=source.directories,
                                 webhook_configured=bool(source.encrypted_secret), cursor=row.cursor,
                                 initial_sha=source.initial_sha,
                                 status=row.status, operation_id=row.operation_id, trigger=row.trigger,
                                 last_completed=row.completed, next_daily=row.next_daily, report=row.report))
    return {"enabled": True, "repositories": statuses}


def _git(repo, *args):
    return subprocess.check_output(
        ["git", *args], cwd=repo, timeout=120, stderr=subprocess.PIPE,
    ).decode("utf-8")


def _manifest_roots(repo, head, paths):
    files = _git(repo, "ls-tree", "-r", "--name-only", "-z", head, "--", *paths)
    return manifest_roots(files.split("\0"))


def resolve_branch(repo_url: str, branch: str) -> str:
    return validate_branch(branch or git_default_branch(repo_url))


def discover(repo_url, branch=""):
    """Inspect a trusted, temporary checkout without executing repository code."""
    branch = resolve_branch(repo_url, branch)
    with TemporaryDirectory(prefix="official_discover_") as folder:
        repo = Path(folder) / "repo"
        head = _git_clone_at_ref(repo_url=repo_url, ref=f"refs/heads/{branch}", dest=repo, depth=1)
        roots = []
        for path in sorted(_manifest_roots(repo, head, ())):
            try:
                entry = inspect_entry(repo, path, (".",))
            except (ValueError, OSError, TypeError, RecursionError):
                continue
            if entry:
                roots.append(path)
    return {"branch": branch, "head": head, "roots": roots, "project_id": fetch_gitcode_project_id(repo_url)}


class SourceConflict(ValueError):
    """The repository or selection changed since discovery."""


def save_source(selection: SaveSource):
    configured = sources()
    current = next((s for s in configured if s.repo == selection.repo), None)
    if (current.key if current else None) != selection.source_key:
        raise SourceConflict("Repository already configured or changed")
    scan = discover(selection.repo_url, selection.branch)
    if scan["head"] != selection.head:
        raise SourceConflict("Repository changed during discovery")
    # Recheck the identity on save, including when the client omits the ID.
    ids = {selection.project_id, scan["project_id"], current.project_id if current else ""} - {""}
    if len(ids) > 1:
        raise SourceConflict("GitCode project ID mismatch")
    project_id = next(iter(ids), "")
    if project_id and any(s is not current and s.project_id == project_id for s in configured):
        raise SourceConflict("Project ID already configured")
    if selection.webhook_secret and (not project_id or not selection.webhook_secret.strip()):
        raise ValueError("Webhook requires a project ID and a nonempty secret")
    retained = current.directories if current else ()
    for path in selection.directories:
        if path in retained:
            continue
        if not any(path == "." or root == path or root.startswith(path + "/") for root in scan["roots"]):
            raise ValueError("Select a directory containing a plugin")

    key = current.key if current else "gitcode.com:repo:" + uuid.uuid4().hex
    with SessionLocal() as db:
        row = _lock(db, key)
        if row and row.status in ("running", "queued"):
            raise SourceConflict("Wait for the current sync to finish")
        if not row:
            row = PluginSyncSource(source_key=key, repo=selection.repo, next_daily=next_daily())
            db.add(row)
        branch_changed = current is not None and current.branch != selection.branch
        row.repo_url = selection.repo_url
        row.branch = selection.branch
        row.directories = list(selection.directories)
        row.project_id = project_id or None
        if not current or branch_changed:
            row.initial_sha = scan["head"]
        if selection.webhook_secret is not None:
            row.encrypted_secret = encrypt_session_value(selection.webhook_secret) if selection.webhook_secret else ""
        if branch_changed:
            row.cursor = None
            db.query(PluginSyncPR).filter_by(source_key=key, status="pending").update({"status": "superseded"})
        if current and (branch_changed or current.directories != selection.directories):
            row.status, row.report, row.completed = "idle", None, None
        try:
            db.commit()
        except IntegrityError as exc:
            raise SourceConflict("Repository or project already configured") from exc
    return key


def _history(folder, cursor, source: PluginSource):
    branch = resolve_branch(source.repo_url, source.branch)
    for depth in (128, 1024, 8192):
        repo = Path(folder) / str(depth)
        head = _git_clone_at_ref(repo_url=source.repo_url, ref=f"refs/heads/{branch}",
                                 dest=repo, depth=depth)
        if not cursor or head == cursor:
            return repo, head, []
        lines = _git(repo, "log", "--first-parent", "--format=%H %P%x09%s", head).splitlines()
        for index, line in enumerate(lines):
            if line.startswith(cursor + " "):
                return repo, head, list(reversed(lines[:index]))
    raise ValueError("cursor_not_on_branch")


def _merge(line):
    commits, title = line.split("\t", 1)
    parents = commits.split()
    match = re.match(r"!(\d{1,18})\s", title)
    if len(parents) != 3 or not match:
        return None
    return parents[0], int(match[1]), parents[2]


def _inspect_changes(repo, config, roots, removed):
    candidates, errors = {}, {}
    for path in roots:
        try:
            candidates[path] = None if path in removed else inspect_entry(repo, path, config.directories)
        except UnrelatedManifest:
            # A web/MCP manifest is unrelated only while this path is unbound.
            with SessionLocal() as db:
                if not db.get(PluginSyncBinding, (config.key, path)):
                    continue
            candidates[path] = None
            errors[path] = "binding_conflict"
        except InvalidManifest as exc:
            candidates[path] = None
            errors[path] = str(exc)
        except (ValueError, OSError, TypeError, RecursionError):
            candidates[path] = None
            errors[path] = "invalid_manifest_or_path"
    return candidates, errors


def _commit_receipt(db, item, action, full, deletions):
    if action in {"same_version", "upgrade", "create"}:
        # Retain deletion history but allow a later deletion after restoration.
        deletions.update({"reason": "restored"}, synchronize_session=False)
    if full and action == "same_version" and item.status in {None, "submitted", "same_version"}:
        db.commit()  # Persist a possible binding move without rewriting the receipt.
        return
    item.status, item.reason = action, None
    db.add(item)
    db.commit()


def _record_failure(db, item, exc):
    db.rollback()
    reason = type(exc).__name__
    if isinstance(exc, ValueError) and re.fullmatch(r"[a-z0-9_]{1,100}", str(exc)):
        reason = str(exc)
    if item.status != "submitted":
        item.status = "failed"
    item.reason = reason
    db.add(item)
    db.commit()
    return reason


def _apply(repo, config: PluginSource, iid, sha, roots, report, renew, *, added=(), removed=(), full=False):
    source = config.key
    candidates, errors = _inspect_changes(repo, config, roots, removed)
    identities = Counter((e.kind, e.name) for e in candidates.values() if e)
    report.identified.update(e.kind for e in candidates.values() if e)
    relocated = set()
    # Process destinations first, so a move is never counted again as a deletion.
    for path in sorted(candidates, key=lambda p: p in removed):
        entry = candidates[path]
        renew()
        details = dict(repo=config.repo, commit_id=sha, pr=iid if iid > 0 else None,
                       source_path=path[:512].replace("\r", "\\r").replace("\n", "\\n"))
        if entry:
            details.update(plugin_type=entry.kind, plugin_id=entry.name, source_version=entry.version)
        if len(path) > 512:
            report.record(path[:512], "invalid_manifest_or_path", **details)
            continue
        with SessionLocal() as db:
            deletions = db.query(PluginSyncItem).filter_by(
                source_key=source, source_path=path, status="deleted", reason=None,
            )
            if path in removed:
                old = db.get(PluginSyncBinding, (source, path))
                if not old or old.asset_id in relocated:
                    continue
                if full and deletions.first():
                    continue  # Still absent, including after an unrelated change at HEAD.
            # A snapshot and a later replay of the same merge share the same item.
            item = db.query(PluginSyncItem).filter_by(source_key=source, merge_sha=sha, source_path=path).one_or_none()
            if not full and item and item.status in FINISHED_ITEMS:
                logger.info("插件同步跳过已处理的变更", previous_result=item.status, **details)
                continue
            if item is None:
                item = PluginSyncItem(source_key=source, iid=iid, source_path=path, merge_sha=sha)
            try:
                if path in errors:
                    action = errors[path]
                elif not entry:
                    action = "deleted"
                    if path in removed:
                        item.asset_id = old.asset_id
                elif identities[entry.kind, entry.name] > 1:
                    action = "duplicate_identity"
                else:
                    item.name, item.version = entry.name, entry.version
                    action, item.asset_id, hub_version = plan_entry(
                        db, source, entry, removed_paths=removed if path in added else (),
                        repo=repo, directories=config.directories, details=details,
                    )
                    details["hub_version"] = hub_version or ("-" if action == "create" else None)
                    if action in {"create", "upgrade"}:
                        details["action"] = action
                    if path in added and action in {"same_version", "upgrade"}:
                        relocated.add(item.asset_id)
                _commit_receipt(db, item, action, full, deletions)
                if action in {"create", "upgrade"}:
                    import_entry(db, repo, item, entry, renew)
                    action = item.status
                report.record(path, action, **details)
            except LeaseLost:
                raise
            except Exception as exc:
                reason = _record_failure(db, item, exc)
                report.record(path, "failed", reason=reason, **details)


class Report:
    EVENTS = {"submitted": "插件已提交审核", "same_version": "插件版本相同，跳过",
              "deleted": "插件清单已删除", "no_changes": "没有待同步的插件变更"}

    def __init__(self, trigger="manual"):
        self.automatic = trigger in {"webhook", "daily"}
        self.counts = Counter()
        self.identified = Counter()
        self.issues = []
        self.head = None
        self.checkpoint = None

    @property
    def retry_count(self):
        # Use all counts, not the truncated list of issues, for both sync modes.
        return sum(count for result, count in self.counts.items() if result not in NON_RETRY_RESULTS)

    def record(self, path, result, **details):
        # Only the report uses the skip label. Keep PluginSyncItem.status as unbound_asset for
        # manual rechecks and reconcile_changelog on bound assets. It cannot prove ownership.
        if result == "unbound_asset" and self.automatic:
            result = "unbound_asset_skipped"
        self.counts[result] += 1
        if result in self.EVENTS:
            logger.info(self.EVENTS[result], result=result, **details)
        else:
            if result == "unbound_asset_skipped":
                event = "同类型插件 ID 已存在且未绑定当前目录，自动同步跳过，不覆盖已有插件"
            elif result == "unbound_asset":
                event = "同类型插件 ID 已存在且未绑定当前目录，手动同步保留原游标"
            else:
                event = "插件源内容异常，跳过当前提交的该插件" if result in SKIPPED_WITH_WARNING else "插件同步异常"
            logger.warning(event, result=result, source_path=details.pop("source_path", path), **details)
            if len(self.issues) < 20:
                issue = {"path": path, "reason": result}
                if result in {"unbound_asset", "unbound_asset_skipped", "duplicate_identity"}:
                    issue.update({key: details[key] for key in ("plugin_id", "bound_source") if key in details})
                self.issues.append(issue)


def _snapshot_id(sha):
    # Keep snapshot retries separate from GitCode PR numbers and other snapshots.
    return -1 - int(sha[:15], 16)


def _run_snapshot(report, renew, config: PluginSource):
    """Compare every selected manifest at the branch tip with the current Hub version."""
    branch = resolve_branch(config.repo_url, config.branch)
    with TemporaryDirectory(prefix="official_snapshot_") as folder:
        repo = Path(folder) / "repo"
        head = _git_clone_at_ref(repo_url=config.repo_url, ref=f"refs/heads/{branch}", dest=repo, depth=1)
        report.head = head
        roots = _manifest_roots(repo, head, config.git_paths)
        with SessionLocal() as db:
            paths = db.query(PluginSyncBinding.source_path).filter_by(source_key=config.key)
            removed = {path for path, in paths if path not in roots and in_scope(path, config.directories)}
        _apply(repo, config, _snapshot_id(head), head, sorted(roots | removed), report, renew,
               added=roots, removed=removed, full=True)
        if not report.counts:
            report.record("", "no_changes")
    if not report.retry_count:
        report.checkpoint = head


def _matches_notice(notice, sha, tip):
    return (not notice.head or notice.head == tip) and (not notice.merge_sha or notice.merge_sha == sha)


def _covered_merges(repo, cursor, pending, config):
    """Prove late notifications against first-parent merges at or behind a persisted cursor."""
    found = {}
    for depth in (None, 1024, 8192):
        if depth:
            branch = resolve_branch(config.repo_url, config.branch)
            repo = repo.parent / f"lookback-{depth}"
            _git_clone_at_ref(repo_url=config.repo_url, ref=f"refs/heads/{branch}", dest=repo, depth=depth)
            # The branch may have moved while deepening. Never infer coverage from its new tip.
            if cursor not in _git(repo, "rev-list", "--first-parent", "HEAD").splitlines():
                continue
        lines = _git(repo, "log", "--first-parent", "--format=%H %P%x09%s", cursor).splitlines()
        for line in lines:
            merge = _merge(line)
            if merge and merge[1] in pending:
                found.setdefault(merge[1], merge)
        if pending <= found.keys() or _git(repo, "rev-parse", "--is-shallow-repository").strip() != "true":
            break
    return found


def _settle_pending(repo, committed_cursor, pending, config, report, renew):
    """Only mark delayed deliveries covered when their merges can be verified."""
    source = config.key
    if pending and committed_cursor:
        for iid, (sha, _, tip) in _covered_merges(repo, committed_cursor, pending, config).items():
            renew()
            pending.discard(iid)
            with SessionLocal() as db:
                _lock(db, source)
                notice = db.get(PluginSyncPR, (source, iid))
                if not _matches_notice(notice, sha, tip):
                    report.record(f"!{iid}", "merge_mismatch")
                    # Keep the mismatch visible without poisoning unrelated future events.
                    notice.status = "waiting"
                    db.commit()
                    continue
                notice.merge_sha, notice.status = sha, "superseded"
                db.commit()
    for iid in sorted(pending):
        report.record(f"!{iid}", "pending_merge")
        with SessionLocal() as db:
            db.get(PluginSyncPR, (source, iid)).status = "waiting"
            db.commit()


def _run_webhook(cursor, report, renew, config: PluginSource):
    source = config.key
    committed_cursor = cursor
    cursor = cursor or config.initial_sha
    with SessionLocal() as db:
        pending = {iid for iid, in db.query(PluginSyncPR.iid).filter_by(source_key=source, status="pending")}
    with TemporaryDirectory(prefix="official_sync_") as folder:
        repo, head, lines = _history(folder, cursor, config)
        checked_out = head
        report.head = head
        # Keep the cursor before the first retryable error, but let independent PRs proceed.
        blocked = False
        report.checkpoint = cursor
        for line in lines:
            renew()
            sha = line.split(" ", 1)[0]
            merge = _merge(line)
            if merge is None:
                # An ordinary direct commit must never become a publish job.
                report.record(sha[:12], "unverified_commit")
                if not blocked:
                    report.checkpoint = sha
                continue
            _, iid, tip = merge
            pending.discard(iid)
            with SessionLocal() as db:
                # Serialize PR discovery against an incoming delivery for the same iid.
                _lock(db, source)
                notice = db.get(PluginSyncPR, (source, iid))
                if notice and not _matches_notice(notice, sha, tip):
                    report.record(f"!{iid}", "merge_mismatch")
                    blocked = True
                    continue
                if notice and notice.status == "processed":
                    if not blocked:
                        report.checkpoint = sha
                    continue
                notice = notice or PluginSyncPR(source_key=source, iid=iid)
                notice.merge_sha = sha
                db.add(notice)
                db.commit()
            # --no-renames gives one NUL-delimited status/path pair per changed file.
            fields = _git(repo, "diff", "--no-renames", "--name-status", "-z", sha + "^1", sha,
                          "--", *config.git_paths).split("\0")
            paths = fields[1::2]
            failures = report.retry_count
            if paths:
                if checked_out != sha:
                    _git(repo, "checkout", "--detach", "--force", sha)
                    checked_out = sha
                roots = changed_roots(repo, paths, config.directories)
                statuses = fields[::2]
                removed = manifest_roots([p for s, p in zip(statuses, paths) if s == "D"])
                added = manifest_roots([p for s, p in zip(statuses, paths) if s == "A"])
                _apply(repo, config, iid, sha, roots, report, renew, added=added, removed=removed)
            retry = report.retry_count > failures
            blocked = blocked or retry
            renew()
            with SessionLocal() as db:
                db.get(PluginSyncPR, (source, iid)).status = "retry" if retry else "processed"
                db.commit()
            if not blocked:
                report.checkpoint = sha
        _settle_pending(repo, committed_cursor, pending, config, report, renew)
        if not report.counts:
            report.record("", "no_changes")


def tick():
    """APScheduler calls this in a worker thread. Idle ticks only read MySQL."""
    if not settings.plugin_sync_enabled:
        return
    with SessionLocal() as db:
        state = PluginSyncSource
        due = db.query(state.source_key).filter(
            state.status.in_(("queued", "running")) | (state.next_daily <= int(time.time()))
        ).all()
    for key, in due:
        try:
            _tick_source(key)
        except Exception as exc:
            logger.error("official sync tick failed", source_key=key, error=type(exc).__name__)


def _tick_source(key: str):
    now = int(time.time())
    with SessionLocal() as db:
        state = _lock(db, key)
        if state.status == "running" and state.expires > now:
            return
        if state.next_daily <= now and state.status not in {"queued", "running"}:
            state.next_daily = next_daily()
            _queue(state, "daily", None)
        if state.status not in {"queued", "running"}:
            return
        # Another admin may have edited this repo while an earlier one was running.
        source = _stored_source(state)
        state.owner = owner = uuid.uuid4().hex
        state.status, state.expires, state.pending = "running", now + LEASE, 0
        op, actor, trigger = state.operation_id, state.requested_by, state.trigger
        cursor = state.cursor
        full = state.trigger in {"manual", "daily"}
        # Never supersede webhooks received after this claim, even if they arrive during the clone.
        covered = []
        if full:
            notices = db.query(PluginSyncPR.iid).filter_by(source_key=source.key)
            covered = [iid for iid, in notices.filter(PluginSyncPR.status.in_(("pending", "retry", "waiting")))]
        db.commit()

    def renew():
        with SessionLocal() as db:
            row = _lock(db, source.key)
            if row.owner != owner or row.expires <= time.time():
                raise LeaseLost("lost sync ownership")
            row.expires = int(time.time()) + LEASE
            db.commit()

    stop = threading.Event()

    def heartbeat():
        while not stop.wait(30):
            try:
                renew()
            except LeaseLost:
                return
            except Exception as exc:
                logger.warning("official sync heartbeat operation=%s failed: %s", op, type(exc).__name__)

    thread = threading.Thread(target=heartbeat, name="plugin-sync-lease", daemon=True)
    thread.start()
    report = Report(trigger)
    started = time.monotonic()
    context = dict(operation_id=op, repo=source.repo, trigger=trigger, mode="full" if full else "incremental")
    logger.info("插件同步开始", branch=source.branch or "HEAD", directories=list(source.directories),
                cursor_before=cursor or source.initial_sha, **context)
    try:
        with operation_context(operation_type="plugin_repo_sync", operation_id=op, actor_id=actor):
            if full:
                _run_snapshot(report, renew, source)
            else:
                _run_webhook(cursor, report, renew, source)
    except Exception as exc:
        logger.warning("official sync operation=%s failed: %s", op, type(exc).__name__)
        reason = "cursor_not_on_branch" if str(exc) == "cursor_not_on_branch" else "repository_error"
        report.record(source.branch or "HEAD", reason)
    finally:
        stop.set()
        thread.join(timeout=1)
    with SessionLocal() as db:
        state = _lock(db, source.key)
        if state.owner != owner or state.expires <= time.time():
            logger.warning("插件同步锁已失效，未更新进度", **context)
            return
        if report.checkpoint:
            state.cursor = report.checkpoint
            if covered:
                db.query(PluginSyncPR).filter_by(source_key=source.key).filter(
                    PluginSyncPR.iid.in_(covered)).update({"status": "superseded"})
        state.report = {"head": report.head, "counts": dict(report.counts), "issues": report.issues}
        state.completed = int(time.time())
        state.owner = state.expires = None
        state.status = "failed" if report.retry_count else "success"
        final_status, final_cursor = state.status, state.cursor
        if state.pending:
            state.pending = 0
            _queue(state, "webhook", None)
        db.commit()
    logger.info("插件同步结束", result=final_status, head=report.head, cursor_after=final_cursor,
                identified=dict(report.identified), counts=dict(report.counts),
                duration_ms=round((time.monotonic() - started) * 1000), **context)
    audit_log(event_type=EventType.SKILL_MANAGE, action=Action.GIT_SYNC,
              operator_id=actor or settings.plugin_sync_publisher_id, resource_type=ResourceType.GIT_SOURCE,
              resource_id=source.key, result=Result.FAILED if final_status == "failed" else Result.SUCCESS,
              detail=f"official plugin sync {op}", extra={"counts": dict(report.counts)})
