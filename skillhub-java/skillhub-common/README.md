# skillhub-common

公共技术能力与跨模块共享契约，根包为 `com.openjiuwen.common`。四个业务模块依赖本模块，业务实现由各自模块提供，应用由 [skillhub-starter](../skillhub-starter/README.md) 统一装配。

## 职责与边界

- 提供统一响应、分页、错误码、参数校验、枚举编码、JSON、traceId、日志脱敏、Redis、分布式锁、MyBatis-Plus 与对象存储适配。
- 托管 `users`、`market_categories`、`market_assets`、`market_asset_versions`、`site_config` 五张共享表的 Entity、Mapper 和 Service 契约；写入实现位于对应业务模块。
- 定义身份/权限、检索、统计、审计、发布事件和调度等共享接口；本模块不发布业务 Controller。

## 代码结构

以下路径均相对于 `src/main/java/com/openjiuwen/common/`：

| 包 | 内容 |
|---|---|
| `data/` | 共享实体、Mapper、查询模型与 Service 契约 |
| `result/`、`error/`、`enums/`、`constant/` | 响应、错误码、字符串枚举与公共常量 |
| `web/`、`json/`、`trace/`、`log/` | MVC、序列化、异常处理、追踪与脱敏 |
| `redis/`、`mybatis/`、`storage/` | 缓存/锁、数据访问配置、S3 适配、一次性写入许可与延迟删除队列 |
| `security/`、`search/`、`statistics/`、`audit/` | 跨模块访问与查询契约 |
| `event/`、`publication/`、`scheduler/` | 领域事件与调度公共能力 |

共享 Mapper XML 位于 `src/main/resources/mapper/`。可从 [Result](src/main/java/com/openjiuwen/common/result/Result.java) 和 [WebMvcConfig](src/main/java/com/openjiuwen/common/web/WebMvcConfig.java) 了解统一协议及 `/api/v1` 前缀。

业务 ID 统一作为字符串处理，当前同时存在 ULID 与审核域的字符串化数值 ID。新对象写入使用服务端分配的 `StorageWriteScope.Target`，不能从已有对象路径恢复写权限。

## 构建与验证

在仓库根目录执行：

```powershell
mvn -pl skillhub-common -am test
```

现有测试覆盖响应相关基础能力、枚举、JSON、异常映射、traceId、日志脱敏、Redis 与存储契约。运行应用及连接参数见 [安装指导](../docs/zh/安装指导/README.md)。

## 相关文档

- [公共能力规范](../docs/zh/开发指南/公共能力规范.md)
- [项目结构与表归属](../docs/zh/开发指南/项目结构.md)
- [表结构总览](../docs/zh/开发指南/表结构总览.md)
