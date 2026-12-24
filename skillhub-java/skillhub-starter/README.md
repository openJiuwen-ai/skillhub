# skillhub-starter

SkillHub 的启动与装配模块，根包为 `com.openjiuwen.starter`。本模块直接依赖 IAM、marketplace、distribution、governance 四个业务模块，通过它们引入 common，输出可执行 Spring Boot JAR。

## 职责与结构

| 路径 | 内容 |
|---|---|
| [SkillHubApplication.java](src/main/java/com/openjiuwen/starter/SkillHubApplication.java) | 启动入口，扫描 `com.openjiuwen`，按 `@Mapper` 扫描各模块 Mapper |
| [application.yml](src/main/resources/application.yml) | 公共配置、默认 profile 和运行目录 `.env` 导入 |
| [application-dev.yml](src/main/resources/application-dev.yml) | 开发环境配置 |
| [application-sit.yml](src/main/resources/application-sit.yml) | SIT 环境配置 |
| [application-uat.yml](src/main/resources/application-uat.yml) | UAT 环境配置 |
| [log4j2.xml](src/main/resources/log4j2.xml) | 控制台、滚动文件与日志脱敏配置 |
| `src/test/` | 模块扫描、Mapper 装配和跨模块事务回归 |

业务 Controller、DTO、Service 和数据写入分别位于各业务模块，启动模块负责装配和运行配置。

## 构建与运行

在仓库根目录执行：

```powershell
mvn -pl skillhub-starter -am package -DskipTests
java -jar skillhub-starter/target/skillhub-starter-1.0.0-SNAPSHOT.jar
```

默认 profile 为 `dev`，HTTP 端口为 8100；可通过 `SPRING_PROFILES_ACTIVE`、`SKILLHUB_SERVER_PORT` 或相应启动参数覆盖。运行目录下的 `.env` 自动加载，系统环境变量优先。dev/sit/uat 默认启用存储和混合检索，而根 `.env.example` 显式关闭两者，复制模板后会覆盖对应 YAML 默认值。

MySQL 和 Redis 需按运行环境配置；发布/草稿/下载依赖已启用的对象存储，混合检索需要额外服务。环境模板见 [`.env.example`](../.env.example)，完整步骤见 [安装指导](../docs/zh/安装指导/README.md)。

健康检查为 `GET /actuator/health`，业务 API 统一位于 `/api/v1`。构建命令中的 `-DskipTests` 只生成产物，不表示验证已通过。

## 验证与模块入口

```powershell
mvn -pl skillhub-starter -am test
```

该命令同时运行启动模块及其上游依赖的测试。启动模块现有回归包括模块装配和资产删除事务，使用隔离 H2 验证相关数据库行为。

| 模块 | 说明 |
|---|---|
| [skillhub-common](../skillhub-common/README.md) | 公共能力与共享契约 |
| [skillhub-iam](../skillhub-iam/README.md) | 身份、权限与群组 |
| [skillhub-marketplace](../skillhub-marketplace/README.md) | 资产管理、发布与审核 |
| [skillhub-distribution](../skillhub-distribution/README.md) | 下载、检索与索引 |
| [skillhub-governance](../skillhub-governance/README.md) | 审计、通知、配置、统计与治理任务 |

配置和日常运维见 [运维指南](../docs/zh/运维指南/README.md)，接口集成见 [API 参考](../docs/zh/API参考/README.md)。
