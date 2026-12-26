# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import asyncio
import hashlib
import json
import tempfile
import time
import unicodedata
from collections import deque
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path as FsPath
from typing import Annotated, Any, Dict, List, Optional, Tuple
from urllib.parse import urlparse

from fastapi import (
    APIRouter,
    BackgroundTasks,
    Depends,
    File,
    Form,
    Header,
    HTTPException,
    Path,
    Query,
    Request,
    UploadFile,
    status,
)
from fastapi.responses import RedirectResponse
from sqlalchemy.orm import Session

from common.security.security_utils import SecurityUtils
from plugins_market.core.audit import audit_log
from plugins_market.core.audit_events import Action, EventType, ResourceType, Result, resolve_batch_audit_result
from plugins_market.core.moderation import is_skill_like_plugin_type
from plugins_market.core.auth import (
    AuthContext,
    get_oauth_user_id_and_login,
    normalize_oauth_provider_header,
    require_auth,
    resolve_oauth_identity,
    resolve_viewer_context,
)
from plugins_market.core.context import (
    set_audit_hint,
    set_user_id,
    set_user_name,
    get_user_id as get_user_id_from_context,
    get_user_id_or_none,
    get_user_name,
)
from plugins_market.core.viewer_context import ViewerContext
from plugins_market.core.cache import cache_delete, cache_get, cache_set, cache_set_nx
from plugins_market.core.config import settings
from plugins_market.core.database import get_db
from plugins_market.core.errors import (
    http_error_payload,
    make_business_error,
    make_publish_error,
    resolve_registered_error_metadata,
)
from plugins_market.core.operation_log import (
    bind_operation_actor,
    bind_operation_resource,
    complete_operation_result,
    get_operation_id,
    is_invalid_or_denied_error,
    operation_context,
    operation_failure_result,
    operation_log_fields,
)
from plugins_market.core.rate_limit import client_ip_from_scope
from plugins_market.core.s3_storage_client import S3StorageClient, get_storage_client
from plugins_market.models.market_assets import MarketAssetDB
from plugins_market.repositories.git_source_repository import GitSourceRepository
from plugins_market.validation.constants import (
    MAX_FILE_SIZE,
    RUNTIME_AGENT_GROUP,
    RUNTIME_AGENT_MCP,
    RUNTIME_AGENT_PLUGIN,
    RUNTIME_AGENT_TEMPLATE,
    RUNTIME_APP,
    RUNTIME_SYSTEM_PLUGIN,
    ZIP_STREAM_READ_CHUNK_BYTES,
)
from plugins_market.imports.skill_import_service import skill_import_from_bundle
from plugins_market.schemas.common import ResponseModel
from plugins_market.schemas.plugin import (
    AdminBatchDeleteData,
    AdminBatchDeleteRequest,
    AssetVersionDeleteData,
    AssetImportResponse,
    CategoryTotalsData,
    GitSourceCreateRequest,
    GitSourceItem,
    GitSourceListResponse,
    GitSyncAcceptedResponse,
    PluginDownloadData,
    PendingVersionBatchDeleteData,
    PendingVersionBatchDeleteRequest,
    PluginListItem,
    PluginListQuery,
    PluginListResponse,
    PluginPublishForm,
    PluginPublishResult,
    PluginTemplatePresignData,
    PluginVersionDeleteData,
    PluginVersionDetail,
    SkillImportBundle,
    SkillImportResponse,
    SkillModerationBatchData,
    SkillModerationBatchRequest,
    SkillModerationRequest,
    SkillModerationResult,
    SkillModerationAuditListResponse,
    TagOption,
    VersionFilesData,
)
from plugins_market.repositories import MarketAssetRepository
from plugins_market.services import (
    PublishError,
    admin_batch_delete_assets_service,
    delete_pending_versions_batch_service,
    delete_plugin_version_service,
    get_plugin_version_detail_service,
    get_version_file_list_service,
    list_my_skill_moderation_audits_service,
    list_plugins_service,
    get_download_info,
    moderate_skill_asset_service,
    moderate_skill_assets_batch_service,
    publish as plugin_publish,
)
from plugins_market.services.git_skill_sync import (
    _start_background_git_sync_operation,
    create_git_source,
    delete_git_source_for_user,
    mark_git_source_syncing,
    prepare_git_source_sync_start,
    recover_stale_git_sources_for_user,
    unregister_local_git_sync,
)
from plugins_market.services.skill_review import schedule_skill_publish_review
from plugins_market.core.logging import background_task_exception_boundary, get_logger
from plugins_market.core.publish_result import (
    PUBLISH_RESULT_PENDING_MODERATION,
    PUBLISH_RESULT_REVIEWING,
)

plugin_router = APIRouter(prefix="/plugins", tags=["plugins"])
artifact_router = APIRouter(prefix="/artifacts", tags=["plugins"])
skill_router = APIRouter(prefix="/skills", tags=["skills"])
logger = get_logger(__name__)


def _asset_audit_resource_type(plugin_type: str | None) -> str:
    """Keep each supported market asset type visible in audit records."""
    return {
        ResourceType.SKILL: ResourceType.SKILL,
        ResourceType.SWARMSKILL: ResourceType.SWARMSKILL,
        ResourceType.PLUGIN: ResourceType.PLUGIN,
        RUNTIME_AGENT_PLUGIN: ResourceType.AGENT_PLUGIN,
        RUNTIME_AGENT_GROUP: ResourceType.AGENT_GROUP,
        RUNTIME_AGENT_TEMPLATE: ResourceType.AGENT_TEMPLATE,
        RUNTIME_AGENT_MCP: ResourceType.AGENT_MCP,
        RUNTIME_SYSTEM_PLUGIN: ResourceType.SYSTEM_PLUGIN,
        RUNTIME_APP: ResourceType.APP,
    }.get((plugin_type or "").strip().lower(), ResourceType.PLUGIN)


@background_task_exception_boundary(
    logger=logger,
    message="skill review background scheduling failed",
    reraise=False,
    context_extractor=lambda plugin_id, version, trigger: {
        "plugin_id": plugin_id,
        "version": version,
        "trigger": trigger,
    },
)
def _schedule_skill_publish_review_background(plugin_id: str, version: str, trigger: str) -> None:
    with operation_context(operation_type="skill_publish_review"):
        logger.info(
            "schedule skill publish review background task",
            **operation_log_fields(
                stage="start",
                result="started",
                plugin_id=plugin_id,
                version=version,
                trigger=trigger,
            ),
        )
        schedule_skill_publish_review(
            plugin_id,
            version,
            trigger,
            parent_operation_id=get_operation_id(),
        )
        logger.info(
            "schedule skill publish review background task",
            **complete_operation_result(
                result="accepted",
                plugin_id=plugin_id,
                version=version,
                trigger=trigger,
            ),
        )
        return None


@background_task_exception_boundary(
    logger=logger,
    message="git sync background task boundary failed",
    reraise=False,
    context_extractor=lambda *, source_id, user_id, fail_fast=False, parent_operation_id=None: {
        "source_id": source_id,
        "user_id": user_id,
        "fail_fast": fail_fast,
        "parent_operation_id": parent_operation_id,
    },
)
def _run_git_source_sync_background_safe(
    *,
    source_id: str,
    user_id: str,
    fail_fast: bool = False,
    parent_operation_id: str | None = None,
    git_action: str = "sync",
    operator_name: str | None = None,
    ip_address: str | None = None,
    user_agent: str | None = None,
) -> None:
    _start_background_git_sync_operation(
        source_id=source_id,
        user_id=user_id,
        fail_fast=fail_fast,
        parent_operation_id=parent_operation_id,
        git_action=git_action,
        operator_name=operator_name,
        ip_address=ip_address,
        user_agent=user_agent,
    )


_skill_import_req_times: deque[float] = deque()
_skill_import_rl_lock = asyncio.Lock()
_asset_import_req_times: deque[float] = deque()
_asset_import_rl_lock = asyncio.Lock()
_git_sync_req_times_by_user: dict[str, deque[float]] = {}
_git_sync_rl_lock = asyncio.Lock()
_git_sync_rl_op_count = 0
_GIT_SYNC_RL_PRUNE_ALL_EVERY = 128


async def _enforce_skill_import_rate_limit() -> None:
    limit = settings.skill_import_rate_limit_per_minute
    if limit <= 0:
        return
    async with _skill_import_rl_lock:
        now = time.monotonic()
        window = 60.0
        while _skill_import_req_times and _skill_import_req_times[0] < now - window:
            _skill_import_req_times.popleft()
        if len(_skill_import_req_times) >= limit:
            raise _auth_error(
                status.HTTP_429_TOO_MANY_REQUESTS,
                "skill-import 请求过于频繁，请稍后再试",
                error="rate_limited",
            ) from None
        _skill_import_req_times.append(now)


