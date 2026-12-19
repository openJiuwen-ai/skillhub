# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

from dataclasses import dataclass
from typing import Any, Dict, Literal, List, Optional

from fastapi import UploadFile
from pydantic import BaseModel, Field, field_validator, model_validator

from plugins_market.core.config import settings
from plugins_market.validation.constants import QUERY_TAGS_MAX_LEN


# system_admin 账号发布的资产，市场列表/详情序列化时打 publisher_official 标记位，
# 前端据此把发布者显示名渲染为 官方/Official（i18n key: plugins.publisher.official）。
# publisher_name 本身始终原样下发：官方与否由显式标记决定，避免与恰好叫
# official / 官方 的真实用户名冲突（防冒充）。审核列表与 clawhub 兼容接口（直读 DB 模型）不受影响。
# 判定依据是 publisher_id == system_admin_user（服务端写入、用户不可控），
# 而不是 publisher_name（展示名，git-import 等路径可为任意值，同名普通用户会被误标记）。
# 官方导入但保留品牌名的资产（如 publisher_id=system_admin、name=huawei）同样标记为官方：
# 发布者确实是官方渠道，品牌名照常展示，仅附带官方认证徽标。
def _is_official_publisher(publisher_id: Any) -> bool:
    return str(publisher_id or "").strip() == settings.system_admin_user


@dataclass
class PluginPublishForm:
    file: UploadFile
    checksum: str
    plugin_id: Optional[str]
    plugin_version: Optional[str]
    version_desc: Optional[str]
    force: bool
    visibility: Literal["public", "private"] = "public"
    asset_name: Optional[str] = None
    display_name: Optional[str] = None
    description: Optional[str] = None
    tags: Optional[List[str]] = None


class AssetCreate(BaseModel):
    """Parameters for creating a market asset."""

    asset_id: str
    name: str
    display_name: str
    asset_type: str = "plugin"
    short_desc: Optional[str] = None
    detail_desc: Optional[str] = None
    tags: Optional[List[str]] = None
    category_id: Optional[str] = None
    category_name: Optional[str] = None
    publisher_id: str = ""
    publisher_name: str = ""
    plugin_type: Optional[str] = None
    latest_version: Optional[str] = None


class AssetVersionCreate(BaseModel):
    """Parameters for creating an asset version."""

    version_id: str
    asset_id: str
    version: str
    changelog: Optional[str] = None
    status: str = "ACTIVE"
    file_path: Optional[str] = None
    artifact_sha256: Optional[str] = None


class PluginPublishResult(BaseModel):
    plugin_id: str
    # Generic alias for non-plugin asset families; kept alongside plugin_id for 1.x compatibility.
    asset_id: Optional[str] = None
    asset_type: str = "plugin"
    name: str
    display_name: Optional[str] = None
    version: str
    status: str
    published_at: str
    storage_url: str
    plugin_type: Optional[str] = None
    publish_result: Optional[str] = None
    visibility: Optional[str] = None
    # 幂等命中（同名同版本同内容，未新增版本）时为 True；默认 False 不影响既有调用方
    deduplicated: bool = False


@dataclass
class SkillImportBundle:
    """POST /plugins/skill-import 多部分请求：上传文件、校验和头、表单选项。"""

    file: UploadFile
    checksum: str
    force: bool
    fail_fast: bool


class SkillImportItemResult(BaseModel):
    """单条 skill 导入结果。"""

    entry: str
    # skipped：幂等命中（同名同版本同内容）或 version_conflict 非 force 场景
    status: Literal["ok", "error", "skipped"]
    plugin_id: Optional[str] = None
    name: Optional[str] = None
    version: Optional[str] = None
    error: Optional[str] = None
    message: Optional[str] = None


class SkillImportSummary(BaseModel):
    """汇总：``total`` 为集合包顶层 skill 目录数；``fail_fast`` 提前结束时 ``ok + failed`` 可能小于 ``total``。"""

    total: int = Field(..., description="集合包内顶层 skill 目录总数")
    ok: int = Field(..., description="成功导入条数")
    failed: int = Field(..., description="失败条数（仅含已尝试并记入 results 的条目）")
    skipped: int = Field(
        0,
        description="跳过条数（幂等重复导入、version_conflict 非 force 等；不计入 ok）",
    )


