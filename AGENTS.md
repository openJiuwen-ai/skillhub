# SkillHub (openJiuwen Agentic Hub) 仓库工程约束与路标

## 1. 核心开发纪律（写代码前先自检）

- **单一职责与强制复用（严禁重复造轮子）**：保持模块职责单一、边界清晰。动手写逻辑前必须先检索并复用各端既有的基础设施模块——例如读取配置必须走既有配置模块（后台 `plugins_market.core.config:settings`、前端 `src/api/config.ts` & `src/config/environment.ts`、CLI `cli_core/handlers.py` 参数解析器），**严禁在业务代码中自行散落 `os.getenv`、重读 `.env`、裸建 HTTP 客户端或重写已有校验器**。
- **最小修改与变更规模熔断（严控改动半径）**：每次修改严格收敛在当前任务直接关联的最小范围内，绝不顺手重构或格式化周边无关代码。
  - **10 行常态基准**：绝大多数 Bug 修复在找准根因后，核心实现改动应控制在 **10 行以内**（配套单测除外）。
  - **100 行方案熔断**：若一个 Bug 级修复的实现改动预计或实际**超过 100 行**，极大概率是找错了抽象/拦截层级或在表象上叠补丁——**必须立即停下重新审视根因与方案正确性**，向开发者说明并获确认前不得继续堆砌代码。

## 2. 多端拓扑与跨端强同步契约（改一端必查关联端）

本仓包含 4 个独立进程/制品，进入对应目录时会自动叠加其子目录 `AGENTS.md`：
- `marketplace/`：FastAPI 主后台服务（含 `plugins_market` 业务主干 + `skill_review` / `retrieval` / `dispatch` / `recommender` 子包）。
- `frontend/`：React 18 + Vite + MUI 前端（生产由 Nginx 托管并反代 `/api`）。
- `cli/`：`openjiuwen-agentichub` 命令行工具（`agentichub` 命令，由 `openjiuwen_agentichub/` 与共享库 `cli_core/` 合并打包）。
- `skill-runner/`：独立的 Playground 在线试跑服务。**进程隔离红线**：`marketplace` 仅通过 `plugins_market/routers/playground_proxy.py` 以 HTTP 反代 `/api/v1/playground/*` 到 `skill-runner`，**严禁**在 `marketplace` 进程内直接 import `skill-runner` 或 `agent-core`（根 `conftest.py` 仅在测试期动态注册 `skill_runner` 模块名）。

**跨端镜像逻辑（修改以下任一处，必须核对其他端是否同步）**：
1. **七类资产清单与压缩包校验**（`skill`、`swarmskill`、`agent-plugin`、`agent-mcp`、`agent-template`、`agent-group`、`system-plugin`）：
   - 后台权威校验与拆包：`marketplace/plugins_market/validation/` + `plugins_market/imports/`
   - CLI 本地校验与打包：`cli/cli_core/plugin.py` + `cli/cli_core/schemas/plugin.py`（注意 `cli_core/market.py:_market_translate_message_for_cli` 用正则匹配后台中文报错文本翻成英文，改后台发布报错文案须核对 CLI 正则）
   - 前端浏览器组包与嗅探：`frontend/src/utils/{buildSkillPublishZip,detectAgentPublishZip,publishZip}.ts`
2. **Git 仓库接入 URL 与子路径安全规则**：
   - 后台 `marketplace/plugins_market/utils/{git_url_safety,git_skills_subpath_rules}.py` ⇄ 前端 `frontend/src/utils/{gitUrlSafety,gitSkillsSubpathSafety}.ts`
3. **MySQL 表结构变更双轨同步**：
   - 后台启动虽调用 SQLAlchemy `Base.metadata.create_all`，但它**不会给已存表 `ALTER TABLE` 加列或改索引**。任何表结构变更必须同步新增 `sql/incremental/<version>/` 与 `sql/rollback/<version>/`（新建核心表同步更新 `sql/baseline/`）。

## 3. 全局环境、编码与安全底线

- **根 `.env` 共享机制与密钥禁令**：后台 `marketplace/main.py` 与前端 `frontend/vite.config.ts`（`envDir = '..'`）均直接读取**仓库根目录 `.env`**（不要在子目录乱建 `.env`）。**严禁读取、打印或提交含真实凭证的 `.env`**；新增配置项必须同步写入 `.env.example`（或 `skill-runner.env.example`）并附说明。
- **Windows 编码与文件头规范**：在 Windows 下运行任何 Python 测试或脚本前必须设 `$env:PYTHONUTF8="1"`，新写文件 I/O 必须显式指定 `encoding="utf-8"`。新建源码文件顶部保留华为版权声明（`Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.`）。