async def _enforce_asset_import_rate_limit() -> None:
    limit = settings.skill_import_rate_limit_per_minute
    if limit <= 0:
        return
    async with _asset_import_rl_lock:
        now = time.monotonic()
        window = 60.0
        while _asset_import_req_times and _asset_import_req_times[0] < now - window:
            _asset_import_req_times.popleft()
        if len(_asset_import_req_times) >= limit:
            raise _auth_error(
                status.HTTP_429_TOO_MANY_REQUESTS,
                "asset-import 请求过于频繁，请稍后再试",
                error="rate_limited",
            ) from None
        _asset_import_req_times.append(now)


def _prune_git_sync_rate_limit_buckets(*, now: float, window: float) -> None:
    """移除窗口外时间戳；删除空 deque，避免按用户 key 无限累积。"""
    for uid in list(_git_sync_req_times_by_user):
        bucket = _git_sync_req_times_by_user[uid]
        while bucket and bucket[0] < now - window:
            bucket.popleft()
        if not bucket:
            del _git_sync_req_times_by_user[uid]


async def _enforce_git_source_sync_rate_limit(user_id: str) -> None:
    limit = settings.git_source_sync_rate_limit_per_minute
    if limit <= 0:
        return
    uid = (user_id or "").strip() or "_anonymous"
    global _git_sync_rl_op_count
    async with _git_sync_rl_lock:
        now = time.monotonic()
        window = 60.0
        bucket = _git_sync_req_times_by_user.get(uid)
        if bucket is None:
            bucket = deque()
            _git_sync_req_times_by_user[uid] = bucket
        while bucket and bucket[0] < now - window:
            bucket.popleft()
        if len(bucket) >= limit:
            raise _auth_error(
                status.HTTP_429_TOO_MANY_REQUESTS,
                "Git 源同步请求过于频繁，请稍后再试",
                error="rate_limited",
            ) from None
        bucket.append(now)
        _git_sync_rl_op_count += 1
        if _git_sync_rl_op_count % _GIT_SYNC_RL_PRUNE_ALL_EVERY == 0:
            _prune_git_sync_rate_limit_buckets(now=now, window=window)


def _auth_error(status_code: int, message: str, *, error: str | None = None) -> HTTPException:
    resolved_error = error
    if resolved_error is None:
        resolved_error = {
            (
                401,
                "Missing/invalid authorization: provide exactly one of "
                "Authorization: Bearer <token>, or X-System-Token",
            ): "auth_header_missing",
            (
                401,
                "Invalid X-System-Token",
            ): "system_token_invalid",
            (401, "Invalid or empty token"): "auth_token_invalid",
            (400, "Invalid X-OAuth-Provider"): "invalid_oauth_provider",
        }.get((status_code, message), "permission_denied")
    return HTTPException(
        status_code=status_code,
        detail=http_error_payload(
            status_code=status_code,
            message=message,
            error=resolved_error,
        ),
    )


def _parse_form_bool(value: Optional[str]) -> bool:
    if not value:
        return False
    return str(value).strip().lower() in ("true", "1", "on")


def _log_operation_started(event: str, *, stage: str = "start", **fields: Any) -> None:
    logger.info(event, **operation_log_fields(stage=stage, result="started", **fields))


def _log_operation_completed(event: str, *, result: str, **fields: Any) -> None:
    logger.info(event, **complete_operation_result(result=result, **fields))


def _log_operation_accepted(event: str, **fields: Any) -> None:
    _log_operation_completed(event, result="accepted", **fields)


def _log_operation_failure_from_error(event: str, error: Exception, **fields: Any) -> None:
    if not isinstance(error, (PublishError, HTTPException)):
        raise TypeError("unsupported error type for operation failure logging")
    if isinstance(error, PublishError):
        payload = error.detail if isinstance(error.detail, dict) else {}
    else:
        payload = (
            error.detail
            if isinstance(error.detail, dict)
            else http_error_payload(
                status_code=error.status_code,
                message=str(error.detail or "Request failed"),
            )
        )
        payload.setdefault("error", "http_error")
        error_code, error_class = resolve_registered_error_metadata(str(payload.get("error") or ""))
        if error_code and payload.get("error_code") is None:
            payload["error_code"] = error_code
        if error_class and payload.get("error_class") is None:
            payload["error_class"] = error_class
    result = operation_failure_result(payload)
    log_method = logger.info if is_invalid_or_denied_error(payload) else logger.warning
    log_method(
        event,
        **complete_operation_result(
            result=result.result,
            error_code=result.error_code,
            error_class=result.error_class,
            error_message=result.error_message,
            result_detail=result.result_detail,
            **fields,
        ),
    )


def _raise_with_operation_failure_log(event: str, error: Exception, **fields: Any):
    _log_operation_failure_from_error(event, error, **fields)
    try:
        setattr(error, "_operation_completion_logged", True)
    except Exception:
        pass
    raise error


def _normalize_asset_visibility(value: Optional[str]) -> str:
    v = (value or "public").strip().lower()
    if v not in ("public", "private"):
        raise make_business_error(
            status_code=400,
            message="visibility 仅支持 public 或 private",
            error="invalid_visibility",
            error_class="validation",
        )
    return v


def _parse_publish_tags(raw: Optional[str]) -> Optional[list[str]]:
    if not raw or not raw.strip():
        return None
    tags = [part.strip() for part in raw.replace("，", ",").split(",") if part.strip()]
    return tags or None


def _parse_fail_fast_query(
    fail_fast: Optional[str] = Query(
        None,
        description="遇首条失败即停止：true/1/on 为开启；未传或其它任意值视为关闭（避免无法解析为布尔时整请求 422）",
    ),
) -> bool:
    """与 multipart 的 fail_fast 表单语义一致；非法查询值视为 false，不把整段 POST 判为 422。"""
    return _parse_form_bool(fail_fast)


def valid_checksum(
    checksum: Optional[str] = Header(None, alias="X-Checksum-SHA256"),
) -> str:
    if not checksum or not str(checksum).strip():
        raise make_business_error(
            status_code=400,
            message="请求头 X-Checksum-SHA256 必填，且为 64 位小写十六进制字符串",
            error="checksum_required",
            error_class="validation",
        )
    value = checksum.strip().lower()
    if len(value) != 64 or any(c not in "0123456789abcdef" for c in value):
        raise make_business_error(
            status_code=400,
            message="请求头 X-Checksum-SHA256 必填，且为 64 位小写十六进制字符串",
            error="checksum_required",
            error_class="validation",
        )
    return value


async def build_skill_import_bundle(
    file: UploadFile = File(..., description="技能集合包（ZIP，顶层为多个 skill 目录）"),
    checksum: str = Depends(valid_checksum),
    force: str = Form("false"),
    fail_fast: str = Form("false"),
) -> SkillImportBundle:
    return SkillImportBundle(
        file=file,
        checksum=checksum,
        force=_parse_form_bool(force),
        fail_fast=_parse_form_bool(fail_fast),
    )


class PublishFormRequired:
    """必填表单参数"""

    def __init__(
        self,
        file: UploadFile = File(..., description="插件包文件（.zip 格式）"),
        checksum: str = Depends(valid_checksum),
    ):
        self.file = file
        self.checksum = checksum


class PublishFormOptional:
    """可选表单参数"""

    def __init__(
        self,
        plugin_id: Optional[str] = Form(
            None,
            description="已存在插件发新版本时必填；首次发布请勿填写，由系统生成 plugin_id",
        ),
        plugin_version: Optional[str] = Form(None),
        version_desc: Optional[str] = Form(None),
        force: bool = Form(False),
        visibility: Optional[str] = Form("public"),
        asset_name: Optional[str] = Form(
            None,
            description="市场包 name；裸 agent 包发布时必填或与 manifest.id 一致",
        ),
        display_name: Optional[str] = Form(None),
        description: Optional[str] = Form(None),
        tags: Optional[str] = Form(None, description="逗号分隔标签，写入 plugin.yaml metadata.tags"),
    ):
        self.plugin_id = plugin_id.strip() if plugin_id else None
        self.plugin_version = plugin_version.strip() if plugin_version else None
        self.version_desc = version_desc.strip() if version_desc else None
        self.force = force
        self.visibility = _normalize_asset_visibility(visibility)
        self.asset_name = asset_name.strip() if asset_name else None
        self.display_name = display_name.strip() if display_name else None
        self.description = description.strip() if description else None
        self.tags = tags.strip() if tags else None


def build_publish_form(
    required: PublishFormRequired = Depends(),
    optional: PublishFormOptional = Depends(),
) -> PluginPublishForm:
    return PluginPublishForm(
        file=required.file,
        checksum=required.checksum,
        plugin_id=optional.plugin_id,
        plugin_version=optional.plugin_version,
        version_desc=optional.version_desc,
        force=optional.force,
        visibility=optional.visibility,
        asset_name=optional.asset_name,
        display_name=optional.display_name,
        description=optional.description,
        tags=_parse_publish_tags(optional.tags),
    )


