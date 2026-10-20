#!/usr/bin/env bash
# Reuse phase1's strict environment parser and numeric metadata fingerprints.
source "$(dirname -- "${BASH_SOURCE[0]}")/../phase1/lib.sh"
P2_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
P2_OPS="$(cd -- "$P2_DIR/../.." && pwd)"
P2_RESOURCES=(config/mdm data/mdm services/dts-platform/upload services/dts-platform/drivers services/dts-admin/vendor)
p2_safe_path() {
 v2_abs "$1"
 [[ $(readlink -m -- "$1") == "$1" && ! -L $1 ]] || v2_die '需要规范绝对路径，不能通过符号链接/../改变对象'
}
p2_external() {
 p2_safe_path "$1"; p2_safe_path "$2"
 [[ $1 != "$2" && $1 != "$2"/* && $2 != "$1"/* ]] || v2_die '证据/计划与部署目录不得重叠'
}
p2_seal() { (cd "$1"; find . -type f ! -path ./SHA256SUMS -print0 | sort -z | xargs -0 -r sha256sum) > "$1/SHA256SUMS"; }
p2_verify_seal() { [[ -s $1/SHA256SUMS ]] || v2_die '缺少校验清单'; (cd "$1"; sha256sum --status -c SHA256SUMS) || v2_die '校验失败，保留证据后重新生成'; }
p2_pg_root() {
 P2_ROOT="$(docker inspect "$1" --format '{{index .Config.Labels "com.docker.compose.project.working_dir"}}')" || v2_die '无法读取 PG 部署身份'
 P2_PROJECT="$(docker inspect "$1" --format '{{index .Config.Labels "com.docker.compose.project"}}')" || v2_die '无法读取项目身份'
 p2_safe_path "$P2_ROOT"
 [[ $P2_PROJECT =~ ^[a-zA-Z0-9][a-zA-Z0-9_-]*$ ]] || v2_die 'PG 不属于正式 Compose 项目'
}
p2_system_id() { docker exec -i "$1" sh -c 'exec psql -X -qAt -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1 -c "SELECT system_identifier FROM pg_control_system()"'; }
p2_fingerprint() {
 local path=$1 out=$2
 [[ ! -L $path ]] || v2_die "不支持符号链接: $path"
 if [[ -d $path ]]; then
  printf 'DIR\n' > "$out.state"; v2_tree_manifest "$path" "$out"
 elif [[ -f $path ]]; then
  printf 'FILE\n' > "$out.state"; sha256sum "$path" | cut -d ' ' -f1 > "$out.sha"; stat -c '%u:%g:%a' "$path" > "$out.meta"
 elif [[ ! -e $path ]]; then printf 'NONE\n' > "$out.state"; : > "$out.sha"; : > "$out.meta"
 else v2_die "不支持特殊文件: $path"; fi
}
p2_match() {
 local path=$1 expected=$2 temp suffix
 temp="$(mktemp -d)"
 p2_fingerprint "$path" "$temp/current"
 for suffix in state sha meta; do cmp -s "$expected.$suffix" "$temp/current.$suffix" || v2_die "内容/数值权限已变化，停止: $path；证据 $temp"; done
 rm -rf -- "$temp"
}
p2_selected_path() {
 local root=$1 rel=$2
 case "$rel" in .env|config/mdm|data/mdm|services/dts-platform/upload|services/dts-platform/drivers|services/dts-admin/vendor) ;; *) v2_die '迁移路径不在明确清单内';; esac
 [[ $(readlink -m -- "$root/$rel") == "$root/$rel" ]] || v2_die '路径中存在符号链接或异常父目录'
}
p2_stopped() {
 local running
 running="$(docker ps -q --filter "label=com.docker.compose.project=$1")" || v2_die 'Docker 状态读取失败，不能按已停机处理'
 [[ -z $running ]] || v2_die '目标项目仍运行；先按第一阶段的 91 停服务，不要 down -v'
}
p2_images() {
 local ref id actual
 while IFS=$'\t' read -r ref id; do
  actual="$(docker image inspect "$ref" --format '{{.Id}}')" || v2_die '镜像读取失败'
  [[ $actual == "$id" ]] || v2_die "同名镜像已变化: $ref"
 done < "$1/inventory/images.tsv"
}
p2_plan_load() {
 P2_PLAN=$1; p2_safe_path "$P2_PLAN"; p2_verify_seal "$P2_PLAN"
 P2_TARGET="$(v2_meta "$P2_PLAN/meta.tsv" target)"; P2_PROJECT="$(v2_meta "$P2_PLAN/meta.tsv" project)"
 p2_external "$P2_PLAN" "$P2_TARGET"
 P2_RUN="$P2_PLAN.execution"
 [[ $P2_PROJECT =~ ^[a-zA-Z0-9][a-zA-Z0-9_-]*$ ]] || v2_die '项目名不合法'
}
p2_mdm_env() {
 local old=$1 base=$2 out=$3 line key
 local -A old_values=() base_values=() written=()
 v2_fresh "$out"; v2_env_read "$old" old_values; v2_env_read "$base" base_values
 while IFS= read -r line || [[ -n $line ]]; do
  if [[ $line =~ ^([A-Za-z_][A-Za-z0-9_]*)= ]]; then
   key=${BASH_REMATCH[1]}; written[$key]=1
   case "$key" in
   DTS_MDM_GATEWAY_ENABLED) line=DTS_MDM_GATEWAY_ENABLED=false ;;
   DTS_MDM_GATEWAY_STORAGE_PATH|DTS_MDM_GATEWAY_LOG_PATH) ;;
   DTS_MDM_GATEWAY_*) [[ -z ${old_values[$key]+x} ]] || line=${old_values[$key]} ;;
   esac
  fi
  printf '%s\n' "$line" >> "$out"
 done < "$base"
 [[ -n ${written[DTS_MDM_GATEWAY_ENABLED]+x} ]] || printf 'DTS_MDM_GATEWAY_ENABLED=false\n' >> "$out"
 for key in $(printf '%s\n' "${!old_values[@]}" | sort); do
  case "$key" in DTS_MDM_GATEWAY_ENABLED|DTS_MDM_GATEWAY_STORAGE_PATH|DTS_MDM_GATEWAY_LOG_PATH) continue;; DTS_MDM_GATEWAY_*) ;; *) continue;; esac
  [[ -n ${written[$key]+x} ]] || printf '%s\n' "${old_values[$key]}" >> "$out"
 done
}