class SkillImportResponse(BaseModel):
    summary: SkillImportSummary
    results: list[SkillImportItemResult]


class AssetImportItemResult(SkillImportItemResult):
    """单条多资产导入结果。"""

    asset_id: Optional[str] = None
    asset_type: Optional[str] = None
    plugin_type: Optional[str] = None


class AssetImportSummary(BaseModel):
    """多资产导入汇总。"""

    total: int = Field(..., description="集合包内资产条目总数")
    ok: int = Field(..., description="成功导入条数")
    failed: int = Field(..., description="失败条数（仅含已尝试并记入 results 的条目）")
    skipped: int = Field(
        0,
        description="跳过条数（幂等重复导入、version_conflict 非 force 等；不计入 ok）",
    )


class AssetImportResponse(BaseModel):
    summary: AssetImportSummary
    results: list[AssetImportItemResult]


# ----- GET /api/v1/plugins/{asset_id}/versions/{version}/files -----


class VersionFileEntry(BaseModel):
    path: str
    size: int


class VersionFilesData(BaseModel):
    """文件列表，可选附带某个文件的文本内容。"""

    files: list[VersionFileEntry]
    content: Optional[str] = Field(None, description="with_content 文件的文本内容；二进制或未请求时为 null")
    content_path: Optional[str] = Field(None, description="实际返回内容的文件路径")


# ----- DELETE /api/v1/plugins/{asset_id}/versions/{version} -----


class PluginVersionDeleteData(BaseModel):
    """Legacy delete response used by Skill and regular plugin assets."""

    asset_id: str
    version: str
    plugin_type: Optional[str] = None
    # 删除前抓拍的名称，主要给审计日志埋点用（asset 删除后 JOIN 拿不到）
    skill_name: Optional[str] = None
    skill_display_name: Optional[str] = None


class AssetVersionDeleteData(PluginVersionDeleteData):
    """Delete response for wrapped agent assets and apps, retaining their exact asset type."""

    asset_type: Literal[
        "agent-plugin",
        "agent-template",
        "agent-group",
        "agent-mcp",
        "system-plugin",
        "app",
    ]


class PluginTemplatePresignData(BaseModel):
    """GET /plugins/publish-template 返回的预签名下载信息。"""

    download_url: str
    expires_in: int
    filename: str


class AgentPackageCapabilityItem(BaseModel):
    kind: str
    id: str
    name: str
    description: Optional[str] = None


class AgentPackageEvent(BaseModel):
    name: str
    description: str = ""


class AgentPackageProfile(BaseModel):
    package_type: Optional[str] = None
    domain: Optional[str] = None
    details: Optional[str] = None
    events: List[AgentPackageEvent] = Field(default_factory=list)
    category: Optional[str] = None
    source: Optional[str] = None
    integration_type: Optional[str] = Field(
        None, description="agent-mcp manifest.integration.type"
    )
    credentials_type: Optional[str] = Field(
        None, description="agent-mcp manifest.credentials.type"
    )
    default_init_input: Optional[str] = None
    quick_inputs: List[str] = Field(default_factory=list)
    persona_markdown: Optional[str] = None
    capabilities: List[AgentPackageCapabilityItem] = Field(default_factory=list)
    manifest_tags: List[str] = Field(default_factory=list)


