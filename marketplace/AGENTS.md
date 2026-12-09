# marketplace（后台服务）代码路标与硬约束

## 1. 配置与基础设施强制复用入口（严禁私自造轮子）

- **配置唯一入口**：所有主业务配置统一在 `plugins_market/core/config.py` 的 `Settings(BaseSettings)` 定义（通过 `AliasChoices` 兼容 `MARKET_*` 与短环境变量名），业务代码只准导入单例 `from plugins_market.core.config import settings`，**严禁**在 router / service / repository 中自行调用 `os.getenv` 或重读 `.env`。（算法子系统独立配置分别复用 `recommender/shared/config.py` 与 `retrieval/retrieval/service/config.py`）。
- **公共底座模块（必须直接调用，禁止重复实现）**：
  - 数据库会话与连接池：`plugins_market/core/database.py`（`SessionLocal` / `engine`）与 `core/db_pool.py`
  - S3 / MinIO / 华为云 OBS 存储：`plugins_market/core/s3_storage_client.py`（`get_storage_client()`）
  - Redis / DCS 缓存与限流：`plugins_market/core/redis_client.py`、`core/cache.py`、`core/rate_limit.py`
  - OAuth 会话与管理员鉴权：`plugins_market/core/auth.py`、`core/oauth_session_store.py`、`core/review_admins.py`、`core/viewer_context.py`
  - 统一错误响应、审计与脱敏日志：`plugins_market/core/errors.py`、`core/audit.py`（失败写操作走 `core/audit_failed.py`）、`core/logging.py:get_logger`、`core/log_redaction.py`

## 2. 主调用链与内部子包边界

- **HTTP 业务主干（`plugins_market/`）**：
  `main.py`（加载根 `../.env`、`lifespan` 建表、恢复中断的 Git 同步源、初始化索引与定时任务）→ `plugins_market/routers/register.py:router_register()`（统一挂载 `/api/v1`，鉴权挂 `/api/v1/auth`）→ `routers/*.py` → `services/*.py` → `repositories/*.py` → `models/*.py`。
- **同级专职子包（按桥接层调用，勿跨层乱耦合）**：
  - `skill_review/`：资产包多引擎静态与语义安全审核（`engines/{rule,facet,behavior,semantic}/` → `aggregation/`），仅经 `plugins_market/services/skill_review*.py` 接入。
  - `retrieval/` 与 `dispatch/`：目录树/BM25/Embedding 索引构建与渐进式检索，业务桥接层在 `plugins_market/retrieval/`。
  - `recommender/`：在线推荐（Milvus + MMR）与离线 `package_sync` / `redis_sync` 任务，业务桥接层在 `plugins_market/recommender/`。
  - `plugins_market/clawhub_compat/`：ClawHub 兼容协议层，由 `settings.clawhub_compat_enabled` 开关控制。

## 3. 高频改动触点与代码级暗坑

- **`retrieval/` 裸顶层导入与 Docker 打包陷阱**：
  `retrieval/` 内部历史代码使用裸导入（如 `from indexing.workflows.artifacts import ...`、`from shared.storage import ...`），依赖 `main.py` 启动时把 `retrieval` 父目录置入 `sys.path`，且 `../docker/Dockerfile.skillhub-backend` 专门将 `/app/retrieval` 独立拷贝并 `rm -rf /app/site-packages/retrieval`。**严禁**在 `marketplace/` 下新建名为 `indexing`、`shared` 等会与 `retrieval/` 内部裸导入冲突的包。
- **推荐路由关闭态兜底不可删**：
  在 `plugins_market/routers/register.py` 中，当 `settings.recommender_enabled` 为 `False` 时仍必须挂载 `routers/recommender_disabled.py`（按 `install_count` 返回卡片），否则外部 Swarm 预热请求 `POST /api/v1/recommend` 会直接 `404`。
- **ORM 建表注册顺序与增量 SQL 双写**：
  - 新增 SQLAlchemy Model 必须在 `main.py` 执行 `Base.metadata.create_all(bind=engine)` **之前**被导入（注意 `models/playground_usage.py` 刻意仅在 `settings.playground_enabled` 开启时动态导入，避免关闭态建空表）。
  - 修改已有表字段、唯一约束或索引时，`create_all` 不会生效，**必须同步在 `../sql/incremental/<version>/` 与 `../sql/rollback/<version>/` 编写成对的 DDL/DML 脚本**。
- **默认站点 Markdown 双环境路径**：
  `privacy-statement.md`、`publish-guide.md`、`publish-guide.en.md` 由 `core/config.py:_default_marketplace_markdown` 兼容源码目录与 Docker `/app/` 根目录；若新增同类默认 Markdown 文件，必须同步在 `../docker/Dockerfile.skillhub-backend` 增加 `COPY`。
- **启动期 LLM 配置 ASCII 预检勿删**：
  `main.py:_skill_tag_llm_config_status` 专门校验解密后的 API Key 与 Base URL 必须为纯 ASCII（防止把 `.env` 行尾中文注释误读进环境变量导致 HTTP 头编码崩溃；同时允许本地 vLLM/Ollama 使用空 key）。

## 4. 本机跑测试的必知陷阱（`sys.modules` Mock 污染）

**致命陷阱**：`plugins_market/tests/conftest.py` 在导入时会向全局 `sys.modules` 注入 `MagicMock()` 桩掉 `skill_review` 及 `skill_review.model`！**绝对禁止在同一次 `pytest` 命令中同时收集 `plugins_market/tests` 与 `skill_review/tests`（或 `marketplace/tests`）**，否则必报 `ModuleNotFoundError: 'skill_review.model' is not a package`。

必须在仓库根目录下使用 `marketplace\.venv` **分进程独立运行**各测试集：

```powershell
$env:PYTHONUTF8="1"; $env:PYTHONPATH="D:\git\skillhub\marketplace"

# 1. 跑 plugins_market 业务单测（按改动定向选对应 test_*.py）
& "D:\git\skillhub\marketplace\.venv\Scripts\python.exe" -m pytest marketplace/plugins_market/tests/<test_xxx.py> -q

# 2. 单独进程跑 skill_review 引擎单测
& "D:\git\skillhub\marketplace\.venv\Scripts\python.exe" -m pytest marketplace/skill_review/tests -q
& "D:\git\skillhub\marketplace\.venv\Scripts\python.exe" -m pytest marketplace/tests -q

# 3. 单独进程跑 recommender / dispatch 单测
& "D:\git\skillhub\marketplace\.venv\Scripts\python.exe" -m pytest marketplace/recommender/tests -q
& "D:\git\skillhub\marketplace\.venv\Scripts\python.exe" -m pytest marketplace/dispatch/tests -q
```
