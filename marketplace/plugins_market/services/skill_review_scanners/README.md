# SecurityScanner Plugin Architecture

`SecurityScanner` 是 skill_review 模块的安全扫描器插件协议。任何第三方安全扫描引擎可以通过实现该协议作为插件接入 skill_review 审核流程，实现可插拔的安全扫描能力。

## 目录结构

```
marketplace/plugins_market/services/skill_review_scanners/
├── __init__.py     # 公开导出 SecurityScanner 协议 + 数据类 + ScannerRegistry
├── base.py         # SecurityScanner Protocol + 4 个数据类定义
├── registry.py     # ScannerRegistry + build_default_registry()
├── agentos/        # agentos scanner 实现（Phase 2）
└── README.md       # 本文档
```

## 架构概览

以下 ASCII 图展示 scanner 插件在 skill_review 审核流程中的位置：

```
┌──────────────────────────────────────────────────────────────────┐
│                        skill_review 审核流程                        │
│                                                                   │
│  ┌──────────────┐    ┌──────────────────┐    ┌────────────────┐   │
│  │ 主审核引擎      │    │  Scanner 循环     │    │ 结果聚合         │   │
│  │ (5-engine      │───→│ _run_enabled_    │───→│ aggregate_     │   │
│  │  pipeline)     │    │ scanners()       │    │ review_result  │   │
│  └──────────────┘    └────────┬─────────┘    └────────┬───────┘   │
│                               │                        │          │
│                               ▼                        ▼          │
│                     ┌─────────────────┐     ┌──────────────────┐  │
│                     │ ScannerRegistry  │     │ _set_review_     │  │
│                     │ get_enabled()    │     │ completed_merged │  │
│                     └────────┬────────┘     └────────┬─────────┘  │
│                              │                       │            │
│                              ▼                       ▼            │
│                     ┌─────────────────┐     ┌──────────────────┐  │
│                     │ SecurityScanner  │     │ raw_output_json  │  │
│                     │ Protocol impls  │     │ .scanner_metadata│  │
│                     └─────────────────┘     └──────────────────┘  │
└──────────────────────────────────────────────────────────────────┘

         ┌─ Scanner A ──┐
         │ scan()       │──── ScannerResult ──→ map_finding_to_review_draft() ──→ ReviewFindingDraft
         └──────────────┘
         ┌─ Scanner B ──┐
         │ scan()       │──── ScannerResult ──→ map_finding_to_review_draft() ──→ ReviewFindingDraft
         └──────────────┘
              │
              │ 每个 scanner 独立执行；任一失败 → 审核失败
              ▼
         ScannerMetadataMap ──→ raw_output["scanner_metadata"] = {...}
```

### 关键设计原则

- **可插拔**：skill_review 对具体 scanner 零认知，仅通过 `SecurityScanner` 协议交互
- **失败阻断**：已启用的 scanner 抛异常或返回 `success=False` → 整个审核标记失败，不发布
- **零侵入默认行为**：scanner 默认禁用 → skill_review 行为与未接入时一致
- **异步扫描**：`scan()` 是 async 方法，通过 `asyncio.run()` 在主审核的 daemon thread 中执行

## SecurityScanner 协议

`base.py` 定义了 `SecurityScanner` Protocol（6 个必须实现的成员）：

```python
class SecurityScanner(Protocol):
    """通用安全扫描器协议。skill_review 通过此协议与具体 scanner 解耦。"""

    @property
    def name(self) -> str: ...
    @property
    def display_name(self) -> str: ...
    @property
    def source_type(self) -> str: ...
    def is_available(self) -> bool: ...
    async def scan(self, context: ScannerContext) -> ScannerResult: ...
    def map_finding_to_review_draft(self, finding: ScannerFinding) -> ReviewFindingDraft: ...
```

### 协议成员说明

| 成员 | 类型 | 说明 |
|------|------|------|
| `name` | `str` property | scanner 内部标识名（小写 snake_case，如 `"agentos"`） |
| `display_name` | `str` property | 人类可读的展示名（如 `"AgentOS Skill Scanner"`） |
| `source_type` | `str` property | 来源类型标识，固定值 `"scanner"`，写入 findings 的 source_type 字段 |
| `is_available()` | `() -> bool` | 检测依赖/配置是否就绪；返回 False 时该 scanner 被跳过 |
| `scan()` | `async (ScannerContext) -> ScannerResult` | 核心扫描方法，永远不抛异常（所有异常转为 `ScannerResult(success=False, error=...)`） |
| `map_finding_to_review_draft()` | `(ScannerFinding) -> ReviewFindingDraft` | 将 scanner 原生 finding 映射为 skill_review 的 ReviewFindingDraft |

### 协议强制约束

1. **`scan()` 永远不抛异常**：所有运行时异常必须捕获并返回 `ScannerResult(success=False, error=..., error_type=...)`。协议违背仅作为兜底（框架有外层 try/except）。
2. **`is_available()` 必须是轻量检查**：不执行实际扫描，只检查依赖和配置是否就绪。
3. **`source_type` 必须返回 `"scanner"`**：这是前端识别 scanner 来源的依据。

## 数据类

### ScannerContext

扫描上下文，由 skill_review 框架在调用 `scan()` 前构建：

```python
@dataclass
class ScannerContext:
    skill_dir: Path      # 技能包 ZIP 归档路径（扫描服务自行解压）
    asset_id: str        # 资产 ID
    version: str         # 版本号
    scan_id: str         # 扫描唯一 ID（如 "scan_{asset_id}_{version}_{timestamp}"）
    started_at_ms: int   # 扫描开始时间戳（毫秒）
    target_kind: str = "skill"  # 目标类型（"skill" / "package"），由 skillhub 依据资产自身类型决定
```

