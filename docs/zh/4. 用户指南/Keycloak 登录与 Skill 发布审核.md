# Keycloak 登录与 Skill 发布审核

本指南适用于已在服务器上部署 Skillhub 和 Keycloak 的环境。管理员配置 Keycloak 登录后，发布者可以上传已下载的 Skill，审核员可在 Skillhub 中处理发布申请。

## 0. 两种接入方式（勿混用）

Skillhub 支持两种使用 Keycloak 的方式，**同一部署只选一种，不要同时配置**：

| 方式 | 谁对接 Keycloak | 登录凭据 | 适用 |
| --- | --- | --- | --- |
| A. 直连 Keycloak（本文 1~6 节） | Skillhub 自身经 identity extension 适配器（`enterprise` 渠道） | 厂商 OAuth session | 独立部署、不引入 identity_center |
| B. 企业统一身份（identity_center 内部 JWT） | **identity_center**（唯一对接方）签发 RS256 内部 JWT，Skillhub 只验签 | 浏览器登录 cookie `openjiuwen_user_access_token` | 配合 jiuwen 企业版部署（Keycloak 已由 identity_center 联邦） |

方式 B 启用后（后端配置 `GATEWAY_IDENTITY_CENTER_URL`）：

- **不要再配置本文 1~6 节的 Keycloak 客户端与 identity extension 渠道**；Identity Center 负责对接 Keycloak。
- 鉴权走“先验签内部 JWT”：`sub→publisher_id`、`name→publisher_name`、`roles` 含
  `admin`/`reviewer` → 审核权限；`surface != user` 拒绝。
- **JWT 形 token 验签失败一律 401，不回落厂商**；完全没有 JWT（或非 JWT 厂商 token）的
  请求在迁移期仍走厂商 OAuth 登录。
- 前端以 `openjiuwen_user_access_token` cookie 为优先会话（双会话并存时前后端身份一致）；
  网络抖动/5xx 不清除共享 cookie，仅凭据无效（401/403）时清理；身份中心临时不可达时
  业务接口返回 503（不是 401），前端保留 cookie 并在下次加载自动重试。
- **首帧 SSO（`bootstrapping`）**：检测到 identity cookie 后，受保护页先进入
  “认证中”状态等待 `/auth/me` 完成再决定是否跳登录（不信任未验签 cookie 的 payload、
  首帧用户资料只用上一次服务端验证的展示态）；`/auth/me` 返回 401/403 才清 cookie 并回退，
  503/网络错误则结束认证中状态、保留 cookie（下次加载自动重试）。
- 配置：见下节“企业统一身份配置”；回退：消费方置空 `GATEWAY_IDENTITY_CENTER_URL` 重启即回到方式 A 或
  原厂商登录。

## 0.1 企业统一身份配置（方式 B）

```dotenv
GATEWAY_IDENTITY_CENTER_URL=http://identity-center:8770
```
（验签 issuer/audience 固定为 identity_center 默认值 `openjiuwen-identity` / `openjiuwen`。）

## 1. 确认服务器访问地址

准备 Skillhub 和 Keycloak 的实际 HTTPS 地址、目标 Realm，以及能管理 Keycloak 客户端和 Skillhub 后端配置的管理员账号。示例中的域名、Realm 和用户名按实际环境替换。

| 项目 | 服务器配置示例 |
|---|---|
| Skillhub 前端入口 | `https://hub.example.com` |
| Keycloak 访问地址 | `https://sso.example.com` |
| Keycloak Realm | `company` |
| Keycloak Issuer | `https://sso.example.com/realms/company` |
| OIDC 客户端 ID | `skillhub` |
| Skillhub 渠道 ID | `keycloak` |
| Skillhub 回调地址 | `https://hub.example.com/api/v1/auth/oauth/keycloak/callback` |
| 发布者与审核员 | `publisher01`、`reviewer01` |