class PluginVersionDetail(BaseModel):
    asset_id: str
    version: str
    asset_type: str
    plugin_type: Optional[str] = None
    moderation_status: Optional[str] = Field(
        None,
        description="Skill 审核状态：PENDING | APPROVED | REJECTED；非 skill 多为 APPROVED",
    )
    moderation_reject_reason: Optional[str] = Field(None, description="审核不通过原因")
    version_moderation_status: Optional[str] = Field(
        None, description="当前版本的审核状态；Skill：PENDING | APPROVED | REJECTED"
    )
    version_moderation_reject_reason: Optional[str] = Field(None, description="当前版本审核驳回原因")
    name: str
    display_name: str
    short_desc: Optional[str] = None
    detail_desc: Optional[str] = None
    publisher_id: str
    publisher_name: str
    publisher_official: bool = Field(False, description="发布者是否为官方（system_admin）；由后端标记，前端据此渲染 官方/Official")

    @model_validator(mode="after")
    def _mark_official_publisher(self) -> "PluginVersionDetail":
        self.publisher_official = _is_official_publisher(self.publisher_id)
        return self

    tags: Optional[List[str]] = None
    category_id: Optional[str] = None
    category_name: Optional[str] = None
    certification: Optional[str] = None
    changelog: Optional[str] = None
    file_path: Optional[str] = None
    icon_uri: Optional[str] = None
    preview_url: Optional[str] = Field(
        None, description="版本预览图预签名链接（包内 assets/preview.png）"
    )
    publish_result: Optional[str] = None
    publish_failed_reason: Optional[str] = None
    review_status: Optional[str] = None
    review_failed_reason: Optional[str] = None
    review_summary: Optional[dict[str, Any]] = None
    review_sections: Optional[list[dict[str, Any]]] = None
    review_mode: Optional[str] = None
    review_engine: Optional[str] = None
    model_name: Optional[str] = None
    trace_id: Optional[str] = None
    install_count: int = Field(
        0,
        description="与列表一致：资产累计下载次数（artifact 预签名下载成功时递增）",
    )
    view_count: int = Field(
        0,
        description="与列表一致：资产累计浏览次数（GET 版本详情成功返回前递增）",
    )
    update_time: Optional[int] = Field(
        None,
        description=(
            "详情页更新时间（毫秒）：优先资产 update_time（审核通过会刷新），"
            "否则版本 create_time"
        ),
    )
    viewer_is_market_moderation_admin: bool = Field(
        False,
        description="当前请求者是否为市场审核管理员（与配置文件 / 系统 token 一致）",
    )
    access_source: Optional[str] = Field(None, description="当前用户访问来源：public | owner | group | admin")
    storage_mode: Optional[str] = Field(None, description="如 git")
    resolved_commit_sha: Optional[str] = Field(None, description="Git 同步解析到的 commit")
    declared_skill_version: Optional[str] = Field(None, description="SKILL 声明的版本")
    git_version_display_as_commit: bool = Field(
        False,
        description="为 true 时本行 version 显示为 commit 短码（仅当 version 等于资产 latest_version）",
    )
    agent_package_profile: Optional[AgentPackageProfile] = Field(
        None,
        description="agent-plugin / agent-template / agent-group / agent-mcp / system-plugin 内层 manifest 只读摘要",
    )
    # App distribution metadata (only present for plugin_type=app).
    file_size: Optional[int] = Field(None, description="应用原包 zip 字节数")
    source_size: Optional[int] = Field(
        None, description="应用源文件总字节数（zip 内非目录条目声明大小之和）"
    )
    requires_project: Optional[bool] = Field(
        None, description="应用是否声明运行期需要项目上下文"
    )
    permissions: Optional[List[str]] = Field(None, description="应用声明的能力白名单")
    has_server_script: Optional[bool] = Field(
        None, description="应用包是否包含 scripts/app_server.py"
    )
    checksum_sha256: Optional[str] = Field(
        None, description="应用原包 SHA-256（浏览详情不触发下载计量）"
    )


# ----- GET /api/v1/plugins 列表 -----


class PluginDownloadData(BaseModel):
    """GET /api/v1/artifacts/{id} 响应体 data。"""

    download_url: str
    asset_id: str
    asset_type: str = "plugin"
    name: str
    display_name: Optional[str] = None
    version: str
    file_size: int
    checksum_sha256: str
    # 资产真实类型（skill / swarmskill / plugin），供下载审计准确记录 resource_type
    plugin_type: Optional[str] = None
    # 本次下载是否计入计量（同源同资产当日去重闸门；False=重复下载照常服务但不计数）。
    # 前端据此做乐观计数，避免与服务端口径不一致造成卡片计数虚增。
    counted: bool = True
    # 计量后的实际下载量（counted=False 时为当前库内值）：前端用
    # max(缓存值, install_count) 就地校准缓存基数，避免并发列表刷新重复累加。
    install_count: int


