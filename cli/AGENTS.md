# cli（agentichub 命令行工具）代码路标与硬约束

## 1. 跨父目录双包打包结构与残留空壳禁区

- **单 wheel 收录双目录**：发行配置位于 `cli/openjiuwen_agentichub/pyproject.toml`（包名 `openjiuwen-agentichub`，入口命令 `agentichub`）。它通过 `[tool.setuptools.packages.find] where = [".", ".."]` 把父级同层的共享库 `cli/cli_core/` 一并打入同一个 wheel（`cli_core` 不单独发布）。
- **历史重命名残留目录勿碰**：`cli/openjiuwen_plugin/` 与 `cli/tests/` 仅残留旧版未清理的 `__pycache__/*.pyc`，**没有任何 `.py` 源码**。所有现行实现均在 `cli/cli_core/` 与 `cli/openjiuwen_agentichub/`（单测在 `cli/openjiuwen_agentichub/tests/`），严禁往上述残留目录新建文件。

## 2. 主调用链与配置/鉴权唯一复用入口

- **调用主链路**：
  `openjiuwen_agentichub/main.py:main()` → `openjiuwen_agentichub/parsers.py:build_parser()`（复用 `cli_core/cli_args.py` 注册公共参数）→ `cli_core/handlers.py:COMMAND_HANDLERS` 分发：
  - 本地脚手架、清单校验、打包与解压安装：`cli_core/plugin.py`（Pydantic Schema 在 `cli_core/schemas/plugin.py`）。
  - 远端市场检索、详情、上传、导入、下载与删除：`cli_core/market.py`。
- **配置、鉴权与终端安全强制复用（严禁另起炉灶）**：
  - **Market 地址解析**：必须统一调用 `cli_core/handlers.py:_cli_effective_market_url` / `_cli_resolve_market_url`（仅从 `--market-url` 或环境变量 `OPENJIUWEN_MARKET_URL` 读取，**安全设计上严禁在代码里硬编码任何默认服务端 URL**）。
  - **双令牌互斥鉴权**：发布与删除等写操作必须复用 `_cli_resolve_publish_auth` / `_cli_resolve_delete_auth`（用户令牌 `--token` / `OPENJIUWEN_USER_TOKEN` 与系统令牌 `--system-token` / `OPENJIUWEN_SYSTEM_TOKEN` **严格二选一互斥**），HTTP 请求头统一由 `cli_core/market.py:_cli_request_headers` 组装（含 `User-Agent`、`X-Checksum-SHA256`、`Authorization` 或 `X-System-Token`）。
  - **终端转义注入防护**：打印服务端返回或包内不可信文本前，必须调用 `cli_core/utils.py:sanitize_terminal_text` 清洗控制字符。

## 3. 高频改动触点与跨端耦合暗坑

- **新增子命令的 4 个固定触点**：
  1. `cli_core/cli_args.py`（公共参数）与 `openjiuwen_agentichub/parsers.py`（注册 subparser）；
  2. `cli_core/plugin.py`（本地操作）或 `cli_core/market.py`（HTTP 交互）+ `cli_core/schemas/plugin.py`（请求/响应模型）；
  3. `cli_core/handlers.py` 实现 `handle_*` 并登记进 `COMMAND_HANDLERS`；
  4. 在 `openjiuwen_agentichub/tests/test_openjiuwen_agentichub.py` 补充单测。
- **列表查询默认过滤陷阱（按 ID 精确查找必带全类型）**：
  后台 `/api/v1/plugins` 列表接口在未传 `plugin_type` 时**默认只返回 `skill` 与 `swarmskill`**！因此在 `cli_core/market.py` 中按 `asset_id` 精确查详情或删除时，必须显式传入 `_MARKET_LIST_ALL_PLUGIN_TYPES`（涵盖全部 7 类）。若新增资产类型，必须同步更新：
  - `cli_core/plugin.py` 的 `SUPPORTED_PLUGIN_TYPES` 与 `_AGENT_MANIFEST_PACKAGE_TYPE`
  - `cli_core/market.py` 的 `_MARKET_LIST_ALL_PLUGIN_TYPES` 及 `_market_translate_message_for_cli` 报错文案映射
  - 后台 `marketplace/plugins_market/validation/` 对应校验器

## 4. 本机实测验证与打包命令（Windows 8.3 短路径避坑）

**Windows `ADMINI~1` 短路径陷阱**：Windows 默认临时目录常为 `C:\Users\ADMINI~1\...`（DOS 8.3 短名），而 `plugin_install` 返回 `.resolve()` 展开后的长路径（`Administrator`），直接运行单测会导致 3 条路径相等断言失败。

- **运行全量单测前必须把 `TMPDIR` 指向完整长路径**（且新写临时目录路径断言时两边均须 `.resolve()`）：
  ```powershell
  $env:PYTHONUTF8="1"; $env:TMPDIR="C:\Users\Administrator\AppData\Local\Temp"
  uv run --directory cli/openjiuwen_agentichub --with pytest pytest -q
  ```
- **构建 wheel 验证双包（`openjiuwen_agentichub` + `cli_core`）打包完整性**：
  ```powershell
  uvx --from build pyproject-build cli/openjiuwen_agentichub
  ```
