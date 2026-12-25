# 一体机 SkillHub HTTPS 接入需求

## 目标与边界

依据 2026-12-24《SkillHub HTTPS 接入设计》及部署图，基线为 SkillHub `origin/develop@e36f4dc`。部署方先升级服务端，再分批升级 Client。新版通过 Manager 的 HTTPS 入口登录、发布和下载。兼容期内旧版仍能使用原地址、原授权和已有功能。关闭兼容不影响新版。独立部署、企业资源管理服务复用的后端镜像以及非 AgentOS 登录渠道保持原有行为。

本仓交付 SkillHub 前端 Nginx 模板、后端入口识别、AgentOS 授权绑定、S3 下载签名选择及出站证书校验。Manager 负责发证、对外 TLS、端口映射、精确回调白名单和镜像装配。Client、Platform 按实际访问地址验证服务端证书。权限、审批、业务接口字段、包内容、存储凭据和数据库结构保持不变。

## 用户路径

| 场景 | 新版 | 旧版兼容开启时 |
| --- | --- | --- |
| 市场入口 | Manager HTTPS 8097 → 前端内网 9003 → 后端 8100 | 宿主 HTTP 8098 → 前端 9002 → 后端 8100 |
| AgentOS 回调 | `https://<host>:8097/api/v1/auth/oauth/agentos/callback` | `http://<host>:8098/api/v1/auth/oauth/agentos/callback` |
| 换取令牌和获取用户资料 | Manager HTTPS | Manager HTTPS |
| 私有 MinIO 下载 | 按 Manager 存储 HTTPS 入口签名 | 按原 MinIO HTTP 地址签名，通常为 8099 |
| 上传、探桶和内部读写 | 原存储连接 | 原存储连接 |

端口采用设计示例，9003 为本仓提出的内网端口，需 Manager 配套。判断依据是本次请求进入 SkillHub 的监听端口。旧 Client 经 Platform 安装时，若 Platform 通过 HTTPS 查询市场，应返回 HTTPS 地址。

## 功能要求

1. **入口隔离**。根路径与 `/hub` 都支持双入口。9003 只允许指定 Manager Nginx 连接，不映射到宿主机。前端以本地端口覆盖 `X-MindAgent-Legacy-Transport` 与转发协议，保留外部 Host 和端口。普通请求与插件上传继续使用原有大小限制。后端只信任指定前端的直连来源，缺少、重复或异常标记默认按 HTTPS 处理。禁止根据 User-Agent、Host 或客户端自带转发头选择 HTTP。
2. **授权一致性**。只从部署配置选择完整的 AgentOS 回调 URI。发起授权时与 state 绑定，回调校验后原样用于换令牌。一次性票据、Cookie 和 Bearer 会话恢复均须核对入口。跨入口请求失败，不扩大权限，不延长会话。保留一次性消费、CSRF、过期和撤销规则，登录回环地址仍只允许原有本机地址。HTTPS 登录必须使用 Secure Cookie。
3. **升级**。兼容期内仅旧入口可恢复升级前无入口标记的有效 AgentOS 会话。升级时尚未完成的无标记 state 和一次性票据须重新发起授权。关闭兼容后旧入口失效，新授权及 HTTPS 存储入口继续可用。
4. **签名前选地址**。私有 MinIO 通过两个独立客户端共享桶、对象、凭据、文件名与有效期。公开签名客户端只用于本地生成 URL，不探桶、不改写已签名 URL。覆盖 artifacts、302、图标、预览和模板。原有 HTTPS OBS 地址及动态凭据逻辑保持不变。禁止缺少新版地址时改发 HTTP 链接。
5. **信任和日志**。Manager 提供可读的 PEM 信任文件。AgentOS 的 HTTPX 保留公共根并加载企业 CA，要求正确的证书链、有效期和域名或 IP 的 SAN，禁用仅匹配 CN 的回退。后端直连私有 HTTPS 存储时给 boto3 显式传递 CA 文件。原 MinIO 可继续使用同机 HTTP。不得下发客户端私钥、忽略验证错误或自动降级。访问日志不记录授权码、票据和完整预签名参数。

## 配置及交付约定

| 配置 | 消费方 | 约束 |
| --- | --- | --- |
| `MINDAGENT_MANAGER_IP` | 前端 | Manager Nginx 直连源 IP。缺省拒绝 9003 的访问。仅供内网使用 |
| `MARKET_MINDAGENT_FRONTEND_IP` | 后端 | 指定前端直连源 IP。部署时固定或由 Manager 注入，禁止共享网段或通配符。保留真实 TCP 对端，不启用 Uvicorn 的全局代理头信任 |
| `LEGACY_CLIENT_HTTP_ENABLED` | 后端及外部部署 | 本次一体机默认 true。false 时拒绝旧入口。独立部署不注入一体机配置 |
| `MARKET_AGENTOS_OAUTH_REDIRECT_URI` 和 `MARKET_AGENTOS_OAUTH_LEGACY_REDIRECT_URI` | 后端 | 前者为 HTTPS 完整回调，后者仅兼容开启时提供。两者使用同一主机名，分别加入 Manager 允许列表 |
| `MARKET_OAUTH_FRONTEND_ORIGIN` | 后端 | 浏览器 HTTPS 登录落点，保留部署路径。旧入口使用旧回调的源站 |
| `MARKET_AGENTOS_OAUTH_AUTHORIZE_URL`、`MARKET_AGENTOS_OAUTH_TOKEN_URL`、`MARKET_AGENTOS_AUTH_USER_API_URL` | 后端 | 一体机 AgentOS 使用 HTTPS |
| `MARKET_S3_ENDPOINT` 和 `MARKET_S3_PUBLIC_HTTPS_ENDPOINT` | 后端 | 原地址负责内部操作和旧签名。后一项为新版 MinIO 专用 HTTPS 源站，无用户信息、路径、查询或片段 |
| `SSL_CERT_FILE` 和 `MARKET_S3_CA_BUNDLE` | 后端 | 公共根与企业 CA 合并包只读挂载。S3 专用路径优先，未设置时一体机复用前者。轮换后重建容器 |

