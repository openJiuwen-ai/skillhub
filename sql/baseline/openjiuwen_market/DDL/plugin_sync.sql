-- Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

CREATE TABLE IF NOT EXISTS plugin_sync_source (
	source_key VARCHAR(64) NOT NULL,
	repo VARCHAR(255) NOT NULL,
	repo_url VARCHAR(280) NOT NULL,
	branch VARCHAR(256) NOT NULL DEFAULT '',
	project_id VARCHAR(19),
	directories JSON NOT NULL,
	initial_sha VARCHAR(40) NOT NULL,
	encrypted_secret TEXT,
	PRIMARY KEY (source_key),
	UNIQUE (repo),
	UNIQUE (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS plugin_sync_state (
	source_key VARCHAR(64) NOT NULL,
	repo VARCHAR(255) NOT NULL,
	`cursor` VARCHAR(40),
	operation_id VARCHAR(32),
	`trigger` VARCHAR(16),
	requested_by VARCHAR(64),
	status VARCHAR(24) NOT NULL,
	pending BIGINT NOT NULL,
	owner VARCHAR(32),
	expires BIGINT,
	next_daily BIGINT NOT NULL,
	completed BIGINT,
	report JSON,
	PRIMARY KEY (source_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS plugin_sync_pr (
	source_key VARCHAR(64) NOT NULL,
	iid BIGINT NOT NULL,
	delivery VARCHAR(128),
	head VARCHAR(40),
	merge_sha VARCHAR(40),
	status VARCHAR(24) NOT NULL,
	PRIMARY KEY (source_key, iid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS plugin_sync_binding (
	source_key VARCHAR(64) NOT NULL,
	source_path VARCHAR(512) COLLATE utf8mb4_bin NOT NULL,
	asset_id VARCHAR(64) NOT NULL,
	PRIMARY KEY (source_key, source_path),
	UNIQUE (asset_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS plugin_sync_item (
	source_key VARCHAR(64) NOT NULL,
	iid BIGINT NOT NULL,
	source_path VARCHAR(512) COLLATE utf8mb4_bin NOT NULL,
	merge_sha VARCHAR(40) NOT NULL,
	asset_id VARCHAR(64),
	name VARCHAR(128),
	version VARCHAR(32),
	status VARCHAR(32) NOT NULL,
	reason VARCHAR(160),
	PRIMARY KEY (source_key, iid, source_path),
	CONSTRAINT uk_plugin_change UNIQUE (source_key, merge_sha, source_path)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
