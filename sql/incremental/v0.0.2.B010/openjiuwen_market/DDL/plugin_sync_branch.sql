-- Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.
-- Keep existing repositories on their previously configured branch.
ALTER TABLE plugin_sync_source ADD COLUMN branch VARCHAR(256) NOT NULL DEFAULT 'main' AFTER repo_url;
ALTER TABLE plugin_sync_source ALTER COLUMN branch SET DEFAULT '';