`target_kind` 是可选字段（默认 `"skill"`）。skillhub 已通过资产记录的类型知道
目标是 skill 还是 package，因此把它随上下文一起交给 scanner：scanner 无需
再看目录内容去猜。不关心该字段的其他 scanner 实现无需任何改动。

### ScannerFinding

scanner 返回的单个发现：

```python
@dataclass
class ScannerFinding:
    finding_id: str        # 发现 ID（scanner 内部唯一）
    severity: str          # scanner 原生严重度（如 "critical"/"high"/"medium"/"low"）
    confidence: float      # 置信度 0.0~1.0
    file_path: str | None  # 关联文件路径（可选）
    line_number: int | None# 关联行号（可选）
    evidence: str | None   # 证据文本（可选）
    title: str             # 标题
    description: str       # 详细描述
    extra: dict            # 额外数据（默认 {}）
```

### ScannerAuditEvent

扫描过程中的审计事件（用于调试和审计追踪）：

```python
@dataclass
class ScannerAuditEvent:
    event_type: str     # 事件类型（如 "scan", "download", "parse"）
    action: str         # 具体动作（如 "file_opened", "api_call"）
    payload: dict       # 事件载荷（默认 {}）
```

### ScannerResult

`scan()` 的返回值：

```python
@dataclass
class ScannerResult:
    scanner_name: str             # scanner 名称
    success: bool                 # 扫描是否成功
    findings: list[ScannerFinding] # 发现的列表
    audit_events: list[ScannerAuditEvent]  # 审计事件列表
    metadata: dict                # 扫描元数据（默认 {}）
    error: str | None             # 错误消息（成功时为 None）
    error_type: str | None        # 错误类型（如 "connection_error"）
```

## ScannerRegistry

`ScannerRegistry` 管理所有注册的 scanner 实例：

```python
class ScannerRegistry:
    def __init__(self, scanners: list[SecurityScanner]):
        # 以 scanner.name 为 key 建立映射

    def get_enabled(self) -> list[SecurityScanner]:
        """返回所有 is_available()=True 的 scanner"""

    def get_scanner(self, name: str) -> SecurityScanner | None:
        """按名称查找 scanner，未注册返回 None"""

    def all_names(self) -> list[str]:
        """返回所有注册的名称（不论可用性）"""
```

### build_default_registry()

`build_default_registry()` 构建默认 registry，动态 import 各 scanner 实现：

```python
def build_default_registry() -> ScannerRegistry:
    scanners: list[SecurityScanner] = []
    try:
        from plugins_market.services.skill_review_scanners.agentos import AgentosScanner
        scanners.append(AgentosScanner())
    except ImportError:
        pass
    return ScannerRegistry(scanners)
```

**当前状态**：`build_default_registry()` 始终注册 `agentos` scanner；`SCANNER_AGENTOS_ENABLED` 未设置或为 false 时 `get_enabled()` 返回 `[]`，主审查流程不会发起任何扫描。

## 配置

### 前置条件

`agentos` scanner 以 HTTP 服务方式接入，skillhub 不导入其 Python 包。需要先独立部署
`security-skill-scan` 服务（默认 `http://127.0.0.1:8000`），再设置
`SCANNER_AGENTOS_ENABLED=true` 与 `SCANNER_AGENTOS_URL`。

服务端必须以单 worker 运行（扫描状态保存在进程内存中）；skillhub 扫描超时后会调用
`DELETE /scans/{scan_id}` 取消服务端任务。

### 环境变量

scanner 配置通过 `SCANNER_<NAME>_*` 环境变量控制：

| 环境变量 | 说明 | 默认值 |
|----------|------|--------|
| `SCANNER_<NAME>_ENABLED` | 启用 scanner（`true`/`1`/`yes`） | 未设置 = 禁用 |
| `SCANNER_<NAME>_URL` | scanner 服务基地址 | 空（启用后为空会导致审核失败） |
| `SCANNER_<NAME>_TIMEOUT_SECONDS` | 单次扫描总超时秒数 | `300` |
| `SCANNER_<NAME>_POLL_INTERVAL_SECONDS` | 轮询扫描结果的间隔 | `1.0` |
| `SCANNER_<NAME>_CONNECT_TIMEOUT_SECONDS` | 建立连接超时 | `5.0` |
| `SCANNER_<NAME>_AUTH_TOKEN` | 可选 Bearer token | 空 |

示例：

```bash
export SCANNER_AGENTOS_ENABLED=true
export SCANNER_AGENTOS_URL=http://127.0.0.1:8000
export SCANNER_AGENTOS_TIMEOUT_SECONDS=600
```

### ScannerConfigEntry

配置在 Python 中解析为 `ScannerConfigEntry` dataclass：

```python
@dataclass
class ScannerConfigEntry:
    enabled: bool = False
    timeout_seconds: int = 300
    url: str = ""
    auth_token: str = ""
    poll_interval_seconds: float = 1.0
    connect_timeout_seconds: float = 5.0
```

配置存储在 `Settings.skill_review_scanners: dict[str, ScannerConfigEntry]`，通过 `get_settings().skill_review_scanners` 访问。

**当前状态**：未设置任何 `SCANNER_*_ENABLED` 时，`skill_review_scanners` 为空 dict；设置后按环境变量动态生成。

