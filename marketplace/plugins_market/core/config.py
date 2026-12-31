# Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import json
import logging
import os
from pathlib import Path
from urllib.parse import urlsplit

from common.redis_namespace import normalize_redis_key_prefix
from common.security.security_utils import read_raw_secret
from pydantic import AliasChoices, Field, ValidationInfo, field_validator, model_validator
from pydantic_settings import BaseSettings

logger = logging.getLogger(__name__)

PACKAGE_SCAN_PLUGIN_TYPES = frozenset({"agent-mcp"})

DEFAULT_AUTH_USER_API_URL = "https://gitcode.com/api/v5/user"
DEFAULT_GITHUB_USER_API_URL = "https://api.github.com/user"


def _secret_from_env_or_file(current: str, *env_names: str) -> str:
    if current:
        return current
    for name in env_names:
        if os.getenv(f"{name}_FILE"):
            value = read_raw_secret(name, default="")
            if value:
                return value
    return current


def _require_agentos_https(name: str, value: str, *, require_path: bool = False) -> None:
    """只校验部署提供的地址，保留登记的原始 URI 用于精确匹配。"""
    try:
        url = urlsplit(value)
        port = url.port
    except ValueError:
        raise ValueError(f"{name} 的地址或端口无效") from None
    if url.scheme != "https" or not url.hostname:
        raise ValueError(f"{name} 必须配置完整的 HTTPS 地址")
    if require_path and not url.path:
        raise ValueError(f"{name} 必须包含回调路径")
    if any(c.isspace() or ord(c) < 32 or c in "*#\\" for c in value):
        raise ValueError(f"{name} 不能包含非法字符或片段")
    if url.username is not None or port == 0 or url.netloc.endswith(":"):
        raise ValueError(f"{name} 不能包含凭据或无效端口")


def _default_marketplace_markdown(filename: str) -> str:
    """
    默认站点 Markdown 路径。
    - 源码运行：`marketplace/<filename>`（config 上两级目录）
    - Docker + wheel：`/app/<filename>`（site-packages 再向上一级）
    """
    here = Path(__file__).resolve()
    candidates = [
        here.parents[2] / filename,
        here.parents[3] / filename,
    ]
    for c in candidates:
        if c.is_file():
            return str(c)
    return str(candidates[0])


def _default_privacy_statement_file() -> str:
    return _default_marketplace_markdown("privacy-statement.md")


def _default_publish_guide_file() -> str:
    return _default_marketplace_markdown("publish-guide.md")


def _default_session_master_key_file() -> str:
    """会话层密钥文件默认路径：marketplace/data/session_master_key（gitignored）。"""
    return str(Path(__file__).resolve().parents[2] / "data" / "session_master_key")


