# skillhub-iam

身份与访问控制模块，根包为 `com.openjiuwen.iam`。内部 Maven 依赖为 [skillhub-common](../skillhub-common/README.md)，由 [skillhub-starter](../skillhub-starter/README.md) 装配运行。

## 职责与当前实现

- 提供 GitHub、GitCode、AgentOS OAuth 接入、站内令牌、当前用户、角色与账号状态管理。
- 提供群组主数据、群组访问密钥及密钥鉴权接口，管理群组成员与版本授权的底层数据。
- 实现 common 中的身份解析、系统权限与资产访问契约，统一判定用户、群组关系、授权范围及有效版本。

本模块负责八张表的业务写入，包括共享 `users` 表。完整成员管理、加入审批和授权审批操作 API 尚未提供；表级服务不代表对应 HTTP 流程已完成。用户角色为 `USER / REVIEWER / SYSTEM_ADMIN`，发布者、群主是资源关系。

## 代码结构

以下路径均相对于 `src/main/java/com/openjiuwen/iam/`：

| 包 | 内容 |
|---|---|
| `controller/`、`dto/` | 认证、用户管理、群组与密钥 HTTP 接口及请求响应模型 |
| `oauth/` | OAuth 厂商接入与协议处理 |
| `filter/`、`interceptor/`、`context/` | 请求认证、权限拦截与当前主体上下文 |
| `access/` | 身份解析、系统权限、资源访问与资产删除关联清理 |
| `cache/`、`config/` | 认证缓存及模块配置 |
| `entity/`、`mapper/`、`service/` | 私有数据层与业务编排，含共享 users 的写实现 |

入口示例：[AuthController](src/main/java/com/openjiuwen/iam/controller/AuthController.java)、[AssetAccessService](src/main/java/com/openjiuwen/iam/access/AssetAccessService.java)。Mapper XML 位于 `src/main/resources/mapper/`。

## 接入约定

OAuth 参数位于启动模块的 `skillhub.oauth.*` 配置中，站点开关与服务端配置共同决定登录方式是否可用。登录主体来自可信令牌；客户端用户名、角色字段和包内作者不能替代认证。

群组密钥代表本组授权范围。具体业务入口仍有独立准入规则，当前资产详情、文件及制品下载要求站内用户登录。

## 构建与验证

在仓库根目录执行：

```powershell
mvn -pl skillhub-iam -am test
```

现有测试覆盖主体解析、系统权限、资源授权及资产删除关系处理。OAuth 联调需配置实际应用和回调地址。

## 相关文档

- [平台接口参考](../docs/zh/API参考/平台接口参考.md)
- [OAuth 登录配置](../docs/zh/运维指南/基础部署/OAuth登录配置.md)
- [业务与接口规范](../docs/zh/开发指南/SkillHub业务与接口规范.md)
