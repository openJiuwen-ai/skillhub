# 第三方账号配置与证书挂载示例

本目录集中提供第三方账号插件的配置和可选证书挂载示例，当前以 Keycloak 为例。插件加载器只读取环境变量 `MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 中的 YAML 正文，不再读取插件配置文件。GitCode、GitHub、AgentOS 的认证、发布和审核实现不变。

| 文件 | 用途 |
| --- | --- |
| [identity-extensions-configmap.example.yaml](identity-extensions-configmap.example.yaml) | 唯一的插件配置模板，现在是可直接应用的独立 ConfigMap；`data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 的正文顶层为 `providers`；渠道默认 `enabled: false`、`ssl_verify: true` |
| [ca-bundle-configmap.example.yaml](ca-bundle-configmap.example.yaml) | 可信 CA 包结构，必须用实际公共及企业 CA PEM 内容替换占位值 |
| [marketplace-deployment-tls.patch.example.yaml](marketplace-deployment-tls.patch.example.yaml) | 仅追加 CA 只读挂载的战略合并补丁；不是完整 Deployment |

完整步骤见[登录接入指南](../../docs/zh/3.%20安装指导/登录接入指南.md)。证书信任的详细操作见[Keycloak HTTPS 证书配置与挂载](<../../docs/zh/3. 安装指导/Keycloak HTTPS 证书配置与挂载.md>)，以 Keycloak 为例的操作演示见[登录与发布审核指南](<../../docs/zh/4. 用户指南/Keycloak 登录与 Skill 发布审核.md>)。

## Kubernetes / OpenShift

1. 复制插件 ConfigMap 模板到受控部署目录，修改 `data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 内的实际地址和客户端信息。已有渠道合并到正文的 `providers`，不要覆盖。
2. 在后端所在命名空间应用这份 ConfigMap 清单，例如 `kubectl -n skillhub apply -f <填写后的配置清单>`；OpenShift 可用 `oc` 替换 `kubectl`，也可在控制台导入完整清单。不再使用 `create configmap --from-file` 包装此模板。
3. 后端容器通过 `envFrom.configMapRef` 引用独立的 `skillhub-identity-extensions`。仓库 K8s/OpenShift Deployment 已配置 `optional: true`，未启用扩展的部署无需创建它。总开关开启但未注入正文时，扩展不可用并记录初始化告警。
4. 后端普通 ConfigMap 仅维护 `MARKET_IDENTITY_EXTENSIONS_ENABLED` 总开关，不要重复设置正文变量。示例总开关和渠道均默认关闭，启用时须显式打开两者。
5. Client Secret 通过现有业务 Secret 注入。内部 CA 场景另行提供 CA 包，应用证书挂载补丁并设置 `SSL_CERT_FILE`；无需插件 YAML 卷。
6. 每次更新环境变量 ConfigMap 或 Secret 后，滚动重启全部后端副本。容器环境变量及进程内注册表不会自动更新。

所有资源须在同一命名空间/Project。模板没有固定 namespace；仓库 K8s 默认使用 `skillhub-system`，命令中的 `skillhub` 仅示意。保留 Deployment 中其他 `envFrom`、`env`、镜像、启动参数、探针和卷。不要在后端 `env` 中再写同名正文变量，以免覆盖 ConfigMap 注入。

## 直接运行 / Docker Compose

复用唯一模板的 `data.MARKET_IDENTITY_EXTENSIONS_CONFIG_YAML` 值作为环境变量正文，不能把整个 ConfigMap 清单或文件路径作为变量值。直接运行由服务管理器注入多行字符串；Compose 在后端 `environment` 中设置同名变量。不再挂载插件 YAML；内部 CA 的文件供应和只读挂载仍保留。示例见通用指南第 6 节。

## 渠道、密钥与证书

示例渠道 ID 与回调路径统一为 `keycloak`；已有部署无需更名。`client_secret_env: SKILLHUB_ENTERPRISE_SECRET` 是凭据变量名，与渠道 ID 独立，沿用现有密钥读取机制。

Keycloak 接企业 SSO 时，可在渠道 `settings` 中配置 `kc_idp_hint: corp-sso`。其值须与当前 Realm 的 **Identity providers → Alias** 一致，不是 Client ID、Audience 或 LDAP 用户联合名称。插件只在 Keycloak 授权请求中追加该参数，由 Keycloak 按认证流程选择外部身份源；它不授予 Skillhub 发布或审核权限。字符串先去除首尾空白；省略、设为 `null`、空字符串或纯空白时不追加参数，保持现有登录行为。先部署支持此字段的后端镜像，再更新 ConfigMap 并滚动重启全部后端副本；无需修改前端或内置登录渠道。与 `prompt: login` 同用时，上游 SSO 是否重新认证仍取决于实际 IdP 协议、参数传递和上游策略，详见登录指南中的重新认证边界说明。

`ssl_verify` 默认 `true`。后端已经信任服务端 CA 时无需额外证书包；企业内部 CA 场景保留公共 CA 并追加所需企业根 CA。`SSL_CERT_FILE` 指向实际可读的 CA 文件，影响进程中采用默认环境设置的 HTTPX 客户端，不只影响本插件。不要把 Client Secret、私钥或客户专用 CA 包提交到示例中。