PLUGIN_ORDER_BY_OPTIONS = (
    "install_count",
    "like_count",
    "view_count",
    "create_time",
    "update_time",
    "review_count",
    "recommend",
    "hot_score",
)


OrderByField = Literal[
    "install_count",
    "like_count",
    "view_count",
    "create_time",
    "update_time",
    "review_count",
    "hot_score",
]


class PluginListQuery(BaseModel):
    """GET /api/v1/plugins 的 query 参数（非必填）。"""

    page: int = Field(1, ge=1, description="页码")
    page_size: int = Field(20, ge=1, le=200, description="每页条数")
    asset_id: Optional[str] = Field(None, description="资产 ID")
    asset_type: Optional[str] = Field(None, description="资产类型")
    publisher_id: Optional[str] = Field(None, description="发布者 ID")
    publisher_name: Optional[str] = Field(None, description="发布者名称（模糊）")
    category_id: Optional[str] = Field(None, description="分类 ID（精确匹配）")
    plugin_type: Optional[str] = Field(None, description="插件类型（精确匹配）")
    plugin_type_exclude: Optional[str] = Field(
        None,
        description='排除某 plugin_type（如 "skill"）：结果包含 plugin_type 为空或与该值不等的记录',
    )
    search_keyword: Optional[str] = Field(
        None,
        description="搜索关键词；Skill/SwarmSkill 与五类 Agent 资产使用各自独立的检索索引",
    )
    moderation_status: Optional[str] = Field(
        None,
        description="按 Skill 审核状态筛选：PENDING | APPROVED | REJECTED；常配合 plugin_type=skill",
    )
    tags: Optional[str] = Field(
        None,
        max_length=QUERY_TAGS_MAX_LEN,
        description=(
            "按标签过滤：逗号分隔多个标签；与 tags_match 组合决定 all(子集)/any(交集) 语义；"
            f"参数长度上限 {QUERY_TAGS_MAX_LEN} 字符，超出返回 422"
        ),
    )
    tags_match: Literal["all", "any"] = Field("all", description="标签匹配模式: all=同时包含全部标签, any=包含任一标签")
    order_by: str = Field(
        "install_count",
        description=(
            "排序字段: install_count, like_count, view_count, create_time, update_time, "
            "review_count, hot_score（火爆值；离线定时重算的加权对数综合分）, "
            "recommend（推荐精选；带 category_id 时回退 install_count；"
            "需 MARKET_RECOMMENDER_ENABLED）"
        ),
    )
    desc: bool = Field(True, description="排序方向: true=降序, false=升序")  # True=降序，False=升序
    # 热门 tab 截断：只返回前 top_k 条（total 同步封顶）。仅前端「热门」页签无搜索/无标签时传入。
    top_k: Optional[int] = Field(
        None,
        ge=1,
        description="截断上限：只返回前 top_k 条，total 同步封顶。用于「热门」页签只展示最火爆的 N 个",
    )

    @field_validator("plugin_type", "plugin_type_exclude", mode="before")
    @classmethod
    def _normalize_plugin_type_alias(cls, v: object) -> object:
        if not isinstance(v, str):
            return v
        # 逗号分隔多值，逐片段归一化旧别名
        parts = [p.strip() for p in v.split(",")]
        normalized = ["swarmskill" if p == "teamskills" else p for p in parts]
        return ",".join(normalized)

    @field_validator("order_by", mode="before")
    @classmethod
    def normalize_order_by(cls, v: object) -> str:
        if v is None:
            return "install_count"
        s = str(v).strip()
        if not s:
            raise ValueError("order_by cannot be empty")
        if s in PLUGIN_ORDER_BY_OPTIONS:
            return s
        allowed = ", ".join(PLUGIN_ORDER_BY_OPTIONS)
        raise ValueError(f"order_by must be one of: {allowed}; got {v!r}")

    @field_validator("moderation_status", mode="before")
    @classmethod
    def normalize_moderation_status(cls, v: object) -> Optional[str]:
        if v is None:
            return None
        s = str(v).strip().upper()
        if not s:
            return None
        if s in ("PENDING", "APPROVED", "REJECTED"):
            return s
        raise ValueError("moderation_status must be one of: PENDING, APPROVED, REJECTED")

    @field_validator("tags_match", mode="before")
    @classmethod
    def normalize_tags_match(cls, v: object) -> str:
        """Normalize tags_match to lowercase so "ANY" / "All" match the Literal options."""
        if v is None:
            return "all"
        s = str(v).strip().lower()
        if s == "":
            return "all"
        return s


