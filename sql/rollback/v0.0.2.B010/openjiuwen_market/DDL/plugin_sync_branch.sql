-- Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.
-- Stop the worker and verify branch selections before reverting to the main-only worker.
ALTER TABLE plugin_sync_source DROP COLUMN branch;
