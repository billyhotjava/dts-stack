#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 03-stop-and-backup
bash "$V2_OPS/run-ops.sh" assert-stopped --snapshot "$DTS_WORK_ROOT/inventory"
V2_CHECK="$(mktemp -d "$DTS_WORK_ROOT/private/pg-permissions.XXXXXX")"
v2_tree_manifest "$DTS_PG_ROOT" "$V2_CHECK/before"
v2_fix_pg_permissions
# Compare with THIS repair attempt, since a prior PG startup may have written WAL.
(cd "$DTS_PG_ROOT"; sha256sum --status -c "$V2_CHECK/before.sha")
v2_mark 04-fix-pg-permissions
printf 'PASS 只修复 PG data/pgdata 和独立日志，本次修复未改变数据文件内容。\n'
