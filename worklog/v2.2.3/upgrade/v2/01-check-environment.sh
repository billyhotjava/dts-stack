#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/lib.sh"
v2_load
[[ $# == 0 ]] || v2_die '本步骤无参数，只检查与盘点'
v2_fresh "$DTS_WORK_ROOT/inventory"
V2_ARGS=(inventory --target "$DTS_DEPLOY_ROOT" --anchor "$DTS_PG_CONTAINER" --output "$DTS_WORK_ROOT/inventory")
for V2_FILE in "${DTS_COMPOSE_FILES[@]}"; do V2_ARGS+=(--compose-file "$V2_FILE"); done
for V2_KEY in IMAGE_DBT IMAGE_AIRFLOW IMAGE_ADDAX; do
 V2_REF="$(awk -F= -v key="$V2_KEY" '$1==key{print $2}' "$DTS_DEPLOY_ROOT/imgversion.conf")"
 [[ $V2_REF =~ ^[a-zA-Z0-9_./:@-]+$ ]] || v2_die "正式版本文件缺少/重复运行时镜像: $V2_KEY"
 V2_ARGS+=(--runtime-image "$V2_REF")
done
if docker info --format '{{range .SecurityOptions}}{{println .}}{{end}}' | grep -Eq 'userns|rootless'; then v2_die '用户命名空间/rootless 模式需要单独 UID 映射'; fi
bash "$V2_OPS/run-ops.sh" "${V2_ARGS[@]}" > "$DTS_WORK_ROOT/private/inventory.log" 2>&1
V2_SNAPSHOT="$DTS_WORK_ROOT/inventory"
[[ $(v2_meta "$V2_SNAPSHOT/meta.tsv" project) == "$DTS_PROJECT" && $(v2_meta "$V2_SNAPSHOT/meta.tsv" root) == "$DTS_DEPLOY_ROOT" ]] || v2_die '实际项目/目录与设置不符'
[[ $(v2_meta "$V2_SNAPSHOT/pg.tsv" source) == "$DTS_PG_ROOT" && $(v2_meta "$V2_SNAPSHOT/pg.tsv" relative_pgdata) == "$DTS_PG_SUBDIR" ]] || v2_die '实际 PG 挂载不符'
[[ $(v2_meta "$V2_SNAPSHOT/pg.tsv" image_id) == "$DTS_EXPECTED_PG_IMAGE_ID" ]] || v2_die 'PG 实际 ID 与旧数据来源镜像不一致，不能只比较 tag'
[[ $(docker image inspect "$DTS_EXPECTED_PG_IMAGE_ID" --format '{{.Architecture}}') == arm64 ]] || v2_die 'PG 不是 ARM64'
V2_MAJOR="$(docker image inspect "$DTS_EXPECTED_PG_IMAGE_ID" --format '{{range .Config.Env}}{{println .}}{{end}}' | awk -F= '$1=="PG_MAJOR"{print $2}')"
[[ -n $V2_MAJOR && $(cat "$DTS_PG_ROOT/$DTS_PG_SUBDIR/PG_VERSION") == "$V2_MAJOR" ]] || v2_die 'PG_VERSION 与镜像主版本不同'
awk -F '\t' -v service="$DTS_PG_SERVICE" -v source="$DTS_PG_LOG_DIR" '$2==service && $3=="bind" && $4==source && $5=="/var/lib/postgresql/data/log" && $6=="true"{found=1}END{exit !found}' "$V2_SNAPSHOT/mounts.tsv" || v2_die 'PG 日志挂载不同'
stat -c '%n %u:%g %a' "$DTS_PG_ROOT" "$DTS_PG_ROOT/$DTS_PG_SUBDIR" "$DTS_PG_LOG_DIR" > "$DTS_WORK_ROOT/pg-permissions-before.tsv"
cat "$DTS_WORK_ROOT/pg-permissions-before.tsv"
df -h "$DTS_DEPLOY_ROOT" "$DTS_WORK_ROOT"
du -sh "$DTS_PG_ROOT" "$DTS_DEPLOY_ROOT/config" "$DTS_DEPLOY_ROOT/data"
v2_mark 01-check-environment
printf 'PASS 盘点完成。镜像含 DTS/PG 及正式配置中的 dbt/Airflow/Addax；确认磁盘足够再继续。\n'
