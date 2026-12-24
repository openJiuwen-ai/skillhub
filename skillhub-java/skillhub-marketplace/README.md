# skillhub-marketplace

资产管理与审核模块，根包为 `com.openjiuwen.marketplace`。内部 Maven 依赖为 [skillhub-common](../skillhub-common/README.md)，由 [skillhub-starter](../skillhub-starter/README.md) 装配运行。

## 职责与当前实现

- 提供六类资产的市场列表、详情、版本分页和文件清单查询。
- 提供 ZIP 预校验、草稿保存、上传/草稿送审，以及资产和版本的下架、恢复、废弃与删除。
- 提供审核流程配置、扫描服务配置、内置/外部扫描、审核工作台与历史快照。
- 负责资产包暂存转正、发布事务补偿、延迟对象清理登记，以及共享资产数据的写入。

本模块负责十五张表的业务写入，其中 `market_categories`、`market_assets`、`market_asset_versions` 的共享契约位于 common。跨模块访问通过共享契约和事件完成。

评价、反馈、点赞、收藏、浏览流水和 Git 源虽有实体及表级服务，当前未提供完整写入/接入 HTTP 流程，不将这些数据层视为已完成产品功能。

## 代码结构

以下路径均相对于 `src/main/java/com/openjiuwen/marketplace/`：

| 包 | 内容 |
|---|---|
| `controller/` | 市场、发布管理、版本、审核及扫描配置入口 |
| `market/`、`detail/`、`files/` | 市场列表、详情聚合、版本与文件查询 |
| `validation/` | ZIP 安全、元数据、包布局与六类资产校验 |
| `publication/`、`storage/` | 草稿/送审、存储编排与事务补偿 |
| `lifecycle/` | 资产/版本状态变更、物理删除与草稿清理协作 |
| `review/` | 审核状态机、扫描执行、配置、查询与历史快照 |
| `entity/`、`mapper/`、`service/` | 私有数据层与共享资产表的写实现 |

主要入口：[AssetPublicationService](src/main/java/com/openjiuwen/marketplace/publication/AssetPublicationService.java)、[PackageInspectionEngine](src/main/java/com/openjiuwen/marketplace/validation/PackageInspectionEngine.java)。Mapper XML 位于 `src/main/resources/mapper/`。

## 接入约定

发布与草稿入口要求 `skillhub.storage.enabled=true`。普通 Skill 当前使用 ZIP 根目录平铺的 `plugin.yaml + SKILL.md` 格式，其他类型按各自规则校验。预校验成功不预留名称或版本。

送审成功初始为 `PENDING + pending + scanning`，不表示已上架。当前六类资产均执行固定内置扫描；具备审核权限的发布者也可审核本人资产。队列/历史状态响应使用中文标签，具体协议见平台 API。新对象保存到含 `uploadId` 的独立目录；资源可见性与下载资格仍由共享访问契约判断。

## 构建与验证

在仓库根目录执行：

```powershell
mvn -pl skillhub-marketplace -am test
```

现有测试覆盖包校验、草稿发布、存储补偿、查询、生命周期、审核配置与决策；部分数据行为使用隔离 H2 验证。

## 相关文档

- [资产接口参考](../docs/zh/API参考/资产接口参考.md)
- [业务与接口规范](../docs/zh/开发指南/SkillHub业务与接口规范.md)
- [平台接口与审核管理](../docs/zh/API参考/平台接口参考.md)
- [对象存储开发说明](../docs/zh/运维指南/基础部署/制品下载与对象存储开发说明.md)
