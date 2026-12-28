# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

"""GitCode PR merge notifications and privileged manual reconciliation."""
import asyncio
import hashlib
import hmac
import json
import subprocess

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import JSONResponse
from sqlalchemy.exc import SQLAlchemyError

from plugins_market.core.audit import audit_log
from plugins_market.core.audit_events import Action, EventType, ResourceType
from plugins_market.core.auth import AuthContext, require_auth
from plugins_market.core.config import settings
from plugins_market.core.errors import PublishError
from plugins_market.core.plugin_sync_config import RepositoryAddress, SaveSource
from plugins_market.core.session_crypto import SessionCryptoError, decrypt_session_value

router = APIRouter(tags=["Official plugin sync"])
_MAX_BODY = 2 * 1024 * 1024
_GIT_ACCESS_ERRORS = (
    "authentication failed", "could not read username", "terminal prompts disabled", "not found", "403", "401",
)


def require_sync_admin(auth: AuthContext = Depends(require_auth)):
    if not auth.is_market_moderation_admin:
        raise HTTPException(403, "Market administrator required")
    return auth


def _worker(request: Request):
    worker = getattr(request.app.state, "plugin_sync_worker", None)
    if worker is None:
        raise HTTPException(503, "Official plugin sync unavailable")
    return worker


@router.post("/admin/plugin-sync/discover")
def discover_plugin_source(body: RepositoryAddress, request: Request, auth: AuthContext = Depends(require_sync_admin)):
    sync = _worker(request)
    try:
        return sync.discover(body.repo_url, body.branch)
    except (PublishError, OSError, subprocess.SubprocessError, ValueError) as exc:
        # Git stderr can contain sensitive information. Return only a known reason.
        reason = "scanError"
        code = getattr(exc, "error", "")
        diagnostic = str(getattr(exc, "stderr", "") or str(exc)).lower()
        if code == "invalid_repo_url":
            reason = "scanHost"
        elif code == "missing_default_branch":
            reason = "scanDefault"
        elif "couldn't find remote ref" in diagnostic:
            reason = "scanBranch"
        elif any(message in diagnostic for message in _GIT_ACCESS_ERRORS):
            reason = "scanAccess"
        raise HTTPException(422, {"error": reason, "message": "Cannot scan GitCode repository"}) from exc


@router.put("/admin/plugin-sync/sources")
def save_plugin_source(body: SaveSource, request: Request, auth: AuthContext = Depends(require_sync_admin)):
    sync = _worker(request)
    try:
        key = sync.save_source(body)
    except sync.SourceConflict as exc:
        raise HTTPException(409, str(exc)) from exc
    except (PublishError, OSError, subprocess.SubprocessError, ValueError) as exc:
        raise HTTPException(422, "Invalid repository or selection") from exc
    except (SessionCryptoError, SQLAlchemyError) as exc:
        raise HTTPException(503, "Cannot store plugin source") from exc
    audit_log(event_type=EventType.SKILL_MANAGE, action=Action.GIT_SYNC,
              operator_id=auth.acting_user_id, operator_name=auth.acting_user_name,
              resource_type=ResourceType.GIT_SOURCE, resource_id=key, detail="official plugin source configured")
    return {"source_key": key}


@router.get("/admin/plugin-sync/status")
def plugin_sync_status(request: Request, auth: AuthContext = Depends(require_sync_admin)):
    if not settings.plugin_sync_enabled:
        return {"enabled": False, "repositories": []}
    return _worker(request).get_status()


@router.post("/admin/plugin-sync", status_code=202)
def manual_plugin_sync(request: Request, source_key: str, auth: AuthContext = Depends(require_sync_admin)):
    if not settings.plugin_sync_enabled:
        raise HTTPException(409, "Official plugin sync disabled")
    sync = _worker(request)
    try:
        op = sync.enqueue("manual", auth.acting_user_id, source_key=source_key)
    except sync.SourceConflict as exc:
        raise HTTPException(409, "Automatic sync in progress") from exc
    if not op:
        raise HTTPException(404, "Unknown plugin project")
    audit_log(event_type=EventType.SKILL_MANAGE, action=Action.GIT_SYNC,
              operator_id=auth.acting_user_id, operator_name=auth.acting_user_name,
              resource_type=ResourceType.GIT_SOURCE, resource_id=source_key,
              detail=f"manual sync requested: {op}")
    return {"operation_id": op}


def _verified_sources(sync, body, signature):
    verified = {}
    for source in sync.sources():
        if not source.project_id or not source.encrypted_secret:
            continue
        try:
            secret = decrypt_session_value(source.encrypted_secret)
        except SessionCryptoError:
            continue
        if not secret or not secret.strip():
            continue
        expected = "sha256=" + hmac.new(secret.encode(), body, hashlib.sha256).hexdigest()
        if hmac.compare_digest(expected.encode(), signature):
            verified[source.project_id] = source
    return verified


@router.post("/webhooks/gitcode")
async def gitcode_plugin_webhook(request: Request):
    if not settings.plugin_sync_enabled:
        raise HTTPException(404)
    sync = _worker(request)
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > _MAX_BODY:
            raise HTTPException(413)
        body.extend(chunk)
    # Verify before decoding. A signature only authorizes projects using that secret.
    signature = request.headers.get("X-GitCode-Signature-256", "").encode()
    verified = await asyncio.to_thread(_verified_sources, sync, body, signature)
    if not verified:
        raise HTTPException(401, "Invalid webhook signature")
    if request.headers.get("X-GitCode-Event") != "Merge Request Hook":
        return {"status": "ignored"}
    try:
        event = json.loads(body)
    except (ValueError, RecursionError) as exc:
        raise HTTPException(400, "Invalid event") from exc
    if not isinstance(event, dict) or not isinstance(event.get("object_attributes"), dict):
        raise HTTPException(400, "Invalid event")
    attrs = event["object_attributes"]
    if (event.get("object_kind"), attrs.get("action"), attrs.get("state")) != (
        "merge_request", "merge", "merged"
    ):
        return {"status": "ignored"}
    target = attrs.get("target")
    project_id = str(attrs.get("target_project_id"))
    source = verified.get(project_id)
    if (not source or not isinstance(target, dict)
            or str(target.get("path_with_namespace")).lower() != source.repo):
        raise HTTPException(403, "Unexpected target")
    try:
        branch = source.branch or await asyncio.to_thread(sync.resolve_branch, source.repo_url, "")
    except (PublishError, OSError, subprocess.SubprocessError, ValueError) as exc:
        raise HTTPException(503, "Cannot resolve target branch") from exc
    if attrs.get("target_branch") != branch:
        return {"status": "ignored"}
    iid = attrs.get("iid")
    commit = attrs.get("last_commit")
    head = commit.get("id") if isinstance(commit, dict) else None
    if type(iid) is not int or not 0 < iid < 10**18:
        raise HTTPException(400, "Invalid pull request")
    if head is not None and (not isinstance(head, str) or not sync.SHA.fullmatch(head)):
        raise HTTPException(400, "Invalid pull request")
    try:
        op = await asyncio.to_thread(
            sync.enqueue, "webhook", source_key=source.key, iid=iid, head=head,
            delivery=request.headers.get("X-GitCode-Delivery", "")[:128],
        )
    except SQLAlchemyError as exc:
        raise HTTPException(503, "Unable to queue notification") from exc
    if not op:
        return {"status": "duplicate"}
    return JSONResponse({"operation_id": op}, status_code=202)
