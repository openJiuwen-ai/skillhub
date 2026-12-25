# 一体机 SkillHub HTTPS 接入需求

## 目标与范围

一体机先升级服务端，新版 Client 与 Manager 通过 HTTPS 访问 SkillHub。兼容期保留前一至两个版本 Client 的原 HTTP 地址、端口和路径。客户端在发布授权时会精确比对回调地址，SkillHub 应根据本次授权的入口选择预先登记的完整回调 URI。

Manager Nginx 负责 TLS 终止。SkillHub 前端仍只监听 HTTP 9002，后端沿用原服务端口。客户端无需增加版本标记。入口校验仅用于 AgentOS OAuth 的 `start` 与 `callback`。原本机 `redirect_to`、票据兑换、Cookie 和 Bearer 会话、账号校验、审批、发布、下载、安装及其他登录渠道保持原逻辑。

| 访问方 | 对外地址示例 | 到达 SkillHub 前端的路径 | 授权回调 |
| --- | --- | --- | --- |
| 新版 Client、Manager | `https://hub.example.com:8097` | Manager Nginx → HTTP 9002 | 同主机 HTTPS 8097 |
| 历史 Client | `http://hub.example.com:8098` | 宿主机端口映射 → HTTP 9002 | 同主机 HTTP 8098 |

示例端口可按现场配置调整。根路径和 `/hub` 部署均支持原 `/api/v1` 接口。兼容期间旧 HTTP 仍为明文，应限制在原有可达范围内，不强制重定向。

## 入口识别与授权

1. Manager Nginx 在 HTTPS 入口覆盖 `X-Forwarded-Proto` 为 `https`，保留外部主机、端口及原路径。SkillHub 前端只对指定的 Manager 直连 IP 采信该值。直接访问的旧请求统一覆盖为 `http`，即使请求自带协议或来源头。来自 Manager 的协议头缺失、重复或异常时，前端不发送授权协议标记。
2. 一体机模式下，SkillHub 后端检查真实 TCP 对端是否为指定前端，且 `X-Forwarded-Proto` 只有一个有效值。入口不明或 HTTP 兼容已关闭的旧授权请求返回 403。禁止根据 Host、外部转发来源、查询参数或客户端版本拼接回调。
3. `GET /api/v1/auth/oauth/agentos/start` 从配置选择完整 URI，在 302 授权地址中传递 `redirect_uri`，并将其写入本次服务端 `state` 记录。客户端的授权决定继续走原 Platform 路径。
4. `GET /api/v1/auth/oauth/agentos/callback` 原子消费 `state`，核对当前入口对应的 URI 与记录完全一致。入口不一致、回调配置改变、状态缺失、过期或重放均不能换取令牌。换令牌时使用记录中的原 URI。升级前尚未完成且没有入口绑定的授权需要重新发起，已生效的会话仍按原规则使用。
5. 沿用原本机回环地址校验与一次性票据机制。访问日志只记录路径，后端脱敏授权码、状态、票据和签名参数。

## 部署配置

以下示例仅供一体机开启 TLS 时使用。独立部署及未启用该功能的复用镜像沿用原单回调配置，不注入一体机专用变量。

| 变量 | 配置位置 | 示例或要求 |
| --- | --- | --- |
| `MINDAGENT_MANAGER_IP` | SkillHub 前端容器 | Manager Nginx 连接前端时的实际源 IP，例如 `172.20.0.2` |
| `MARKET_MINDAGENT_FRONTEND_IP` | SkillHub 后端容器 | 前端连接后端时的实际源 IP，例如 `172.21.0.3`，配置该值启用入口识别 |
| `MARKET_AGENTOS_OAUTH_REDIRECT_URI` | SkillHub 后端 | `https://hub.example.com:8097/api/v1/auth/oauth/agentos/callback`，与 Manager 的 `OAUTH2_REDIRECT_URI` 完全一致 |
| `MARKET_AGENTOS_OAUTH_LEGACY_REDIRECT_URI` | SkillHub 后端 | `http://hub.example.com:8098/api/v1/auth/oauth/agentos/callback`，与 Manager 的 `OAUTH2_LEGACY_REDIRECT_URI` 完全一致 |
| `LEGACY_CLIENT_HTTP_ENABLED` | Manager 部署配置并同步注入 SkillHub 后端 | 兼容期默认 `true`。现场显式关闭后，升级与重启必须保留 `false` |

- 由部署方固定或注入两跳的实际 IP。前端和后端可能位于不同的容器网络。禁止信任整个共享网段。配置后端时保留 TCP 对端，避免 Uvicorn 用转发头改写对端地址。前端容器需显式传入 Manager IP，缺失时无法确认授权入口。
- 开启兼容时，两条 URI 必须采用同一主机及精确的回调路径。禁止凭据、通配符、查询参数和片段。关闭兼容时保留受信来源和 HTTPS 回调，移除旧地址。TLS 关闭时沿用原部署配置。
- Manager 负责端口绑定、证书和两条精确回调的登记。新版 Client 与 Manager 校验服务端证书，失败不得改用 HTTP。SkillHub 无需新增 TLS 监听、客户端私钥、存储代理或下载签名地址。

## 升级与回退

1. 先记录历史客户端使用原配置、原信任库和已有授权时的功能结果。Manager 先支持两条精确回调，核对两端登记值、受信 IP、镜像版本和端口映射，再重建相关容器。配置不一致时保留原可用环境。
2. 兼容期间同时开放 8097 和原 8098，后者由 Manager 的 `SKILLHUB_FRONTEND_BIND` 映射到前端 9002。关闭兼容时将 8098 恢复为仅回环绑定，同步停止生成和接受旧回调。保留内部 9002、HTTPS 8097 和原本机探测。
3. 回退时先恢复原入口、匹配的前后端镜像和原回调，再撤销多余登记。移除兼容逻辑后恢复单一 HTTPS 回调。

## 验收

| 用例 | 检查重点 |
| --- | --- |
| T01、T02、T06 | 新版 Client 与 Manager 正常查询，支持已有 HTTPS 地址覆盖。异常证书被拒绝，不回退 HTTP |
| T03、T04 | 旧版保留有效授权，与新版并发查询、重新授权、发布及审批。两条回调分别匹配原入口，身份校验和业务结果与升级前一致 |
| T05 | 历史客户端在原信任库下查看 README，查询同一资源、下载并分别安装至本机和一体机。逐步核对元数据、实际下载、安装位置及可用性。失败时记录版本和环节，单独评估兼容范围，不改写预签名 URL |
| T07 | 关闭兼容并再次升级，外部 8098 关闭，旧授权失效，8097 仍经 9002 正常查询、授权与发布 |
| T08 | 未登记回调、来源不受信、协议标记异常、入口不一致或重放 state 时，无法获得有效会话 |

仓内 `marketplace/plugins_market/tests/test_mindagent_https.py` 验证授权流程与配置，`tests/integration/test_mindagent_nginx.py` 使用本地 Nginx 验证同端口转发。交付验收还需使用实际 Manager、Client、现场证书、对象存储和历史安装包完成上述用例。
