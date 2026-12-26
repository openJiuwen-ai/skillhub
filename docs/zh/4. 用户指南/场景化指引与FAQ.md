# 场景化指引与 FAQ

本文提供 **实操教程**、**集成说明** 与 **常见问题**，帮助创作者与集成方降低排查成本。

---

## 场景一：从零发布第一个 Skill

### 目标

将本地 Skill 目录发布到 Hub，通过审核后在市场可见。

### 前置条件

- 已登录 openJiuwen Agentic Hub（GitCode 或 GitHub）
- 本地 Skill 目录结构正确

### 推荐目录结构

```
my-demo-skill/
├── SKILL.md          # 必需，位于根目录
├── icon.png          # 可选，发布时可单独上传
├── scripts/
├── references/
└── assets/
```

`SKILL.md` 头部示例：

```yaml
---
name: my-demo-skill
description: 一句话描述该 Skill 的用途
version: 1.0.0
tags:
  - demo
---
# 正文说明（Markdown）
```

SwarmSkill 另须在 `SKILL.md` frontmatter 中设置 `kind: swarm-skill` 及 `roles` 列表（至少 2 个角色），详见发布表单校验提示。

插件、连接器、专家、专家团改为上传 zip，步骤见 [Agent资产发布](./Agent资产发布.md)。

### 操作步骤

1. 点击 **「+ 发布」** → 选择 **新 Skill**
2. **下载模板**（若可用）并对照修改
3. 填写技能名（与目录名规则一致）、显示名、版本 `1.0.0`
4. 选择 Skill **文件夹**（非 zip；系统自动打包）
5. 上传 PNG 图标（可选但推荐）
6. 提交 → 进入 **个人中心 → 我的 Skills** 查看状态
7. 若启用审查，先查看 **审查详情**；通过后等待审核
8. 审核通过后，在首页搜索并验证 Skill 可见

### 验收标准

- 个人中心显示「发布成功」或「审核中」→「审核通过」
- 首页可搜索到该 Skill，版本号与发布一致
- 详情页可正常下载 zip

---

## 场景二：发布新版本并维护 changelog

### 何时发新版本

- 修复 Skill 逻辑或文档
- 审核被驳回后须 **发布新版本** 重新提交（不可在驳回态上直接覆盖）
- 功能迭代（版本号递增，建议 semver）

### 操作步骤

1. 本地修改 Skill 内容，更新 `SKILL.md` 中 `version`（或与表单版本号一致）
2. **「+ 发布」** → 关联 Skill 选择 **已有项**
3. 填写 **新版本号**（如 `1.1.0`）与 **版本说明**
4. 提交审核

### 市场行为

- 审核完成前，访客仍看到 **旧已通过版本**
- 审核通过后，市场 `latest_version` 切换为新版本
- 历史版本可在 **个人中心 → Skill 详情** 查看或单独删除

### 强制覆盖同版本

若须覆盖已存在的相同版本号（如测试环境），勾选 **强制覆盖**。生产环境慎用。

---

## 场景三：Git 仓库批量接入

### 适用情况

多个 Skill 存放在同一公开 Git 仓库的 monorepo 结构中。

### 操作步骤

1. 个人中心 → **Git 源**
2. 填写 `https://` 克隆地址、分支/tag、`skills_subpath`（如 `skills`；同仓库不同目录请填各自路径）
3. 创建并等待同步完成
4. 同步成功的 Skill 出现在「我的 Skills」；**仍需按实例审核策略完成审核**（系统 Token 导入除外）

### 常见问题

| 现象 | 处理 |
|------|------|
| 同步一直「同步中」 | 等待最多约 30 分钟；仍无结果联系管理员查服务端 git 与日志 |
| 部分失败 | 查看失败 Skill 名称与日志；修正仓库后 **再次同步** |
| 重复注册 | 同一 URL+分支+子路径已被注册（全站唯一）；换子路径或联系已注册方 |
| 再次同步却反复更新 | 正常情况仅内容变化才更新；若仍异常，联系管理员查同步跳过逻辑 |
| 删除后想再接入 | 删除会级联移除该源导入的 Skill 并释放去重；确认后重新填写并创建 |

---

## 场景四：CLI 检索与安装

```bash
# 安装 CLI（示例）
pip install openjiuwen-agentichub

# 搜索
agentichub search pdf

# 安装指定 Skill
agentichub install my-demo-skill

# 指定市场地址（自建实例）
export OPENJIUWEN_MARKET_URL=https://your-hub.example.com
```

详细命令见 [agentichub](../../../cli/openjiuwen_agentichub/README.md)。ClawHub 兼容说明见 [ClawHub 兼容层 API](../7.%20API参考/ClawHub兼容层.md)。

---

## 场景五：审核员日常处理待审 Skill

1. 登录审核账号（须在 `MARKET_REVIEW_ADMIN_USERNAMES` 中）
2. 个人中心 → **待审核**
3. 打开 Skill，阅读描述与包内文件
4. 若启用审查，可先查看 **审查详情**
5. **通过** 或 **驳回**（驳回必填原因）
6. 在 **审核历史** 追溯操作记录

