# 可选能力

本页仅说明当前代码已接入且需要额外依赖或开关的能力。基础部署见 [运维入口](../README.md)，公共契约见 [公共能力规范](../../开发指南/公共能力规范.md)。

## 1. 混合检索

`skillhub-distribution` 已接入 OpenAI 兼容 Embedding、Milvus 向量召回、Lucene BM25 和 RRF 融合。`SKILLHUB_SEARCH_ENABLED` 控制混合检索，环境模板将其设为 `false`；关闭或召回双路不可用时可走 MySQL LIKE 兜底。

| 环境变量 | 用途 |
|---|---|
| `SKILLHUB_SEARCH_ENABLED` | 混合检索开关 |
| `SKILLHUB_SEARCH_EMBEDDING_ENDPOINT`、`SKILLHUB_SEARCH_EMBEDDING_MODEL`、`SKILLHUB_SEARCH_EMBEDDING_API_KEY` | 配置兼容接口、模型与可选凭据，变量均以 `SKILLHUB_SEARCH_EMBEDDING_` 为前缀 |
| `SKILLHUB_SEARCH_DIMENSIONS` | 向量维度，当前配置默认 768，须与模型和集合一致 |
| `SKILLHUB_SEARCH_MILVUS_URI`、`SKILLHUB_SEARCH_MILVUS_DATABASE`、`SKILLHUB_SEARCH_MILVUS_USERNAME`、`SKILLHUB_SEARCH_MILVUS_PASSWORD` | Milvus 地址、数据库与凭据，变量均以 `SKILLHUB_SEARCH_MILVUS_` 为前缀 |
| `SKILLHUB_SEARCH_LOCAL_DIRECTORY` | 本机 Lucene/索引文件目录，默认 `./data/search` |

在线市场仍通过 `GET /api/v1/assets?keyword=...` 查询。结果中的 `degraded` 表示是否降级，`totalScope` 区分数据库匹配总数和候选集总数；检索索引不替代数据库权限校验。

## 2. 索引重建

实际手动入口为 `POST /api/v1/admin/search/rebuild`，要求站内系统管理员的 `system.config` 权限，并且 `skillhub.search.enabled` 与 `skillhub.storage.enabled` 同时为 `true`。

```json
{"mode":"full"}
```

增量使用 `{"mode":"incremental","assetIds":["<assetId>"]}`，显式提供 1～100 个 ID；全量不得指定资产筛选。接口同步返回构建结果。模型或维度变化时应配置兼容集合后全量构建；不会自动删除不兼容集合。

资产变更通过 `AssetIndexChangedEvent` 提交后入队维护；旧每日 `index-rebuild` 只发布尚无消费者的 `SearchIndexRebuildEvent`，不能当作已接入的全量校准。需要完整重建时调用有效手动入口。

入口、返回字段和限制见 [平台接口参考](../../API参考/平台接口参考.md#5-说明)。

## 3. 外部扫描

六类资产送审均执行固定内置扫描，外部节点通过扫描服务与审核流程配置接口追加。默认只允许 HTTPS，私网访问默认关闭；按部署需求配置 `skillhub.review.scan.allow-http / allow-private-network / allowed-hosts`。

外部扫描失败可走失败节点重试，内置扫描失败不能通过该入口重试。配置接口及权限见 [审核管理接口](../../API参考/平台接口参考.md#6-审核管理接口与权限说明)。

## 4. 清理任务

| 任务 | 当前行为 |
|---|---|
| 草稿清理 | `SKILLHUB_DRAFT_CLEANUP_ENABLED` 默认 true，并要求存储启用；默认每天 03:30 处理超过 30 天未更新且未送审的草稿 |
| 对象对账 | `SKILLHUB_STORAGE_CLEANUP_ENABLED` 默认 true，并要求存储启用；默认每天 03:00 扫描暂存与孤儿对象 |
| 删除队列 | 存储启用时每分钟处理到期任务，版本对象至少保留七天，物理删除前重新检查引用 |

关闭每日对象对账不会关闭版本删除产生的延迟清理队列。保护期、共桶限制及补偿规则见 [对象存储说明](../基础部署/制品下载与对象存储开发说明.md)。
