-- Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

CREATE TABLE IF NOT EXISTS plugin_sync_source (
	source_key VARCHAR(64) NOT NULL,
	repo VARCHAR(255) NOT NULL,
	repo_url VARCHAR(280) NOT NULL,
	project_id VARCHAR(19),
	directories JSON NOT NULL,
	initial_sha VARCHAR(40) NOT NULL,
	encrypted_secret TEXT,
	PRIMARY KEY (source_key),
	UNIQUE (repo),
	UNIQUE (project_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