@dataclass(frozen=True)
class _ServiceDeps:
    db: Session
    storage: Any
    viewer: ViewerContext


def _get_service_deps(
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    viewer: ViewerContext = Depends(resolve_viewer_context),
) -> "_ServiceDeps":
    return _ServiceDeps(db=db, storage=storage, viewer=viewer)


@dataclass(frozen=True)
class PublishPluginDependencies:
    db: Session
    storage: Any


def get_publish_plugin_dependencies(
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
) -> PublishPluginDependencies:
    return PublishPluginDependencies(db=db, storage=storage)


@dataclass(frozen=True)
class GitSourceSyncRouteDeps:
    request: Request
    background_tasks: BackgroundTasks
    auth: AuthContext
    db: Session
    fail_fast: bool


def get_git_source_sync_route_deps(
    request: Request,
    background_tasks: BackgroundTasks,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    fail_fast: bool = Depends(_parse_fail_fast_query),
) -> GitSourceSyncRouteDeps:
    return GitSourceSyncRouteDeps(
        request=request,
        background_tasks=background_tasks,
        auth=auth,
        db=db,
        fail_fast=fail_fast,
    )


async def get_publish_auth(
    request: Request,
    authorization: Optional[str] = Header(None, description="Authorization: Bearer <token>"),
    x_system_token: Optional[str] = Header(None, alias="X-System-Token"),
    x_oauth_provider: Optional[str] = Header(None, alias="X-OAuth-Provider"),
) -> Tuple[Optional[str], bool, Optional[str], str]:
    """
    返回 (provider_token, is_system_token, acting_user_id, oauth_provider)

    - 浏览器：服务端会话 Cookie；写请求需带 X-CSRF-Token。
    - CLI/API：``Authorization: Bearer skhub_sess_...``（或 legacy 第三方 Bearer，需显式开启）。
    - ``X-System-Token``：系统管理员（provider_token 为 None）。

    调用方（发布/删除等）会再用 provider_token 调厂商 userinfo 解析发布者名；
    会话模式下该 token 来自服务端会话记录，不再由浏览器直接提供。
    """
    has_auth = bool(authorization and authorization.strip().lower().startswith("bearer "))
    has_system = bool(x_system_token and x_system_token.strip())
    has_cookie = bool(
        (request.cookies.get(settings.session_cookie_name) or "").strip()
    )

    if has_system:
        if has_auth or has_cookie:
            raise _auth_error(
                status.HTTP_401_UNAUTHORIZED,
                "Cannot use X-System-Token together with user credentials",
            )
        system_admin_token = SecurityUtils.get_decrypt_secret("SYSTEM_ADMIN_TOKEN", default="") or ""
        if system_admin_token and x_system_token.strip() == system_admin_token:
            acting = settings.system_admin_user
            return (None, True, acting, "gitcode")
        raise _auth_error(status.HTTP_401_UNAUTHORIZED, "Invalid X-System-Token")

    if not has_auth and not has_cookie:
        raise _auth_error(
            status.HTTP_401_UNAUTHORIZED,
            "Missing/invalid authorization: provide a skillhub session cookie, "
            "Authorization: Bearer <token>, or X-System-Token",
        )

    identity = await resolve_oauth_identity(request, authorization, x_oauth_provider)
    if not identity.provider_token:
        raise _auth_error(
            status.HTTP_401_UNAUTHORIZED,
            "当前会话缺少第三方授权凭证，请重新登录",
            error="auth_token_invalid",
        )
    return (
        identity.provider_token,
        False,
        identity.user_id,
        identity.provider or normalize_oauth_provider_header(x_oauth_provider),
    )