class TagOption(BaseModel):
    """GET /plugins/tags 返回的标签选项。"""

    tag: str = Field(..., description="标签文本")
    count: int = Field(..., ge=0, description="使用该标签的可见资产数")


class CategoryTotalsData(BaseModel):
    """GET /plugins/category-totals 返回的分类计数聚合。"""

    totals: Dict[str, int] = Field(default_factory=dict, description="category_id -> 可见资产数（未分类不计入）")
    all: int = Field(0, ge=0, description="全部可见资产总数（含未分类），与不带 category_id 的列表 total 同口径")


class SkillModerationRequest(BaseModel):
    """POST /plugins/{asset_id}/moderation 请求体。"""

    action: Literal["approve", "reject"]
    reason: Optional[str] = Field(None, description="action=reject 时必填")
    version: Optional[str] = Field(
        None,
        description="要审核的版本号，缺省为资产当前 latest_version",
    )


class SkillModerationResult(BaseModel):
    asset_id: str
    moderation_status: str
    moderation_reject_reason: Optional[str] = None
    publish_result: Optional[str] = None
    version: Optional[str] = Field(None, description="本次操作针对的版本号")


# ----- POST /api/v1/plugins/batch-delete (system admin only) -----


class AdminBatchDeleteRequest(BaseModel):
    """POST /plugins/batch-delete 请求体（仅系统管理员）。"""

    asset_ids: List[str] = Field(
        ...,
        min_length=1,
        description="待删除资产 ID 列表（服务端去重保序；单次数量上限可配，"
        "默认 100，见 settings.admin_batch_delete_max_assets）",
    )
    reason: Optional[str] = Field(
        None,
        max_length=500,
        description="批量删除原因（仅写入审计日志，不影响执行）",
    )

    @field_validator("asset_ids")
    @classmethod
    def _check_batch_limit(cls, value: List[str]) -> List[str]:
        # strip 后为空的项直接判非法：否则 ["", "  "] 能过 min_length 校验，
        # 服务端去重后得到空批次，返回 200/total=0 而非 422。
        for raw in value:
            if not (raw or "").strip():
                raise ValueError("asset_ids 内含空 ID")
        limit = settings.admin_batch_delete_max_assets
        if len(value) > limit:
            raise ValueError(f"asset_ids 数量超过上限 {limit}")
        return value


class AdminBatchDeleteItemResult(BaseModel):
    """批量删除单条结果：status=deleted / error（含人读错误信息）。"""

    asset_id: str
    status: Literal["deleted", "error"]
    # 删除前抓拍的名称（资产删除后列表 JOIN 不到，与 PluginVersionDeleteData 同用途）
    name: Optional[str] = None
    plugin_type: Optional[str] = None
    # agent 系资产保留原始 asset_type（审计与前端提示用）
    asset_type: Optional[str] = None
    error: Optional[str] = Field(None, description="status=error 时的错误码")
    message: Optional[str] = Field(None, description="status=error 时的人读信息")
    status_code: Optional[int] = Field(None, description="status=error 时的 HTTP 状态码")


class AdminBatchDeleteSummary(BaseModel):
    total: int = Field(0, ge=0, description="去重后的请求数")
    ok: int = Field(0, ge=0)
    failed: int = Field(0, ge=0)