class Settings(BaseSettings):
    """Store 服务配置。"""

    app_name: str = "Store Service"
    app_version: str = "0.1.0"
    debug: bool = False

    # 默认仅监听本机回环（secure by default）；局域网/容器场景用 STORE_HOST 显式指定
    host: str = "127.0.0.1"
    port: int = 8100
    reload: bool = Field(default=False, validation_alias=AliasChoices("STORE_RELOAD", "RELOAD"))

    db_url: str = ""

    # Global opt-in for all additional identity providers; built-in OAuth is unchanged.
    identity_extensions_enabled: bool = False
    # YAML body injected by the optional identity ConfigMap; no file loading.
    identity_extensions_config_yaml: str = ""

    # Skill 审核管理员：env 中逗号分隔或 JSON 数组（如 ["a","b"]），须为 str 以便 pydantic-settings 不作 JSON 预解析
    review_admin_usernames: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_REVIEW_ADMIN_USERNAMES", "REVIEW_ADMIN_USERNAMES"),
    )
    # 备选：从文件每行一个用户名（UTF-8；# 行为注释）。仅当 review_admin_usernames 为空时使用
    review_admin_usernames_file: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_REVIEW_ADMIN_USERNAMES_FILE",
            "REVIEW_ADMIN_USERNAMES_FILE",
        ),
    )

    # 鉴权：系统管理员 token，与请求头 X-System-Token 比对（环境变量 SYSTEM_ADMIN_TOKEN）
    system_admin_token: str = Field(default="", validation_alias="SYSTEM_ADMIN_TOKEN")
    # 系统管理员用户标识（管理员请求时作为 publisher_id / user_id 写入）；默认 system_admin
    system_admin_user: str = Field(default="system_admin", validation_alias="SYSTEM_ADMIN_USER")
    # 用户信息接口：GitCode，query 参数 access_token；默认地址见 DEFAULT_AUTH_USER_API_URL
    auth_user_api_url: str = Field(default=DEFAULT_AUTH_USER_API_URL, validation_alias="AUTH_USER_API_URL")

    # 市场搜索框下方标签筛选：运营配置优先展示的标签（逗号分隔），
    # 其余标签按使用次数自动推荐；为空则纯按热门度推荐
    market_featured_tags: str = Field(default="", validation_alias="MARKET_FEATURED_TAGS")

    # OAuth 回调后浏览器重定向到此前缀下的 /login?oauth_session=...（须与前端访问前缀一致；根路径默认无 /hub）
    oauth_frontend_origin: str = Field(
        default="http://localhost:9002",
        validation_alias=AliasChoices("MARKET_OAUTH_FRONTEND_ORIGIN", "OAUTH_FRONTEND_ORIGIN"),
    )

    # ------------------------------------------------------------------
    # skillhub 服务端会话（OAuth 兑换后由后端签发，浏览器只持有 HttpOnly Cookie）
    # ------------------------------------------------------------------
    # 会话绝对寿命（秒）：从登录成功起算，到期必须重新登录。默认 8 小时。
    session_ttl_seconds: int = Field(
        default=28800,
        validation_alias=AliasChoices("MARKET_SESSION_TTL_SECONDS", "SESSION_TTL_SECONDS"),
    )
    # 空闲超时（秒）：连续无操作达到该时长后会话失效。默认 60 分钟。
    session_idle_seconds: int = Field(
        default=3600,
        validation_alias=AliasChoices("MARKET_SESSION_IDLE_SECONDS", "SESSION_IDLE_SECONDS"),
    )
    session_cookie_name: str = Field(
        default="skillhub_session",
        validation_alias=AliasChoices("MARKET_SESSION_COOKIE_NAME", "SESSION_COOKIE_NAME"),
    )
    session_csrf_cookie_name: str = Field(
        default="skillhub_csrf",
        validation_alias=AliasChoices(
            "MARKET_SESSION_CSRF_COOKIE_NAME", "SESSION_CSRF_COOKIE_NAME"
        ),
    )
    # Cookie Path；子路径部署（如 /hub）时需与前端访问前缀一致，根路径保持 "/"。
    session_cookie_path: str = Field(
        default="/",
        validation_alias=AliasChoices("MARKET_SESSION_COOKIE_PATH", "SESSION_COOKIE_PATH"),
    )
    # auto 同时考虑请求和部署配置的外部前端协议，显式 true/false 优先。
    session_cookie_secure: str = Field(
        default="auto",
        validation_alias=AliasChoices(
            "MARKET_SESSION_COOKIE_SECURE", "SESSION_COOKIE_SECURE"
        ),
    )

    @field_validator("session_cookie_secure", mode="before")
    @classmethod
    def _normalize_session_cookie_secure(cls, value: object) -> str:
        mode = "auto" if value is None else str(value).strip().lower()
        if mode in ("auto", "true", "false"):
            return mode
        raise ValueError(
            "session_cookie_secure must be one of: auto, true, false"
        )
    # 会话层专用主密钥文件：未配置 SERVER_AES_MASTER_KEY 时自动生成并持久化（0600）。
    # 仅同主机多 worker 可共享；多主机/多副本必须显式配置共享的 SERVER_AES_MASTER_KEY。
    session_master_key_file: str = Field(
        default_factory=_default_session_master_key_file,
        validation_alias=AliasChoices(
            "MARKET_SESSION_MASTER_KEY_FILE", "SESSION_MASTER_KEY_FILE"
        ),
    )
    # 登出时吊销第三方 token 记录的 TTL 上限（秒）；实际取厂商 token 剩余有效期与该值的较小者。
    session_revoked_provider_token_max_ttl_seconds: int = Field(
        default=86400,
        ge=1,
        validation_alias=AliasChoices(
            "MARKET_SESSION_REVOKED_PROVIDER_TOKEN_MAX_TTL_SECONDS",
            "SESSION_REVOKED_PROVIDER_TOKEN_MAX_TTL_SECONDS",
        ),
    )
    # 每个客户端 IP 每分钟允许的厂商 token 外呼校验次数（兼容 Bearer 映射、/auth/token 换票）。
    # 0 = 关闭。不受 RATE_LIMITING_ENABLED 影响：用于限制伪造 Bearer 触发的厂商 userinfo 外呼。
    session_provider_token_verify_per_minute: int = Field(
        default=30,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_SESSION_PROVIDER_TOKEN_VERIFY_PER_MINUTE",
            "SESSION_PROVIDER_TOKEN_VERIFY_PER_MINUTE",
        ),
    )
    # 是否继续接受「第三方原始 OAuth access_token」作为 Bearer。默认关闭（安全），
    # 关闭后旧 CLI / 手工脚本需改用 skillhub 会话 token；过渡期可显式打开。
    legacy_oauth_bearer_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices(
            "MARKET_LEGACY_OAUTH_BEARER_ENABLED", "LEGACY_OAUTH_BEARER_ENABLED"
        ),
    )

    @field_validator("session_ttl_seconds", "session_idle_seconds", mode="before")
    @classmethod
    def _normalize_session_seconds(cls, value: object, info: ValidationInfo) -> int:
        try:
            seconds = int(value)  # type: ignore[arg-type]
        except (TypeError, ValueError):
            # fail-fast：配置写错时启动/实例化即报错，避免静默退化成 1 秒导致会话不可用。
            raise ValueError(
                f"{info.field_name} must be an integer number of seconds, got {value!r}"
            ) from None
        return max(1, seconds)

    @field_validator("session_cookie_path", mode="before")
    @classmethod
    def _normalize_session_cookie_path(cls, value: object) -> str:
        path = "" if value is None else str(value).strip()
        if not path.startswith("/"):
            return "/"
        return path.rstrip("/") or "/"

    # 可选：Redis / 华为云 DCS（多 worker / 多实例时必须配置，否则 OAuth pending 仅存内存）；REDIS_HOST 为空则仅用进程内存
    # CACHE_BACKEND=redis|dcs：dcs 时默认启用 SSL（可用 MARKET_REDIS_SSL 显式覆盖）
    redis_host: str = Field(default="", validation_alias=AliasChoices("MARKET_REDIS_HOST", "REDIS_HOST"))
    redis_port: int = Field(default=6379, validation_alias=AliasChoices("MARKET_REDIS_PORT", "REDIS_PORT"))
    redis_db: int = Field(default=0, validation_alias=AliasChoices("MARKET_REDIS_DB", "REDIS_DB"))
    redis_username: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_REDIS_USERNAME", "REDIS_USERNAME"),
    )
    redis_password: str = Field(default="", validation_alias="MARKET_REDIS_PASSWORD")
    redis_key_prefix: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_REDIS_KEY_PREFIX", "REDIS_KEY_PREFIX"),
    )

    @field_validator("redis_key_prefix", mode="before")
    @classmethod
    def _normalize_redis_key_prefix(cls, value: str | None) -> str:
        return normalize_redis_key_prefix(value)

    cache_backend: str = Field(
        default="redis",
        validation_alias=AliasChoices("MARKET_CACHE_BACKEND", "CACHE_BACKEND", "REDIS_BACKEND"),
    )
    # 空字符串 = 未显式配置，由 cache_backend 推断；true/false 显式覆盖
    redis_ssl_env: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_REDIS_SSL", "REDIS_SSL"),
    )

    # GitCode OAuth2（应用回调 URL 须与 gitcode_oauth_redirect_uri 完全一致）
    gitcode_oauth_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_ENABLED", "GITCODE_OAUTH_ENABLED"),
    )
    gitcode_oauth_client_id: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_CLIENT_ID", "GITCODE_OAUTH_CLIENT_ID"),
    )
    gitcode_oauth_client_secret: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_CLIENT_SECRET", "GITCODE_OAUTH_CLIENT_SECRET"),
    )
    gitcode_oauth_redirect_uri: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_REDIRECT_URI", "GITCODE_OAUTH_REDIRECT_URI"),
    )
    gitcode_oauth_scope: str = Field(
        default="user_info",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_SCOPE", "GITCODE_OAUTH_SCOPE"),
    )
    gitcode_oauth_authorize_url: str = Field(
        default="https://gitcode.com/oauth/authorize",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_AUTHORIZE_URL", "GITCODE_OAUTH_AUTHORIZE_URL"),
    )
    gitcode_oauth_token_url: str = Field(
        default="https://gitcode.com/oauth/token",
        validation_alias=AliasChoices("MARKET_GITCODE_OAUTH_TOKEN_URL", "GITCODE_OAUTH_TOKEN_URL"),
    )

    # GitHub OAuth2（回调 URL 须与 github_oauth_redirect_uri 完全一致）
    github_oauth_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_ENABLED", "GITHUB_OAUTH_ENABLED"),
    )
    github_oauth_client_id: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_CLIENT_ID", "GITHUB_OAUTH_CLIENT_ID"),
    )
    github_oauth_client_secret: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_CLIENT_SECRET", "GITHUB_OAUTH_CLIENT_SECRET"),
    )
    github_oauth_redirect_uri: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_REDIRECT_URI", "GITHUB_OAUTH_REDIRECT_URI"),
    )
    # public_repo scope：标星公开仓库需要（PUT /user/starred/{owner}/{repo}）
    github_oauth_scope: str = Field(
        default="read:user user:email public_repo",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_SCOPE", "GITHUB_OAUTH_SCOPE"),
    )
    github_oauth_authorize_url: str = Field(
        default="https://github.com/login/oauth/authorize",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_AUTHORIZE_URL", "GITHUB_OAUTH_AUTHORIZE_URL"),
    )
    github_oauth_token_url: str = Field(
        default="https://github.com/login/oauth/access_token",
        validation_alias=AliasChoices("MARKET_GITHUB_OAUTH_TOKEN_URL", "GITHUB_OAUTH_TOKEN_URL"),
    )
    github_auth_user_api_url: str = Field(
        default=DEFAULT_GITHUB_USER_API_URL,
        validation_alias=AliasChoices("MARKET_GITHUB_AUTH_USER_API_URL", "GITHUB_AUTH_USER_API_URL"),
    )
    # 一键标星功能开关：false 时前端不显示按钮、后端 POST /github/watch 返回 404
    github_star_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_GITHUB_STAR_ENABLED", "GITHUB_STAR_ENABLED"),
    )
    # 一键标星目标仓库：逗号分隔的仓库名列表（不含 owner 前缀）。
    # 为空时回退使用硬编码默认值（见 github_watch.py DEFAULT_STAR_REPO_NAMES）。
    # 示例：MARKET_GITHUB_STAR_REPOS=jiuwenswarm,agent-studio,agent-core
    github_star_repos: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_GITHUB_STAR_REPOS", "GITHUB_STAR_REPOS",
        ),
    )
    # 一键标星目标组织：标星的 GitHub 组织名，默认 openJiuwen-ai。
    github_star_org: str = Field(
        default="openJiuwen-ai",
        validation_alias=AliasChoices("MARKET_GITHUB_STAR_ORG", "GITHUB_STAR_ORG"),
    )

    # AgentOS OAuth2（Control Panel）
    agentos_oauth_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_ENABLED", "AGENTOS_OAUTH_ENABLED"),
    )
    agentos_oauth_client_id: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_CLIENT_ID", "AGENTOS_OAUTH_CLIENT_ID"),
    )
    agentos_oauth_client_secret: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_CLIENT_SECRET", "AGENTOS_OAUTH_CLIENT_SECRET"),
    )
    agentos_oauth_redirect_uri: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_REDIRECT_URI", "AGENTOS_OAUTH_REDIRECT_URI"),
    )
    agentos_oauth_authorize_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_AUTHORIZE_URL", "AGENTOS_OAUTH_AUTHORIZE_URL"),
    )
    agentos_oauth_token_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_OAUTH_TOKEN_URL", "AGENTOS_OAUTH_TOKEN_URL"),
    )
    agentos_auth_user_api_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_AGENTOS_AUTH_USER_API_URL", "AGENTOS_AUTH_USER_API_URL"),
    )

    @property
    def oauth_frontend_https(self) -> bool:
        """TLS 在外层代理终止时，使用部署配置判断浏览器访问协议。"""
        return urlsplit(self.oauth_frontend_origin).scheme == "https"

    @model_validator(mode="after")
    def validate_agentos_https_urls(self) -> "Settings":
        if not self.agentos_oauth_enabled or not self.oauth_frontend_https:
            return self
        _require_agentos_https("MARKET_AGENTOS_OAUTH_REDIRECT_URI", self.agentos_oauth_redirect_uri, require_path=True)
        _require_agentos_https("MARKET_AGENTOS_OAUTH_AUTHORIZE_URL", self.agentos_oauth_authorize_url)
        _require_agentos_https("MARKET_AGENTOS_OAUTH_TOKEN_URL", self.agentos_oauth_token_url)
        _require_agentos_https("MARKET_AGENTOS_AUTH_USER_API_URL", self.agentos_auth_user_api_url)
        return self

    # 发布页「下载模板」zip：桶内对象 Key（私有桶）；为空则 GET /plugins/publish-template 返回 503
    # 仅读取环境变量 MARKET_PLUGIN_TEMPLATE_OBJECT_KEY（与类上 env_prefix 拼接字段名）
    plugin_template_object_key: str = Field(default="")

    # 发布页「下载 Skill/Swarm Skill 模板」zip：桶内对象 Key；为空则 kind=skill/swarmskill 时 GET /plugins/publish-template 返回 503
    # 仅读取 MARKET_SKILL_TEMPLATE_OBJECT_KEY
    skill_template_object_key: str = Field(default="")

    # 检索模块：skill / plugin 索引在 OBS 桶内的根路径前缀（不含前导斜杠）
    # 实际写入路径：{prefix}/{YYYYMMDDH}/，例如 skills-index/2026042117/
    retrieval_skill_index_obs_prefix: str = Field(
        default="skills-index",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_SKILL_INDEX_OBS_PREFIX", "RETRIEVAL_SKILL_INDEX_OBS_PREFIX"),
    )
    retrieval_plugin_index_obs_prefix: str = Field(
        default="plugins-index",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_PLUGIN_INDEX_OBS_PREFIX", "RETRIEVAL_PLUGIN_INDEX_OBS_PREFIX"),
    )
    retrieval_agent_plugin_index_obs_prefix: str = Field(
        default="agent-plugins-index",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_PLUGIN_INDEX_OBS_PREFIX",
            "RETRIEVAL_AGENT_PLUGIN_INDEX_OBS_PREFIX",
        ),
    )
    retrieval_agent_template_index_obs_prefix: str = Field(
        default="agent-templates-index",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_TEMPLATE_INDEX_OBS_PREFIX",
            "RETRIEVAL_AGENT_TEMPLATE_INDEX_OBS_PREFIX",
        ),
    )
    retrieval_agent_group_index_obs_prefix: str = Field(
        default="agent-groups-index",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_GROUP_INDEX_OBS_PREFIX",
            "RETRIEVAL_AGENT_GROUP_INDEX_OBS_PREFIX",
        ),
    )
    retrieval_agent_mcp_index_obs_prefix: str = Field(
        default="agent-mcps-index",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_MCP_INDEX_OBS_PREFIX",
            "RETRIEVAL_AGENT_MCP_INDEX_OBS_PREFIX",
        ),
    )
    retrieval_system_plugin_index_obs_prefix: str = Field(
        default="system-plugins-index",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_SYSTEM_PLUGIN_INDEX_OBS_PREFIX",
            "RETRIEVAL_SYSTEM_PLUGIN_INDEX_OBS_PREFIX",
        ),
    )

    # 检索模块：OBS 上保留的索引版本数（默认 168 = 每小时构建一次保留最近一周）
    retrieval_index_max_versions: int = Field(
        default=168,
        validation_alias=AliasChoices("MARKET_RETRIEVAL_INDEX_MAX_VERSIONS", "RETRIEVAL_INDEX_MAX_VERSIONS"),
    )

    # 检索模块：索引版本最长保留时长（秒）。与版本数双约束取交集删除（删除 = 同时超出
    # 版本数上限且超过该时长）：高频发版节奏下时间约束把回退窗口托底到该时长，低频节奏
    # 下版本数约束保持原有窗口——有效保留窗口 = max(版本数覆盖时长, 该时长)。
    # 0 = 关闭时间约束，仅按版本数回收。
    retrieval_index_max_age_seconds: int = Field(
        default=7 * 24 * 3600,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_INDEX_MAX_AGE_SECONDS", "RETRIEVAL_INDEX_MAX_AGE_SECONDS"
        ),
    )

    # 检索模块：事件增量 flush 总开关。队列无人写入时 flush 空转跳过，行为零变化；
    # 置 false 可一键回退到「仅全量重建」形态。
    retrieval_index_flush_enabled: bool = Field(
        default=True,
        validation_alias=AliasChoices("MARKET_RETRIEVAL_INDEX_FLUSH_ENABLED", "RETRIEVAL_INDEX_FLUSH_ENABLED"),
    )

    # 检索模块：增量 flush 攒批窗口（秒）。窗口越大产出的索引版本数越少，
    # 新资产可搜延迟的上限越高；默认 300s = 最坏 5 分钟可搜。
    retrieval_index_flush_interval_seconds: int = Field(
        default=300,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_INDEX_FLUSH_INTERVAL_SECONDS",
            "RETRIEVAL_INDEX_FLUSH_INTERVAL_SECONDS",
        ),
    )

    # 检索模块：索引定时重建的 cron 表达式（标准 5 字段，默认每小时整点触发）
    retrieval_rebuild_cron: str = Field(
        default="0 * * * *",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_REBUILD_CRON", "RETRIEVAL_REBUILD_CRON"),
    )
    retrieval_skill_tag_cron: str = Field(
        default="* * * * *",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_SKILL_TAG_CRON", "RETRIEVAL_SKILL_TAG_CRON"),
    )

    # 检索模块：启动时是否立即触发一次全量索引构建（默认 false）
    retrieval_rebuild_on_startup: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_RETRIEVAL_REBUILD_ON_STARTUP", "RETRIEVAL_REBUILD_ON_STARTUP"),
    )
    retrieval_skill_tag_on_startup: bool = Field(
        default=False,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_SKILL_TAG_ON_STARTUP",
            "RETRIEVAL_SKILL_TAG_ON_STARTUP",
        ),
    )

    # 火爆值（hot_score）定时重算 cron（标准 5 字段，默认每 2 小时整点触发）。
    # 近期下载使用 7 天滚动窗口（业界 marketplace trending 标准），评分本身滞后，2 小时内排名几乎无变化；频繁重算只增 DB 负载无收益。
    # 属于核心市场功能，不受 recommender_enabled 控制。
    hot_score_recompute_cron: str = Field(
        default="0 */2 * * *",
        validation_alias=AliasChoices("MARKET_HOT_SCORE_RECOMPUTE_CRON", "HOT_SCORE_RECOMPUTE_CRON"),
    )
    # 启动时是否立即重算一次 hot_score（默认 true，确保首次加载即有火爆值）
    hot_score_recompute_on_startup: bool = Field(
        default=True,
        validation_alias=AliasChoices("MARKET_HOT_SCORE_RECOMPUTE_ON_STARTUP", "HOT_SCORE_RECOMPUTE_ON_STARTUP"),
    )
    # 「热门」页签只展示最火爆的前 N 个（total 同步封顶，不暴露全量列表）
    hot_list_top_k: int = Field(
        default=100,
        ge=1,
        le=2000,
        validation_alias=AliasChoices("MARKET_HOT_LIST_TOP_K", "HOT_LIST_TOP_K"),
    )

    # 检索模块：直接指定 skill / plugin 索引的 OBS URI（obs://bucket/path 格式）
    # 设置后跳过 list_index_dirs 自动发现，优先用于测试或手动指定已有索引
    retrieval_skill_index_path: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_SKILL_INDEX_PATH", "RETRIEVAL_SKILL_INDEX_PATH"),
    )
    retrieval_plugin_index_path: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_PLUGIN_INDEX_PATH", "RETRIEVAL_PLUGIN_INDEX_PATH"),
    )
    retrieval_agent_plugin_index_path: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_PLUGIN_INDEX_PATH",
            "RETRIEVAL_AGENT_PLUGIN_INDEX_PATH",
        ),
    )
    retrieval_agent_template_index_path: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_TEMPLATE_INDEX_PATH",
            "RETRIEVAL_AGENT_TEMPLATE_INDEX_PATH",
        ),
    )
    retrieval_agent_group_index_path: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_GROUP_INDEX_PATH",
            "RETRIEVAL_AGENT_GROUP_INDEX_PATH",
        ),
    )
    retrieval_agent_mcp_index_path: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_AGENT_MCP_INDEX_PATH",
            "RETRIEVAL_AGENT_MCP_INDEX_PATH",
        ),
    )
    retrieval_system_plugin_index_path: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_SYSTEM_PLUGIN_INDEX_PATH",
            "RETRIEVAL_SYSTEM_PLUGIN_INDEX_PATH",
        ),
    )

    # 检索模块：模型 / API 配置（非密钥字段，密钥在 main.py startup 中经 SecurityUtils 解密后注入）
    retrieval_model_api_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_MODEL_API_BASE_URL", "RETRIEVAL_MODEL_API_BASE_URL"),
    )
    retrieval_default_llm_model: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_DEFAULT_LLM_MODEL", "RETRIEVAL_DEFAULT_LLM_MODEL"),
    )
    retrieval_finder_llm_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_FINDER_LLM_BASE_URL", "RETRIEVAL_FINDER_LLM_BASE_URL"),
    )
    retrieval_finder_llm_model: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_FINDER_LLM_MODEL", "RETRIEVAL_FINDER_LLM_MODEL"),
    )
    # 独立的技能标签分类 LLM 配置（build_skill_tags 专用）
    retrieval_skill_tag_llm_model: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_SKILL_TAG_LLM_MODEL", "RETRIEVAL_SKILL_TAG_LLM_MODEL"),
    )
    retrieval_skill_tag_llm_api_base_url: str = Field(
        default="",
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_SKILL_TAG_LLM_API_BASE_URL",
            "RETRIEVAL_SKILL_TAG_LLM_API_BASE_URL",
        ),
    )
    retrieval_embedding_api_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_EMBEDDING_API_BASE_URL", "RETRIEVAL_EMBEDDING_API_BASE_URL"),
    )
    retrieval_embedding_model: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_EMBEDDING_MODEL", "RETRIEVAL_EMBEDDING_MODEL"),
    )
    retrieval_embedding_batch_size: int = Field(
        default=16,
        validation_alias=AliasChoices("MARKET_RETRIEVAL_EMBEDDING_BATCH_SIZE", "RETRIEVAL_EMBEDDING_BATCH_SIZE"),
    )
    # 离线索引构建策略：bm25 | embedding | embedding_bm25 | all（all 包含 tree，需配 LLM）
    # 默认 embedding_bm25，不调用 LLM；填 all 时会用大模型构建 tree 索引（progressive 检索依赖）
    retrieval_build_method: str = Field(
        default="embedding_bm25",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_BUILD_METHOD", "RETRIEVAL_BUILD_METHOD"),
    )

    # 在线检索策略：auto | embedding | bm25 | progressive
    # auto: 有 LLM 时走 progressive+embedding+bm25，无 LLM 时走 embedding+bm25，无 embedding 时纯 bm25
    # embedding: embedding+bm25（无 LLM，性能好，默认推荐）
    # bm25: 纯关键词，最快
    # progressive: LLM 树状检索（精度最高但延迟高）
    retrieval_search_method: str = Field(
        default="embedding",
        validation_alias=AliasChoices("MARKET_RETRIEVAL_SEARCH_METHOD", "RETRIEVAL_SEARCH_METHOD"),
    )
    # 在线检索过滤阈值：卡掉低相关召回结果；绝对阈值未设置时关闭
    retrieval_embedding_min_score: float | None = Field(
        default=None,
        ge=-1.0,
        le=1.0,
        allow_inf_nan=False,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_EMBEDDING_MIN_SCORE",
            "RETRIEVAL_EMBEDDING_MIN_SCORE",
        ),
    )
    retrieval_embedding_relative_min_score: float | None = Field(
        default=0.9,
        ge=0.0,
        le=1.0,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_EMBEDDING_RELATIVE_MIN_SCORE",
            "RETRIEVAL_EMBEDDING_RELATIVE_MIN_SCORE",
        ),
    )
    retrieval_bm25_min_score: float | None = Field(
        default=None,
        ge=0.0,
        allow_inf_nan=False,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_BM25_MIN_SCORE",
            "RETRIEVAL_BM25_MIN_SCORE",
        ),
    )
    retrieval_bm25_min_query_term_matches: int = Field(
        default=0,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_BM25_MIN_QUERY_TERM_MATCHES",
            "RETRIEVAL_BM25_MIN_QUERY_TERM_MATCHES",
        ),
    )
    # RRF 融合时 BM25 的权重占比；向量权重为 1 - 此值
    retrieval_rrf_bm25_weight: float = Field(
        default=0.5,
        ge=0.0,
        le=1.0,
        allow_inf_nan=False,
        validation_alias=AliasChoices(
            "MARKET_RETRIEVAL_RRF_BM25_WEIGHT",
            "RETRIEVAL_RRF_BM25_WEIGHT",
        ),
    )

    # skill-import：单进程滑动窗口限流（每分钟请求数，0 关闭）；多 worker 时各进程独立计数
    skill_import_rate_limit_per_minute: int = Field(
        default=30,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_SKILL_IMPORT_RATE_LIMIT_PER_MINUTE",
            "SKILL_IMPORT_RATE_LIMIT_PER_MINUTE",
        ),
    )

    # Git 源创建/同步：单进程滑动窗口限流（每分钟请求数，0 关闭）；与 skill-import 独立计数
    git_source_sync_rate_limit_per_minute: int = Field(
        default=30,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_GIT_SOURCE_SYNC_RATE_LIMIT_PER_MINUTE",
            "GIT_SOURCE_SYNC_RATE_LIMIT_PER_MINUTE",
        ),
    )

    # 官方插件同步。目标分支须禁止直接推送，使用 GitCode 普通合并提交。
    plugin_sync_enabled: bool = Field(
        default=False, validation_alias=AliasChoices("MARKET_PLUGIN_SYNC_ENABLED", "PLUGIN_SYNC_ENABLED"),
    )
    plugin_sync_publisher_id: str = Field(
        default="", validation_alias=AliasChoices("MARKET_PLUGIN_SYNC_PUBLISHER_ID", "PLUGIN_SYNC_PUBLISHER_ID"),
    )
    plugin_sync_publisher_name: str = Field(
        default="", validation_alias=AliasChoices("MARKET_PLUGIN_SYNC_PUBLISHER_NAME", "PLUGIN_SYNC_PUBLISHER_NAME"),
    )
    plugin_sync_cron: str = Field(
        default="0 3 * * *", validation_alias=AliasChoices("MARKET_PLUGIN_SYNC_CRON", "PLUGIN_SYNC_CRON"),
    )
    plugin_sync_timezone: str = Field(
        default="Asia/Shanghai", validation_alias=AliasChoices("MARKET_PLUGIN_SYNC_TIMEZONE", "PLUGIN_SYNC_TIMEZONE"),
    )

    @field_validator("plugin_sync_enabled", mode="before")
    @classmethod
    def _safe_plugin_sync_flag(cls, value: object) -> bool:
        flag = str(value).strip().lower()
        if flag in ("true", "1", "yes", "on"):
            return True
        if flag in ("false", "0", "no", "off"):
            return False
        logger.error("Invalid plugin_sync_enabled, keeping plugin sync disabled")
        return False

    # ClawHub 兼容层：匿名接口进程内滑动窗口限流（每分钟 / IP；0 关闭）
    clawhub_compat_rate_limit_per_minute: int = Field(
        default=60,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_CLAWHUB_COMPAT_RATE_LIMIT_PER_MINUTE",
            "CLAWHUB_COMPAT_RATE_LIMIT_PER_MINUTE",
        ),
    )

    # ── 通用 Marketplace API 统一限流 ─────────────────────────
    # 总开关：默认 false，升级不改变存量部署行为；显式置 true 后限流中间件才生效。
    rate_limiting_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_RATE_LIMITING_ENABLED", "RATE_LIMITING_ENABLED"),
    )
    # 各档位每分钟限额（0 = 关闭该档位）；档位与路由规则见 core/rate_limit.py::_DEFAULT_RULES
    # 公开查询（搜索/详情/下载/群组发现等 GET）：按 IP
    rate_limit_public_read_per_minute: int = Field(
        default=300,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_PUBLIC_READ_PER_MINUTE",
            "RATE_LIMIT_PUBLIC_READ_PER_MINUTE",
        ),
    )
    # 发布（POST /api/v1/plugins，含新版本）：按凭证用户
    rate_limit_publish_per_minute: int = Field(
        default=10,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_PUBLISH_PER_MINUTE",
            "RATE_LIMIT_PUBLISH_PER_MINUTE",
        ),
    )
    # 批量/重型查询（interactions/batch、recommend*）：按凭证用户
    rate_limit_batch_per_minute: int = Field(
        default=5,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_BATCH_PER_MINUTE",
            "RATE_LIMIT_BATCH_PER_MINUTE",
        ),
    )
    # 登录/OAuth（/api/v1/auth/*）：按 IP
    rate_limit_auth_per_minute: int = Field(
        default=20,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_AUTH_PER_MINUTE",
            "RATE_LIMIT_AUTH_PER_MINUTE",
        ),
    )
    # 其余变更类端点兜底（交互/群组管理/通知/标星/审核等）：按凭证用户
    rate_limit_default_write_per_minute: int = Field(
        default=30,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_DEFAULT_WRITE_PER_MINUTE",
            "RATE_LIMIT_DEFAULT_WRITE_PER_MINUTE",
        ),
    )
    # 是否信任 X-Forwarded-For / X-Real-IP 作为客户端 IP（用于 IP 维度限流）。
    # 默认 True：兼容 SkillHub 常规 nginx 前置部署（由代理覆写转发头）。
    # 后端直连暴露（无受信代理覆盖该头）时应设为 false，避免客户端伪造转发头绕过限流。
    rate_limit_trust_forwarded: bool = Field(
        default=True,
        validation_alias=AliasChoices(
            "MARKET_RATE_LIMIT_TRUST_FORWARDED",
            "RATE_LIMIT_TRUST_FORWARDED",
        ),
    )

    # Skill 发布自动审查总开关
    skill_review_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_SKILL_REVIEW_ENABLED", "SKILL_REVIEW_ENABLED"),
    )

    # Skill 审查引擎（仅在 skill_review_enabled=true 时有意义）：
    # legacy 只跑原语义审查（需要审查模型）；agentos 只跑安全扫描器（不需要审查模型）。
    skill_review_engine: str = Field(
        default="legacy",
        validation_alias=AliasChoices(
            "MARKET_SKILL_REVIEW_ENGINE",
            "SKILL_REVIEW_ENGINE",
        ),
    )

    # 非 Skill 资产的包扫描总开关。
    package_scan_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices(
            "MARKET_PACKAGE_SCAN_ENABLED",
            "PACKAGE_SCAN_ENABLED",
        ),
    )

    # 开关：允许审核员审核自己发布的 Skill。默认关闭（安全优先）；如需自审自审场景，置
    # MARKET_ALLOW_SELF_MODERATION=true。仅当发布者同时也是拥有审核权限的市场审核员时才生效，
    # 不会绕过 is_market_moderation_admin 权限校验。
    allow_self_moderation: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_ALLOW_SELF_MODERATION", "ALLOW_SELF_MODERATION"),
    )

    # 开关：开启后服务端拒绝发布非 moderated 类型（tools / mcp-stdio / restful-api 等），
    # 仅允许 Skill / SwarmSkill / 五类 Agent 上架。默认开启（安全优先）；
    # 如需放开历史插件类型，置 MARKET_BLOCK_NONSKILL_PLUGIN_PUBLISH=false。
    block_nonskill_plugin_publish: bool = Field(
        default=True,
        validation_alias=AliasChoices(
            "MARKET_BLOCK_NONSKILL_PLUGIN_PUBLISH", "BLOCK_NONSKILL_PLUGIN_PUBLISH"
        ),
    )

    # Skill 能力默认模型配置：预留给非审查类 Skill 能力使用，审查不会隐式回退到这里
    skill_model_default_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_MODEL_DEFAULT_BASE_URL", "SKILL_MODEL_DEFAULT_BASE_URL"),
    )
    skill_model_default_api_key: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_MODEL_DEFAULT_API_KEY", "SKILL_MODEL_DEFAULT_API_KEY"),
    )
    skill_model_default_model: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_MODEL_DEFAULT_MODEL", "SKILL_MODEL_DEFAULT_MODEL"),
    )
    skill_model_default_timeout_seconds: int = Field(
        default=300,
        ge=1,
        validation_alias=AliasChoices(
            "MARKET_SKILL_MODEL_DEFAULT_TIMEOUT_SECONDS",
            "SKILL_MODEL_DEFAULT_TIMEOUT_SECONDS",
        ),
    )

    # Skill 审查专用模型配置；开启审查时必须显式配置完整，缺省按 fail-close 处理
    skill_review_model_base_url: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_REVIEW_MODEL_BASE_URL", "SKILL_REVIEW_MODEL_BASE_URL"),
    )
    skill_review_model_api_key: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_REVIEW_MODEL_API_KEY", "SKILL_REVIEW_MODEL_API_KEY"),
    )
    skill_review_model_name: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_SKILL_REVIEW_MODEL_NAME", "SKILL_REVIEW_MODEL_NAME"),
    )
    skill_review_model_timeout_seconds: int = Field(
        default=300,
        ge=1,
        validation_alias=AliasChoices(
            "MARKET_SKILL_REVIEW_MODEL_TIMEOUT_SECONDS",
            "SKILL_REVIEW_MODEL_TIMEOUT_SECONDS",
        ),
    )

    # AgentOS 扫描服务地址与鉴权；留空时若扫描开关打开会 fail-closed 拦截发布
    agentos_scan_url: str = Field(default="", validation_alias="SCANNER_AGENTOS_URL")
    agentos_scan_auth_token: str = Field(default="", validation_alias="SCANNER_AGENTOS_AUTH_TOKEN")

    # 接口日志开关（默认开启）
    interface_log_enabled: bool = Field(
        default=True,
        validation_alias=AliasChoices("MARKET_INTERFACE_LOG_ENABLED", "INTERFACE_LOG_ENABLED"),
    )

    # Skill Playground：在线试用功能开关。关闭时后端路由不注册，前端按钮不显示，不影响现有功能。
    playground_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_ENABLED", "PLAYGROUND_ENABLED"),
    )
    # skill-runner 服务地址（Playground 后端；仅 playground_enabled=true 时生效）
    skill_runner_url: str = Field(
        default="http://127.0.0.1:8900",
        validation_alias=AliasChoices("MARKET_SKILL_RUNNER_URL", "SKILL_RUNNER_URL"),
    )
    # Shared credential used only for authenticated marketplace -> runner requests.
    skill_runner_control_api_token: str = Field(
        default="",
        validation_alias=AliasChoices(
            "SKILL_RUNNER_CONTROL_API_TOKEN",
            "MARKET_SKILL_RUNNER_CONTROL_API_TOKEN",
        ),
    )
    # Playground 每日配额：每用户每自然日最多创建的 session 数（0 = 不限制；管理员始终不受限）
    playground_daily_limit: int = Field(
        default=20,
        ge=0,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_DAILY_LIMIT", "PLAYGROUND_DAILY_LIMIT"),
    )
    # Playground 每用户同时可活跃的 session 数上限（0 = 不限制；管理员始终不受限）
    playground_max_concurrent_sessions: int = Field(
        default=3,
        ge=0,
        validation_alias=AliasChoices(
            "MARKET_PLAYGROUND_MAX_CONCURRENT_SESSIONS", "PLAYGROUND_MAX_CONCURRENT_SESSIONS"
        ),
    )
    # Playground 每用户每分钟发消息上限（0 = 不限制；管理员始终不受限）
    playground_message_rate_per_minute: int = Field(
        default=10,
        ge=0,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_MSG_RATE_PER_MIN", "PLAYGROUND_MSG_RATE_PER_MIN"),
    )
    # 每用户最多创建的组群数（0 = 不限制；特权用户始终不受限）
    max_groups_per_user: int = Field(
        default=10,
        ge=0,
        validation_alias=AliasChoices("MARKET_MAX_GROUPS_PER_USER", "MAX_GROUPS_PER_USER"),
    )
    # 每组群最多成员数（0 = 不限制；特权用户始终不受限）
    max_members_per_group: int = Field(
        default=500,
        ge=0,
        validation_alias=AliasChoices("MARKET_MAX_MEMBERS_PER_GROUP", "MAX_MEMBERS_PER_GROUP"),
    )
    # 每用户最多发布的 Skill 类资产数（Skill / SwarmSkill；0 = 不限制；系统管理员始终不受限）
    max_skills_per_user: int = Field(
        default=200,
        ge=0,
        validation_alias=AliasChoices("MARKET_MAX_SKILLS_PER_USER", "MAX_SKILLS_PER_USER"),
    )
    # Playground 多实例开关：false（默认）= 单实例，会话跟踪状态存进程内存，行为与
    # 引入本开关前完全一致；true = 状态外置 Redis（复用 REDIS_HOST 等配置，必须已配置，
    # 否则启动即报错），marketplace 可多副本部署，且支持 skill-runner 多实例的粘性路由。
    playground_multi_instance: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_MULTI_INSTANCE", "PLAYGROUND_MULTI_INSTANCE"),
    )
    # 多实例模式下会话注册记录的 Redis TTL 兜底（秒）；应 ≥ skill-runner 会话最大生命周期
    # 加余量。正常路径由 DELETE/beacon/探活清理，TTL 只兜底异常残留。
    playground_session_ttl_seconds: int = Field(
        default=7200,
        ge=60,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_SESSION_TTL", "PLAYGROUND_SESSION_TTL"),
    )
    # Playground 上传单文件字节上限（入口主闸；会话累计/数量上限在 skill-runner 侧）
    playground_upload_max_file_bytes: int = Field(
        default=5 * 1024 * 1024,
        gt=0,
        validation_alias=AliasChoices("MARKET_PLAYGROUND_UPLOAD_MAX_FILE_BYTES", "PLAYGROUND_UPLOAD_MAX_FILE_BYTES"),
    )

    # ClawHub CLI 兼容：与 marketplace 同进程，路由挂在 /api/v1
    clawhub_compat_enabled: bool = Field(
        default=True,
        validation_alias=AliasChoices("MARKET_CLAWHUB_COMPAT_ENABLED", "CLAWHUB_COMPAT_ENABLED"),
    )
    clawhub_plugin_type: str = Field(
        default="skill",
        validation_alias=AliasChoices("MARKET_CLAWHUB_PLUGIN_TYPE", "CLAWHUB_PLUGIN_TYPE"),
    )

    # 管理员批量删除资产（POST /plugins/batch-delete）单次请求数量上限。
    # 上限存在的意义：删除串行执行且含逐版本对象存储清理，过大批次会长时间
    # 占用 DB 事务与请求线程；再大的清理量应拆多次调用或走异步任务。
    admin_batch_delete_max_assets: int = Field(
        default=100,
        ge=1,
        validation_alias=AliasChoices(
            "MARKET_ADMIN_BATCH_DELETE_MAX_ASSETS", "ADMIN_BATCH_DELETE_MAX_ASSETS"
        ),
    )

    # Recommender（个性化推荐：Milvus + Redis 历史 / 下载量兜底）。默认关闭，本地部署按需开启。
    recommender_enabled: bool = Field(
        default=False,
        validation_alias=AliasChoices("MARKET_RECOMMENDER_ENABLED", "RECOMMENDER_ENABLED"),
    )
    # 首页「推荐精选」一次召回上限，再按 page/page_size 切片
    rec_list_top_k: int = Field(
        default=50,
        ge=1,
        le=2000,
        validation_alias=AliasChoices("MARKET_REC_LIST_TOP_K", "REC_LIST_TOP_K"),
    )
    # POST /recommend 公开页进程内缓存条数；Swarm 首页 top_k 更小时切前缀。改后需重启。
    rec_plaza_cache_top_k: int = Field(
        default=30,
        ge=1,
        le=500,
        validation_alias=AliasChoices("MARKET_REC_PLAZA_CACHE_TOP_K", "REC_PLAZA_CACHE_TOP_K"),
    )
    milvus_host: str = Field(
        default="127.0.0.1",
        validation_alias=AliasChoices("MARKET_MILVUS_HOST", "MILVUS_HOST"),
    )
    milvus_port: int = Field(
        default=19530,
        validation_alias=AliasChoices("MARKET_MILVUS_PORT", "MILVUS_PORT"),
    )
    milvus_collection: str = Field(
        default="skill_index",
        validation_alias=AliasChoices("MARKET_MILVUS_COLLECTION", "MILVUS_COLLECTION"),
    )
    # Optional Milvus auth (when server authorizationEnabled=true; default root/Milvus)
    milvus_user: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_MILVUS_USER", "MILVUS_USER"),
    )
    milvus_password: str = Field(
        default="",
        validation_alias=AliasChoices("MARKET_MILVUS_PASSWORD", "MILVUS_PASSWORD"),
    )
    rec_package_sync_cron: str = Field(
        default="30 * * * *",
        validation_alias=AliasChoices("MARKET_REC_PACKAGE_SYNC_CRON", "REC_PACKAGE_SYNC_CRON"),
    )
    rec_milvus_incremental_cron: str = Field(
        # 避开检索重建（每小时整点）和拉包（:30）。多副本靠 Redis 锁只跑一个。
        default="45 * * * *",
        validation_alias=AliasChoices(
            "MARKET_REC_MILVUS_INCREMENTAL_CRON",
            "REC_MILVUS_INCREMENTAL_CRON",
        ),
    )
    rec_milvus_full_cron: str = Field(
        # 避开每天 03:00 的检索重建。与增量任务共用同一把锁。
        default="15 3 * * *",
        validation_alias=AliasChoices("MARKET_REC_MILVUS_FULL_CRON", "REC_MILVUS_FULL_CRON"),
    )
    rec_redis_sync_cron: str = Field(
        default="15 * * * *",
        validation_alias=AliasChoices("MARKET_REC_REDIS_SYNC_CRON", "REC_REDIS_SYNC_CRON"),
    )
    # 服务启动时立即跑一轮离线任务（redis_sync + milvus_full）；默认开启
    rec_rebuild_on_startup: bool = Field(
        default=True,
        validation_alias=AliasChoices("MARKET_REC_REBUILD_ON_STARTUP", "REC_REBUILD_ON_STARTUP"),
    )
    redis_topk_install_key: str = Field(
        default="skill_rec:topk:install",
        validation_alias=AliasChoices("MARKET_REDIS_TOPK_INSTALL_KEY", "REDIS_TOPK_INSTALL_KEY"),
    )
    redis_user_seq_key_prefix: str = Field(
        default="skill_rec:user",
        validation_alias=AliasChoices("MARKET_REDIS_USER_SEQ_KEY_PREFIX", "REDIS_USER_SEQ_KEY_PREFIX"),
    )

    # 隐私声明：本地 Markdown（UTF-8）。默认 marketplace/privacy-statement.md；可用环境变量覆盖路径；显式置空则不再读文件
    privacy_statement_file: str = Field(
        default_factory=_default_privacy_statement_file,
        validation_alias=AliasChoices(
            "MARKET_PRIVACY_STATEMENT_FILE",
            "PRIVACY_STATEMENT_FILE",
        ),
    )
    # 上传指南：本地 Markdown（UTF-8）。默认 marketplace/publish-guide.md；显式置空则页面为空
    publish_guide_file: str = Field(
        default_factory=_default_publish_guide_file,
        validation_alias=AliasChoices(
            "MARKET_PUBLISH_GUIDE_FILE",
            "PUBLISH_GUIDE_FILE",
        ),
    )

    @field_validator("system_admin_user", mode="before")
    @classmethod
    def _normalize_system_admin_user(cls, v: object) -> str:
        s = "" if v is None else str(v).strip()
        return s or "system_admin"

    def model_post_init(self, __context: object) -> None:
        skill_engine = (self.skill_review_engine or "legacy").strip().lower()
        if skill_engine not in {"legacy", "agentos"}:
            logger.warning("unknown MARKET_SKILL_REVIEW_ENGINE=%r, using legacy", skill_engine)
            skill_engine = "legacy"
        self.skill_review_engine = skill_engine
        self.system_admin_token = _secret_from_env_or_file(self.system_admin_token, "SYSTEM_ADMIN_TOKEN")
        self.redis_password = _secret_from_env_or_file(self.redis_password, "MARKET_REDIS_PASSWORD")
        self.gitcode_oauth_client_secret = _secret_from_env_or_file(
            self.gitcode_oauth_client_secret,
            "MARKET_GITCODE_OAUTH_CLIENT_SECRET",
            "GITCODE_OAUTH_CLIENT_SECRET",
        )
        self.github_oauth_client_secret = _secret_from_env_or_file(
            self.github_oauth_client_secret,
            "MARKET_GITHUB_OAUTH_CLIENT_SECRET",
            "GITHUB_OAUTH_CLIENT_SECRET",
        )
        self.agentos_oauth_client_secret = _secret_from_env_or_file(
            self.agentos_oauth_client_secret,
            "MARKET_AGENTOS_OAUTH_CLIENT_SECRET",
            "AGENTOS_OAUTH_CLIENT_SECRET",
        )
        self.skill_model_default_api_key = _secret_from_env_or_file(
            self.skill_model_default_api_key,
            "MARKET_SKILL_MODEL_DEFAULT_API_KEY",
            "SKILL_MODEL_DEFAULT_API_KEY",
        )
        self.skill_review_model_api_key = _secret_from_env_or_file(
            self.skill_review_model_api_key,
            "MARKET_SKILL_REVIEW_MODEL_API_KEY",
            "SKILL_REVIEW_MODEL_API_KEY",
        )
        self.agentos_scan_auth_token = _secret_from_env_or_file(
            self.agentos_scan_auth_token,
            "SCANNER_AGENTOS_AUTH_TOKEN",
        )
        self.milvus_password = _secret_from_env_or_file(
            self.milvus_password,
            "MARKET_MILVUS_PASSWORD",
            "MILVUS_PASSWORD",
        )
        self.skill_runner_control_api_token = _secret_from_env_or_file(
            self.skill_runner_control_api_token,
            "SKILL_RUNNER_CONTROL_API_TOKEN",
            "MARKET_SKILL_RUNNER_CONTROL_API_TOKEN",
        )

    class Config:
        env_prefix = "MARKET_"
        env_file = "../../../.env"
        case_sensitive = False
        extra = "ignore"


def parse_review_admin_usernames_value(raw: str) -> list[str]:
    """解析 MARKET_REVIEW_ADMIN_USERNAMES：逗号分隔，或 JSON 数组（与 GitCode login 精确匹配）。"""
    s = (raw or "").strip()
    if not s:
        return []
    if s.startswith("["):
        try:
            data = json.loads(s)
        except json.JSONDecodeError:
            return []
        if isinstance(data, list):
            return [str(x).strip() for x in data if str(x).strip()]
        return []
    return [p.strip() for p in s.split(",") if p.strip()]


settings = Settings()
