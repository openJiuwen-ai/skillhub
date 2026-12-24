# SkillHub 业务与接口规范

本文记录当前 Java 版的资产发布、审核、展示、下载与群组授权规则，以本仓库实现为准。[openJiuwen SkillHub enterprise-dev](https://atomgit.com/openJiuwen/skillhub/tree/enterprise-dev) 仅作为业务对照，相关差异和后续事项单独列出。

参考基线为提交 `0d55ee969d2fa409b4322eace67252fdf9700ab6`，本地核对分支为 `release/20261224`。下文分别说明共同业务规则、Java 版现状和待对齐项；待对齐项不代表接口已支持。Java 版请求与响应见 [资产接口参考](../API参考/资产接口参考.md)，公共协议见 [公共能力规范](公共能力规范.md)。

## 1. 参考来源与适用范围

上游主要参考文档：

| 文档 | 对齐内容 |
|---|---|
| [Agent 资产](https://atomgit.com/openJiuwen/skillhub/blob/0d55ee969d2fa409b4322eace67252fdf9700ab6/docs/zh/5.%20开发指南/Agent资产.md) | 类型编码、包入口、版本与资源校验边界 |
| [Agent 资产审核机制](https://atomgit.com/openJiuwen/skillhub/blob/0d55ee969d2fa409b4322eace67252fdf9700ab6/docs/zh/5.%20开发指南/Agent资产审核机制.md) | 发布校验、审查、人工审核与上架的区别 |
| [角色与权限](https://atomgit.com/openJiuwen/skillhub/blob/0d55ee969d2fa409b4322eace67252fdf9700ab6/docs/zh/4.%20用户指南/角色与权限.md) | 访客、发布者、审核员与管理能力 |
| [群组管理](https://atomgit.com/openJiuwen/skillhub/blob/0d55ee969d2fa409b4322eace67252fdf9700ab6/docs/zh/4.%20用户指南/群组管理.md) | 资产归属、成员关系与群组授权 |
| [API 接口参考](https://atomgit.com/openJiuwen/skillhub/blob/0d55ee969d2fa409b4322eace67252fdf9700ab6/docs/zh/7.%20API参考/openJiuwen-Agentic-Hub-接口参考.md) | 市场、发布、版本、文件、制品与审核接口 |

首批覆盖当前 Java 版的六类资产。上游基线另有 `system-plugin`、`app`、SkillPack 兼容发布、ClawHub、CLI 和在线体验等能力，不能据此宣称 Java 版已经支持。

## 2. 资产与包规范

### 2.1 类型编码

| 产品名称 | Java `assetType` | 上游 `plugin_type` | 内容入口 |
|---|---|---|---|
| Skill | `skill` | `skill` | `SKILL.md` |
| SwarmSkill | `swarmskill` | `swarmskill` | `SKILL.md` 的团队类型与角色声明 |
| 插件 | `agent-plugin` | `agent-plugin` | `manifest.json`，`package_type=plugin` |
| 连接器 | `agent-mcp` | `agent-mcp` | `manifest.json`，`package_type=mcp` |
| 专家 | `agent-template` | `agent-template` | `manifest.json`，`package_type=agent_template` |
| 专家团 | `agent-group` | `agent-group` | `manifest.json`，`package_type=agent_group` |

发布者身份来自已校验的登录用户。包内 `author`、请求中的用户名称或客户端角色标记均不能替代登录身份。包名、版本、实际类型由服务端解析 ZIP 得到，追加版本不得改变已有资产的包名与类型。

### 2.2 普通 Skill：上游规则与当前格式

上游允许只包含 `SKILL.md` 和资源的工作目录，也允许唯一的 Skill 子目录。`SKILL.md` 必须有 YAML frontmatter，包含非空 `name`、`description`；`name` 最长 64 字符，使用小写字母、数字及单个连字符。CLI 可补充市场元数据，工作目录不强制包含 `plugin.yaml`。

**当前 Java 版要求上传完整 ZIP，并使用以下平铺格式：**

```text
example-skill.zip
├── plugin.yaml
├── SKILL.md
└── scripts/
    └── main.py
```

- `plugin.yaml` 和 `SKILL.md` 必须直接位于 ZIP 根目录且唯一，不接受旧外层目录或混合布局。
- `plugin.yaml` 必填 `name`、`version`、`display_name`、`description`、`runtime.type=skill`、`metadata.author`，以及指向真实文件的 `entry` 和数组 `input.params`（可为空）。
- `name` 当前最长 128 字符，版本当前为最长 50 字符的 `x.y.z` 三段数字；`SKILL.md.name` 必须与之相同，声明版本时也必须一致。
- 普通 Skill 不得声明团队 `kind` 或 `roles`。输入参数需有唯一名称、受支持的类型及描述。
- 完整约束由 `PackageInspectionEngine`、`PackageLayout` 与 `SkillFlatPackageFormat` 执行。

因此，上游可发布的纯 `SKILL.md` 包不能直接视为当前 Java 版的合法上传包。支持该格式需要同步调整上传、草稿送审和审核内置扫描，见第 7 节。

### 2.3 SwarmSkill 与 Agent 资产

上游 SwarmSkill 使用 `kind: swarm-skill`，至少两个角色，各角色 `id` 非空且唯一。Java 版也检查角色数量和唯一性，并兼容 `team-skill`；市场包装的 `runtime.type` 仍为 `skill`。

Java 版除普通 Skill 外的五类资产当前保留外层目录：`<outer>/plugin.yaml` 与 `<outer>/<name>/`；SwarmSkill 的 `SKILL.md`、Agent 资产的 `manifest.json` 位于内层。Agent 清单的类型、标识、版本必须与市场元数据一致。

上游允许 Agent 原生裸包按表单信息自动包装，并将运行时资源是否齐套留给消费端。Java 版目前仍检查声明的资源文件、专家的 persona/model 及专家团引用等，不能承诺与上游裸包或缺失资源包兼容。

### 2.4 发布校验边界

共同规则是检查 ZIP 结构、路径安全、元数据一致性和危险内容。预校验成功不预留资产名或版本；正式保存仍需重新校验并处理并发冲突。

Java 版默认压缩体积和实际解压体积分别不超过 512 MiB，普通文件最多 1000 个，压缩比最多 50；限制可通过 `skillhub.validation.*` 在允许范围内配置。校验结果返回相对路径、大小、文件及整包摘要，不返回配置正文、临时绝对路径或存储凭据。静态校验不会执行包内代码。

## 3. 发布、审查、审核与上架

四个概念须区分：发布校验验证上传包；审查/扫描检查风险；人工审核由审核员决策；上架才使合格版本进入对外访问范围。发布接口返回成功仅表示送审已受理。

上游在审查开关开启时，对 Skill/SwarmSkill 先审查再人工审核；审查关闭时及其他 Agent 类型直接进入人工审核。系统 Token 发布另有免审路径。

**Java 版当前所有六类资产送审都先执行固定内置扫描，可追加配置的外部扫描节点，无上游系统 Token 免审发布入口。**

| 层次 | Java 编码 | 语义 |
|---|---|---|
| 资产生命周期 | `draft / published / offline / deprecated` | 资产整体状态 |
| 版本审核状态 | `DRAFT / PENDING / APPROVED / REJECTED` | 草稿、待审核、通过、驳回 |
| 版本发布结果 | `pending / success / failed / offline` | 当前版本发布结果 |
| 审核记录状态 | `scanning / pending / approved / rejected` | 扫描、待人工处理、审结 |
| 扫描节点状态 | `pending / running / done / failed` | 单个扫描节点执行状态 |

处理规则：

1. 草稿保存为 `DRAFT + pending`，不生成审核记录；草稿送审转换为 `PENDING + pending`，审核记录初始为 `scanning`。
2. 内置扫描失败会阻塞审核通过，不自动驳回，也不能重试该内置节点；审核员可手工驳回。失败的外部节点可通过专门接口重试。
3. 符合审核条件后进入 `pending`，人工通过后版本为 `APPROVED + success`，驳回为 `REJECTED + failed`；驳回必须填写原因。
4. 已审结记录保留历史快照，不能把重复通过、重复驳回或上游的改判行为当作当前接口支持。
5. 当前仅从未送审的上传草稿资产可以继续保存或提交草稿；已有已发布上传资产的更新直接上传新版本送审。同资产同版本不得覆盖。

上游 `reviewing / pending_moderation / publish_success / publish_failed` 与 Java 发布结果不能直接按字符串互换。

## 4. 身份、可见性与版本解析

Java 平台角色为 `USER / REVIEWER / SYSTEM_ADMIN`；发布者和群主是资源关系，不是新增平台角色。审核需要 `moderation.review`，资产管理仍检查作者归属或系统管理员身份，审核员角色本身不授予他人资产写权限。

| 操作 | Java 当前准入 | 资源规则 |
|---|---|---|
| 正常市场列表 | 可匿名 | 仅公开、已发布且存在有效版本的资产 |
| 草稿列表 | 登录用户 | 仅本人未送审草稿 |
| 废弃资产列表 | 登录用户 | 作者或系统管理员的管理范围 |
| 详情、版本列表、文件清单 | 站内用户登录 | 按资源及版本权限返回；群组密钥不能代替用户登录 |
| 发布、草稿、预校验 | 站内用户登录 | 资产身份及归属由服务端判定 |
| 下载元数据、下载 ZIP | 站内用户登录 | 仍须通过对外版本下载权限校验 |
| 审核 | `REVIEWER / SYSTEM_ADMIN` | 权限码、记录状态与扫描条件同时满足 |

待审新版本不替换当前已通过的对外版本。从未通过审核的资产不进入公开市场。Java 详情用 `displayVersion` 表示当前主体可查看的版本，用 `effectiveVersion` 表示对外有效版本；管理查看能力不等于下载未通过版本的资格。

Java 对外版本要求资产 `lifecycle=published`，版本 `moderationStatus=APPROVED` 且 `publishResult=success`。未指定版本时，在允许访问的范围内按 `create_time`、`version_id` 倒序选择；不是按最高语义化版本选择。指定版本不存在、无权访问或不可用时不静默替换为其他版本。

## 5. 下载、下架与删除

下载先查询元数据，再沿用返回的 `versionId` 请求 ZIP；普通响应为 307 预签名重定向，签名服务故障可降级为受鉴权的文件流。下载完成后按原始 ZIP 的大小和 SHA-256 校验。下载流水表示请求次数，不表示文件已传输完成。

下架修改状态并阻止后续下载授权，不立即删除对象。已签发链接可能持续有效到 TTL 到期（最长五分钟）。资产整体下架与单版本下架分别调用对应生命周期接口。

Java 整体资产物理删除只允许已废弃资产。单版本删除需要检查审核、扫描和 Git 同步等进行中任务；删除最后一个版本必须传 `confirmDeleteAsset=true`。数据库删除与对象删除不是同一时刻：对象通过延迟清理队列至少保留七天，执行清理前再次检查引用；响应中的清理时间不表示业务数据可自动恢复。

## 6. 群组授权

共同业务语义是“资产归发布者所有，群组承接授权”。成员关系和资产授权是两层条件，退出群组、移除成员或撤销授权后，不能继续通过该群组获得访问资格。

Java 群组当前全部私有，`groupType=app / agent / user` 是消费主体类型，不是上游的 `private / listed` 可发现性。创建者自动成为群主；已提供群组主数据、访问密钥及密钥鉴权接口，见 [现有接口清单](../API参考/平台接口参考.md)。上游的发现、加入申请、成员管理与授权审批完整 API 在当前分支尚未提供对应 Controller，不能从已有表结构推断为已实现。

Java 底层授权读取支持指定版本，以及 `version_id=NULL` 覆盖全部有效版本；多个版本授权取并集。群组密钥只代表本组授权范围，不能解释为上游系统 Token，也不授予发布、审核或系统管理权限。虽然 `/groups/key/auth` 可验证密钥并返回授权范围，当前资产详情、文件和制品 HTTP 入口仍要求站内用户登录。

## 7. 差异与后续对齐顺序

| 顺序 | 上游参考行为 | Java 当前差异 | 后续需要同步的范围 |
|---|---|---|---|
| P0 | 普通 Skill 支持纯 `SKILL.md` 工作目录与自动补充元数据 | 强制平铺 `plugin.yaml + SKILL.md + entry/input`，名称上限也不同 | 包识别、前端组包、上传、草稿、内置扫描与摘要口径 |
| P0 | 公开资产详情与已通过版本支持访客访问 | 列表可匿名，详情、文件和下载强制登录 | 产品访问策略、HTTP 准入与资源权限测试 |
| P1 | Skill/SwarmSkill 可选审查，其他类型直接人工审核 | 六类固定内置扫描；发布结果编码不同 | 扫描编排、状态模型、前端状态展示和通知 |
| P1 | 原生 Agent 包可自动包装，缺失运行资源不一律拒发 | 要求市场包装且资源校验更严格 | 包转换、资源校验边界与制品摘要 |
| P1 | 默认禁止自审，可配置放行；支持部分驳回改判 | 当前审核链路没有同等自审开关和改判协议 | 审核权限、状态机、历史快照 |
| P1 | 群组发现、成员、申请与授权审批形成闭环 | 群组全部私有，完整操作 API 尚未提供 | IAM 接口、授权状态与前端群组流程 |
| P2 | `system-plugin`、`app`、SkillPack 等扩展 | 六类枚举和现有校验不支持这些格式 | 类型模型、DDL、校验、检索与消费端协议 |

以上为明确的实现差异，不在本轮文档调整中改变代码行为。Java 保留 `/assets`、`versionId`、camelCase 字段、`Result` 与 `PageResult`；与上游 `/plugins`、版本号路径及 snake_case 参数的对应关系见 [资产接口参考](../API参考/资产接口参考.md)。

## 8. 文档维护约定

- 业务规则变更时同步本文、实际接口文档和相关状态说明；公共响应、分页、枚举及错误码统一维护在 [公共能力规范](公共能力规范.md)。
- API 需写明方法、完整外部路径、认证方式、请求字段、响应及状态限制。版本记录 ID `versionId` 与展示版本号 `version` 必须区分。
- 接口是否存在以 Controller 为准；表、Service 或上游文档存在不代表当前 HTTP API 已支持。未提交的 OpenAPI/Postman 文件不得作为可用导入入口。
- 更新参考分支时记录提交号，并重新核对差异表，避免上游变化后仍声称完全兼容。