class AdminBatchDeleteData(BaseModel):
    """POST /plugins/batch-delete 响应 data：部分失败不报 HTTP 错，逐条结果自描述。"""

    summary: AdminBatchDeleteSummary
    results: List[AdminBatchDeleteItemResult]


# ----- POST /api/v1/plugins/moderation/batch（审核待办批量通过/驳回） -----


class SkillModerationBatchItem(BaseModel):
    """批量审核单条：必须显式给出待审版本，不回退 latest_version。"""

    asset_id: str = Field(..., description="资产 ID")
    version: str = Field(..., description="要审核的版本号")

    @field_validator("asset_id", "version", mode="before")
    @classmethod
    def _strip_required(cls, value: object) -> object:
        # strip 后为空直接判非法：否则空值混入批次后只能在逐条执行时才报 404。
        if isinstance(value, str):
            value = value.strip()
        if not value:
            raise ValueError("必须为资产与版本提供非空值")
        return value


class SkillModerationBatchRequest(BaseModel):
    """POST /plugins/moderation/batch 请求体（仅审核管理员）。"""

    action: Literal["approve", "reject"]
    reason: Optional[str] = Field(
        None,
        max_length=500,
        description="action=reject 时必填（整批预校验），本批共用一条",
    )
    items: List[SkillModerationBatchItem] = Field(
        ...,
        min_length=1,
        description="待审核版本列表（单次数量上限可配，"
        "默认 50，见 settings.pending_batch_max_items）",
    )

    @field_validator("items")
    @classmethod
    def _check_batch_limit(cls, value: List[SkillModerationBatchItem]) -> List[SkillModerationBatchItem]:
        limit = settings.pending_batch_max_items
        if len(value) > limit:
            raise ValueError(f"items 数量超过上限 {limit}")
        return value


class SkillModerationBatchItemResult(BaseModel):
    """批量审核单条结果：status=moderated / error（含人读错误信息）。"""

    asset_id: str
    version: str
    status: Literal["moderated", "error"]
    moderation_status: Optional[str] = None
    publish_result: Optional[str] = None
    error: Optional[str] = Field(None, description="status=error 时的错误码")
    message: Optional[str] = Field(None, description="status=error 时的人读信息")
    status_code: Optional[int] = Field(None, description="status=error 时的 HTTP 状态码")


class SkillModerationBatchSummary(BaseModel):
    total: int = Field(0, ge=0, description="请求条数（不去重：同条目重复提交会逐条各自执行）")
    ok: int = Field(0, ge=0)
    failed: int = Field(0, ge=0)


class SkillModerationBatchData(BaseModel):
    """POST /plugins/moderation/batch 响应 data：部分失败不报 HTTP 错，逐条结果自描述。"""

    summary: SkillModerationBatchSummary
    results: List[SkillModerationBatchItemResult]


# ----- POST /api/v1/plugins/versions/batch-delete（审核待办批量删除待审版本） -----


class PendingVersionBatchDeleteItem(BaseModel):
    """批量删除单条：只删给出的待审版本，不接受 version=all。"""

    asset_id: str = Field(..., description="资产 ID")
    version: str = Field(..., description="要删除的版本号（不接受 all）")

    @field_validator("asset_id", "version", mode="before")
    @classmethod
    def _strip_and_reject_all(cls, value: object) -> object:
        if isinstance(value, str):
            value = value.strip()
        if not value:
            raise ValueError("必须为资产与版本提供非空值")
        if str(value).lower() == "all":
            raise ValueError("批量删除不接受 version=all")
        return value


class PendingVersionBatchDeleteRequest(BaseModel):
    """POST /plugins/versions/batch-delete 请求体（仅审核管理员）。"""

    items: List[PendingVersionBatchDeleteItem] = Field(
        ...,
        min_length=1,
        description="待删除的待审版本列表（单次数量上限可配，"
        "默认 50，见 settings.pending_batch_max_items）",
    )

    @field_validator("items")
    @classmethod
    def _check_batch_limit(cls, value: List[PendingVersionBatchDeleteItem]) -> List[PendingVersionBatchDeleteItem]:
        limit = settings.pending_batch_max_items
        if len(value) > limit:
            raise ValueError(f"items 数量超过上限 {limit}")
        return value


