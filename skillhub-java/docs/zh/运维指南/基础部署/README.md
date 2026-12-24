# 基础部署

配置文件位于 `skillhub-starter/src/main/resources/`。公共 `application.yml` 与当前 `dev / sit / uat` profile 合并，环境变量可以覆盖 YAML 默认值；运行目录下的 `.env` 是可选配置补充。

## 部署检查点

| 项目 | 当前约定 |
|---|---|
| 数据库 | MySQL 8；新装执行 [初始化脚本](../../../../db/init-ddl.sql)，存量变更核对 `db/logs/ddl/`、`db/logs/dml/` |
| Redis | Redis 7，承载认证、缓存、分布式锁与延迟任务；需配置正确的主机、库号和凭据 |
| 端口与路径 | 默认 8100；业务路径 `/api/v1`，健康检查 `/actuator/health` |
| 日志 | 默认输出到控制台与运行目录下 `logs/skillhub/skillhub.log`，路径可由 `SKILLHUB_LOG_HOME / SKILLHUB_LOG_DIR / SKILLHUB_LOG_APP_NAME` 覆盖；通过 `SKILLHUB_LOG_LEVEL` 与 `SKILLHUB_SQL_SLOW_THRESHOLD_MS` 调整 |
| 登录 | 服务端 OAuth 配置与站点登录开关共同决定入口是否可用 |
| 对象存储 | 发布、草稿与制品下载依赖私有 S3 兼容桶，需同时配置内部读写与客户端下载地址 |

## 配置说明

- [OAuth 登录配置](OAuth登录配置.md)：GitHub、GitCode、AgentOS 的应用配置、回调与排查。
- [制品下载与对象存储](制品下载与对象存储开发说明.md)：存储参数、对象路径、上传补偿、预签名下载和延迟清理。
- [可选能力](../可选能力/README.md)：检索依赖、索引维护、外部扫描及清理开关。

多环境部署需分别核对数据库、Redis 与桶的使用范围。对象清理只检查当前应用数据库引用，跨环境共桶不能仅凭桶名相同就视为安全共享。
