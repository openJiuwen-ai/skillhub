# skillhub-distribution

资产分发与检索模块，根包为 `com.openjiuwen.distribution`。内部 Maven 依赖为 [skillhub-common](../skillhub-common/README.md)，由 [skillhub-starter](../skillhub-starter/README.md) 装配运行。

## 职责与当前实现

- 提供制品下载元数据、预签名下载、Range 流式降级、限流和下载流水查询。
- 实现 common 的资产检索契约，接入 Embedding、Milvus、Lucene BM25、RRF 融合与数据库兜底。
- 构建和维护派生索引及对象存储快照，处理资产事件产生的索引更新与补偿。

本模块负责 `download_events` 表的业务写入，通过共享资产契约查询资产与版本，不直接依赖其他业务模块。

## 代码结构

以下路径均相对于 `src/main/java/com/openjiuwen/distribution/`：

| 包 | 内容 |
|---|---|
| `controller/` | 制品、下载流水与索引构建接口 |
| `download/` | 版本解析协作、元数据、下载与限流 |
| `search/client/` | Embedding、Milvus、Lucene 客户端 |
| `search/retrieval/` | 召回、RRF、降级与检索门面 |
| `search/index/` | 索引构建、快照、锁及维护 |
| `statistics/` | 下载统计契约实现 |
| `entity/`、`mapper/`、`service/` | 下载流水数据层 |

主要入口：[ArtifactController](src/main/java/com/openjiuwen/distribution/controller/ArtifactController.java)、[DefaultAssetSearchService](src/main/java/com/openjiuwen/distribution/search/retrieval/DefaultAssetSearchService.java)、[AssetIndexBuildService](src/main/java/com/openjiuwen/distribution/search/index/AssetIndexBuildService.java)。

## 配置与准入

| 配置 | 影响 |
|---|---|
| `skillhub.storage.enabled` | 注册制品元数据/下载接口；制品入口要求站内用户登录 |
| `skillhub.search.enabled` | 启用混合检索客户端；关闭时保留数据库查询兜底 |
| 检索和存储同时启用 | 注册 `POST /api/v1/admin/search/rebuild`，要求 `system.config` 权限 |

检索候选最终回表执行版本与权限检查。下载只能选择授权范围内已发布且审核通过的有效版本；不能直接用索引中的版本信息签发链接。

索引更新由 `AssetIndexChangedEvent` 提交后入队，再由 `IndexMaintenance` 维护。governance 的旧定时 `SearchIndexRebuildEvent` 当前没有对应消费者，不代表已完成每日全量构建。

## 构建与验证

在仓库根目录执行：

```powershell
mvn -pl skillhub-distribution -am test
```

常规 Maven 测试排除 `live` 标签；真实检索与索引联调通过 `search-live` profile 显式启用，需先准备依赖与配置。现有测试覆盖下载协议、限流、检索客户端、融合/降级及索引构建。

## 相关文档

- [资产与制品接口](../docs/zh/API参考/资产接口参考.md)
- [检索及索引运维](../docs/zh/运维指南/可选能力/README.md)
- [公共检索契约](../docs/zh/开发指南/公共能力规范.md)
- [对象存储与下载说明](../docs/zh/运维指南/基础部署/制品下载与对象存储开发说明.md)