class PendingVersionBatchDeleteItemResult(BaseModel):
    """批量删除单条结果：status=deleted / error（含人读错误信息）。"""

    asset_id: str
    version: str
    status: Literal["deleted", "error"]
    # 删除前抓拍的名称（资产删除后列表 JOIN 不到，审计与前端提示用）
    name: Optional[str] = None
    plugin_type: Optional[str] = None
    # agent 系资产保留原始 asset_type（审计与前端提示用）
    asset_type: Optional[str] = None
    asset_deleted: bool = Field(
        False,
        description="删除后该资产是否已整行删除（最后一个版本被删时）",
    )
    error: Optional[str] = Field(None, description="status=error 时的错误码")
    message: Optional[str] = Field(None, description="status=error 时的人读信息")
    status_code: Optional[int] = Field(None, description="status=error 时的 HTTP 状态码")


class PendingVersionBatchDeleteSummary(BaseModel):
    total: int = Field(0, ge=0, description="去重后的请求数")
    ok: int = Field(0, ge=0)
    failed: int = Field(0, ge=0)


class PendingVersionBatchDeleteData(BaseModel):
    """POST /plugins/versions/batch-delete 响应 data：部分失败不报 HTTP 错，逐条结果自描述。"""

    summary: PendingVersionBatchDeleteSummary
    results: List[PendingVersionBatchDeleteItemResult]


class SkillModerationAuditListItem(BaseModel):
    """审核员个人审核历史列表项（来自 audit_logs，event_type=SKILL_MODERATION）。"""

    event_id: str
    asset_id: str
    skill_name: str = Field(..., description="Skill 标识 name")
    skill_display_name: Optional[str] = None
    version: str
    moderation_action: Literal["APPROVE", "REJECT"] = Field(
        ...,
        description="本次审核操作：通过或驳回",
    )
    reject_reason: Optional[str] = Field(None, description="驳回原因；通过时为空")
    created_at_ms: int = Field(..., description="操作时间（毫秒时间戳，东八区写入）")


class SkillModerationAuditListResponse(BaseModel):
    """GET /plugins/audit/skill-moderation 响应 data。"""

    page: int
    page_size: int
    total: int
    items: list[SkillModerationAuditListItem]


class PluginListItem(BaseModel):
    """列表项，不包含 status。"""

    asset_id: str
    asset_type: str
    name: str
    display_name: Optional[str] = None
    short_desc: Optional[str] = None
    detail_desc: Optional[str] = None
    icon_uri: Optional[str] = None
    publisher_id: str
    publisher_name: str
    publisher_official: bool = Field(False, description="发布者是否为官方（system_admin）；由后端标记，前端据此渲染 官方/Official")

    @model_validator(mode="after")
    def _mark_official_publisher(self) -> "PluginListItem":
        self.publisher_official = _is_official_publisher(self.publisher_id)
        return self

    tags: Optional[List[str]] = None
    category_id: Optional[str] = None
    category_name: Optional[str] = None
    certification: Optional[str] = None
    plugin_type: Optional[str] = None
    publish_result: Optional[str] = None
    visibility: Optional[str] = Field("public", description="资产可见性：public | private")
    moderation_status: Optional[str] = Field(None, description="Skill：PENDING | APPROVED | REJECTED")
    moderation_reject_reason: Optional[str] = None
    latest_version: Optional[str] = None
    public_latest_version: Optional[str] = Field(
        None,
        description="当前对外可下载/展示的已通过审最新版本；非发布者/非审核员列表与下载以此为准",
    )
    all_versions: List[str] = Field(
        default_factory=list,
        description="对当前用户可见的版本号：他人仅含已通过审版本；作者与审核员可见全部",
    )
    has_pending_skill_version: bool = Field(
        False,
        description="Skill：作者或审核员可见；仍有任一版本在审核中时为 true，用于个人中心「新版本审核中」",
    )
    skill_version_moderation: Optional[Dict[str, str]] = Field(
        None,
        description="Skill：仅发布者或审核员；version -> PENDING|APPROVED|REJECTED，用于详情/个人中心版本下拉展示",
    )
    skill_version_publish_result: Optional[Dict[str, str]] = Field(
        None,
        description=(
            "Skill：仅发布者或审核员；version -> "
            "reviewing|pending_moderation|publish_success|publish_failed，用于详情/个人中心版本下拉展示发布阶段"
        ),
    )
    view_count: int = 0
    install_count: int = 0
    like_count: int = 0
    star_count: int = 0
    review_count: int = 0
    average_rating: float = 8.0
    hot_score: float = 0.0
    create_time: Optional[int] = None
    update_time: Optional[int] = None
    pin_order: Optional[int] = Field(
        None,
        description="置顶顺序：非空表示置顶，数字越小越靠前；为空则按 order_by 排序",
    )
    viewer_is_market_moderation_admin: bool = Field(
        False,
        description="当前请求者是否为市场审核管理员",
    )
    access_source: Optional[str] = Field(None, description="当前用户访问来源：public | owner | group | admin")
    storage_mode: Optional[str] = Field(None, description="如 git；与 declared / commit 共同决定版本展示")
    resolved_commit_sha: Optional[str] = Field(None, description="Git 同步解析到的 commit 全串")
    declared_skill_version: Optional[str] = Field(None, description="SKILL 声明的版本；空且为 git 时可用 commit 短码展示")
    git_version_display_as_commit: bool = Field(
        False,
        description="为 true 时前端将 latest_version 文案显示为 commit 短码（仅当展示串与资产 latest_version 一致）",
    )

    model_config = {"from_attributes": True}


