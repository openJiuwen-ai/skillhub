# skillhub-governance

运营治理模块，根包为 `com.openjiuwen.governance`。内部 Maven 依赖为 [skillhub-common](../skillhub-common/README.md)，由 [skillhub-starter](../skillhub-starter/README.md) 装配运行。

## 职责与当前实现

- 提供审计查询、通知、站点配置、统计看板/CSV 与定时任务状态接口。
- 消费发布、审核及生命周期事件，写入审计或发送相关通知。
- 执行过期草稿清理、对象对账与延迟删除等治理任务，通过共享契约和事件协调业务操作。

本模块负责 `audit_logs`、`site_notifications` 与共享 `site_config` 三张表的业务写入。资产物理删除和下载分别由资产管理、分发模块承接。

## 代码结构

以下路径均相对于 `src/main/java/com/openjiuwen/governance/`：

| 包 | 内容 |
|---|---|
| `controller/`、`dto/` | 通知、审计、统计、站点配置和任务状态入口 |
| `service/` | 治理业务编排、统计查询与定时任务协作 |
| `listener/`、`publication/` | 事件消费、发布审核通知和生命周期审计 |
| `job/` | 草稿、对象对账与延迟对象清理 |
| `config/`、`enums/` | 模块配置与治理枚举 |
| `entity/`、`mapper/` | 私有数据层，Mapper XML 位于 `src/main/resources/mapper/` |

可从 [StorageCleanupJob](src/main/java/com/openjiuwen/governance/job/StorageCleanupJob.java) 和 [StorageDeletionJob](src/main/java/com/openjiuwen/governance/job/StorageDeletionJob.java) 了解对账与延迟清理的不同职责。

## 任务与接口边界

- 草稿清理由 `skillhub.draft-cleanup.*` 配置，默认处理超过 30 天未更新且未送审的草稿，并要求存储启用。
- 每日对象对账由 `skillhub.storage.cleanup.*` 控制；版本删除形成的延迟队列由独立任务处理，至少保留对象七天，物理删除前回表检查引用。
- 手动索引构建入口 `/api/v1/admin/search/rebuild` 位于 distribution；本模块旧 `/api/v1/admin/search/reindex` 方法已注释。旧定时任务仅发布当前未被消费的 `SearchIndexRebuildEvent`，不能将其成功状态视为索引已完成重建。
- `/api/v1/admin/scheduler/tasks` 只显示 `SchedulerTaskExecutor` 登记的本实例任务，不涵盖 `job/` 和 distribution 索引维护中的全部定时方法。

## 构建与验证

在仓库根目录执行：

```powershell
mvn -pl skillhub-governance -am test
```

现有测试覆盖发布/审核/生命周期事件、审计协作、草稿清理、对象对账及延迟删除保护。

## 相关文档

- [平台接口参考](../docs/zh/API参考/平台接口参考.md)
- [基础部署](../docs/zh/运维指南/基础部署/README.md)
- [可选能力与清理任务](../docs/zh/运维指南/可选能力/README.md)
- [对象存储与补偿](../docs/zh/运维指南/基础部署/制品下载与对象存储开发说明.md)