浏览器需要能访问 Skillhub 和 Keycloak 的对外地址。Skillhub 后端需要能访问 Keycloak 的 Discovery、Token、UserInfo 和 JWKS 地址；默认启用 HTTPS 证书校验，后端需信任 Keycloak 的证书。证书配置见第 3 节的 `ssl_verify` 说明。Skillhub 网关需要将回调请求转发给后端。

## 2. 在 Keycloak 配置客户端和账号

### 创建 OIDC 客户端

1. 登录 Keycloak 管理控制台并切换到目标 Realm。如果需要新建业务 Realm，在 Realm 选择器中选择 **Create realm**，填入名称，例如 `company`，并保存。
2. 进入 **Clients → Create client**。设置 **Client type** 为 `OpenID Connect`，**Client ID** 为 `skillhub`。如果客户端已存在，打开它，按后续步骤核对配置。
3. 打开 **Client authentication** 和 **Standard flow**。本流程使用授权码模式，可以关闭 **Direct access grants**、**Implicit flow** 和 **Service accounts roles**。
4. 在客户端的登录设置中，将第 1 节选定的完整回调地址填入 **Valid redirect URIs**，例如 `https://hub.example.com/api/v1/auth/oauth/keycloak/callback`。**Root URL** 和 **Home URL** 可以留空，或填写 Skillhub 前端入口。本流程可将 **Web origins** 留空。
5. 保存客户端。在 **Advanced** 设置中确认 **PKCE method** 为 `S256`，并确认 **ID Token Signature Algorithm** 为 `RS256`，或继承使用 `RS256` 的 Realm 默认值。不同 Keycloak 版本可能将 PKCE 放在创建向导或高级设置中。
6. 在 **Client scopes** 确认客户端可以请求 `profile` 和 `email`，并确认 UserInfo 能返回 `sub` 和 `preferred_username`。`name` 和 `picture` 可用于显示姓名和头像。定制过客户端映射时，检查用户名映射已启用 **Add to userinfo**。
7. 在 **Credentials** 页确认 **Client Authenticator** 为 **Client Id and Secret**，把生成的 **Client Secret** 存入部署所用的密钥管理系统，供 Skillhub 后端读取。

