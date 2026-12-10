#!/bin/bash
# MySQL 初始化脚本：按版本+依赖顺序执行全部 DDL 建表和增量变更。
# 被 MySQL 官方镜像的 entrypoint 在首次启动时自动调用。
set -e

# The official entrypoint executes an executable script in a new shell.
# In that case load its SQL helper and read the same mounted root credential.
if ! declare -F docker_process_sql >/dev/null; then
  source /usr/local/bin/docker-entrypoint.sh
  source /usr/local/bin/skillhub-mysql-credentials.sh
  unset MYSQL_ROOT_PASSWORD
  MYSQL_ROOT_PASSWORD="$(read_mysql_password /run/skillhub/mysql-root/password)"
fi

SKIPPED=0

run_sql() {
  local label="$1"
  local file="$2"
  if [ -f "$file" ]; then
    echo "[mysql-init] $label: $file"
    docker_process_sql < "$file"
  else
    echo "[mysql-init] WARNING: $file not found, skipped ($label)"
    SKIPPED=$((SKIPPED + 1))
  fi
}

index_exists() {
  local table="$1"
  local index_name="$2"
  local count
  count=$(docker_process_sql -N -s -e \
    "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema='${MYSQL_DATABASE}' AND table_name='${table}' AND index_name='${index_name}'")
  [ "${count:-0}" != "0" ]
}

column_exists() {
  local table="$1"
  local column="$2"
  local count
  count=$(docker_process_sql -N -s -e \
    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='${MYSQL_DATABASE}' AND table_name='${table}' AND column_name='${column}'")
  [ "${count:-0}" != "0" ]
}

column_type() {
  local table="$1"
  local column="$2"
  docker_process_sql -N -s -e \
    "SELECT COLUMN_TYPE FROM information_schema.columns WHERE table_schema='${MYSQL_DATABASE}' AND table_name='${table}' AND column_name='${column}'"
}

# ── Baseline：初始建表（按外键依赖排序） ──
BL="/sql/baseline/openjiuwen_market/DDL"
run_sql "baseline" "$BL/market_assets.sql"
run_sql "baseline" "$BL/market_asset_versions.sql"
run_sql "baseline" "$BL/market_asset_interactions.sql"
run_sql "baseline" "$BL/audit_logs.sql"
run_sql "baseline" "$BL/plugin_fetch_records.sql"
run_sql "baseline" "$BL/site_notifications.sql"

# ── Incremental v0.0.2.B001：Git 源、审查、资产字段扩展 ──
INC1_DDL="/sql/incremental/v0.0.2.B001/openjiuwen_market/DDL"
INC1_DML="/sql/incremental/v0.0.2.B001/openjiuwen_market/DML"
run_sql "B001" "$INC1_DDL/market_assets.sql"
run_sql "B001" "$INC1_DDL/market_asset_versions.sql"
run_sql "B001" "$INC1_DDL/market_skill_reviews.sql"
run_sql "B001" "$INC1_DDL/git_sources.sql"
run_sql "B001-DML" "$INC1_DML/market_assets.sql"

# ── Incremental v0.0.2.B002：audit_logs 重建 ──
INC2_DDL="/sql/incremental/v0.0.2.B002/openjiuwen_market/DDL"
run_sql "B002" "$INC2_DDL/audit_logs.sql"

# ── Incremental v0.0.2.B003：群组管理 + 可见性 + 试用配额 ──
INC3_DDL="/sql/incremental/v0.0.2.B003/openjiuwen_market/DDL"
run_sql "B003" "$INC3_DDL/01_market_groups.sql"
run_sql "B003" "$INC3_DDL/02_market_group_members.sql"
run_sql "B003" "$INC3_DDL/03_market_group_join_requests.sql"
run_sql "B003" "$INC3_DDL/04_market_group_skill_grants.sql"
run_sql "B003" "$INC3_DDL/market_assets_visibility.sql"
run_sql "B003" "$INC3_DDL/playground_usage.sql"

# ── Incremental v0.0.2.B004：发布者名称唯一索引改为含 asset_type ──
# 当前 baseline 已是 uk_publisher_asset_type_name。旧库才有 uk_publisher_name。
# 全新初始化若无条件执行 B004，会因 DROP 不存在的旧索引失败，后续 B005 加列也到不了。
INC4_DDL="/sql/incremental/v0.0.2.B004/openjiuwen_market/DDL"
if index_exists "market_assets" "uk_publisher_name"; then
  run_sql "B004" "$INC4_DDL/market_assets_asset_type_name_unique.sql"
elif index_exists "market_assets" "uk_publisher_asset_type_name"; then
  echo "[mysql-init] B004: uk_publisher_asset_type_name already present, skip"
else
  echo "[mysql-init] ERROR: market_assets has neither publisher-name unique index"
  exit 1
fi

# ── Incremental v0.0.2.B005：hot_score 列 + 下载流水时间索引 ──
INC5_DDL="/sql/incremental/v0.0.2.B005/openjiuwen_market/DDL"
run_sql "B005" "$INC5_DDL/market_assets_hot_score.sql"
run_sql "B005" "$INC5_DDL/plugin_fetch_records_create_time_index.sql"

# ── Incremental v0.0.2.B006：版本预览图标记 has_preview ──
# baseline 已含该列；全新初始化在此跳过，避免重复加列失败。
INC6_DDL="/sql/incremental/v0.0.2.B006/openjiuwen_market/DDL"
if column_exists "market_asset_versions" "has_preview"; then
  echo "[mysql-init] B006: has_preview already present, skip"
else
  run_sql "B006" "$INC6_DDL/market_asset_versions_has_preview.sql"
fi

# ── Incremental v0.0.2.B007：审计资源版本列与应用版本上限对齐 ──
# baseline 已是 varchar(32)；全新初始化在此跳过，旧库（varchar(30)）才执行增量。
# B007 DDL 位于仓库 sql/ 目录，compose 以 ../sql:/sql:ro 挂载。
INC7_DDL="/sql/incremental/v0.0.2.B007/openjiuwen_market/DDL"
if [ "$(column_type "audit_logs" "resource_version")" = "varchar(32)" ]; then
  echo "[mysql-init] B007: resource_version already varchar(32), skip"
else
  run_sql "B007" "$INC7_DDL/audit_logs_resource_version_32.sql"
fi

if [ "$SKIPPED" -gt 0 ]; then
  echo "[mysql-init] ERROR: $SKIPPED SQL file(s) skipped (not found). DDL may be incomplete."
  exit 1
fi

if [ -n "${SKILLHUB_MYSQL_INIT_PENDING:-}" ]; then
  unlink "$SKILLHUB_MYSQL_INIT_PENDING"
fi
echo "[mysql-init] all baseline + incremental DDL executed"