@plugin_router.post("", response_model=ResponseModel[PluginPublishResult])
async def publish_plugin(
    request: Request,
    background_tasks: BackgroundTasks,
    form: PluginPublishForm = Depends(build_publish_form),
    dependencies: PublishPluginDependencies = Depends(get_publish_plugin_dependencies),
    auth: Tuple[Optional[str], bool, Optional[str], str] = Depends(get_publish_auth),
):
    db = dependencies.db
    storage = dependencies.storage
    token, is_system_token, acting_user_id, oauth_provider = auth
    publisher_name_override: str | None = None
    if not is_system_token:
        acting_user_id, publisher_name_override = await get_oauth_user_id_and_login(
            token or "",
            oauth_provider,
        )
    else:
        publisher_name_override = settings.system_admin_user
    set_user_id(acting_user_id or "")
    set_user_name(publisher_name_override)
    set_audit_hint(filename=form.file.filename, resource_type="skill")
    if form.plugin_id:
        set_audit_hint(resource_id=form.plugin_id)
    if form.plugin_version:
        set_audit_hint(resource_version=form.plugin_version)

    with operation_context(operation_type="plugin_publish"):
        bind_operation_actor(
            actor_id=acting_user_id or "",
            actor_name=publisher_name_override,
            actor_type="user",
        )
        _log_operation_started("plugin publish", filename=form.file.filename)
        try:
            if form.file.size is not None and form.file.size > MAX_FILE_SIZE:
                raise PublishError(code=413, error="file_too_large", message="文件大小超过限制（最大512MB）")
            content = await form.file.read()
            result = await asyncio.to_thread(
                plugin_publish,
                user_id=acting_user_id or "",
                content=content,
                filename=form.file.filename,
                expected_checksum=form.checksum,
                plugin_id=form.plugin_id,
                plugin_version=form.plugin_version,
                version_desc=form.version_desc,
                force=form.force,
                visibility=form.visibility,
                db=db,
                storage=storage,
                publisher_name_override=publisher_name_override,
                is_system_token=is_system_token,
                asset_name=form.asset_name,
                display_name=form.display_name,
                description=form.description,
                tags=form.tags,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log("plugin publish", exc, filename=form.file.filename)
        asset_resource_type = _asset_audit_resource_type(result.plugin_type)
        bind_operation_resource(
            resource_type=asset_resource_type,
            resource_id=result.plugin_id,
            resource_version=result.version,
        )
        _log_operation_completed(
            "plugin publish",
            result="success",
            plugin_id=result.plugin_id,
            version=result.version,
            publish_result=result.publish_result,
        )

        if result.publish_result == PUBLISH_RESULT_REVIEWING:
            background_tasks.add_task(
                _schedule_skill_publish_review_background,
                result.plugin_id,
                result.version,
                "api_background",
            )

        is_skill_like = is_skill_like_plugin_type(result.plugin_type)
        event_type = "SKILL_MANAGE" if is_skill_like else "PLUGIN_MANAGE"
        resource_type = asset_resource_type
        audit_log(
            event_type=event_type,
            action="PUBLISH",
            operator_id=acting_user_id or "",
            operator_name=publisher_name_override,
            resource_type=resource_type,
            resource_id=result.plugin_id if hasattr(result, "plugin_id") else str(result),
            resource_version=result.version if hasattr(result, "version") else None,
            detail=f"发布{resource_type}成功: {getattr(result, 'plugin_id', '')} v{getattr(result, 'version', '')}",
            ip_address=request.client.host if request.client else None,
            user_agent=request.headers.get("user-agent"),
            extra={
                "force": form.force,
                "visibility": form.visibility,
                "asset_type": getattr(result, "asset_type", None),
                "plugin_type": getattr(result, "plugin_type", None),
                "skill_name": getattr(result, "name", None) or None,
                "skill_display_name": getattr(result, "display_name", None) or None,
            },
        )

        return ResponseModel(
            code=status.HTTP_200_OK,
            message=(
                "资产已提交，正在审查"
                if result.publish_result == PUBLISH_RESULT_REVIEWING
                else (
                    "资产已提交，等待审核"
                    if result.publish_result == PUBLISH_RESULT_PENDING_MODERATION
                    else "Publish plugin successfully"
                )
            ),
            data=result,
        )


def _template_filename_from_key(key: str) -> str:
    base = (key or "").strip().rstrip("/").split("/")[-1]
    return base or "plugin-template.zip"


@plugin_router.get(
    "/publish-template",
    response_model=ResponseModel[PluginTemplatePresignData],
)
async def get_publish_template_presigned(
    auth: AuthContext = Depends(require_auth),
    storage=Depends(get_storage_client),
    kind: Optional[str] = Query(
        None,
        description='模板种类：不传或 "plugin" 为插件模板；传 "skill" 为 Skill 模板',
    ),
):
    """为发布页「下载模板」生成私有桶对象的预签名 GET URL（需 Bearer 或 X-System-Token）。"""
    _ = auth
    use_skill = is_skill_like_plugin_type(kind)
    if use_skill:
        key = (settings.skill_template_object_key or "").strip()
        unset_msg = "未配置 Skill 发布模板对象路径（MARKET_SKILL_TEMPLATE_OBJECT_KEY）"
    else:
        key = (settings.plugin_template_object_key or "").strip()
        unset_msg = "未配置发布模板对象路径（MARKET_PLUGIN_TEMPLATE_OBJECT_KEY）"
    if not key:
        raise make_business_error(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            message=unset_msg,
            error="template_not_configured",
            error_class="upstream",
        )
    try:
        url = storage.presigned_get_url(key)
        ttl = storage.config.presigned_expires_seconds
    except Exception as e:
        logger.exception("failed to generate publish template presigned url for key=%s", key)
        raise make_business_error(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            message="生成模板下载链接失败",
            error="presign_failed",
            error_class="internal",
        ) from e

    return ResponseModel(
        code=status.HTTP_200_OK,
        message="ok",
        data=PluginTemplatePresignData(
            download_url=url,
            expires_in=int(ttl),
            filename=_template_filename_from_key(key),
        ),
    )


async def _import_uploaded_bundle(
    request: Request,
    bundle: SkillImportBundle,
    db: Session,
    storage,
    auth: Tuple[Optional[str], bool, Optional[str], str],
    *,
    allow_multi_asset: bool,
):
    if allow_multi_asset:
        await _enforce_asset_import_rate_limit()
    else:
        await _enforce_skill_import_rate_limit()

    _token, is_system_token, acting_user_id, _oauth_provider = auth
    if not is_system_token:
        raise _auth_error(
            status.HTTP_403_FORBIDDEN,
            "批量导入仅支持 X-System-Token（系统管理员）",
            error="forbidden",
        )
    set_user_id(acting_user_id or "")

    with operation_context(operation_type="skill_import"):
        bind_operation_actor(
            actor_id=acting_user_id or "",
            actor_name=settings.system_admin_user,
            actor_type="system",
        )
        _log_operation_started(
            "skill import",
            force=bundle.force,
            fail_fast=bundle.fail_fast,
            filename=bundle.file.filename,
        )

        tmp_path: FsPath | None = None
        upload_tmp_name: str | None = None
        try:
            with tempfile.NamedTemporaryFile(
                prefix="oj_skill_bundle_",
                suffix=".zip",
                delete=False,
                mode="wb",
            ) as out:
                upload_tmp_name = out.name
                tmp_path = FsPath(out.name)
                bind_operation_resource(resource_type="skill_bundle", resource_id=tmp_path.name)
                hasher = hashlib.sha256()
                written = 0
                while True:
                    chunk = await bundle.file.read(ZIP_STREAM_READ_CHUNK_BYTES)
                    if not chunk:
                        break
                    written += len(chunk)
                    if written > MAX_FILE_SIZE:
                        raise make_publish_error(
                            status_code=400,
                            message=(
                                "资产集合包原始大小超过 512MB 上限"
                                if allow_multi_asset
                                else "技能集合包原始大小超过 512MB 上限"
                            ),
                            error="payload_too_large",
                            error_class="validation",
                        ) from None
                    hasher.update(chunk)
                    out.write(chunk)

            if hasher.hexdigest() != bundle.checksum:
                raise make_publish_error(
                    status_code=400,
                    message=(
                        "资产集合包 X-Checksum-SHA256 与实际上传内容不一致"
                        if allow_multi_asset
                        else "技能集合包 X-Checksum-SHA256 与实际上传内容不一致"
                    ),
                    error="checksum_mismatch",
                    error_class="validation",
                ) from None

            import_options = {}
            if allow_multi_asset:
                import_options.update(
                    single_entry_name_hint=bundle.file.filename,
                    is_system_token=True,
                    publisher_name_override=acting_user_id,
                    allow_multi_asset=True,
                )
            data = skill_import_from_bundle(
                bundle_path=tmp_path,
                user_id=acting_user_id or "",
                db=db,
                storage=storage,
                force=bundle.force,
                fail_fast=bundle.fail_fast,
                **import_options,
            )
            result = "success"
            if data.summary.failed > 0 and data.summary.ok > 0:
                result = "partial_failure"
            elif data.summary.failed > 0 and data.summary.ok == 0:
                result = "failure"
            elif data.summary.skipped > 0 and data.summary.ok == 0 and data.summary.failed == 0:
                result = "skipped"
            _log_operation_completed(
                "skill import",
                result=result,
                total=data.summary.total,
                ok_count=data.summary.ok,
                failed_count=data.summary.failed,
                skipped_count=data.summary.skipped,
                force=bundle.force,
                fail_fast=bundle.fail_fast,
            )

            failed_entries = [
                {
                    "entry": item.entry,
                    "plugin_id": item.plugin_id,
                    "name": item.name,
                    "version": item.version,
                    "error": item.error,
                    "message": item.message,
                }
                for item in data.results
                if item.status == "error"
            ]
            skipped_entries = [
                {
                    "entry": item.entry,
                    "plugin_id": item.plugin_id,
                    "name": item.name,
                    "version": item.version,
                    "message": item.message,
                }
                for item in data.results
                if item.status == "skipped"
            ]
            _audit_result = resolve_batch_audit_result(
                ok_count=data.summary.ok,
                failed_count=data.summary.failed,
                skipped_count=data.summary.skipped,
            )
            audit_log(
                event_type="SKILL_MANAGE",
                action="IMPORT",
                result=_audit_result,
                operator_id=acting_user_id or "",
                operator_name=settings.system_admin_user,
                resource_type="skill_bundle",
                detail=(
                    f"批量导入{'资产' if allow_multi_asset else ' Skill '}完成，"
                    f"成功 {data.summary.ok} 个，"
                    f"失败 {data.summary.failed} 个，跳过 {data.summary.skipped} 个，"
                    f"共 {data.summary.total} 个"
                ),
                ip_address=request.client.host if request.client else None,
                user_agent=request.headers.get("user-agent"),
                extra={
                    "force": bundle.force,
                    "fail_fast": bundle.fail_fast,
                    "total": data.summary.total,
                    "ok_count": data.summary.ok,
                    "failed_count": data.summary.failed,
                    "skipped_count": data.summary.skipped,
                    "failed_items": failed_entries[:50],
                    "skipped_items": skipped_entries[:50],
                    "skipped_items_truncated": len(skipped_entries) > 50,
                },
            )

            return ResponseModel(
                code=status.HTTP_200_OK,
                message=(
                    "Import assets finished"
                    if allow_multi_asset
                    else "Import skills finished"
                ),
                data=data,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log(
                "skill import",
                exc,
                force=bundle.force,
                fail_fast=bundle.fail_fast,
                filename=bundle.file.filename,
            )
        finally:
            if upload_tmp_name:
                try:
                    FsPath(upload_tmp_name).unlink(missing_ok=True)
                except OSError:
                    pass


@plugin_router.post(
    "/skill-import",
    response_model=ResponseModel[SkillImportResponse],
)
async def skill_import(
    request: Request,
    bundle: SkillImportBundle = Depends(build_skill_import_bundle),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    auth: Tuple[Optional[str], bool, Optional[str], str] = Depends(get_publish_auth),
):
    """批量导入 skill：仅 X-System-Token；须 X-Checksum-SHA256。"""
    return await _import_uploaded_bundle(
        request,
        bundle,
        db,
        storage,
        auth,
        allow_multi_asset=False,
    )


@plugin_router.post(
    "/asset-import",
    response_model=ResponseModel[AssetImportResponse],
)
async def asset_import(
    request: Request,
    bundle: SkillImportBundle = Depends(build_skill_import_bundle),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    auth: Tuple[Optional[str], bool, Optional[str], str] = Depends(get_publish_auth),
):
    """批量导入支持的市场资产：仅 X-System-Token；须 X-Checksum-SHA256。"""
    return await _import_uploaded_bundle(
        request,
        bundle,
        db,
        storage,
        auth,
        allow_multi_asset=True,
    )


@plugin_router.get(
    "/git-sources",
    response_model=ResponseModel[GitSourceListResponse],
)
def list_my_git_sources(
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
):
    """当前用户注册的 Git 仓库源列表。"""
    _ = set_user_id(auth.acting_user_id)
    recover_stale_git_sources_for_user(db, auth.acting_user_id)
    rows = GitSourceRepository(db).list_by_user(auth.acting_user_id)
    items = [GitSourceItem.model_validate(r) for r in rows]
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=GitSourceListResponse(items=items))


@plugin_router.post(
    "/git-sources",
    response_model=ResponseModel[GitSyncAcceptedResponse],
)
async def create_git_source_and_sync_route(
    body: GitSourceCreateRequest,
    deps: GitSourceSyncRouteDeps = Depends(get_git_source_sync_route_deps),
):
    auth = deps.auth
    await _enforce_git_source_sync_rate_limit(auth.acting_user_id)
    set_user_id(auth.acting_user_id)
    with operation_context(operation_type="git_source_sync"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        _log_operation_started("git source sync", source_name=body.name)
        src = create_git_source(
            db=deps.db,
            user_id=auth.acting_user_id,
            name=body.name,
            repo_url=body.repo_url,
            ref=body.ref,
            skills_subpath=body.skills_subpath,
        )
        bind_operation_resource(resource_type="git_source", resource_id=src.id)

        try:
            prepare_git_source_sync_start(deps.db, src)
            mark_git_source_syncing(deps.db, src)
            deps.background_tasks.add_task(
                _run_git_source_sync_background_safe,
                source_id=src.id,
                user_id=auth.acting_user_id,
                fail_fast=deps.fail_fast,
                parent_operation_id=get_operation_id(),
                git_action="create",
                operator_name=auth.acting_user_name,
                ip_address=deps.request.client.host if deps.request.client else None,
                user_agent=deps.request.headers.get("user-agent"),
            )
        except Exception:
            unregister_local_git_sync(src.id)
            raise

        _log_operation_accepted("git source sync", source_id=src.id)

        return ResponseModel(
            code=status.HTTP_200_OK,
            message="ok",
            data=GitSyncAcceptedResponse(source_id=src.id),
        )


@plugin_router.post(
    "/git-sources/{source_id}/sync",
    response_model=ResponseModel[GitSyncAcceptedResponse],
)
async def sync_git_source_route(
    source_id: str,
    deps: GitSourceSyncRouteDeps = Depends(get_git_source_sync_route_deps),
):
    auth = deps.auth
    await _enforce_git_source_sync_rate_limit(auth.acting_user_id)
    set_user_id(auth.acting_user_id)
    with operation_context(operation_type="git_source_sync"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        bind_operation_resource(resource_type="git_source", resource_id=source_id)
        _log_operation_started("git source sync", source_id=source_id)
        gs_repo = GitSourceRepository(deps.db)
        src = gs_repo.get_by_id(source_id)
        if src is None or src.created_by_user_id != auth.acting_user_id:
            raise _auth_error(
                status.HTTP_403_FORBIDDEN,
                "无权同步该 Git 源或资源不存在",
                error="forbidden",
            )
        try:
            prepare_git_source_sync_start(deps.db, src)
            mark_git_source_syncing(deps.db, src)
            deps.background_tasks.add_task(
                _run_git_source_sync_background_safe,
                source_id=src.id,
                user_id=auth.acting_user_id,
                fail_fast=deps.fail_fast,
                parent_operation_id=get_operation_id(),
                git_action="sync",
                operator_name=auth.acting_user_name,
                ip_address=deps.request.client.host if deps.request.client else None,
                user_agent=deps.request.headers.get("user-agent"),
            )
        except Exception:
            unregister_local_git_sync(src.id)
            raise

        _log_operation_accepted("git source sync", source_id=src.id)

        return ResponseModel(
            code=status.HTTP_200_OK,
            message="ok",
            data=GitSyncAcceptedResponse(source_id=src.id),
        )


@plugin_router.delete(
    "/git-sources/{source_id}",
    response_model=ResponseModel[dict],
)
def delete_git_source_route(
    request: Request,
    source_id: str,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
):
    set_user_id(auth.acting_user_id)
    src = GitSourceRepository(db).get_by_id(source_id)
    source_snapshot = None
    if src is not None and (src.created_by_user_id or "").strip() == auth.acting_user_id:
        source_snapshot = {
            "name": (getattr(src, "name", None) or "").strip() or None,
            "repo_url": (getattr(src, "repo_url", None) or "").strip() or None,
            "ref": (getattr(src, "ref", None) or "").strip() or None,
            "skills_subpath": (getattr(src, "skills_subpath", None) or "").strip() or None,
        }
    with operation_context(operation_type="delete_git_source"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        bind_operation_resource(resource_type="git_source", resource_id=source_id)
        try:
            data = delete_git_source_for_user(
                db=db,
                user_id=auth.acting_user_id,
                source_id=source_id,
                storage=storage,
                auth=auth,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log("delete git source", exc, source_id=source_id)
        _log_operation_completed(
            "delete git source",
            result="success",
            source_id=source_id,
            deleted_skill_count=data.get("deleted_skill_count"),
        )

    deleted_skill_count = int(data.get("deleted_skill_count") or 0)
    audit_log(
        event_type="SKILL_MANAGE",
        action="GIT_SOURCE_DELETE",
        operator_id=auth.acting_user_id,
        operator_name=auth.acting_user_name,
        resource_type="git_source",
        resource_id=source_id,
        detail=f"删除 Git 源注册（级联删除关联 Skill {deleted_skill_count} 个）",
        ip_address=request.client.host if request.client else None,
        user_agent=request.headers.get("user-agent"),
        extra={**(source_snapshot or {}), "deleted_skill_count": deleted_skill_count},
    )
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.get(
    "",
    response_model=ResponseModel[PluginListResponse],
)
def list_plugins(
    query: Annotated[PluginListQuery, Query()],
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    viewer: ViewerContext = Depends(resolve_viewer_context),
):
    data = list_plugins_service(query=query, db=db, storage=storage, viewer=viewer)
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


# 标签热度变化慢；按 (type, keyword, limit) 缓存 30s，挡住搜索框每键/跨用户的重复子串扫描。
# 无 Redis 时 cache_get 返回 None、cache_set 静默跳过，端点照常回源计算。
_TAG_OPTIONS_CACHE_TTL = 30


@plugin_router.get(
    "/tags",
    response_model=ResponseModel[List[TagOption]],
)
def list_plugin_tags(
    db: Session = Depends(get_db),
    plugin_type: Optional[str] = Query(None, description="限定插件类型（如 skill / swarmskill）"),
    limit: int = Query(20, ge=1, le=100, description="返回的标签数量上限"),
    keyword: Optional[str] = Query(None, description="标签子串搜索；提供时按子串匹配返回热门度前 N，跳过运营置顶"),
):
    """市场搜索框下方的标签筛选选项：按使用次数自动推荐热门标签。

    运营可通过 MARKET_FEATURED_TAGS 配置优先展示的标签（逗号分隔），
    配置中的标签按配置顺序排前，其余按使用次数降序补齐。
    数据库中无可见资产使用的标签（count=0）不展示，避免点击后空结果。

    keyword 非空时进入子串搜索模式：在全量标签上 ilike 匹配，按使用次数降序
    返回前 limit 个，跳过运营置顶--用于覆盖长尾标签（低 count 但名字匹配）。
    """
    repo = MarketAssetRepository(db)
    pt = (plugin_type or "").strip() or None
    # keyword 在直接调用（单测未走 FastAPI 解析）时默认是 Query 哨兵（truthy），须按 str 判定。
    kw = (keyword if isinstance(keyword, str) else "").strip()

    # 命中缓存直接返回；手动构造 dict 序列化，绕开 pydantic v1/v2 的 dump API 差异。
    cache_key = f"plugins:tags:v1:{pt or '-'}:{kw or '-'}:{limit}"
    hit = cache_get(cache_key)
    if hit is not None:
        try:
            return ResponseModel(
                code=status.HTTP_200_OK,
                message="ok",
                data=[TagOption(tag=x["tag"], count=x["count"]) for x in json.loads(hit)],
            )
        except Exception:
            pass  # 缓存值损坏（反序列化失败）-> 回退重新计算，不阻断请求

    if kw:
        rows = repo.list_tag_options(plugin_type=pt, keyword=kw, limit=limit)
        data = [TagOption(tag=t, count=c) for t, c in rows]
    else:
        count_map = dict(repo.list_tag_options(plugin_type=pt, limit=1000))
        featured: List[str] = []
        raw = getattr(settings, "market_featured_tags", "") or ""
        for t in raw.split(","):
            # 与发布校验侧同口径归一化：count_map 键来自 DB（已 NFKC + casefold），
            # 配置值不归一化会因大小写/全半角不一致而字典查找失败，置顶标签被静默跳过。
            t = unicodedata.normalize("NFKC", t.strip()).casefold()
            if t and t not in featured:
                featured.append(t)
        ordered: List[TagOption] = [
            TagOption(tag=tag_name, count=count_map[tag_name])
            for tag_name in featured
            if tag_name in count_map
        ]
        ordered_names = {opt.tag for opt in ordered}
        for tag, cnt in sorted(count_map.items(), key=lambda kv: (-kv[1], kv[0])):
            if len(ordered) >= limit:
                break
            if tag not in ordered_names:
                ordered.append(TagOption(tag=tag, count=cnt))
                ordered_names.add(tag)
        data = ordered[:limit]

    cache_set(cache_key, json.dumps([{"tag": opt.tag, "count": opt.count} for opt in data]), _TAG_OPTIONS_CACHE_TTL)
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


# 分类计数变化慢，缓存 30s 挡住首页侧栏的计数扇出
_CATEGORY_TOTALS_CACHE_TTL = 30


@plugin_router.get(
    "/category-totals",
    response_model=ResponseModel[Dict[str, CategoryTotalsData]],
)
def get_category_totals(db: Session = Depends(get_db)):
    """侧栏分类计数聚合：一次返回所有市场 tab 类型的分类计数，口径与列表 total 一致。"""
    cache_key = "plugins:category-totals:v2"
    hit = cache_get(cache_key)
    if hit is not None:
        try:
            payload = json.loads(hit)
            return ResponseModel(
                code=status.HTTP_200_OK,
                message="ok",
                data={t: CategoryTotalsData(totals=v["totals"], all=v["all"]) for t, v in payload.items()},
            )
        except Exception:
            pass  # 缓存值损坏（反序列化失败）-> 回源重算，不阻断请求

    by_type = MarketAssetRepository(db).category_totals_by_type()
    data = {t: CategoryTotalsData(totals=totals, all=total_all) for t, (totals, total_all) in by_type.items()}
    cache_set(
        cache_key,
        json.dumps({t: {"totals": d.totals, "all": d.all} for t, d in data.items()}),
        _CATEGORY_TOTALS_CACHE_TTL,
    )
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.get(
    "/audit/skill-moderation",
    response_model=ResponseModel[SkillModerationAuditListResponse],
)
def list_my_skill_moderation_audits(
    db: Session = Depends(get_db),
    auth: AuthContext = Depends(require_auth),
    page: int = Query(1, ge=1, description="页码，从 1 开始"),
    page_size: int = Query(20, ge=1, le=200, description="每页条数"),
):
    """审核管理员：本人作为操作者产生的 Skill 审核审计记录，按时间倒序。"""
    data = list_my_skill_moderation_audits_service(
        auth=auth,
        db=db,
        page=page,
        page_size=page_size,
    )
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@artifact_router.get(
    "/{id}",
    response_model=ResponseModel[PluginDownloadData],
)
def get_artifact_download(
    request: Request,
    artifact_id: str = Path(..., alias="id"),
    version: Optional[str] = Query(
        None,
        description="版本号（如 1.0.0）；不指定则返回最新已通过审核的对外版本",
    ),
    is_cli_download: bool = Query(False, description="是否 CLI 下载；CLI=true 下载原始 zip，其他下载 raw.zip"),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    viewer: ViewerContext = Depends(resolve_viewer_context),
):
    result = _prepare_artifact_download(
        request=request,
        artifact_id=artifact_id,
        version=version,
        is_cli_download=is_cli_download,
        db=db,
        storage=storage,
        viewer=viewer,
    )
    return ResponseModel(
        code=status.HTTP_200_OK,
        message="ok",
        data=result,
    )


def _prepare_artifact_download(
    *,
    request: Request,
    artifact_id: str,
    version: str | None,
    is_cli_download: bool,
    db: Session,
    storage: S3StorageClient,
    viewer: ViewerContext,
    direct_link: bool = False,
) -> PluginDownloadData:
    fetch_user_id: Optional[str] = get_user_id_from_context()
    operation = "skill download redirect" if direct_link else "artifact download"
    operation_type = "download_skill_redirect" if direct_link else "download_artifact"
    audit_action = "直链下载" if direct_link else "下载"

    # 计量去重闸门：同一来源（登录按 user_id，匿名按 IP+UA）同一天同一资产只计一次量，
    # 防脚本/API 刷量虚增 install_count 与火爆值；重复下载照常服务，只是不重复计数。
    # 火爆值 recent_dl 即近 7 天 fetch 记录数，闸门挡在写入前，口径自动成为「不同来源数」。
    # Redis 不可用时 cache_set_nx fail-open 返回 True，照常计数（可用性优先）。
    # 注意必须用 get_user_id_or_none()：get_user_id() 对匿名返回 "anonymous" 哨兵，
    # 若当成登录态，所有匿名访客会共享同一指纹，同资产同天只计 1 次（严重少计）。
    counted_user_id = get_user_id_or_none()
    # 匿名指纹的 IP 与限流同源（client_ip_from_scope + rate_limit_trust_forwarded）：
    # nginx 前置时 peer 是代理 IP，直接用会把所有匿名访客的指纹坍缩成 UA 去重，失去 IP 维度。
    _ip = client_ip_from_scope(request.scope, trust_forwarded=settings.rate_limit_trust_forwarded)
    _ua = request.headers.get("user-agent", "")
    if counted_user_id:
        source_fp = f"u:{counted_user_id}"
    else:
        source_fp = "ip:" + hashlib.sha256(f"{_ip}|{_ua}".encode()).hexdigest()[:16]
    utc_today = datetime.now(timezone.utc).strftime("%Y%m%d")
    gate_key = f"dlcnt:{artifact_id}:{source_fp}:{utc_today}"
    counted_today = cache_set_nx(gate_key, 86400 * 8)

    with operation_context(operation_type=operation_type):
        bind_operation_actor(actor_id=fetch_user_id, actor_type="viewer")
        bind_operation_resource(resource_type="artifact", resource_id=artifact_id, resource_version=version)
        try:
            result = get_download_info(
                asset_id=artifact_id,
                version=version,
                db=db,
                storage=storage,
                fetch_user_id=fetch_user_id,
                viewer=viewer,
                is_cli_download=is_cli_download,
                counted=counted_today,
            )
        except (PublishError, HTTPException) as exc:
            # 下载失败（404/403 等）时释放闸门：失败的首日下载不该消耗该来源当天的计量名额。
            # 仅在本次请求确实占用闸门时释放——counted_today=False 说明名额是更早的成功请求占的，不能动。
            if counted_today:
                cache_delete(gate_key)
            _raise_with_operation_failure_log(
                operation,
                exc,
                asset_id=artifact_id,
                version=version,
                is_cli_download=is_cli_download,
            )
        download_resource_type = _asset_audit_resource_type(result.plugin_type)
        bind_operation_resource(
            resource_type=download_resource_type,
            resource_id=artifact_id,
            resource_version=result.version,
        )
        _log_operation_completed(
            operation,
            result="success",
            asset_id=artifact_id,
            version=result.version,
            is_cli_download=is_cli_download,
        )

    # 审计：下载是系统对外提供数据出口，需长期保留下载记录。
    # resource_type 依资产实际 plugin_type 记录；五类 Agent 资产保留精确 type。
    # 团队技能下载会被统计成 skill，会污染 resource_type 维度下的“使用量”展示。
    # 失败下载（404/403 等）当前由 GET 路径外，不在 audit_failed 覆盖范围内，暂不补录失败；
    # 若未来需要追踪未授权访问尝试，可在上方 except 分支前补一条 FAILED 审计。
    try:
        audit_log(
            event_type=EventType.SKILL_USE,
            action=Action.DOWNLOAD,
            operator_id=fetch_user_id or "anonymous",
            operator_name=get_user_name(),
            resource_type=download_resource_type,
            resource_id=result.asset_id,
            resource_version=result.version,
            result=Result.SUCCESS,
            detail=f"{audit_action} {result.name} v{result.version}",
            ip_address=request.client.host if request.client else None,
            user_agent=request.headers.get("user-agent"),
            extra={
                "asset_type": result.asset_type,
                "plugin_type": result.plugin_type,
                "skill_name": result.name,
                "skill_display_name": result.display_name,
                "file_size": int(result.file_size),
                "checksum_sha256": result.checksum_sha256,
                "is_cli_download": bool(is_cli_download),
                **({"download_mode": "302_redirect"} if direct_link else {}),
            },
        )
    except Exception as exc:  # noqa: BLE001
        logger.warning(
            "audit_log DOWNLOAD suppressed exception",
            error_message=str(exc),
            exc_info=True,
        )

    return result


@plugin_router.get(
    path="/{id}/download",
    response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND,
    summary="Direct skill package download (302 redirect to S3)",
    description="Get an S3 presigned URL by skill asset_id and return a 302 Found redirect",
)
async def download_skill_redirect(
    request: Request,
    artifact_id: str = Path(..., alias="id", description="Skill asset_id (e.g. skill-xxx)"),
    version: Optional[str] = Query(
        default=None,
        description="Version (e.g. 1.0.0); defaults to the latest approved public version when omitted",
    ),
    is_cli_download: bool = Query(
        default=False,
        description="CLI download: true downloads the original zip; false downloads raw.zip",
    ),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    viewer: ViewerContext = Depends(resolve_viewer_context),
) -> RedirectResponse:
    result = _prepare_artifact_download(
        request=request,
        artifact_id=artifact_id,
        version=version,
        is_cli_download=is_cli_download,
        db=db,
        storage=storage,
        viewer=viewer,
    )
    return _download_redirect_response(result)


def _download_redirect_response(
    result: PluginDownloadData, *, no_store: bool = False,
) -> RedirectResponse:
    filename = f"{result.name}_{result.version}.zip"
    headers = {
        "Content-Disposition": f'attachment; filename="{filename}"',
        "X-Skill-Name": result.name,
        "X-Skill-Version": result.version,
        "X-Checksum-Sha256": result.checksum_sha256,
    }
    if no_store:
        headers["Cache-Control"] = "no-store"
    return RedirectResponse(
        url=result.download_url,
        status_code=status.HTTP_302_FOUND,
        headers=headers,
    )


def _do_download_skill_redirect(
    request: Request,
    artifact_id: str,
    version: str | None,
    is_cli_download: bool,
    deps: _ServiceDeps,
) -> RedirectResponse:
    asset_repo = MarketAssetRepository(deps.db)
    asset = asset_repo.get_by_asset_id(artifact_id)
    if asset is None:
        candidates = (
            asset_repo.filter_by(name=artifact_id)
            .filter(MarketAssetDB.status != "OFFLINE")
            .order_by(MarketAssetDB.install_count.desc(), MarketAssetDB.create_time.desc())
        )
        asset = next((item for item in candidates if deps.viewer.can_download_skill_asset(item, deps.db)), None)
    result = _prepare_artifact_download(
        request=request,
        artifact_id=asset.asset_id if asset is not None else artifact_id,
        version=(version or "").strip() or None,
        is_cli_download=is_cli_download,
        db=deps.db,
        storage=deps.storage,
        viewer=deps.viewer,
        direct_link=True,
    )
    return _download_redirect_response(result, no_store=True)


@skill_router.get(
    "/{id}/versions/{version}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="技能包指定版本直链下载",
)
@skill_router.get(
    "/{id}/{version}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="技能包指定版本直链下载（简写路径）",
)
@artifact_router.get(
    "/{id}/versions/{version}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="资产包指定版本直链下载",
)
@artifact_router.get(
    "/{id}/{version}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="资产包指定版本直链下载（简写路径）",
)
def download_skill_version_redirect(
    request: Request,
    artifact_id: str = Path(..., alias="id", description="资产 ID 或资产名称"),
    version: str = Path(..., description="版本号（如 1.0.0）"),
    is_cli_download: bool = Query(False, description="CLI 下载使用原始 ZIP，默认下载 raw.zip"),
    deps: _ServiceDeps = Depends(_get_service_deps),
) -> RedirectResponse:
    """按资产 ID 或名称下载指定版本，通过 302 跳转到 S3 预签名链接。"""
    return _do_download_skill_redirect(request, artifact_id, version, is_cli_download, deps)


@skill_router.get(
    "/{id}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="技能包直链下载",
)
@artifact_router.get(
    "/{id}/download", response_class=RedirectResponse,
    status_code=status.HTTP_302_FOUND, summary="资产包直链下载",
)
def download_skill_direct_link(
    request: Request,
    artifact_id: str = Path(..., alias="id", description="资产 ID 或资产名称"),
    version: str | None = Query(None, description="版本号，默认使用最新可下载版本"),
    is_cli_download: bool = Query(False, description="CLI 下载使用原始 ZIP，默认下载 raw.zip"),
    deps: _ServiceDeps = Depends(_get_service_deps),
) -> RedirectResponse:
    """按资产 ID 或名称下载指定版本或最新可下载版本，通过 302 跳转到 S3 预签名链接。"""
    return _do_download_skill_redirect(request, artifact_id, version, is_cli_download, deps)


@plugin_router.get(
    "/{asset_id}/versions/{version}/files",
    response_model=ResponseModel[VersionFilesData],
)
def list_version_files(
    asset_id: str,
    version: str,
    with_content: Optional[str] = Query(None, description="同时返回该文件的文本内容"),
    deps: _ServiceDeps = Depends(_get_service_deps),
):
    """返回版本 zip 包内文件列表；传 with_content=<path> 可在同一请求内附带指定文件内容。"""
    data = get_version_file_list_service(
        asset_id=asset_id,
        version=version,
        db=deps.db,
        storage=deps.storage,
        viewer=deps.viewer,
        with_content=with_content,
    )
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.get(
    "/{asset_id}/versions/{version}",
    response_model=ResponseModel[PluginVersionDetail],
)
def get_plugin_version_detail(
    asset_id: str,
    version: str,
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
    viewer: ViewerContext = Depends(resolve_viewer_context),
):
    data = get_plugin_version_detail_service(
        asset_id=asset_id,
        version=version,
        db=db,
        storage=storage,
        viewer=viewer,
    )
    return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.post(
    "/{asset_id}/moderation",
    response_model=ResponseModel[SkillModerationResult],
)
def moderate_skill(
    asset_id: str,
    body: SkillModerationRequest,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
):
    with operation_context(operation_type="skill_moderation"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        bind_operation_resource(resource_type="skill", resource_id=asset_id, resource_version=body.version)
        _log_operation_started("skill moderation", asset_id=asset_id, action=body.action)
        try:
            data = moderate_skill_asset_service(
                asset_id=asset_id,
                action=body.action,
                reason=body.reason,
                version=body.version,
                auth=auth,
                db=db,
                storage=storage,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log(
                "skill moderation",
                exc,
                asset_id=asset_id,
                action=body.action,
                version=body.version,
            )
        bind_operation_resource(resource_type="skill", resource_id=asset_id, resource_version=data.version)
        _log_operation_completed(
            "skill moderation",
            result="success",
            asset_id=asset_id,
            action=body.action,
            version=data.version,
            publish_result=data.publish_result,
        )
        return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.post(
    "/moderation/batch",
    response_model=ResponseModel[SkillModerationBatchData],
)
def moderate_skills_batch(
    body: SkillModerationBatchRequest,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage=Depends(get_storage_client),
):
    """审核管理员批量通过/驳回待审版本（登录态，区别于系统令牌的批量删除）。

    逐条独立成功或失败：部分失败不报 HTTP 错，summary+results 逐条自描述
    （与 admin_batch_delete_assets 同口径）；每条成功审核由单删服务内
    留 EVENT_SKILL_MODERATION 审计，本层只补一条批量汇总审计。
    """
    with operation_context(operation_type="skill_moderation_batch"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        _log_operation_started(
            "skill moderation batch",
            action=body.action,
            item_count=len(body.items),
        )
        try:
            data = moderate_skill_assets_batch_service(
                action=body.action,
                reason=body.reason,
                items=body.items,
                auth=auth,
                db=db,
                storage=storage,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log(
                "skill moderation batch",
                exc,
                action=body.action,
                item_count=len(body.items),
            )
        op_result = (
            "success"
            if data.summary.failed == 0
            else "partial_failure"
            if data.summary.ok > 0
            else "failure"
        )
        _log_operation_completed(
            "skill moderation batch",
            result=op_result,
            total=data.summary.total,
            ok_count=data.summary.ok,
            failed_count=data.summary.failed,
        )
        # 批量汇总审计（部分失败=PARTIAL_FAILED，与批量删除/导入口径对齐）
        audit_result = resolve_batch_audit_result(
            ok_count=data.summary.ok, failed_count=data.summary.failed
        )
        action_cn = "批量通过" if body.action == "approve" else "批量驳回"
        summary_detail = (
            f"{action_cn}待审版本完成，成功 {data.summary.ok} 个，"
            f"失败 {data.summary.failed} 个，共 {data.summary.total} 个"
        )
        if body.action == "reject" and (body.reason or "").strip():
            summary_detail = f"{summary_detail}；原因：{body.reason.strip()}"
        reject_reason = (
            body.reason.strip()
            if body.action == "reject" and (body.reason or "").strip()
            else None
        )
        audit_log(
            event_type=EventType.SKILL_MANAGE,
            action=Action.APPROVE if body.action == "approve" else Action.REJECT,
            result=audit_result,
            operator_id=auth.acting_user_id,
            operator_name=auth.acting_user_name,
            resource_type=ResourceType.SKILL,
            detail=summary_detail,
            ip_address=auth.ip_address,
            user_agent=auth.user_agent,
            extra={
                "batch": True,
                "total": data.summary.total,
                "ok_count": data.summary.ok,
                "failed_count": data.summary.failed,
                **({"reject_reason": reject_reason} if reject_reason else {}),
            },
        )
        return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.post(
    "/batch-delete",
    response_model=ResponseModel[AdminBatchDeleteData],
)
def admin_batch_delete_assets(
    body: AdminBatchDeleteRequest,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage: Any = Depends(get_storage_client),
):
    """系统管理员批量删除资产（整资产含全部版本）。

    单条失败不回滚已删、不报 HTTP 错，逐条结果自描述（部分失败属正常
    结果，与批量导入同口径）；每条成功删除单独留痕 + 一条批量汇总审计。
    """
    total_requested = len(body.asset_ids)
    with operation_context(operation_type="admin_batch_delete_assets"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        _log_operation_started("admin batch delete assets", total=total_requested)
        try:
            data = admin_batch_delete_assets_service(
                auth=auth,
                db=db,
                storage=storage,
                asset_ids=body.asset_ids,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log(
                "admin batch delete assets", exc, total=total_requested
            )

        op_result = (
            "success"
            if data.summary.failed == 0
            else "partial_failure"
            if data.summary.ok > 0
            else "failure"
        )
        _log_operation_completed(
            "admin batch delete assets",
            result=op_result,
            total=data.summary.total,
            ok_count=data.summary.ok,
            failed_count=data.summary.failed,
        )

        # 批量汇总审计（部分失败=PARTIAL_FAILED，与批量导入/git 同步口径对齐）
        audit_result = resolve_batch_audit_result(
            ok_count=data.summary.ok, failed_count=data.summary.failed
        )
        summary_detail = (
            f"批量删除资产完成，成功 {data.summary.ok} 个，"
            f"失败 {data.summary.failed} 个，共 {data.summary.total} 个"
        )
        if body.reason:
            summary_detail = f"{summary_detail}；原因：{body.reason}"
        audit_log(
            event_type=EventType.SKILL_MANAGE,
            action=Action.DELETE,
            result=audit_result,
            operator_id=auth.acting_user_id,
            operator_name=auth.acting_user_name,
            resource_type=ResourceType.SKILL,
            detail=summary_detail,
            ip_address=auth.ip_address,
            user_agent=auth.user_agent,
            extra={
                "batch": True,
                "total": data.summary.total,
                "ok_count": data.summary.ok,
                "failed_count": data.summary.failed,
                **({"reason": body.reason} if body.reason else {}),
            },
        )
        # 每条成功删除单独留痕（resource_type 口径与单删一致）
        for item in data.results:
            if item.status != "deleted":
                continue
            is_skill_like = is_skill_like_plugin_type(item.plugin_type)
            agent_asset_type = item.asset_type
            resource_type = (
                ResourceType.SKILL
                if is_skill_like
                else _asset_audit_resource_type(agent_asset_type)
                if agent_asset_type
                else ResourceType.PLUGIN
            )
            item_detail = f"批量删除{resource_type} {item.asset_id} 全部版本"
            if body.reason:
                item_detail = f"{item_detail}；原因：{body.reason}"
            audit_log(
                event_type=(
                    EventType.SKILL_MANAGE if is_skill_like else EventType.PLUGIN_MANAGE
                ),
                action=Action.DELETE,
                operator_id=auth.acting_user_id,
                operator_name=auth.acting_user_name,
                resource_type=resource_type,
                resource_id=item.asset_id,
                resource_version="all",
                detail=item_detail,
                ip_address=auth.ip_address,
                user_agent=auth.user_agent,
                extra={
                    "batch": True,
                    "skill_name": item.name or None,
                    **(
                        {"asset_type": agent_asset_type, "plugin_type": item.plugin_type}
                        if agent_asset_type
                        else {}
                    ),
                },
            )
        return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.delete(
    "/{asset_id}/versions/{version}",
    response_model=ResponseModel[AssetVersionDeleteData | PluginVersionDeleteData],
)
def delete_plugin_version(
    asset_id: str,
    version: str,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage: Any = Depends(get_storage_client),
):
    with operation_context(operation_type="delete_asset_version"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        bind_operation_resource(resource_type="asset", resource_id=asset_id, resource_version=version)
        try:
            data = delete_plugin_version_service(
                asset_id=asset_id,
                version=version,
                auth=auth,
                db=db,
                storage=storage,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log("delete asset version", exc, asset_id=asset_id, version=version)

        is_skill_like = is_skill_like_plugin_type(data.plugin_type)
        agent_asset_type = (
            data.asset_type if isinstance(data, AssetVersionDeleteData) else None
        )
        resource_type = (
            "skill"
            if is_skill_like
            else _asset_audit_resource_type(agent_asset_type)
            if agent_asset_type
            else "plugin"
        )
        bind_operation_resource(resource_type=resource_type, resource_id=asset_id, resource_version=version)
        _log_operation_completed(
            "delete asset version",
            result="success",
            asset_id=asset_id,
            version=version,
            deleted_all=version.lower() == "all",
        )

        event_type = "SKILL_MANAGE" if is_skill_like else "PLUGIN_MANAGE"
        audit_log(
            event_type=event_type,
            action="DELETE",
            operator_id=auth.acting_user_id,
            operator_name=auth.acting_user_name,
            resource_type=resource_type,
            resource_id=asset_id,
            resource_version=version,
            detail=f"删除{resource_type} {asset_id} 版本 {version}",
            ip_address=auth.ip_address,
            user_agent=auth.user_agent,
            extra={
                "deleted_all": version.lower() == "all",
                "skill_name": data.skill_name or None,
                "skill_display_name": data.skill_display_name or None,
                **(
                    {"asset_type": agent_asset_type, "plugin_type": data.plugin_type}
                    if agent_asset_type
                    else {}
                ),
            },
        )

        return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


@plugin_router.post(
    "/versions/batch-delete",
    response_model=ResponseModel[PendingVersionBatchDeleteData],
)
def delete_plugin_versions_batch(
    body: PendingVersionBatchDeleteRequest,
    auth: AuthContext = Depends(require_auth),
    db: Session = Depends(get_db),
    storage: Any = Depends(get_storage_client),
):
    """审核管理员批量删除待审/审查中版本（登录态，非系统令牌整资产批量删除）。

    仅允许删除待审或审查中的版本（单删服务内校验），最后一个版本被删时整资产
    删除并清理存储。单条失败不中断、不回滚已删：部分失败不报 HTTP 错，
    summary+results 逐条自描述；每条成功删除单独留痕 + 一条批量汇总审计
    （与 admin_batch_delete_assets 同口径）。
    """
    with operation_context(operation_type="delete_pending_versions_batch"):
        bind_operation_actor(
            actor_id=auth.acting_user_id,
            actor_name=auth.acting_user_name,
            actor_type="user",
        )
        total_requested = len(body.items)
        _log_operation_started("batch delete pending versions", total=total_requested)
        try:
            data = delete_pending_versions_batch_service(
                items=body.items,
                auth=auth,
                db=db,
                storage=storage,
            )
        except (PublishError, HTTPException) as exc:
            _raise_with_operation_failure_log(
                "batch delete pending versions", exc, total=total_requested
            )

        op_result = (
            "success"
            if data.summary.failed == 0
            else "partial_failure"
            if data.summary.ok > 0
            else "failure"
        )
        _log_operation_completed(
            "batch delete pending versions",
            result=op_result,
            total=data.summary.total,
            ok_count=data.summary.ok,
            failed_count=data.summary.failed,
        )

        # 批量汇总审计（部分失败=PARTIAL_FAILED，与批量删除资产/导入口径对齐）
        audit_result = resolve_batch_audit_result(
            ok_count=data.summary.ok, failed_count=data.summary.failed
        )
        audit_log(
            event_type=EventType.SKILL_MANAGE,
            action=Action.DELETE,
            result=audit_result,
            operator_id=auth.acting_user_id,
            operator_name=auth.acting_user_name,
            resource_type=ResourceType.SKILL,
            detail=(
                f"批量删除待审版本完成，成功 {data.summary.ok} 个，"
                f"失败 {data.summary.failed} 个，共 {data.summary.total} 个"
            ),
            ip_address=auth.ip_address,
            user_agent=auth.user_agent,
            extra={
                "batch": True,
                "total": data.summary.total,
                "ok_count": data.summary.ok,
                "failed_count": data.summary.failed,
            },
        )
        # 每条成功删除单独留痕（resource_type 口径与单删一致）
        for item in data.results:
            if item.status != "deleted":
                continue
            is_skill_like = is_skill_like_plugin_type(item.plugin_type)
            agent_asset_type = item.asset_type
            resource_type = (
                ResourceType.SKILL
                if is_skill_like
                else _asset_audit_resource_type(agent_asset_type)
                if agent_asset_type
                else ResourceType.PLUGIN
            )
            item_detail = f"批量删除待审版本 {item.asset_id} v{item.version}"
            audit_log(
                event_type=(
                    EventType.SKILL_MANAGE if is_skill_like else EventType.PLUGIN_MANAGE
                ),
                action=Action.DELETE,
                operator_id=auth.acting_user_id,
                operator_name=auth.acting_user_name,
                resource_type=resource_type,
                resource_id=item.asset_id,
                resource_version=item.version,
                detail=item_detail,
                ip_address=auth.ip_address,
                user_agent=auth.user_agent,
                extra={
                    "batch": True,
                    "skill_name": item.name,
                },
            )
        return ResponseModel(code=status.HTTP_200_OK, message="ok", data=data)


router = APIRouter()
router.include_router(plugin_router)
router.include_router(artifact_router)
router.include_router(skill_router)