---

## 场景六：把本地 MCP 连接器发布到 Hub（以实时语音识别为例）

### 目标

已有可用的流式能力（本例为实时语音识别），把它封装成 stdio MCP 连接器，打进 zip 上传 Hub，安装后由智能体直接调用，调用方不必关心签名、分帧与断线重连。

### 前置条件

- 已登录 openJiuwen Agentic Hub，发布类型准备选「连接器」
- 已拿到上游服务的调用凭据（形如 APPID + SecretId + SecretKey）
- 本机 `python3` 能跑通 MCP 服务；`package_type` 必须是 `mcp`，只有 `mcp.json` 的旧包发不上去

### 推荐目录结构

```text
my-connector/
├── manifest.json          # 必需，根级
├── mcp.json               # stdio MCP 的启动方式
├── token-schema.json      # 凭据表单，字段与 mcp.json 的 ${VAR} 对应
├── bootstrap.py           # 启动入口，先把 src 加进 sys.path
├── icon.png               # PNG，建议 512×512
├── SKILL.md
├── README.md
├── src/<pkg>/
│   ├── server.py          # MCP 服务与工具定义
│   ├── client.py          # 上游协议：签名、分帧、定句
│   └── sign.py
├── examples/
└── tests/
```

### 关键字段

`manifest.json` 最小可用形态：

```json
{
  "version": "1.0.0",
  "package_type": "mcp",
  "id": "my-connector",
  "name": "我的连接器",
  "description": "一句话说明连接器做什么",
  "integration": { "type": "stdio-mcp", "file": "mcp.json" },
  "credentials": { "type": "token", "file": "token-schema.json" },
  "icon": "icon.png"
}
```

`mcp.json` 声明启动命令，`env` 用 `${VAR}` 占位，安装时由 `token-schema.json` 收集的值注入：

```json
{
  "mcpServers": {
    "my-connector": {
      "command": "python3",
      "args": ["-u", "bootstrap.py"],
      "env": {
        "MY_APP_ID": "${MY_APP_ID}",
        "MY_SECRET_KEY": "${MY_SECRET_KEY}"
      }
    }
  }
}
```

| 文件 | 约束 |
|------|------|
| `manifest.json` | `package_type` 为 `mcp`；`version` 与表单填的版本号、包内版本三处一致 |
| `mcp.json` | `stdio-mcp` 必须有 `command`；远程 MCP 写 `url`，两类字段不要混填 |
| `token-schema.json` | `fields[].key` 必须覆盖 `mcp.json` 里出现的每个 `${VAR}` |
| `icon.png` | 必须是真的 PNG，`manifest.icon` 指向它；`icon.svg` 不认 |
| `bootstrap.py` | 固定用它做入口：先把 `src` 加入 `sys.path` 再启动服务，避免宿主环境报 `ModuleNotFoundError` |

### 操作步骤

1. 按上表把五个文件写到包根级。
2. 本地起服务自测：`python3 bootstrap.py`，用任意 MCP 客户端列工具，确认工具全部列出。
3. 用示例音频跑一次端到端：开启会话 → 推送音频块 → 结束会话取回文本，文本非空。
4. 打包：进入包目录后 `zip -qr my-connector-1.0.0.zip . -x "*.pyc" -x "__pycache__/*"`。
5. 发布表单选「连接器」，填版本号、上传 PNG 图标、上传 zip，提交。
6. 审核通过后安装，按 `token-schema.json` 填凭据保存，再发一次调用验证。

### 自测清单（上传前逐条过）

- [ ] `unzip -l` 看根级直接是 `manifest.json`、`mcp.json`、`bootstrap.py`，没有多套一层目录
- [ ] `manifest.json` 的 `version`、表单版本号、zip 文件名三处一致
- [ ] `mcp.json` 里每个 `${VAR}` 在 `token-schema.json` 都有对应 `key`
- [ ] 图标是 PNG 且本地能正常打开
- [ ] 服务日志只写 stderr；stdout 留给 JSON-RPC 消息，混进日志会让装机后调用无响应
- [ ] 上游在最后一帧后不返回 close frame 直接断开时，按正常收尾处理，不要重连

### 验收标准

- 个人中心显示「审核中」→「发布成功」，市场「连接器」页签可搜到
- 安装后凭据可保存，调用返回非空结果
- 故意漏填一项凭据或填错一个字符，调用给出明确报错，不静默成功

### 常见失败