Manager 必须将 8097 的反代上游切至 9003，覆盖外来转发头，保留外部 Host、端口及大包上传能力。存储 HTTPS 入口保留签名的 Host、路径和查询，支持 GET、HEAD、Range 和流式响应。关闭兼容时同步撤销 8098、8099 的对外映射及旧回调白名单，不移除同机存储或新版入口。升级和重启保留已有显式关闭值。支持窗口按发布清单维护一至两个版本。

## 升级与兼容

| 部署方式 | 预期行为 | 上线前检查 |
| --- | --- | --- |
| 原配置直接换镜像 | 仍走原单入口，沿用原回调与存储地址。新内网端口默认拒绝请求 | 不注入上述一体机新增变量，尤其不要给独立的 skill-installer 注入它们 |
| 同时启用新旧入口 | 旧版继续访问 HTTP，新版使用 HTTPS。一次登录从发起到会话恢复始终走同一入口 | 先配置双回调、存储入口、证书和容器 IP，再同步切换前后端及上游。仅配置兼容开关或公开签名地址、漏配前端 IP 时后端会拒绝启动 |
| 停用 HTTP 兼容 | 原 HTTP 请求和会话无法继续使用，HTTPS 正常 | 部署脚本的健康检查和预置资源导入必须先迁出旧端口。新旧安装包均验收后再撤销映射 |

部署联调还需确认以下事项。

- Manager 当前的 `deploy/skillhub/skillhub.sh` 中，`wait_healthy` 和预置资源导入仍访问本机 8098。健康检查可改用容器内 `/api/health`，预置资源导入应使用已验证 CA 的正式 HTTPS 入口。前端 Compose 的 `environment` 要显式传入 `MINDAGENT_MANAGER_IP`，仅写到宿主配置文件无法让容器取得该值。
- 旧 HTTP 地址要对旧 Client 可达。若 Manager 仍将 8098 只绑定回环或把原 MinIO 8099 切换为 HTTPS，单独更新 SkillHub 无法恢复外部 HTTP 访问。兼容仅限受控网络并按计划退出。
- 沿用主线的会话兼容协议。浏览器带 Origin 兑换 `/session` 时只发放会话 Cookie，无 Origin 的客户端可以从 `data.access_token` 读取 SkillHub 会话令牌。两种方式都不返回上游厂商令牌。用实际制品确认发布授权以及旧版厂商 Bearer 的恢复和登出都在同一入口完成。
- 一体机的 AgentOS HTTPX 和 S3 HTTPS 使用直连配置，不读取环境代理。使用外部 OBS 的现场需确认网络直达与合并信任包。检索、分发和推荐离线任务在一体机环境复用相同的 S3 配置。boto3 的 [verify 参数](https://docs.aws.amazon.com/boto3/latest/reference/core/session.html) 支持 CA 路径，严格禁止 CN 回退还需设置 botocore 连接池中的 TLS 上下文。升级 SDK 时须复跑真实 TLS 测试，无法设置时拒绝该连接。

回退时应同步恢复原前端、后端和 Manager 的上游、端口及白名单配置。无需迁移数据库或轮换业务密钥。禁止通过关闭证书验证或在请求失败后自动改走 HTTP 来回退。

## 验收

| 编号 | 验证动作 | 通过条件 |
| --- | --- | --- |
| T02–T05 | 用两种路径访问市场，浏览器登录、上传大包、审批、撤回，本机及一体机安装 | 外部 HTTPS 无降级，业务结果与原链路一致 |
| T06、T07 | 分别用正确 CA、错误 CA、过期、缺中间证书、错误 SAN、仅 CN 的证书建连 | 正确链和名称通过，失败不切换协议，公共信任仍可用 |
| T11、T16 | 并发访问新旧入口，伪造协议头，跨入口使用 state、票据和会话 | 只按可信来源选回调和签名，跨入口不能登录或复用会话 |
| T09、T10、T14、T15、T17 | 旧版保留登录后升级，关闭兼容，重启并轮换证书 | 旧授权在兼容期有效，关闭后旧入口失效，HTTPS 仍可用 |
| T19 | 核对前后端访问日志 | 无授权码、令牌、一次性票据或完整签名查询串 |

合入前运行仓内自动化测试。交付验收还需 Manager、Platform 与 Client 使用同一组实际镜像、现场证书及历史安装包，核对回调白名单、存储下载内容与端口隔离。
