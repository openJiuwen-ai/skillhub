# frontend（Web 前端）代码路标与硬约束

## 1. 配置、接口请求与基路径强制复用入口

- **环境变量只读仓库根 `.env`**：`vite.config.ts` 显式配置了 `envDir = path.resolve(__dirname, '..')`，所有构建与本地代理变量（`FRONTEND_BASE_PATH`、`VITE_API_BASE_URL`、`BACKEND_URL`、`BACKEND_PORT`、`VITE_MINIO_*`）均从**上一级仓库根 `.env`** 加载，**严禁在 `frontend/` 目录下新建 `.env`**。（注意：`BACKEND_URL` 填前端进程可直连的主机如 `127.0.0.1`，不可填 `0.0.0.0`）。
- **HTTP 客户端与鉴权唯一入口**：
  - 所有后端接口路径常量统一维护在 `src/api/config.ts`（`API_CONFIG` / `API_ENDPOINTS`），按领域封装在 `src/api/*.ts` 并配合 `react-query`（v3）hooks 使用。
  - 发请求**必须调用 `src/api/client.ts:getApiClient()`**（已统一处理 `src/auth/gitcodeStorage.ts` 的 `Bearer` token、`X-OAuth-Provider` 请求头注入及 `401` 清理会话跳登录页），**严禁在组件内裸调 `axios` / `fetch` 或私自读写 `localStorage` 鉴权字段**。
- **根路径 `/` 与子路径 `/hub` 双部署兼容铁律**：
  - 本前端需同时支持根路径（`FRONTEND_BASE_PATH=`）与子路径（如 `FRONTEND_BASE_PATH=hub`）部署。
  - React Router 内部跳转走 `<Link>` / `useNavigate`（`src/main.tsx` 已配 `basename`）；但**凡涉及 `window.location`、`window.open`、登录回调跳转、静态文档或图标 URL 拼接，必须复用 `src/utils/appBasePath.ts`（`getAppBasePath` / `resolveAppPath` / `getAppAbsoluteUrl`）及 `siteMarkdownUrl.ts` / `resolvePluginIconUrl.ts`**，严禁硬编码 `/` 开头的裸路径。
  - 若改动 `nginx/` 反代规则，必须同时更新 `nginx/default.root.conf.template` 与 `nginx/default.hub.conf.template` 两套模板。

## 2. 核心路标、高频触点与多语言生成陷阱

- **禁止直接手改 `src/locales/zh-CN.json`（生成物覆盖陷阱！）**：
  - **`src/locales/zh-CN.json` 是由 `scripts/emit-zh-CN-locale.mjs` 生成的产物**（脚本内用 `\u` 转义维护中文以防编码损坏）。直接手改 `zh-CN.json` 会在下次执行脚本时被完全覆盖丢失！
  - **新增/修改国际化文案的唯一正确流程**：
    1. 英文直接改 `src/locales/en-US.json`；
    2. 中文**修改 `scripts/emit-zh-CN-locale.mjs`**，然后运行 `npm.cmd run locale:zh` 重新生成 `src/locales/zh-CN.json`。
- **路由壳与全局抽屉解耦**：
  - 页面路由统一在 `src/App.tsx` 注册。全局发布抽屉通过 `src/contexts/PublishDrawer.tsx`（仅存状态，不 import 业务表单组件防循环依赖）与挂在 `App.tsx` 根部的 `GlobalPublishDrawer`（`src/components/Publish/PublishDrawer.tsx`）协作打开。
- **通用 UI 与跨端校验复用**：
  - 表格与网格视图优先复用 `src/components/Common/common-table/`（`ConfigTable` 分页/选行/列宽拖拽）与 `common-grid/`，勿重复造表格轮子。
  - 浏览器端打包与清单嗅探位于 `src/utils/{buildSkillPublishZip,detectAgentPublishZip,publishZip,sha256File}.ts`；Git URL 与子路径安全校验位于 `src/utils/{gitUrlSafety,gitSkillsSubpathSafety}.ts`（修改校验规则须与后台 `marketplace/plugins_market/` 保持一致）。

## 3. 包管理准绳与 Windows 本机验证命令

- **锁文件以 `package-lock.json`（npm）为准**：尽管目录中存在 `pnpm-lock.yaml`，但生产构建 `../docker/Dockerfile.skillhub-frontend` 严格拷贝 `package-lock.json` 并执行 **`npm ci`**。任何 `package.json` 依赖增删必须用 `npm` 同步更新 `package-lock.json`，否则镜像构建必挂。
- **Windows PowerShell 执行策略避坑**：本机 PowerShell 默认禁止执行 `npm.ps1` / `npx.ps1`，运行前端命令**必须显式加 `.cmd` 后缀（`npm.cmd` / `npx.cmd`）**：

```powershell
# 1. TypeScript 全量类型检查（秒级无产物，每次改完 TS/TSX 必跑）
Push-Location frontend; npx.cmd tsc --noEmit; Pop-Location

# 2. 重新生成 zh-CN.json（改过 scripts/emit-zh-CN-locale.mjs 后必跑）
Push-Location frontend; npm.cmd run locale:zh; Pop-Location

# 3. 生产构建全流程校验（tsc && vite build）
Push-Location frontend; npm.cmd run build; Pop-Location
```
