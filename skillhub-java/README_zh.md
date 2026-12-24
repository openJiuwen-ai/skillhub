# SkillHub（Java 版）

SkillHub 是面向企业内部的 AI 资产托管、治理与分发平台，覆盖 **Skill、SwarmSkill、插件、MCP 连接器、专家和专家团** 六类资产，支持团队在自有环境中部署使用。

本仓库包含 **Java 17 + Spring Boot 多模块后端**与 **Vue 3 Web 前端**，提供资产发现、发布、审核、版本管理、下载及运营管理界面。

**English**：[README.md](README.md) · **中文文档**：[docs/zh/README.md](docs/zh/README.md)

## 目录

- [核心能力](#核心能力)
- [架构一览](#架构一览)
- [技术栈与依赖](#技术栈与依赖)
- [快速开始](#快速开始)
- [工程模块](#工程模块)
- [文档索引](#文档索引)
- [安全与贡献](#安全与贡献)

## 核心能力

- **资产市场**：六类资产的搜索、分类与标签筛选、卡片/列表展示、详情与版本浏览；在浏览器中读取 ZIP，预览包内 Markdown 和源码，按版本下载。
- **资产发布与治理**：ZIP 或目录导入、包校验、草稿保存与送审、已有资产新版本发布、上下架、废弃与删除；审核工作台展示内置/外部扫描、人工决策与审核历史，支持审核流程和扫描服务配置。
- **身份与团队**：GitCode、GitHub、AgentOS OAuth 接入，访客浏览、用户角色与权限、群组主数据和访问密钥管理；前端菜单和受保护路由按当前用户权限开放。
- **检索与分发**：Embedding + Milvus 向量召回、Lucene BM25 与 RRF 融合，支持数据库兜底、派生索引维护、下载元数据与预签名下载。
- **运营管理**：个人中心、通知与未读计数、单条/全部已读、统计趋势和 CSV 导出、审计查询、用户管理、站点设置与任务状态查看。

公开市场列表支持访客浏览；资产详情、发布与下载要求登录，下载还需通过版本和资源权限检查。群组成员/审批/授权操作、互动评价写入、Git 源接入尚无完整后端 HTTP 流程；在线体验、推荐和 ClawHub 等配置项不代表已提供对应业务接口。

## 架构一览

```mermaid
flowchart LR
  Browser[Web 浏览器] --> Web[web / Vue 3]
  Web -->|/api/v1：开发代理或部署网关| API[skillhub-starter / Spring Boot]
  API --> DB[(MySQL)]
  API --> Cache[(Redis)]
  API --> Storage[S3 兼容对象存储]
  API --> OAuth[OAuth：AgentOS / GitCode / GitHub]
  API --> Search[可选：Milvus / Embedding]
```

前后端分别构建和部署。后端由 `skillhub-starter` 装配四个业务模块，业务模块共享 `skillhub-common` 契约与 Spring 事件；前端通过统一 API 前缀访问后端。

## 技术栈与依赖

| 组件 | 当前实现 |
|---|---|
| 后端 | Java 17、Spring Boot 3.5.14、Maven、MyBatis-Plus 3.5.12、Log4j2；见 [pom.xml](pom.xml) |
| 前端 | Vue 3.5、Vite 6.2、Ant Design Vue 4.2、Pinia、Vue Router、Tailwind CSS；见 [web/package.json](web/package.json) |
| 数据与缓存 | MySQL 8、Redis 7 |
| 制品存储 | S3 兼容私有桶，如 MinIO；发布、草稿和下载时启用 |
| 混合检索 | Milvus、Lucene BM25、OpenAI 兼容 Embedding 服务；通过开关启用 |
| 登录 | 已配置的 GitCode、GitHub 或 AgentOS OAuth 应用，入口受站点开关控制 |

本地后端开发需要 JDK 17 和 Maven，前端开发基线采用 Node.js 22 与 npm，依赖由 `web/package-lock.json` 锁定。运行参数分别参考根目录 [`.env.example`](.env.example) 和前端 [web/env.example](web/env.example)。

## 快速开始

### 1. 准备后端配置与数据库

准备 MySQL、Redis，创建目标数据库后导入 [db/init-ddl.sql](db/init-ddl.sql)。首次运行时，在仓库根目录复制模板；已有本地配置时仅补充缺少的参数：

```powershell
Copy-Item .env.example .env
```

编辑 `.env`，填写数据库、Redis 和所需外部服务配置。后端读取**运行目录**下的 `.env`，系统环境变量优先。

本例前端使用端口 3000，因此将后端回跳 origin 调整为：

```ini
SKILLHUB_OAUTH_FRONTEND_ORIGIN=http://localhost:3000
```

根模板原值为 3100，使用本例时需要修改。要发布、保存草稿或下载，还需设置 `SKILLHUB_STORAGE_ENABLED=true` 并配置私有桶与凭据；根模板将存储和混合检索显式关闭。

### 2. 构建与启动后端

在仓库根目录执行：

```powershell
mvn clean package -DskipTests
java -jar skillhub-starter/target/skillhub-starter-1.0.0-SNAPSHOT.jar
```

默认端口 **8100**，默认 profile 为 `dev`；可通过 `SKILLHUB_SERVER_PORT`、`SPRING_PROFILES_ACTIVE` 覆盖。健康检查为 `http://localhost:8100/actuator/health`，业务 API 前缀为 `/api/v1`。

### 3. 启动 Web 前端

新开终端，从仓库根目录进入 `web/`，首次运行时复制前端模板并安装依赖：

```powershell
cd web
Copy-Item env.example .env.development.local
npm ci
```

编辑 `web/.env.development.local`，按本例设置：

```ini
VITE_APP_PORT=3000
VITE_APP_API_URL=http://localhost:8100
VITE_APP_API_BASE=/api/v1
VITE_APP_PROXY_ENABLE=true
```

然后在 `web/` 执行：

```powershell
npm run dev
```

访问 **http://localhost:3000/#/dashboard**（实际端口以终端输出为准）。代理保留 `/api/v1` 路径；模板中的服务地址为空，需填写后端地址后才会建立开发代理。前端环境文件放在 `web/`，与根目录后端 `.env` 分开维护。

### 4. 登录与前后端联调

配置 OAuth 客户端凭据、后端回调和实际前端 origin，重启后端后确认 `/api/v1/auth/oauth/providers` 中对应厂商就绪。登录页根据站点配置展示入口，授权窗口通过同源通道完成一次性会话兑换。

先验证访客市场列表，再登录验证详情、发布、审核与下载。通知中心支持单条和全部已读。完整配置见 [OAuth 登录说明](docs/zh/运维指南/基础部署/OAuth登录配置.md) 与 [前端说明](web/README.md)。

### 5. 生产构建与验证

在 `web/` 配置 `.env.production.local` 或等效构建环境变量后执行：

```powershell
npm run build
npm run preview
```

构建产物为 `web/dist/`，`preview` 用于本地预览。正式部署由静态服务器托管，网关转发 `/api/v1`；Vite 开发代理不会进入产物。前端使用 Hash 路由，但 OAuth 回跳的 `/login` 路径仍需返回同一个入口页面，并与发起登录的页面同源。

后端常规测试在仓库根目录执行 `mvn test`；单模块命令见模块说明，真实服务测试需显式启用相应 profile。`-DskipTests` 构建不代表测试通过，前端当前提供 `dev / build / preview` 三个 npm 脚本。

## 工程模块

| 路径 | 职责与说明 |
|---|---|
| [web](web/README.md) | Vue 前端：工作区、资产、发布、审核、群组、通知与运营管理 |
| [skillhub-common](skillhub-common/README.md) | 公共能力、共享数据与跨模块契约 |
| [skillhub-iam](skillhub-iam/README.md) | OAuth、身份权限、群组与访问密钥 |
| [skillhub-marketplace](skillhub-marketplace/README.md) | 资产管理、包校验、草稿发布、审核与生命周期 |
| [skillhub-distribution](skillhub-distribution/README.md) | 下载、混合检索与派生索引 |
| [skillhub-governance](skillhub-governance/README.md) | 审计、通知、配置、统计与治理任务 |
| [skillhub-starter](skillhub-starter/README.md) | 统一装配、环境配置与可执行 JAR |

模块依赖和表写归属见 [项目结构](docs/zh/开发指南/项目结构.md)，前端目录、访问方式和部署参数见 [web/README.md](web/README.md)。

## 文档索引

| 主题 | 入口 |
|---|---|
| 文档总览与完整目录 | [中文文档](docs/zh/README.md) · [文档导航](docs/zh/SUMMARY.md) |
| 安装与运行 | [安装指导](docs/zh/安装指导/README.md) |
| 前端使用与部署 | [Web 前端说明](web/README.md) |
| 资产使用流程 | [用户指南](docs/zh/用户指南/README.md) |
| 模块与数据模型 | [开发指南](docs/zh/开发指南/README.md) |
| 登录、存储与检索配置 | [运维指南](docs/zh/运维指南/README.md) |
| HTTP 接口 | [API 参考](docs/zh/API参考/README.md) |

## 安全与贡献

后端凭据通过运行环境注入，不提交真实 `.env`。所有 `VITE_` 变量会进入浏览器可读范围，不能存放密码、OAuth 客户端密钥或访问令牌。前端权限控制配合后端身份和资源鉴权使用。

反馈问题请附页面/API、复现步骤与脱敏日志；提交代码或文档时说明验证方式，并同步相关接口、配置和数据结构说明。