管理控制台字段参考。 [Keycloak 客户端配置](https://www.keycloak.org/docs/latest/server_admin/index.html#_oidc_clients)

### 确定发布者和审核员账号

1. 在客户端所在的 Realm 选择两个已启用的账号，分别作为发布者和审核员。需要新增账号时，在 **Users → Add user** 中创建，并按界面填写所需信息。
2. 若新增了账号，在 **Credentials → Set password** 中设置密码。启用临时密码时，用户需要在首次登录时修改密码。
3. 检查发布者和审核员的 **Username**。后续配置审核名单时填写 `reviewer01` 这样的用户名。Skillhub 使用 Keycloak 返回的 `preferred_username` 与审核名单匹配。

新建用户时按 Realm 的用户资料规则填写必填项。邮箱、名字和姓氏不是 Skillhub 的强制要求；Keycloak 若在首次登录时要求补充资料、验证邮箱或修改临时密码，先完成后再返回 Skillhub。

两个账号都可以是 Realm 普通用户。Skillhub 按现有权限规则允许已登录用户发布，并向审核名单中的用户授予审核权限。 [Skillhub 角色与权限](./角色与权限.md)

## 3. 启用 Skillhub 的 Keycloak 登录

### 创建身份扩展配置

复制[唯一插件 ConfigMap 模板](../../../config/identity-extensions/identity-extensions-configmap.example.yaml)到服务器受控部署目录，命名为 `identity-extensions-configmap.yaml`。这是可直接应用的完整 ConfigMap 清单，名称为 `skillhub-identity-extensions`；插件正文位于 `data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML`，正文顶层为 `providers`。修改其中的实际地址和客户端 ID，已有渠道合并到正文中。渠道默认 `enabled: false`、`ssl_verify: true`，准备启用时再把渠道开关改为 `true`。

后端只读取环境变量中的插件 YAML 正文。不要把整个 ConfigMap 清单或文件路径当作正文。新环境按下文创建独立 ConfigMap 并注入后端；CA 文件按需挂载。

- 示例默认 `enabled: false`；改为 `enabled: true` 开启当前渠道，还须打开后端的框架总开关 `MARKET_IDENTITY_EXTENSIONS_ENABLED`，渠道才会生效。总开关默认 `false`，关闭时所有扩展渠道均不可用。需要独立控制该渠道时，可用 `enabled_env: KEYCLOAK_LOGIN_ENABLED` 替换此行，并同时将总开关与 `KEYCLOAK_LOGIN_ENABLED` 设为 `true`。原来的 `enabled_env: MARKET_IDENTITY_EXTENSIONS_ENABLED` 写法继续兼容。
- `display_name` 是登录页的按钮文字。`keycloak` 是 Skillhub 渠道 ID。更改渠道 ID 时，同步更新两边回调地址中的对应路径段。
- `issuer` 是 Realm 的标识。Keycloak 插件会在加载配置时去掉其尾部斜杠，例如 `https://sso.example.com/realms/company/` 会统一为 `https://sso.example.com/realms/company`。适配器会访问它下面的 `/.well-known/openid-configuration`，自动取得授权、Token、UserInfo 和 JWKS 地址。Discovery 返回的 `issuer` 和 ID Token 的 `iss` 必须与处理后的配置值完全一致；服务端返回值不会去掉斜杠或放宽比较。推荐直接填写 Discovery 响应中的 `issuer`，本例不带尾斜杠。 [Keycloak OIDC 端点](https://www.keycloak.org/securing-apps/oidc-layers)
- `redirect_uri` 是 Keycloak 登录后让浏览器访问的 Skillhub 后端回调地址。客户端的 **Valid redirect URIs** 要包含同一个 URL。
- `client_secret_env` 只填环境变量名。`client_secret_basic` 指 Skillhub 后端在兑换授权码时，用客户端 ID 和密钥进行 HTTP Basic 客户端认证。
- `ssl_verify` 控制当前渠道的后端 HTTPS 证书校验，默认 `true`，省略时保持原有校验行为；仅接受 YAML 布尔值 `true`、`false`，不要加引号。此设置覆盖 Discovery、JWKS 公钥、Token 兑换和 UserInfo 请求，包括登录后发布、审核时的用户资料查询。内部 CA 环境优先保持 `true`，挂载包含公共 CA 和企业根 CA 的证书包，并通过后端环境变量 `SSL_CERT_FILE` 指向该文件。
- 明确接受未验证的身份服务时，可在当前渠道的 `settings` 下配置 `ssl_verify: false`。HTTPS 仍加密传输，但不再校验证书链、有效期和域名，存在服务器被冒充的风险。此开关不影响浏览器的证书信任，不等同于 `allow_insecure_http`，也不关闭 state、PKCE、nonce、ID Token 签名/issuer/audience/有效期、用户身份及审核权限校验。不同渠道独立配置，GitCode/GitHub/AgentOS 的现有实现和行为不变。先部署支持该字段的后端镜像，再更新 YAML 并滚动重启全部后端副本；仅更新 ConfigMap 不会刷新已运行进程的配置。
- 需要请求重新认证时，在 `settings` 下增加 `prompt: login`。Skillhub 退出只清除应用登录态，Keycloak 及上游企业 SSO 的浏览器会话可能继续有效；企业 SSO 场景下的重新认证及账号切换，还需核对下文的上游配置与行为。

### 通过 Keycloak 选择企业 SSO（可选）

如果目标 Realm 已在 **Identity providers** 中接入企业 SSO，可在当前渠道的 `settings` 下追加 `kc_idp_hint`，保留其他配置：

```yaml
settings:
  # 保留现有 issuer、client_id、redirect_uri 等配置
  kc_idp_hint: corp-sso
```

将 `corp-sso` 替换为 **Keycloak → 当前 Realm → Identity providers → 企业 SSO → Alias** 的实际值；例如只有 Alias 确实为 `mcp-gateway` 时才填写该名称，不能用 Client ID、Audience 或网关名称代替。直接通过 **User federation** 接入 LDAP 的场景通常无需该参数。Keycloak 按现有会话和认证流程处理这一提示，可能引导用户到企业 SSO；SSO 账号关联及后续 Token 签发仍由 Keycloak 完成。 [Keycloak 身份源提示说明](https://www.keycloak.org/docs/latest/server_admin/#_client_suggested_idp)

此字段仅接受字符串或 `null`；字符串先去除首尾空白，省略、设为 `null`、空字符串或纯空白时不追加授权参数，保持原有行为。规整后的非空值经 URL 编码追加到授权请求，不写入 Token 兑换或 UserInfo 请求，也不更改 state、PKCE、nonce、签名及审核权限校验。可与 `prompt: login` 同时配置，GitCode/GitHub/AgentOS 不读取此字段。

**上游 SSO 的重新认证边界。** 同时配置这两个参数，表示 Skillhub 向 Keycloak 指定身份源并请求重新认证，不保证企业 SSO 一定重新显示登录页或支持切换账号。Skillhub 不会因此调用 Keycloak 或企业 SSO 的退出接口。

- 上游使用 OIDC 时，在 **Keycloak → Identity providers → 对应企业 SSO** 中核对 **Prompt** 或参数转发配置。部分版本会在未显式配置 IdP Prompt 时自动转发客户端的 `prompt`；如果客户版本提供 **Pass prompt** 开关，则按实际版本启用该转发能力。不要把“必须打开某个固定名称的开关”当作所有版本的通用步骤。上游 SSO 也须支持并处理 `prompt=login`。 [官方 OIDC 身份代理实现](https://github.com/keycloak/keycloak/blob/main/services/src/main/java/org/keycloak/broker/oidc/AbstractOAuth2IdentityProvider.java)
- 上游使用 SAML 时，应核对实际版本的 **Force Authentication / ForceAuthn** 或等效强制认证配置，以及企业 SSO 的处理策略，不能直接套用 OIDC 的 Prompt 开关。 [Keycloak SAML 身份代理说明](https://www.keycloak.org/docs/latest/server_admin/)
- 验证时在浏览器 Network 中开启保留日志，检查 **Keycloak 发往企业 SSO** 的真实认证请求是否包含 `prompt=login` 或等效强制认证信息，再确认企业 SSO 是否执行重新认证。仅确认 Skillhub 发往 Keycloak 的请求包含 `prompt=login` 不足以证明上游行为。重新认证也不必然要求输入密码或提供账号选择，最终以客户 SSO 的认证和账号切换策略为准。

先部署包含该字段支持的后端镜像，再修改独立 ConfigMap 的 `data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 并滚动重启全部后端副本。旧镜像可能将此字段视为未知配置并停用当前渠道。前端无需修改或重建。验证时在浏览器 Network 中查看 `/api/v1/auth/oauth/keycloak/start` 的 302 响应，其 `Location` 指向 Keycloak 授权端点且查询参数包含所配 `kc_idp_hint`；再用实际企业账号验证登录、发布和审核。

### 配置后端环境变量

将以下公共环境变量写入现有后端部署配置。Kubernetes/OpenShift 的插件正文另由独立 ConfigMap 注入，不在普通 ConfigMap 中重复定义；直接运行和 Docker Compose 的正文注入方式见下文。

```dotenv
MARKET_IDENTITY_EXTENSIONS_ENABLED=true
MARKET_OAUTH_FRONTEND_ORIGIN=https://hub.example.com
MARKET_REVIEW_ADMIN_USERNAMES=reviewer01
```

- `MARKET_IDENTITY_EXTENSIONS_ENABLED` 是所有第三方账号扩展的总开关，渠道的 `enabled` 或其他 `enabled_env` 不能覆盖它。关闭后扩展登录、回调、会话兑换以及已有扩展 token 的业务鉴权均被拒绝，GitCode、GitHub、AgentOS 和系统管理员 Token 的原有行为不变。修改开关后需重启全部后端副本；不会删除已有资产，也不会撤销 Keycloak 自身的 token 或单点登录会话。
- `MARKET_OAUTH_FRONTEND_ORIGIN` 是 GitCode、GitHub、AgentOS 和第三方插件（如 Keycloak）共用的前端回跳地址，只需配置一次。OpenShift 模板中的注释示例位于登录/审核公共配置区域，紧随 `MARKET_GITHUB_OAUTH_ENABLED`，同样供 Keycloak 使用；在后端实际引用的 ConfigMap 的 `data` 下取消该项注释，填写浏览器实际访问的前端基地址，包含协议、实际端口和路径前缀。已有正确值时沿用，不重复添加同名项；保存后滚动重启全部后端副本。此项不代替各渠道的启用开关、客户端凭据和回调地址。前端以 `/hub` 部署时，基地址可为 `https://hub.example.com/hub`，回调继续使用同一域名根路径下的 `/api/v1/auth/oauth/keycloak/callback`，并确保网关转发这条路径。
- 审核名单已有账号时，将 `reviewer01` 追加到原名单，例如 `alice,bob,reviewer01`。如果部署使用 `MARKET_REVIEW_ADMIN_USERNAMES_FILE`，在原名单文件中追加，保持环境变量名单为空以继续使用文件。权限判断按用户名跨渠道匹配，应采用在已启用渠道中不会冲突的审核员用户名，并由管理员管控其使用。
- 通过部署的密钥管理机制，将 Keycloak Client Secret 以 `SKILLHUB_ENTERPRISE_SECRET` 注入后端进程。已启用 Skillhub 密钥加密的部署，沿用现有 Root Key 或 KMS 体系生成兼容密文再注入。将真实凭证仅保存在密钥管理系统及其受控运行环境。 [Skillhub 密钥读取实现](../../../marketplace/common/security/security_utils.py)
- Skillhub 默认禁止自审。启用自动审查的环境中，Skill 需先通过自动审查，再进入人工审核。 [配置项与默认值](../../../.env.example)

### 应用服务器配置

确认已部署前后端包含扩展功能，后端镜像支持新的 `MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 入口。多副本或多进程使用共享 Redis 保存 OAuth 临时状态。

**直接运行或 Docker Compose。** 复用模板 `data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 的完整正文，通过服务管理器或 Compose `environment` 注入同名变量。Client Secret 沿用现有密钥机制。插件 YAML 不再挂载到容器；Compose 须重建后端容器才能应用新环境变量。抽取正文和完整合并示例见[通用指南第 6 节](<../3. 安装指导/Keycloak HTTPS 证书配置与挂载.md#6-按部署方式注入配置与提供-ca-文件>)。

**Kubernetes / OpenShift。** 后端普通 ConfigMap（仓库 K8s 为 `marketplace-env`，OpenShift 为 `skillhub-backend-config`）只合并公共项，保留其他值；模板总开关默认关闭，准备启用时改为 `"true"`：

```yaml
data:
  MARKET_IDENTITY_EXTENSIONS_ENABLED: "true"
  MARKET_OAUTH_FRONTEND_ORIGIN: "https://hub.example.com"
  MARKET_REVIEW_ADMIN_USERNAMES: "reviewer01"
```

在实际后端所在命名空间应用填写后的独立插件 ConfigMap。以下命名空间 `skillhub` 仅示意，仓库 K8s 默认是 `skillhub-system`：

```sh
kubectl -n skillhub apply -f ./identity-extensions-configmap.yaml
```

OpenShift 可用 `oc`，或在 **Workloads → ConfigMaps → Create ConfigMap → YAML view** 导入完整清单。Form view 的 Key 为 `MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML`，Value 为以 `providers:` 开头的正文；详情见[通用指南第 4.1 节](<../3. 安装指导/Keycloak HTTPS 证书配置与挂载.md#41-创建身份配置-configmap>)。

把 Client Secret 追加到后端实际引用的业务 Secret，键名为 `SKILLHUB_ENTERPRISE_SECRET`，保留其他凭据。不必重复新建 Secret。随后在现有后端容器的 `envFrom` 中追加：

```yaml
# 合并到实际后端容器，保留原来的普通 ConfigMap 和 Secret 引用。
envFrom:
  - configMapRef:
      name: skillhub-identity-extensions
      optional: true
```

仓库 K8s/OpenShift Deployment 已包含上述引用。`optional: true` 允许默认关闭扩展时不创建该 ConfigMap；打开总开关但缺少正文时扩展不可用并记录告警。不要在普通 ConfigMap、Secret 或容器 `env` 再设置同名正文变量。无需插件配置 volume/volumeMount。

修改插件 ConfigMap、Secret 或公共环境变量后，更新全部后端副本；环境变量和注册表不会热更新：

```sh
kubectl -n skillhub rollout restart deployment/skillhub-backend
kubectl -n skillhub rollout status deployment/skillhub-backend
```

部署模板及命名以实际为准：[K8s](../../../docker/k8s/marketplace-deploy.yaml)、[OpenShift](../../../docker/openshift/DEPLOYMENT.md)。

### 启用 HTTPS 证书校验（通用）

证书信任配置适用于直接运行、Docker Compose、Kubernetes 和 OpenShift；下面列出 Kubernetes/OpenShift 步骤，其他部署方式见[通用指南第 6 节](<../3. 安装指导/Keycloak HTTPS 证书配置与挂载.md#6-按部署方式注入配置与提供-ca-文件>)。仓库提供[身份配置](../../../config/identity-extensions/identity-extensions-configmap.example.yaml)、[证书包结构](../../../config/identity-extensions/ca-bundle-configmap.example.yaml)和[挂载补丁](../../../config/identity-extensions/marketplace-deployment-tls.patch.example.yaml)。这些示例不属于默认部署集合，渠道默认关闭；挂载补丁不是完整 Deployment，不能直接导入覆盖。

1. 确认 Keycloak 服务就绪且 Discovery 返回 JSON，配置客户端和用户。公共配置与本文统一使用渠道 `keycloak`，保持所选渠道与两边回调地址一致；已有部署无需因示例统一而更名。
2. 如果 Keycloak 使用后端已经信任的公共 CA，保持 `ssl_verify: true`，无需自定义 CA 包。内部 CA 场景从管理员或 Route 的 CA 证书字段获取正确根 CA，合并公共 CA 后创建 `skillhub-ca-bundle`，数据键为 `ca-bundle.pem`。
3. 创建插件 ConfigMap，把 Client Secret 追加到后端实际引用的 Secret；显式打开总开关和渠道开关，更新前端地址和审核员名单，通过 `envFrom` 注入插件正文。内部 CA 场景另设 `SSL_CERT_FILE=/app/certs/ca-bundle.pem`。
4. 内部 CA 路线仅合并证书只读挂载，保留原有 Deployment 配置；公共 CA 路线无需该卷。插件正文通过环境变量提供，不挂载 YAML 文件。仅设置 `SSL_CERT_FILE` 不会创建证书文件。
5. 查看 Conditions、Events 和新 ReplicaSet；配额满时先释放经确认不再需要的历史版本名额或联系管理员。旧 Pod 可继续健康响应，但没有新挂载；必须等所有副本切换到新 ReplicaSet。
6. 在每个新 Pod 的实际后端容器检查插件环境变量及可选 CA 文件存在、可读，并显式开启 HTTPS 校验访问 Discovery/JWKS；随后按第 4～6 节验证登录、上传 Skill 和审核。多副本先确认 OAuth 使用共享 Redis。

详细的控制台点击位置、证书合并、验证命令、配额处理和证书更新步骤集中维护在 [Keycloak HTTPS 证书配置与挂载](<../3. 安装指导/Keycloak HTTPS 证书配置与挂载.md>)。插件环境变量通过 ConfigMap 注入、CA 文件通过 `subPath` 挂载时，修改后均须滚动更新全部后端副本。

## 4. 使用 Keycloak 登录 Skillhub

配置应用后，先检查三个位置。

1. 从后端 Pod 的终端访问 `https://sso.example.com/realms/company/.well-known/openid-configuration`，确认返回的 `issuer` 与 YAML 中去掉尾部斜杠后的值完全一致，且后端可访问响应中的 Token、UserInfo 和 JWKS 地址。
2. 在浏览器打开 `https://hub.example.com/api/v1/site/config`，确认 `identity_extensions` 中包含 `id: keycloak`、`adapter: keycloak` 和 `display_name: 企业账号登录`。
3. 如果渠道为空，检查后端 Pod 日志、总开关和渠道开关、独立 ConfigMap 的 `MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 正文、后端容器的 `envFrom` 引用及 Secret 键名。修正后滚动更新后端。

配置多个扩展渠道时，一个渠道初始化失败只会隐藏和禁用该渠道，其他正常渠道继续可用。同一 Keycloak 适配器下的渠道分别校验配置和 Secret。若只有某个渠道缺失，查后端 `stage=provider_init` 日志中的 `provider_id`、配置项序号 `entry_index` 和 `error_type`；若正文未注入、为空，或 YAML 存在语法、顶层结构、重复键等错误，则不加载扩展渠道，查 `stage=registry_init`、`config_source=environment`。日志不输出原始异常或密钥值。修复后滚动更新全部后端副本，初始化失败不会在每次登录时自动重试。

打开服务器上的 Skillhub，点击 **登录 → 企业账号登录**。浏览器跳转到 Keycloak 后，使用发布者账号登录，例如 `publisher01`。返回 Skillhub 后，在个人中心查看当前账号。

浏览器开发者工具的 **Network** 面板中，`/api/v1/auth/me` 响应的 `data.login` 应为 `publisher01`，`data.is_market_moderation_admin` 应为 `false`。审核员登录后，后一个字段应为 `true`。

排查登录问题时，可通过响应头的 `x-request-id` 查询后端现有日志目录中的 `app.log`，查看 `provider=keycloak` 以及 `oauth_start`、`oauth_callback`、`oauth_session_exchange` 或 `oauth_me` 操作。每个请求的完成日志包含操作 ID 和处理结果；回调通过 `302` 返回登录页时也可能是认证失败，应查看 `result` 和标准错误码。总开关关闭、渠道初始化失败及请求参数错误也会记录。上述操作日志不会输出原始凭证、完整回调参数或插件异常正文，日志查询时无需提供 Token 或 Client Secret。操作日志和资产发布、审核的数据库审计记录分别用于技术排查与业务追溯。 [操作日志说明](./扩展账号接入.md#操作日志与错误处理)

## 5. 用发布者账号上传资产

以已下载的 `hello-skill` 为例。

1. 在 Skillhub 右上角点击 **+ 发布**，选择 **Skill** 和 **新 Skill（首次发布）**。给已有 Skill 发布新版本时，在表单中关联该 Skill。
2. 点击目录选择器，选择已下载的 Skill 目录。如果下载的是 ZIP，先解压，再选择直接包含 `SKILL.md` 的目录。
3. 填写表单。**Skill 包名**与 `SKILL.md` 中的 `name` 一致，例如 `hello-skill`。填写**显示名**和**版本号**，首次发布可用 `1.0.0`。按发布需求选择 **公开** 或 **私有**。
4. 点击 **发布Skill**。在 **个人中心 → 我的上传** 查看该版本。**审核中**表示已进入人工审核队列。**审查中**表示自动审查尚未结束。**发布失败**时，打开详情查看原因。 [Skill 发布表单与状态](./Agent资产发布.md)

## 6. 用审核员账号审核 Skill

1. 在另一浏览器配置文件或无痕窗口打开 Skillhub，通过 **企业账号登录**使用审核员账号，例如 `reviewer01`。
2. 进入 **个人中心 → 待审核**，在 **资产类型** 中选择 **Skill**。按显示名找到提交的 Skill，打开详情，核对发布者和待审核版本。
3. 点击 **审核通过**。页面显示「审核已更新」后，可以在 **审核历史** 查看处理记录。如需退回，点击 **审核驳回**并填写原因。 [审核管理员操作](./角色与权限.md#审核管理员操作)
4. 审核通过后，发布者可在 **个人中心 → 我的上传** 查看 **发布成功** 的状态。公开的 Skill 随后进入市场，私有的 Skill 按权限访问。

## 常见问题

| 现象 | 按顺序检查 |
|---|---|
| 登录页没有 **企业账号登录** | 查 `/api/v1/site/config` 的 `identity_extensions`。为空时先确认总开关 `MARKET_IDENTITY_EXTENSIONS_ENABLED=true`，再检查渠道的 `enabled` 或 `enabled_env`、正文环境变量及其 `envFrom` 注入、密钥注入和启动日志，并确认所有后端副本已重启。接口已有渠道时，确认浏览器加载的是包含扩展入口的前端构建，必要时强制刷新页面。 |
| 其他第三方渠道正常，只有企业渠道缺失 | 查 `stage=provider_init`、`provider_id=keycloak` 的初始化日志，核对该渠道字段、适配器目录、Secret 注入及异步接口。修正后重启全部后端副本。正常渠道无需删除或重新配置。 |
| Keycloak 报 `Invalid parameter: redirect_uri` | 逐字符对照客户端的 **Valid redirect URIs** 和 YAML 的 `redirect_uri`，包括 HTTPS、端口、渠道 ID、路径和末尾斜杠。 |
| 发起登录返回 `502`，Pod 内访问 Discovery 报 `CERTIFICATE_VERIFY_FAILED` | 默认 `ssl_verify: true` 会校验证书。优先修复 Keycloak 证书链或挂载可信 CA 证书包并设置 `SSL_CERT_FILE`；明确接受未验证的身份服务时，在该渠道 `settings` 下设置 `ssl_verify: false` 并滚动重启全部后端副本。`allow_insecure_http` 和对象存储的证书开关不能替代此设置。 |
| 登录回调失败或兑换授权码失败 | 检查回调请求是否经原访问域名到达 Skillhub 后端。核对客户端认证、密钥、`S256`、Issuer、证书和后端网络。多副本部署检查共享 Redis。修正后从登录页重新发起登录。 |
| 需要定位某次登录失败 | 用响应头 `x-request-id` 查询 `app.log` 中对应操作的完成结果、错误码和阶段诊断。发起登录、回调和会话兑换分别是不同请求，不应把 state、授权码或 Token 复制到日志中作为关联值。 |
| 使用审核员账号登录后没有 **待审核** | 查 `/api/v1/auth/me` 的 `login` 与权限标志。核对 Keycloak 的 `preferred_username`、Skillhub 生效的审核名单及其优先级。修改环境变量后滚动更新后端，再用独立窗口登录。 |
| 有 **待审核**菜单，但找不到版本 | 用发布者账号确认提交成功，并检查版本处于 **审核中**。若仍为 **审查中**，先看自动审查结果。 |

适配器配置、登录链路和扩展约定可参见仓库说明。 [扩展账号接入](./扩展账号接入.md)
