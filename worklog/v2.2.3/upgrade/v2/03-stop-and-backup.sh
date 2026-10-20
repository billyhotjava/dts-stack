#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load; v2_yes "$@"; v2_require 02-backup-images
v2_fresh "$DTS_WORK_ROOT/backup"
install -d -m700 "$DTS_WORK_ROOT/backup"
v2_compose stop --timeout 120 > "$DTS_WORK_ROOT/private/stop.log" 2>&1
v2_assert_stopped
bash "$V2_OPS/run-ops.sh" assert-stopped --snapshot "$DTS_WORK_ROOT/inventory"
bash "$V2_OPS/run-ops.sh" copy-pg --snapshot "$DTS_WORK_ROOT/inventory" --destination "$DTS_WORK_ROOT/backup/pg" --target-image "$DTS_EXPECTED_PG_IMAGE_ID" --receipt "$DTS_WORK_ROOT/backup/pg-copy.tsv" --verify-sha256 --yes
V2_PATHS=(.env)
for V2_PATH in config data services/certs services/dts-admin/vendor services/dts-platform/drivers services/dts-platform/upload services/dts-dbt/profiles services/dts-airflow/config services/dts-airflow/dags; do [[ ! -e $DTS_DEPLOY_ROOT/$V2_PATH ]] || V2_PATHS+=("$V2_PATH"); done
printf '%s\n' "${V2_PATHS[@]}" > "$DTS_WORK_ROOT/backup/site-paths.txt"
tar --numeric-owner --acls --xattrs -cpf "$DTS_WORK_ROOT/backup/site-files.tar" -C "$DTS_DEPLOY_ROOT" -- "${V2_PATHS[@]}"
v2_tree_manifest "$DTS_WORK_ROOT/backup/pg" "$DTS_WORK_ROOT/backup/pg-content"
(cd "$DTS_WORK_ROOT/backup"; sha256sum site-files.tar site-paths.txt pg-copy.tsv pg-content.sha pg-content.meta > SHA256SUMS)
find "$DTS_DEPLOY_ROOT" -xdev -printf '%U:%G\0%p\0' > "$DTS_WORK_ROOT/private/owners-before.nul"
v2_mark 03-stop-and-backup
printf 'PASS 已停止并冷备当前已拷入的旧库副本、现场文件；不是拷库前原新库的恢复点。\n'
