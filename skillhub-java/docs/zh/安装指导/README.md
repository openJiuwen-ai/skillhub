# 安装指导

本文说明当前 Java 后端的本地启动流程。所有命令均在仓库根目录执行；`web/` 当前为占位目录，没有可运行的前端构建脚本。

## 1. 环境准备

| 依赖 | 用途 |
|---|---|
| JDK 17、Maven 3.8+ | 编译和运行后端 |
| MySQL 8 | 业务数据；需预先创建目标数据库 |
| Redis 7 | 登录会话、缓存、锁及任务队列 |
| S3 兼容对象存储，如 MinIO | 启用资产发布、草稿和下载时需要 |
| OAuth 应用 | 用户登录与需登录接口的联调 |
| Milvus 与 OpenAI 兼容 Embedding 服务 | 启用混合检索时需要 |

## 2. 初始化数据库

使用 MySQL 客户端执行 [db/init-ddl.sql](../../../db/init-ddl.sql)。例如在已连接目标库的客户端中执行：

```sql
SOURCE D:/Project/skillhub/skillhub/db/init-ddl.sql;
```

示例路径需替换为实际检出位置。脚本包含 27 张表，字段与归属见 [表结构总览](../开发指南/表结构总览.md)。存量环境的变更脚本位于 `db/logs/ddl/` 和 `db/logs/dml/`，不要将新装初始化步骤直接当成升级流程。

## 3. 配置应用

复制环境模板：

```powershell
Copy-Item .env.example .env
```

在 `.env` 中填写 MySQL、Redis 及本次要启用的外部服务参数。模板见 [`.env.example`](../../../.env.example)；不要提交填写后的凭据。

后端自动加载**运行目录**下的 `.env`，系统环境变量优先。配置由 `application.yml` 与当前 profile 的 `application-dev.yml / application-sit.yml / application-uat.yml` 合并，默认 profile 为 `dev`。

模板显式设置 `SKILLHUB_STORAGE_ENABLED=false`、`SKILLHUB_SEARCH_ENABLED=false`，适合先验证数据库、Redis 和后端启动。发布、草稿和制品下载需要配置私有桶并启用存储；混合检索的依赖和开关见 [可选能力](../运维指南/可选能力/README.md)。

## 4. 构建与启动

```powershell
mvn clean package -DskipTests
java -jar skillhub-starter/target/skillhub-starter-1.0.0-SNAPSHOT.jar
```

已有完整依赖缓存时可给 Maven 加 `-o` 离线构建。示例构建命令跳过测试，不代表测试已通过。需要切换环境时使用 `SPRING_PROFILES_ACTIVE` 或启动参数 `--spring.profiles.active=sit`。

## 5. 验证服务

```http
GET http://localhost:8100/actuator/health
GET http://localhost:8100/api/v1/site/config
GET http://localhost:8100/api/v1/assets?pageNum=1&pageSize=10
```

默认端口为 8100。健康检查路径不带 `/api/v1`，业务 API 带该前缀；首次启动暂无已上架资产时，市场列表可为空。

需验证完整发布链路时，继续配置 [OAuth 登录](../运维指南/基础部署/OAuth登录配置.md) 和 [对象存储](../运维指南/基础部署/制品下载与对象存储开发说明.md)，然后按 [用户指南](../用户指南/README.md) 联调。