class PluginListResponse(BaseModel):
    """GET /api/v1/plugins 响应体 data。"""

    page: int
    page_size: int
    total: int
    items: list[PluginListItem]


# ----- Git 源：用户从仓库批量接入 Skill -----


class GitSourceCreateRequest(BaseModel):
    name: str = Field(
        default="",
        max_length=128,
        description="兼容旧客户端；服务端以 repo_url 为准展示，可留空",
    )
    repo_url: str = Field(..., max_length=512, description="https:// 或 http:// 公有克隆地址")
    ref: str = Field(
        "main",
        max_length=256,
        description="分支名或 tag；不支持 commit SHA 作为拉取目标；与仓库 URL、skills_subpath 共同决定全站唯一一条 Git 源",
    )
    skills_subpath: Optional[str] = Field(None, max_length=512, description="仓库内技能根目录相对路径，缺省为仓库根")

    @field_validator("name", mode="before")
    @classmethod
    def _git_source_name_none_as_empty(cls, v: Any) -> str:
        """部分客户端会传 name: null，避免整段请求 422。"""
        return "" if v is None else str(v)

    @field_validator("ref", mode="before")
    @classmethod
    def _git_source_ref_none_as_default(cls, v: Any) -> str:
        """部分客户端会传 ref: null；缺省与前端一致为 main。"""
        if v is None:
            return "main"
        s = str(v).strip()
        return s if s else "main"


class GitSourceItem(BaseModel):
    id: str
    name: str
    repo_url: str
    ref: str
    skills_subpath: Optional[str] = None
    git_source_dedup_key: Optional[str] = None
    created_by_user_id: str
    create_time_ms: int
    update_time_ms: int
    last_index_status: Optional[str] = None
    last_index_error: Optional[str] = None
    last_indexed_at_ms: Optional[int] = None

    model_config = {"from_attributes": True}


class GitSourceListResponse(BaseModel):
    items: list[GitSourceItem]


class GitSyncRunResponse(BaseModel):
    """一次同步的结果；与 skill-import 条目结构对齐（含 skipped）。"""

    source_id: str
    resolved_commit_sha: str
    skill_import: SkillImportResponse


class GitSyncAcceptedResponse(BaseModel):
    """POST 创建/再次同步：后台执行，客户端轮询 git-sources 列表状态。"""

    source_id: str
    status: str = "syncing"
    message: str = "Git 同步已在后台执行，请在列表中查看进度与结果"
