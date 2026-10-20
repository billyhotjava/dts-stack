#!/usr/bin/env bash
# Shared implementation. Numbered entry scripts load settings explicitly.
set -euo pipefail
umask 077
export LC_ALL=C
V2_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
V2_OPS="$(cd -- "$V2_DIR/../.." && pwd)"
v2_die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
v2_abs() { [[ $1 == /* && $1 != / && $1 != *$'\n'* && $1 != *$'\t'* ]] || v2_die "需要非根绝对路径: $1"; }
v2_fresh() { [[ ! -e $1 && ! -L $1 ]] || v2_die "已存在，保留证据后核对，不能覆盖重跑: $1"; }
v2_meta() { awk -F '\t' -v key="$2" '$1==key{v=$2;n++}END{if(n!=1)exit 1;print v}' "$1"; }
v2_mark() { printf 'complete\n' > "$DTS_WORK_ROOT/$1.complete"; }
v2_require() { [[ -f $DTS_WORK_ROOT/$1.complete ]] || v2_die "请先完成 $1"; }
v2_yes() { [[ ${1:-} == --yes && $# == 1 ]] || v2_die '修改操作必须显式传 --yes；先阅读 README 和该步骤说明'; }
v2_load() {
 (( BASH_VERSINFO[0] > 4 || (BASH_VERSINFO[0] == 4 && BASH_VERSINFO[1] >= 4) )) || v2_die '需要 Bash 4.4+'
 [[ -n ${DTS_V2_SETTINGS:-} && -f $DTS_V2_SETTINGS && ! -L $DTS_V2_SETTINGS ]] || v2_die '先复制 00-settings.sh，设置 DTS_V2_SETTINGS'
 v2_abs "$DTS_V2_SETTINGS"
 [[ $(stat -c %u "$DTS_V2_SETTINGS") == "$EUID" ]] || v2_die '设置文件须归当前操作用户所有'
 local v2_mode; v2_mode="$(stat -c %a "$DTS_V2_SETTINGS")"
 (( (8#$v2_mode & 8#022) == 0 )) || v2_die '设置文件不能允许组/其他用户写入'
 source "$DTS_V2_SETTINGS" # Operator-owned executable settings, NEVER the product .env.
 for v2_path in "$DTS_DEPLOY_ROOT" "$DTS_WORK_ROOT" "$DTS_PG_ROOT" "$DTS_PG_LOG_DIR"; do v2_abs "$v2_path"; done
 [[ $DTS_PROJECT =~ ^[a-zA-Z0-9][a-zA-Z0-9_-]*$ ]] || v2_die '项目名非法'
 [[ $DTS_WORK_ROOT != *CHANGE_ME* && $DTS_EXPECTED_PG_IMAGE_ID =~ ^sha256:[0-9a-f]{64}$ ]] || v2_die '先填写维护编号和旧 PG 实际 Image ID'
 [[ $DTS_PG_SUBDIR == pgdata ]] || v2_die '本手册只适用已核实的 PGDATA=.../data/pgdata；其他布局须另核对'
 [[ $(readlink -m "$DTS_WORK_ROOT") != "$(readlink -m "$DTS_DEPLOY_ROOT")"/* && $(readlink -m "$DTS_DEPLOY_ROOT") != "$(readlink -m "$DTS_WORK_ROOT")"/* && $(readlink -m "$DTS_WORK_ROOT") != "$(readlink -m "$DTS_DEPLOY_ROOT")" ]] || v2_die '证据和部署目录不得重叠'
 [[ $DTS_PG_ROOT == "$DTS_DEPLOY_ROOT/services/dts-pg/data" && $DTS_PG_LOG_DIR == "$DTS_DEPLOY_ROOT/logs/postgresql" ]] || v2_die '本轮 PG/日志路径与核实布局不同'
 [[ $EUID == 0 ]] || v2_die '现场脚本要求 root 执行'
 for v2_command in docker awk sort sha256sum diff find stat cp readlink mktemp tar cut install xargs cmp; do command -v "$v2_command" >/dev/null || v2_die "缺少离线命令 $v2_command"; done
 [[ -f $DTS_DEPLOY_ROOT/.env && -f $DTS_DEPLOY_ROOT/imgversion.conf ]] || v2_die '目标必须是已有正式新版本部署，含 .env 和 imgversion.conf'
 V2_COMPOSE=(docker-compose)
 if ! command -v docker-compose >/dev/null; then docker compose version >/dev/null 2>&1 || v2_die '需要可离线执行的 Compose'; V2_COMPOSE=(docker compose); fi
 V2_COMPOSE+=(-p "$DTS_PROJECT" --project-directory "$DTS_DEPLOY_ROOT")
 for v2_file in "${DTS_COMPOSE_FILES[@]}"; do [[ $v2_file != /* && -f $DTS_DEPLOY_ROOT/$v2_file ]] || v2_die 'Compose 文件不存在或不是部署目录相对路径'; V2_COMPOSE+=(-f "$DTS_DEPLOY_ROOT/$v2_file"); done
 install -d -m700 "$DTS_WORK_ROOT" "$DTS_WORK_ROOT/private"
 local v2_pin; v2_pin="$(printf '%s\n' "$DTS_DEPLOY_ROOT" "$DTS_PROJECT" "$DTS_PG_CONTAINER" "$DTS_PG_ROOT" "$DTS_PG_SUBDIR" "$DTS_PG_LOG_DIR" "$DTS_EXPECTED_PG_IMAGE_ID" "$DTS_WORK_ROOT" "${DTS_COMPOSE_FILES[@]}" | sha256sum | cut -d ' ' -f1)"
 if [[ -f $DTS_WORK_ROOT/settings.sha256 ]]; then [[ $(cat "$DTS_WORK_ROOT/settings.sha256") == "$v2_pin" ]] || v2_die '部署/源备份位置或镜像身份已变化；不能在原维护目录混用'; else printf '%s\n' "$v2_pin" > "$DTS_WORK_ROOT/settings.sha256"; fi
}
v2_compose() { (cd "$DTS_DEPLOY_ROOT"; "${V2_COMPOSE[@]}" "$@"); }
v2_assert_stopped() { [[ -z $(docker ps -q --filter "label=com.docker.compose.project=$DTS_PROJECT") ]] || v2_die '目标项目仍有运行容器，不能修权限/覆盖配置/恢复'; }
v2_assert_only_pg() {
 local v2_c v2_s
 while read -r v2_c; do
  [[ -n $v2_c ]] || continue
  v2_s="$(docker inspect "$v2_c" --format '{{ index .Config.Labels "com.docker.compose.service" }}')"
  [[ $v2_s == "$DTS_PG_SERVICE" ]] || v2_die "此步骤只允许 PG 运行，仍有服务: $v2_s"
 done < <(docker ps -q --filter "label=com.docker.compose.project=$DTS_PROJECT")
}
v2_psql() { local v2_db=$1; shift; docker exec -i "$DTS_PG_CONTAINER" sh -c 'v2_db_name=$1; shift; exec psql -X -q -U "$POSTGRES_USER" -d "$v2_db_name" -v ON_ERROR_STOP=1 "$@"' sh "$v2_db" "$@"; }
v2_tree_manifest() {
 local v2_tree=$1 v2_out=$2
 [[ -d $v2_tree && ! -L $v2_tree ]] || v2_die "缺少普通目录: $v2_tree"
 [[ -z $(find "$v2_tree" -type l -print -quit) && -z $(find "$v2_tree" ! -type d ! -type f -print -quit) ]] || v2_die '目录含符号链接或特殊文件，须单独方案'
 (cd "$v2_tree"; find . -type f -print0 | sort -z | xargs -0 -r sha256sum) > "$v2_out.sha"
 (cd "$v2_tree"; find . -printf '%y\t%P\t%m\t%U\t%G\n' | sort) > "$v2_out.meta"
}
v2_compare_tree() {
 local v2_t; v2_t="$(mktemp -d)"
 v2_tree_manifest "$1" "$v2_t/a"; v2_tree_manifest "$2" "$v2_t/b"
 diff -q "$v2_t/a.sha" "$v2_t/b.sha" || v2_die "目录内容不一致，证据: $v2_t"
 diff -q "$v2_t/a.meta" "$v2_t/b.meta" || v2_die "目录数值属主/权限不一致，证据: $v2_t"
 rm -rf -- "$v2_t"
}
v2_env_read() {
 local v2_path=$1 v2_name=$2 v2_line v2_key
 local -n v2_map=$v2_name
 [[ -f $v2_path && ! -L $v2_path ]] || v2_die '缺少普通 .env 文件'
 while IFS= read -r v2_line || [[ -n $v2_line ]]; do
  [[ $v2_line =~ ^[[:space:]]*(#.*)?$ ]] && continue
  [[ $v2_line =~ ^([A-Za-z_][A-Za-z0-9_]*)= ]] || v2_die '.env 含不支持的格式/多行值，先人工核对；不能 source/eval'
  v2_key=${BASH_REMATCH[1]}; [[ -z ${v2_map[$v2_key]+x} ]] || v2_die "重复 .env 键: $v2_key"
  v2_map[$v2_key]=$v2_line
 done < "$v2_path"
}
v2_fix_pg_permissions() {
 v2_require 03-stop-and-backup
 [[ -f $DTS_WORK_ROOT/backup/pg/$DTS_PG_SUBDIR/global/pg_control ]] || v2_die '缺少修复前冷备'
 v2_assert_stopped
 [[ -f $DTS_PG_ROOT/$DTS_PG_SUBDIR/PG_VERSION && -f $DTS_PG_ROOT/$DTS_PG_SUBDIR/global/pg_control ]] || v2_die '当前 PG 数据不完整，不能修改属主'
 [[ ! -e $DTS_PG_ROOT/$DTS_PG_SUBDIR/postmaster.pid ]] || v2_die 'PG 未正常停止，不能删除 pid 绕过'
 [[ ! -L $DTS_PG_ROOT && -z $(find "$DTS_PG_ROOT" -type l -print -quit) ]] || v2_die 'PG 有符号链接，拒绝递归修改'
 [[ $(docker image inspect "$DTS_EXPECTED_PG_IMAGE_ID" --format '{{.Id}}') == "$DTS_EXPECTED_PG_IMAGE_ID" ]] || v2_die '原 PG 镜像丢失'
 local v2_uid v2_gid
 read -r v2_uid v2_gid < <(docker run --rm --network none --entrypoint sh "$DTS_EXPECTED_PG_IMAGE_ID" -c 'printf "%s %s\n" "$(id -u postgres)" "$(id -g postgres)"')
 [[ $v2_uid =~ ^[0-9]+$ && $v2_gid =~ ^[0-9]+$ && $v2_uid != 0 ]] || v2_die '无法确定 postgres 数值 UID/GID'
 [[ ! -L $DTS_PG_LOG_DIR ]] || v2_die '日志不能是符号链接'
 install -d -m750 "$DTS_PG_LOG_DIR"
 [[ -z $(find "$DTS_PG_LOG_DIR" -type l -print -quit) ]] || v2_die '日志目录含符号链接'
 chown -hR "$v2_uid:$v2_gid" "$DTS_PG_ROOT" "$DTS_PG_LOG_DIR"
 chmod 700 "$DTS_PG_ROOT" "$DTS_PG_ROOT/$DTS_PG_SUBDIR"
 chmod 750 "$DTS_PG_LOG_DIR"
 [[ $(stat -c '%u:%g:%a' "$DTS_PG_ROOT") == "$v2_uid:$v2_gid:700" && $(stat -c '%u:%g:%a' "$DTS_PG_ROOT/$DTS_PG_SUBDIR") == "$v2_uid:$v2_gid:700" && $(stat -c '%u:%g:%a' "$DTS_PG_LOG_DIR") == "$v2_uid:$v2_gid:750" ]] || v2_die '权限修改后核验不符'
 stat -c '%n %u:%g %a' "$DTS_PG_ROOT" "$DTS_PG_ROOT/$DTS_PG_SUBDIR" "$DTS_PG_LOG_DIR" > "$DTS_WORK_ROOT/pg-permissions-after.tsv"
 cat "$DTS_WORK_ROOT/pg-permissions-after.tsv"
}
v2_wait_pg() {
 local v2_end=$((SECONDS+DTS_HEALTH_TIMEOUT))
 while (( SECONDS < v2_end )); do
  if docker exec "$DTS_PG_CONTAINER" sh -c 'pg_isready -U "$POSTGRES_USER" -d postgres' >/dev/null 2>&1; then return 0; fi
  sleep 2
 done
 v2_die 'PG 未就绪，运行 90-diagnose-service.sh dts-pg；不要继续后续步骤'
}
v2_check_image_refs() {
 local v2_ref v2_id
 while IFS=$'\t' read -r v2_ref v2_id; do
  [[ $(docker image inspect "$v2_ref" --format '{{.Id}}') == "$v2_id" ]] || v2_die "镜像引用已变化: $v2_ref；核对交付/归档，不能盲目启动"
 done < "$DTS_WORK_ROOT/inventory/images.tsv"
}
v2_write_mdm_hold() {
 local v2_env=$1 v2_out=$2 v2_line v2_key v2_found=0
 local -A v2_values=()
 v2_fresh "$v2_out"; v2_env_read "$v2_env" v2_values
 while IFS= read -r v2_line || [[ -n $v2_line ]]; do
  if [[ $v2_line =~ ^DTS_MDM_GATEWAY_ENABLED= ]]; then v2_line=DTS_MDM_GATEWAY_ENABLED=false; v2_found=1; fi
  printf '%s\n' "$v2_line" >> "$v2_out"
 done < "$v2_env"
 (( v2_found )) || printf 'DTS_MDM_GATEWAY_ENABLED=false\n' >> "$v2_out"
}
