-- SkillHub V3 最终表结构（由 docs/表结构总览.md 生成，27 张表）
-- 口径：所有 id 为 varchar(50)；时间统一 datetime；JSON 统一 text；不建物理外键。
-- 逻辑外键：本文件不建物理外键；业务关联列在字段 COMMENT 中注明「关联 表名.字段名」，关系由应用事务保证。
-- 本文件在 db/init.sql 基础上按业务属性补充审计字段：created_by/create_time/update_by/update_time。
-- 原则：人工维护或可变更的业务主表/配置表补充创建人、更新人、创建时间、更新时间；
-- 已有业务角色列（publisher_id/owner_id/user_id/applicant_id/reviewer_id/reply_by 等）可表达操作者的不重复造列；
-- 流水、日志、关系、令牌、不可变明细只保留创建时间（及业务时间），不补更新人/更新时间。
SET NAMES utf8mb4;

CREATE TABLE `users` (
  `user_id` varchar(50) NOT NULL COMMENT '用户 ID，ULID（时间有序字符串），全局唯一',
  `provider` varchar(32) NOT NULL COMMENT '登录来源：gitcode / github / agentos',
  `provider_user_id` varchar(255) NOT NULL COMMENT '第三方平台内的用户唯一标识',
  `login` varchar(128) NOT NULL COMMENT '第三方平台登录名，展示兜底与重名判断',
  `name` varchar(128) NOT NULL COMMENT '显示名，第三方资料只读快照，每次登录刷新',
  `email` varchar(255) NULL DEFAULT NULL COMMENT '邮箱，可空；仅通知/申诉使用，不参与登录',
  `role_code` varchar(32) NOT NULL DEFAULT 'USER' COMMENT '角色编码：USER 普通用户 / REVIEWER 审核员 / SYSTEM_ADMIN 系统管理员',
  `status` varchar(16) NOT NULL DEFAULT 'active' COMMENT '账号状态：active 正常 / disabled 停用',
  `last_login_at` datetime NULL DEFAULT NULL COMMENT '最后登录时间（北京时间）',
  `last_login_ip` varchar(64) NULL DEFAULT NULL COMMENT '最后登录 IP，用于异地登录排查',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `uk_provider_user` (`provider`, `provider_user_id`),
  UNIQUE KEY `uk_provider_login` (`provider`, `login`),
  KEY `idx_role_status` (`role_code`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='站内用户主表';

CREATE TABLE `permissions` (
  `permission_id` varchar(50) NOT NULL COMMENT '角色 ID，ULID（时间有序字符串）',
  `role_code` varchar(32) NOT NULL COMMENT '角色编码：USER / REVIEWER / SYSTEM_ADMIN，鉴权唯一输入',
  `role_name` varchar(64) NOT NULL COMMENT '角色名称，前端展示用，如 普通用户 / 审核员 / 系统管理员',
  `description` varchar(255) NOT NULL COMMENT '角色说明',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  PRIMARY KEY (`permission_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='角色字典';

CREATE TABLE `user_tokens` (
  `token_id` varchar(50) NOT NULL COMMENT '令牌 ID，ULID（时间有序字符串）',
  `user_id` varchar(50) NOT NULL COMMENT '用户 ID，关联 users.user_id',
  `token` varchar(128) NOT NULL COMMENT '登录令牌，明文存储；一次登录一条，前端每次请求携带',
  `provider` varchar(32) NOT NULL COMMENT '登录来源：gitcode / github / agentos',
  `ip` varchar(64) NULL DEFAULT NULL COMMENT '登录 IP',
  `last_active_at` datetime NULL DEFAULT NULL COMMENT '最后活跃时间（北京时间），每次请求异步批量刷新（同一令牌 5 分钟内最多刷一次）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  PRIMARY KEY (`token_id`),
  UNIQUE KEY `uk_token` (`token`),
  KEY `idx_last_active` (`last_active_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='登录令牌';

CREATE TABLE `market_categories` (
  `category_id` varchar(50) NOT NULL COMMENT '分类 ID，ULID（时间有序字符串）',
  `dimension` varchar(16) NULL COMMENT '维度：domain 业务领域 / scene 使用场景 / capability 能力类型',
  `name` varchar(64) NOT NULL COMMENT '分类名称',
  `sort` int NULL DEFAULT 0 COMMENT '同维度内排序，越小越靠前',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id；系统预置或标签解析为空',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id；系统预置或标签解析为空',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`category_id`),
  KEY `idx_dim_sort` (`dimension`, `sort`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='分类/标签记录';

CREATE TABLE `market_assets` (
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，ULID（时间有序字符串），全库引用此列',
  `asset_type` varchar(32) NOT NULL DEFAULT 'skill' COMMENT '资产类型：skill Skill / swarmskill SwarmSkill / agent-plugin 插件 / agent-mcp 连接器 / agent-template 专家 / agent-group 专家团',
  `storage_mode` varchar(16) NOT NULL DEFAULT 'upload' COMMENT '存储模式：upload 上传包 / git 仓库同步',
  `git_source_id` varchar(50) NULL DEFAULT NULL COMMENT 'Git 源 ID，关联 git_sources.git_source_id',
  `name` varchar(128) NOT NULL COMMENT '包名（资产标识），发布者内唯一，小写字母数字连字符',
  `display_name` varchar(255) NOT NULL COMMENT '显示名，市场卡片/详情展示，可与包名不同',
  `description` text NULL COMMENT '资产简介，卡片副标题',
  `publisher_id` varchar(50) NOT NULL COMMENT '发布者用户 ID，关联 users.user_id',
  `category_id` varchar(50) NULL DEFAULT NULL COMMENT '分类 ID，关联 market_categories.category_id',
  `tags` text NULL COMMENT '包内声明的原始标签，中文逗号分隔（如「数据,SQL,审核」）；解析后的标签字典行落 market_categories（dimension 为空）',
  `visibility` varchar(16) NOT NULL DEFAULT 'public' COMMENT '可见性：public 公开 / private 私有',
  `lifecycle` varchar(16) NOT NULL DEFAULT 'draft' COMMENT '生命周期：draft 草稿 / published 已发布 / offline 已下架 / deprecated 已废弃',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（发布者或系统管理员）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`asset_id`),
  UNIQUE KEY `uk_publisher_name` (`publisher_id`, `name`),
  KEY `idx_market` (`visibility`, `lifecycle`),
  KEY `idx_category` (`category_id`),
  KEY `idx_publisher_time` (`publisher_id`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='资产主表';

CREATE TABLE `market_asset_versions` (
  `version_id` varchar(50) NOT NULL COMMENT '版本 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version` varchar(50) NOT NULL COMMENT '语义化版本号，固定 x.x.x 三段数字，如 1.0.0 / 2.3.1',
  `changelog` text NULL COMMENT '版本更新说明',
  `file_path` text NOT NULL COMMENT '包在对象存储中的 path（相对根路径，如 pkg/{asset_id}/{version}/）',
  `file_size` bigint unsigned NOT NULL DEFAULT 0 COMMENT '包大小，字节',
  `artifact_sha256` varchar(64) NOT NULL COMMENT '包文件 SHA-256，下载校验与秒传判断',
  `moderation_status` varchar(16) NOT NULL DEFAULT 'PENDING' COMMENT '版本审核状态：DRAFT 草稿 / PENDING 待审 / APPROVED 通过 / REJECTED 驳回；列表与下载只查本列',
  `publish_result` varchar(32) NOT NULL DEFAULT 'pending' COMMENT '发布结果：pending 处理中 / success 成功 / failed 失败 / offline 该版本已下架',
  `review_record_id` varchar(50) NULL DEFAULT NULL COMMENT '审核登记 ID，关联 market_review_records.review_record_id；空=未送审',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id（发布者；Git 同步为触发同步的用户）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（审核状态变更人；系统流转为空）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`version_id`),
  UNIQUE KEY `uk_asset_version` (`asset_id`, `version`),
  KEY `idx_asset_time` (`asset_id`, `moderation_status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='资产版本表';

CREATE TABLE `market_asset_files` (
  `file_id` varchar(50) NOT NULL COMMENT '文件记录 ID，ULID（时间有序字符串）',
  `version_id` varchar(50) NOT NULL COMMENT '版本 ID，关联 market_asset_versions.version_id',
  `path` varchar(512) NOT NULL COMMENT '包内相对路径，如 SKILL.md、scripts/run.py',
  `file_size` varchar(255) NOT NULL DEFAULT '0' COMMENT '文件大小，字节',
  `file_sha256` varchar(64) NULL DEFAULT NULL COMMENT '单文件 SHA-256，下载校验与秒传判断',
  `content_type` varchar(128) NULL DEFAULT NULL COMMENT '文件 MIME 类型（内容类型），如 text/markdown',
  `is_icon` int NOT NULL DEFAULT 0 COMMENT '是否为图标文件：1 是 / 0 否；一个版本最多一个图标',
  `create_time` datetime NOT NULL COMMENT '解析写入时间（北京时间）',
  PRIMARY KEY (`file_id`),
  UNIQUE KEY `uk_version_path` (`version_id`, `path`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='版本包内文件清单';

CREATE TABLE `market_reviews` (
  `review_id` varchar(50) NOT NULL COMMENT '评价 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `user_id` varchar(50) NOT NULL COMMENT '评价人用户 ID，关联 users.user_id',
  `user_name` varchar(128) NULL DEFAULT NULL COMMENT '评价人名称快照，避免联表',
  `score` int NOT NULL COMMENT '评分，1-5 星',
  `content` text NULL COMMENT '文字评价，最多 500 字',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`review_id`),
  KEY `idx_asset_time` (`asset_id`, `create_time`),
  KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='评价表';

CREATE TABLE `market_feedbacks` (
  `feedback_id` varchar(50) NOT NULL COMMENT '反馈 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version` varchar(50) NULL DEFAULT NULL COMMENT '关联版本号',
  `user_id` varchar(50) NOT NULL COMMENT '提交人用户 ID，关联 users.user_id',
  `user_name` varchar(128) NULL DEFAULT NULL COMMENT '提交人名称快照',
  `severity` varchar(16) NOT NULL DEFAULT 'normal' COMMENT '严重程度：high 高 / normal 一般 / low 低',
  `description` text NULL COMMENT '问题描述，含输入/期望/实际现象，最多 4000 字',
  `images` text NULL COMMENT '截图对象存储 key 数组，最多 3 张',
  `status` varchar(16) NOT NULL DEFAULT 'open' COMMENT '处理状态：open 待处理 / resolved 已答复',
  `reply` text NULL COMMENT '作者回复',
  `reply_by` varchar(50) NULL DEFAULT NULL COMMENT '回复人用户 ID，关联 users.user_id',
  `reply_at` datetime NULL DEFAULT NULL COMMENT '回复时间（北京时间）',
  `resolved_at` datetime NULL DEFAULT NULL COMMENT '标记已答复时间（北京时间）',
  `create_time` datetime NOT NULL COMMENT '提交时间（北京时间）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`feedback_id`),
  KEY `idx_asset_status` (`asset_id`, `status`),
  KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='用户反馈表';

CREATE TABLE `market_asset_likes` (
  `like_id` varchar(50) NOT NULL COMMENT '点赞记录 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `user_id` varchar(50) NOT NULL COMMENT '用户 ID，关联 users.user_id',
  `create_time` datetime NOT NULL COMMENT '点赞时间（北京时间）',
  PRIMARY KEY (`like_id`),
  UNIQUE KEY `uk_asset_user` (`asset_id`, `user_id`),
  KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='点赞关系表';

CREATE TABLE `market_asset_stars` (
  `star_id` varchar(50) NOT NULL COMMENT '收藏记录 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `user_id` varchar(50) NOT NULL COMMENT '用户 ID，关联 users.user_id',
  `create_time` datetime NOT NULL COMMENT '收藏时间（北京时间）',
  PRIMARY KEY (`star_id`),
  UNIQUE KEY `uk_asset_user` (`asset_id`, `user_id`),
  KEY `idx_user_time` (`user_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='收藏关系表';

CREATE TABLE `market_groups` (
  `group_id` varchar(50) NOT NULL COMMENT '群组 ID，ULID（时间有序字符串）',
  `name` varchar(128) NOT NULL COMMENT '群组名称',
  `description` text NULL COMMENT '群组描述',
  `owner_id` varchar(50) NOT NULL COMMENT '群主用户 ID，关联 users.user_id（唯一群主，无管理员）',
  `group_type` varchar(16) NOT NULL DEFAULT 'user' COMMENT '群组分类：app 应用群组 / agent 智能体群组 / user 用户群组（唯一分类）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`group_id`),
  KEY `idx_owner` (`owner_id`, `create_time`),
  KEY `idx_type_update` (`group_type`, `update_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='群组表';

CREATE TABLE `market_group_members` (
  `member_id` varchar(50) NOT NULL COMMENT '成员记录 ID，ULID（时间有序字符串）',
  `group_id` varchar(50) NOT NULL COMMENT '群组 ID，关联 market_groups.group_id',
  `user_id` varchar(50) NOT NULL COMMENT '成员用户 ID，关联 users.user_id',
  `create_time` datetime NOT NULL COMMENT '加入时间（北京时间）',
  PRIMARY KEY (`member_id`),
  UNIQUE KEY `uk_group_user` (`group_id`, `user_id`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='群组成员表';

CREATE TABLE `market_group_skill_grants` (
  `grant_id` varchar(50) NOT NULL COMMENT '授权记录 ID，ULID（时间有序字符串）',
  `group_id` varchar(50) NOT NULL COMMENT '群组 ID，关联 market_groups.group_id',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version_id` varchar(50) NULL DEFAULT NULL COMMENT '授权版本 ID，关联 market_asset_versions.version_id；NULL=该资产全部版本',
  `created_by` varchar(50) NOT NULL COMMENT '授权人用户 ID，关联 users.user_id（群主）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`grant_id`),
  UNIQUE KEY `uk_group_asset_version` (`group_id`, `asset_id`, `version_id`),
  KEY `idx_asset` (`asset_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='群组技能授权';

CREATE TABLE `market_group_asset_approvals` (
  `approval_id` varchar(50) NOT NULL COMMENT '审核单 ID，ULID（时间有序字符串）',
  `group_id` varchar(50) NOT NULL COMMENT '目标群组 ID，关联 market_groups.group_id',
  `asset_id` varchar(50) NOT NULL COMMENT '上传的技能资产 ID，关联 market_assets.asset_id',
  `version_id` varchar(50) NOT NULL COMMENT '上传的版本 ID，关联 market_asset_versions.version_id',
  `applicant_id` varchar(50) NOT NULL COMMENT '上传人用户 ID，关联 users.user_id（群成员）',
  `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT '审批状态：pending 待群主审批 / approved 通过 / rejected 驳回',
  `reject_reason` text NULL COMMENT '驳回原因，仅 rejected 时非空',
  `reviewer_id` varchar(50) NULL DEFAULT NULL COMMENT '审批人用户 ID，关联 users.user_id（群主）',
  `review_time` datetime NULL DEFAULT NULL COMMENT '审批时间（北京时间）',
  `create_time` datetime NOT NULL COMMENT '上传时间（北京时间）',
  PRIMARY KEY (`approval_id`),
  KEY `idx_group_status` (`group_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='群组资产上传审核表';

CREATE TABLE `market_group_access_keys` (
  `access_key_id` varchar(50) NOT NULL COMMENT '密钥记录 ID，ULID（时间有序字符串）',
  `group_id` varchar(50) NOT NULL COMMENT '所属群组 ID，关联 market_groups.group_id',
  `name` varchar(128) NOT NULL COMMENT '密钥名称，便于识别，如 数据平台组-CI',
  `key_value` varchar(128) NOT NULL COMMENT '完整密钥明文，如 skh_u_xxxxxxxx；展示时脱敏（前 8 后 4）',
  `last_used_at` datetime NULL DEFAULT NULL COMMENT '最近使用时间（北京时间）',
  `created_by` varchar(50) NOT NULL COMMENT '创建人用户 ID，关联 users.user_id（群主）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  PRIMARY KEY (`access_key_id`),
  UNIQUE KEY `uk_key_value` (`key_value`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='群组访问密钥';

CREATE TABLE `market_scan_endpoints` (
  `endpoint_id` varchar(50) NOT NULL COMMENT '扫描服务 ID，ULID（时间有序字符串）',
  `name` varchar(128) NOT NULL COMMENT '服务名称',
  `method` varchar(8) NOT NULL DEFAULT 'POST' COMMENT '请求方法：GET / POST',
  `url` text NOT NULL COMMENT '扫描 API 地址（仅 HTTPS）',
  `headers_json` text NULL COMMENT '请求头模板，JSON 编码；鉴权直接明文写在这里，如 `{"Authorization":"Bearer sk-xxx"}`，${asset_id} 等占位符发送时替换',
  `body_template` text NULL COMMENT '请求体模板，JSON 编码，支持 ${version_id}、${file_path} 等占位符',
  `timeout_sec` int NOT NULL DEFAULT 600 COMMENT '单次提交/等待超时，秒',
  `retry_times` int NOT NULL DEFAULT 2 COMMENT '失败重试次数',
  `enabled` int NOT NULL DEFAULT 1 COMMENT '是否启用：1 启用 / 0 禁用',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（系统管理员）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`endpoint_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='外部扫描/能力服务配置';

CREATE TABLE `market_asset_scans` (
  `scan_id` varchar(50) NOT NULL COMMENT '扫描记录 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version_id` varchar(50) NOT NULL COMMENT '版本 ID，关联 market_asset_versions.version_id',
  `run_id` varchar(50) NULL DEFAULT NULL COMMENT '审核流程实例 ID（逻辑流程实例标识，无独立表）；手动扫描为空',
  `endpoint_id` varchar(50) NULL DEFAULT NULL COMMENT '外部扫描服务 ID，关联 market_scan_endpoints.endpoint_id；空=内置扫描',
  `status` varchar(16) NOT NULL DEFAULT 'pending' COMMENT '状态：pending 待执行 / running 执行中 / done 完成 / failed 失败',
  `verdict` text NULL COMMENT '扫描结论：接口文本直接填入',
  `error` text NULL COMMENT '失败原因',
  `started_at` datetime NULL DEFAULT NULL COMMENT '开始时间（北京时间）',
  `finished_at` datetime NULL DEFAULT NULL COMMENT '结束时间（北京时间）',
  `create_time` datetime NOT NULL COMMENT '记录创建时间（北京时间）',
  PRIMARY KEY (`scan_id`),
  KEY `idx_version` (`version_id`, `started_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='代码扫描记录';

CREATE TABLE `market_review_flows` (
  `flow_step_id` varchar(50) NOT NULL COMMENT '步骤行 ID，ULID（时间有序字符串）',
  `flow_id` varchar(50) NOT NULL COMMENT '模板分组 ID，同一模板多行共用（逻辑关联字段，对应 market_review_flows.flow_id）',
  `flow_name` varchar(128) NOT NULL COMMENT '模板名，同一 flow_id 的值相同',
  `endpoint_id` varchar(50) NOT NULL COMMENT '外部扫描服务 ID，关联 market_scan_endpoints.endpoint_id',
  `sort_no` int NOT NULL DEFAULT 1 COMMENT '排序号，1、2、3… 按此顺序串行调用',
  `enabled` int NOT NULL DEFAULT 1 COMMENT '模板启用：1 启用 / 0 停用',
  `block_on_fail` int NOT NULL DEFAULT 1 COMMENT '失败是否阻塞：1 阻塞不可强制通过 / 0 继续后续节点',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id（系统管理员）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（系统管理员）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`flow_step_id`),
  KEY `idx_flow_sort` (`flow_id`, `sort_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='审核模板步骤';

CREATE TABLE `market_review_records` (
  `review_record_id` varchar(50) NOT NULL COMMENT '登记 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version_id` varchar(50) NOT NULL COMMENT '版本 ID，关联 market_asset_versions.version_id；同一版本被驳回后可重新送审，本表允许多行，按 create_time 取最新',
  `flow_id` varchar(50) NULL DEFAULT NULL COMMENT '使用的模板 ID 快照，关联 market_review_flows.flow_id（模板分组 ID）；空=默认纯人工',
  `flow_name` varchar(128) NULL DEFAULT NULL COMMENT '模板名快照',
  `status` varchar(16) NOT NULL DEFAULT 'scanning' COMMENT '状态：scanning 扫描中 / pending 待审核 / approved 通过 / rejected 驳回',
  `reviewer_id` varchar(50) NULL DEFAULT NULL COMMENT '审核人用户 ID，关联 users.user_id（通过/驳回时写入）',
  `reject_reason` text NULL COMMENT '驳回原因，仅 rejected 时非空；通过不写备注',
  `reviewed_at` datetime NULL DEFAULT NULL COMMENT '审结时间（北京时间）',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id（送审人/发布者）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（审核员；系统流转为空）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`review_record_id`),
  KEY `idx_version_time` (`version_id`, `create_time`),
  KEY `idx_status_time` (`status`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='审核登记';

CREATE TABLE `market_review_history_snapshots` (
  `snapshot_id` varchar(50) NOT NULL COMMENT '快照 ID，ULID（时间有序字符串）',
  `review_record_id` varchar(50) NOT NULL COMMENT '审核登记 ID，逻辑关联 market_review_records.review_record_id；历史详情按此唯一查询',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID 快照，逻辑关联 market_assets.asset_id',
  `asset_name` varchar(255) NOT NULL COMMENT '资产显示名称快照（market_assets.display_name）',
  `asset_type` varchar(32) NOT NULL COMMENT '资产类型快照（market_assets.asset_type）',
  `version` varchar(50) NOT NULL COMMENT '版本号快照（market_asset_versions.version）',
  `flow_id` varchar(50) NULL DEFAULT NULL COMMENT '审核流程 ID 快照，逻辑关联 market_review_flows.flow_id；纯人工审核为空',
  `flow_name` varchar(128) NULL DEFAULT NULL COMMENT '审核流程名称快照（market_review_flows.flow_name）；纯人工审核为空',
  `publisher_name` varchar(128) NOT NULL COMMENT '发布人名称快照（users.name）',
  `reviewer_name` varchar(128) NULL DEFAULT NULL COMMENT '审核人名称快照（users.name）',
  `status` varchar(16) NOT NULL COMMENT '审核结果快照：approved 通过 / rejected 驳回',
  `reviewed_at` datetime NOT NULL COMMENT '审结时间快照（北京时间）',
  `reject_reason` text NULL COMMENT '驳回原因快照，仅驳回时非空',
  `submit_time` datetime NOT NULL COMMENT '送审时间快照（原审核记录 create_time）',
  `update_time` datetime NOT NULL COMMENT '审核记录最后更新时间快照',
  `detail_json` longtext NOT NULL COMMENT '审核详情完整快照 JSON，不关联任何源表',
  `snapshot_time` datetime NOT NULL COMMENT '快照生成时间（北京时间）',
  PRIMARY KEY (`snapshot_id`),
  UNIQUE KEY `uk_review_record_id` (`review_record_id`),
  KEY `idx_status_reviewed` (`status`, `reviewed_at`),
  KEY `idx_asset_type` (`asset_type`),
  KEY `idx_submit_time` (`submit_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='审核通过/驳回后的历史详情快照；列表字段为普通列，详情字段为 detail_json，不关联源表';

CREATE TABLE `audit_logs` (
  `audit_id` varchar(50) NOT NULL COMMENT '日志 ID，ULID（时间有序字符串）',
  `object_type` varchar(16) NOT NULL COMMENT '对象类型（列表第 3 列）：asset 资产 / group 群组 / user 用户 / config 配置 / scan 扫描 / review 审核',
  `object_id` varchar(50) NULL DEFAULT NULL COMMENT '对象 ID（多态关联：object_type=asset/group/user/config/scan/review 时分别关联 market_assets.asset_id / market_groups.group_id / users.user_id / site_config.config_key / market_asset_scans.scan_id / market_review_records.review_record_id；仅用于按对象过滤查询）',
  `object_name` varchar(255) NULL DEFAULT NULL COMMENT '对象显示名（列表第 2 列第一行，现实名），如 SQL 审核助手',
  `object_package` varchar(128) NULL DEFAULT NULL COMMENT '对象包名（列表第 2 列第二行），如 sql-reviewer',
  `object_version` varchar(50) NULL DEFAULT NULL COMMENT '对象版本号（列表第 4 列），如 1.0.0',
  `operation_type` varchar(32) NOT NULL DEFAULT 'other' COMMENT '操作类型（列表第 5 列）：publish 资产发布 / review_approve 审核通过 / review_reject 审核驳回 / other 其他操作',
  `status` varchar(16) NOT NULL DEFAULT 'success' COMMENT '操作状态（列表第 6 列）：success 成功 / failed 失败',
  `operator_id` varchar(50) NULL DEFAULT NULL COMMENT '操作人用户 ID，关联 users.user_id（列表第 7 列第二行，如 u_1001）',
  `operator_name` varchar(128) NULL DEFAULT NULL COMMENT '操作人名称（列表第 7 列第一行，如 张启明）',
  `source` varchar(16) NOT NULL DEFAULT 'web' COMMENT '来源（列表第 8 列）：web 页面 / api 接口 / cli 命令行 / system 系统',
  `duration_ms` int NULL DEFAULT NULL COMMENT '操作耗时（列表第 9 列），毫秒',
  `create_time` datetime NOT NULL COMMENT '操作时间（列表第 10 列，北京时间）',
  PRIMARY KEY (`audit_id`),
  KEY `idx_object` (`object_type`, `object_id`, `create_time`),
  KEY `idx_operator` (`operator_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='审计日志';

CREATE TABLE `site_notifications` (
  `notification_id` varchar(50) NOT NULL COMMENT '通知 ID，ULID（时间有序字符串）',
  `user_id` varchar(50) NOT NULL COMMENT '接收人用户 ID，关联 users.user_id',
  `type` varchar(32) NOT NULL DEFAULT 'system' COMMENT '通知类型：review 审核 / group 群组 / system 系统',
  `title` varchar(255) NOT NULL COMMENT '通知标题',
  `content` text NULL COMMENT '通知正文',
  `is_read` int NOT NULL DEFAULT 0 COMMENT '是否已读：0 未读 / 1 已读',
  `read_at` datetime NULL DEFAULT NULL COMMENT '阅读时间（北京时间）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  PRIMARY KEY (`notification_id`),
  KEY `idx_user_read` (`user_id`, `is_read`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='站内通知';

CREATE TABLE `git_sources` (
  `git_source_id` varchar(50) NOT NULL COMMENT 'Git 源 ID，ULID（时间有序字符串）',
  `user_id` varchar(50) NOT NULL COMMENT '归属人用户 ID，关联 users.user_id',
  `name` varchar(128) NOT NULL COMMENT '源名称',
  `repo_url` text NOT NULL COMMENT '仓库地址，可含凭据：`https://user:token@host/org/repo.git`（后端回显须掩码）',
  `ref` varchar(128) NULL DEFAULT NULL COMMENT '分支或标签',
  `skills_subpath` text NULL COMMENT 'skills 子路径',
  `visibility_scope` varchar(16) NOT NULL DEFAULT 'private' COMMENT '同步资产默认可见性：public 公开 / private 私有',
  `enabled` int NOT NULL DEFAULT 1 COMMENT '是否启用：1 启用 / 0 停用',
  `last_index_status` varchar(32) NULL DEFAULT NULL COMMENT '最近同步状态：syncing 同步中 / success 成功 / partial_failure 部分失败 / failed 失败',
  `last_index_error` text NULL COMMENT '最近同步错误',
  `last_indexed_at` datetime NULL DEFAULT NULL COMMENT '最近同步时间（北京时间）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id（归属人/管理员；后台同步为空）',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`git_source_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='Git 源';

CREATE TABLE `download_events` (
  `download_event_id` varchar(50) NOT NULL COMMENT '下载记录 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `version_id` varchar(50) NOT NULL COMMENT '版本 ID，关联 market_asset_versions.version_id',
  `consumer_type` varchar(16) NOT NULL DEFAULT 'user' COMMENT '消费类型：user 用户 / app 应用 / agent 智能体 / anonymous 匿名',
  `consumer_id` varchar(50) NULL DEFAULT NULL COMMENT '消费者 ID；consumer_type=user 时关联 users.user_id；群组密钥场景为用户 ID',
  `source` varchar(16) NOT NULL DEFAULT 'web' COMMENT '来源：web 页面 / api 接口 / cli 命令行',
  `ip` varchar(64) NULL DEFAULT NULL COMMENT '客户端 IP',
  `duration_ms` int NULL DEFAULT NULL COMMENT '下载耗时，毫秒',
  `create_time` datetime NOT NULL COMMENT '下载时间（北京时间）',
  PRIMARY KEY (`download_event_id`),
  KEY `idx_asset_time` (`asset_id`, `create_time`),
  KEY `idx_consumer` (`consumer_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='下载流水';

CREATE TABLE `view_events` (
  `view_event_id` varchar(50) NOT NULL COMMENT '浏览记录 ID，ULID（时间有序字符串）',
  `asset_id` varchar(50) NOT NULL COMMENT '资产 ID，关联 market_assets.asset_id',
  `viewer_type` varchar(16) NOT NULL DEFAULT 'user' COMMENT '浏览者类型：user 用户 / anonymous 匿名',
  `viewer_id` varchar(50) NULL DEFAULT NULL COMMENT '浏览者用户 ID，关联 users.user_id；viewer_type=anonymous 时为空',
  `create_time` datetime NOT NULL COMMENT '浏览时间（北京时间）',
  PRIMARY KEY (`view_event_id`),
  KEY `idx_asset_time` (`asset_id`, `create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='浏览流水';

CREATE TABLE `site_config` (
  `config_key` varchar(50) NOT NULL COMMENT '配置键（主键），如 review_enabled（不强制 ULID）',
  `config_value` text NULL COMMENT '配置值，统一 JSON 编码',
  `description` text NULL COMMENT '配置说明',
  `created_by` varchar(50) NULL DEFAULT NULL COMMENT '创建人用户 ID，关联 users.user_id（系统初始化可为空）',
  `create_time` datetime NOT NULL COMMENT '创建时间（北京时间）',
  `update_by` varchar(50) NULL DEFAULT NULL COMMENT '最后修改人用户 ID，关联 users.user_id',
  `update_time` datetime NOT NULL COMMENT '更新时间（北京时间）',
  PRIMARY KEY (`config_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='站点配置';