| 现象 | 原因 | 处理 |
|------|------|------|
| 提示「无法识别布局包」 | zip 根级没有 `manifest.json`，或打包时多套了一层目录 | `cd` 进包目录再 `zip .`，按自测清单第 1 条复核 |
| 发布时提示版本不一致 | `manifest.json` 的 `version` 与表单版本号不同 | 改包内版本重新打包，或改表单版本号 |
| 安装后调用无响应 | 服务把日志写进了 stdout，污染 JSON-RPC | 日志统一走 stderr，或降低日志级别 |
| 安装后报 `ModuleNotFoundError` | 入口直接 `python -m pkg.server`，`src` 不在 `sys.path` | 用 `bootstrap.py` 先插入 `src` 再启动 |
| 凭据保存后仍提示未授权 | `${VAR}` 与 `token-schema.json` 的 `key` 拼写不一致 | 逐个对名字母，注意大小写 |
| 长句只在最后返回一次 | 上游断句参数被显式覆盖，阈值失效 | 先按厂商默认值跑通，再逐项改参数 |

---

## 常见问题（FAQ）

### 登录与账号

**Q：点击登录无反应或回调失败？**
A：确认访问的前端地址与管理员配置的 `MARKET_OAUTH_FRONTEND_ORIGIN` 一致；OAuth 回调 URL 须在 GitCode/GitHub 应用设置中 **完全一致** 注册。

**Q：我应该是审核员但看不到「待审核」菜单？**
A：确认 OAuth 登录名与 `MARKET_REVIEW_ADMIN_USERNAMES` **精确匹配**（区分大小写以配置为准）。通过 GitHub 登录的审核员须配置在 `MARKET_REVIEW_ADMIN_GITHUB_USERNAMES`，`MARKET_REVIEW_ADMIN_USERNAMES` 中的同名对 GitHub 登录不生效。重新登录或联系管理员。

### 发布与打包

**Q：提示「SKILL.md 必须位于根目录」？**
A：选择文件夹时应选中 **Skill 根目录**（内含 SKILL.md），不要选上级目录或仅选子文件夹。推荐使用 Chrome / Edge。

**Q：版本号格式错误？**
A：须为三段数字，如 `1.0.0`（不含 `v` 前缀）。

**Q：获取模板下载链接失败？**
A：管理员未配置 `MARKET_SKILL_TEMPLATE_OBJECT_KEY` 或对象存储中无对应对象；可手动按 [场景一](#场景一从零发布第一个-skill) 结构准备。

**Q：发布成功但首页搜不到？**
A：Skill 可能仍在 **审查中** 或 **审核中**；或从未有过 `APPROVED` 版本。在个人中心确认状态。

**Q：新版本发布后市场仍显示旧版本？**
A：新版本待审期间对外 **故意** 保持旧版本；审核通过后会切换。

### 审核

**Q：审核按钮灰色不可用？**
A：Skill 可能仍在 **审查中**；或当前版本状态不允许该操作（如已通过不可驳回）。

**Q：驳回后如何重新上架？**
A：修改 Skill 内容后 **发布新版本**；若审核员认为驳回有误，也可在详情页对该版本执行 **审核通过**。

### 下载与 CLI

**Q：下载链接过期？**
A：预签名 URL 默认约 30 分钟有效（`MARKET_S3_PRESIGNED_EXPIRES`）；请重新点击下载。

**Q：CLI 连不上市场？**
A：用 `--market-url` 或环境变量 `OPENJIUWEN_MARKET_URL` 指定市场根地址（不要带 `/api/v1`）。自建实例需网络可达。

### 互动

**Q：无法点赞自己的 Skill / SwarmSkill？**
A：产品设计如此。Skill / SwarmSkill 不能给自己的作品点赞或收藏。插件、连接器、专家、专家团不受这条限制。

---

## 错误码速查（API）

Web 发布失败时，响应体含 `detail.error_code`。常见码：

| error_code | 含义 | 建议 |
|------------|------|------|
| `SKILLHUB_IMPORT_CHECKSUM_MISMATCH` | 校验和不匹配 | 重新选择文件/目录让浏览器重算 SHA-256 |
| `SKILLHUB_IMPORT_VALIDATION_*` | 包结构或字段校验失败 | 对照表单错误与 `SKILL.md` frontmatter 规范（旧版插件包可能含 `plugin.yaml`） |
| `permission_denied` | 无权限 | 确认登录账号或审核员身份 |
| `http_403` | 鉴权失败 | Token 过期，重新登录 |

完整错误模型见 [openJiuwen Agentic Hub API — 全局错误响应](../7.%20API参考/openJiuwen-Agentic-Hub-OpenAPI.md#全局错误响应)。

---

## 最佳实践

1. **版本号语义化**：修复用 patch（1.0.1），兼容功能用 minor（1.1.0）
2. **changelog 写清楚**：便于用户与审核员理解变更
3. **先本地验证 SKILL.md**：YAML 头缩进错误是常见驳回原因
4. **图标统一 PNG**：避免发布阶段图标校验失败
5. **Git 同步后抽查**：批量导入后逐个确认审核状态与市场展示
6. **生产禁用客户端 System Token**：仅服务端持有 `X-System-Token`

---

## 相关文档

- [快速开始](../2.%20快速开始.md)
- [角色与权限](./角色与权限.md)
- [安装指导](../3.%20安装指导/本地安装/openJiuwen-Agentic-Hub安装指导.md)
