# 开发指南

本项目采用六个 Maven 模块，四个业务模块通过 `skillhub-common` 的共享契约及 Spring 事件协作。开发前先确认模块边界、表写归属和公共协议。

| 文档 | 内容 |
|---|---|
| [项目结构与开发约定](项目结构.md) | 模块职责、包结构、共享契约、实现状态与构建方式 |
| [业务与接口规范](SkillHub业务与接口规范.md) | 六类资产、包格式、发布审核、可见性、版本及待对齐项 |
| [公共能力规范](公共能力规范.md) | Result、分页、错误码、枚举、JSON、traceId、日志、Redis 与检索契约 |
| [表结构总览](表结构总览.md) | 27 张表的字段、索引与数据口径 |
| [领域类图](类图.md) | 用户、资产、群组、审核与治理的数据关系 |

## 模块说明

| 模块 | 入口 |
|---|---|
| 公共能力 | [skillhub-common](../../../skillhub-common/README.md) |
| 身份与访问控制 | [skillhub-iam](../../../skillhub-iam/README.md) |
| 资产管理与审核 | [skillhub-marketplace](../../../skillhub-marketplace/README.md) |
| 资产分发与检索 | [skillhub-distribution](../../../skillhub-distribution/README.md) |
| 运营治理 | [skillhub-governance](../../../skillhub-governance/README.md) |
| 启动与装配 | [skillhub-starter](../../../skillhub-starter/README.md) |

新增或修改 HTTP 接口时同步 [API 参考](../API参考/README.md)；修改部署参数时同步 [运维指南](../运维指南/README.md) 与环境模板。业务实现、HTTP 路由和配置能力以当前代码为准。
