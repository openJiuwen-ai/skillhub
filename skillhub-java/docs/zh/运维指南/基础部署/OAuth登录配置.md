# OAuth 登录配置

本文说明当前 Java 后端的 GitHub、GitCode 与 AgentOS OAuth 接入。仓库 `web/` 只有占位说明，客户端需另行实现回跳参数接收；完整接口流程见 [平台接口参考](../../API参考/平台接口参考.md#2-获取-bearer-token)。

## 1. 启用与就绪状态

后端通过两层配置决定登录能力：`site_config` 表的 `github_oauth_enabled / gitcode_oauth_enabled / agentos_oauth_enabled` 优先；表内无值或读取失败时回退 `skillhub.oauth.<provider>.enabled`。

`GET /api/v1/auth/oauth/providers` 返回 `Result` 包装的状态列表：`enabled` 为开关状态，`configured` 为配置完整性，`ready=enabled && configured`。三种厂商均需 Client ID、Client Secret 与后端回调地址；AgentOS 还需显式提供授权、换令牌和用户资料三个端点。

Client ID/Secret 标识 OAuth 应用，同一应用服务多个登录用户，不为每个用户分别配置。用户按厂商和第三方用户标识识别。

## 2. 配置来源与回跳地址

配置位于启动模块 `application.yml` 及当前 profile 文件。后端加载运行目录下可选 `.env`，系统环境变量优先，修改文件或环境配置后需重启应用。

| 配置来源 | `SKILLHUB_OAUTH_FRONTEND_ORIGIN` 未设置时的值 |
|---|---|
| 公共 YAML、SIT、UAT | `http://localhost:9002` |
| dev profile | `http://127.0.0.1:3100` |
| 根 `.env.example` 复制后 | 显式设置为 `http://localhost:3100`，覆盖 YAML |

`frontend-origin` 是默认客户端回跳地址，后端会追加 `/login`；第三方 OAuth 应用登记的是后端 `redirect-uri`，不是客户端 origin。统一使用实际部署的主机名与端口，避免混用 localhost、127.0.0.1 或代理域名。

授权入口另支持 `redirect_to`，用于 HTTP 回环客户端地址（127.0.0.1 或 ::1），不是任意站外回跳地址。完整限制由 IAM 的 [OAuth 登录实现](../../../../skillhub-iam/src/main/java/com/openjiuwen/iam/service/impl/OAuthLoginServiceImpl.java) 校验。

## 3. 厂商配置

以下变量中的 `<PROVIDER>` 使用 `GITHUB / GITCODE / AGENTOS`：

| 环境变量 | 用途 |
|---|---|
| `SKILLHUB_OAUTH_<PROVIDER>_ENABLED` | YAML 回退启用开关 |
| `SKILLHUB_OAUTH_<PROVIDER>_CLIENT_ID` | 应用标识 |
| `SKILLHUB_OAUTH_<PROVIDER>_CLIENT_SECRET` | 服务端换令牌密钥 |
| `SKILLHUB_OAUTH_<PROVIDER>_REDIRECT_URI` | 提供方登记的完整后端回调地址 |
| `SKILLHUB_OAUTH_<PROVIDER>_AUTHORIZE_URL` | 授权页端点 |
| `SKILLHUB_OAUTH_<PROVIDER>_TOKEN_URL` | 服务端换令牌端点 |
| `SKILLHUB_OAUTH_<PROVIDER>_USER_INFO_URL` | 服务端用户资料端点 |

GitHub、GitCode 在公共 YAML 中已有提供方端点默认值，仍需填写应用凭据和确认回调。AgentOS 的端点默认留空，按实际身份服务配置；其服务端部署和浏览器登录态实现不属于本仓库。

以 GitHub 本地接入为例，填写运行目录 `.env`：

```ini
SKILLHUB_OAUTH_FRONTEND_ORIGIN=http://localhost:3100
SKILLHUB_OAUTH_GITHUB_ENABLED=true
SKILLHUB_OAUTH_GITHUB_CLIENT_ID=<client-id>
SKILLHUB_OAUTH_GITHUB_CLIENT_SECRET=<client-secret>
SKILLHUB_OAUTH_GITHUB_REDIRECT_URI=http://localhost:8100/api/v1/auth/oauth/github/callback
```

在提供方应用中登记相同回调。GitHub/GitCode 授权范围可分别通过 `SKILLHUB_OAUTH_GITHUB_SCOPE`、`SKILLHUB_OAUTH_GITCODE_SCOPE` 覆盖；AgentOS 不发送 scope。

## 4. 会话与首个管理员

一次性 state 默认 10 分钟，由 `SKILLHUB_OAUTH_STATE_TTL` 配置；回调成功返回的 `oauth_session` 默认 2 分钟，由 `SKILLHUB_OAUTH_SESSION_TTL` 配置。state 与会话绑定厂商，过期、重复或不匹配的兑换会失败。

`INITIAL_ADMIN_PROVIDER_ID` 用于首次管理员引导，支持 `provider:identifier`，也支持显式的 `provider:id:...` 或 `provider:login:...`。仅当不存在 `SYSTEM_ADMIN` 时，匹配账号完成 OAuth 登录才自动成为管理员。它不是登录白名单，其他用户仍可正常注册为普通用户。

## 5. 排查

| 现象 | 检查点 |
|---|---|
| `enabled=false` | 先查站点配置表，再查 YAML/环境回退开关 |
| `configured=false` | 检查应用凭据、回调；AgentOS 另查三个端点 |
| 修改 `.env` 后无变化 | 确认运行目录、系统环境覆盖值及是否重启 |
| 回调或兑换失败 | 核对登记地址、厂商、state/session 有效期及一次性使用规则 |
| 回跳地址携带 `oauth_error` | 读取 `oauth_status / oauth_error_code` 定位；start/callback 返回 302，不能只按 HTTP 200/失败判断 |
| 无客户端页面可接收回跳 | 使用独立客户端接收 `/login` 参数，或按协议配置回环 `redirect_to` |

实际逻辑见 [OAuthProperties](../../../../skillhub-iam/src/main/java/com/openjiuwen/iam/config/OAuthProperties.java) 和 [配置就绪校验](../../../../skillhub-iam/src/main/java/com/openjiuwen/iam/oauth/OAuthProviderConfigValidator.java)。凭据只在服务端配置，不放入前端、日志或版本库。
