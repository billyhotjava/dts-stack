#!/usr/bin/env bash
# 生成补丁包（现场用同目录的 upgrade.sh 执行）。
# dts-stack/ 只放两个版本之间改动过的运行文件（bin/lib/dts-runtime-files.sh 的规则），
# 删除的运行文件写入 remove.list，镜像、env.add、steps、tools 按参数放入对应目录。
set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
REPO=$(git -C "$SCRIPT_DIR" rev-parse --show-toplevel)

usage() {
  cat <<'EOF'
用法：opmanager/patch/make-patch.sh --from <现场版本 commit> --name <补丁名> [选项]
  --to <commit>         目标版本，默认 HEAD
  --output <目录>       输出目录，默认 builds/patch-dist
  --image-tar <文件>    放入 images/ 的镜像归档，可重复
  --include <路径>      目标版本中要随包覆盖到现场的其它文件（如 docker-compose.legacy.yml），可重复
  --env-add <文件>      .env 需要新增的键（KEY=VALUE 每行一个）
  --step <文件>         本次专用处理脚本（NN-说明.sh），可重复
  --tool <文件>         手工排障脚本，放入 tools/，可重复
  --remove <路径>       额外删除的现场文件（相对部署目录），可重复
现场版本可在部署目录的 .dts-patch-history 最后一行 to= 处查到；没有记录时用上次交付包的 sourceCommit。
EOF
}

die() { printf '[make-patch] 错误：%s\n' "$*" >&2; exit 1; }

FROM="" TO=HEAD NAME="" OUTPUT="$REPO/builds/patch-dist" ENV_ADD=""
IMAGE_TARS=() STEP_FILES=() TOOL_FILES=() EXTRA_REMOVES=() INCLUDES=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --from) FROM="${2:?}"; shift 2 ;;
    --to) TO="${2:?}"; shift 2 ;;
    --name) NAME="${2:?}"; shift 2 ;;
    --output) OUTPUT="${2:?}"; shift 2 ;;
    --image-tar) IMAGE_TARS+=("${2:?}"); shift 2 ;;
    --env-add) ENV_ADD="${2:?}"; shift 2 ;;
    --step) STEP_FILES+=("${2:?}"); shift 2 ;;
    --tool) TOOL_FILES+=("${2:?}"); shift 2 ;;
    --remove) EXTRA_REMOVES+=("${2:?}"); shift 2 ;;
    --include) INCLUDES+=("${2:?}"); shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) usage >&2; die "未知参数：$1" ;;
  esac
done
[[ -n "$FROM" && -n "$NAME" ]] || { usage >&2; die "需要 --from 和 --name"; }
[[ "$NAME" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || die "补丁名只能包含字母、数字、点、横线和下划线：$NAME"
FROM_SHA=$(git -C "$REPO" rev-parse --verify "$FROM^{commit}") || die "找不到版本 $FROM"
TO_SHA=$(git -C "$REPO" rev-parse --verify "$TO^{commit}") || die "找不到版本 $TO"
[[ "$FROM_SHA" != "$TO_SHA" ]] || [[ ${#IMAGE_TARS[@]} -gt 0 || -n "$ENV_ADD" || ${#STEP_FILES[@]} -gt 0 ]] ||
  die "起点和目标是同一版本，且没有镜像、env.add 或 steps"

PKG="$OUTPUT/dts-patch-$NAME"
[[ ! -e "$PKG" && ! -e "$PKG.tar.gz" ]] || die "输出已存在：$PKG"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
STAGE="$WORK/dts-patch-$NAME"
mkdir -p "$STAGE"

safe_rel() {
  [[ -n "$1" && "$1" != /* && "$1" != *$'\n'* && "$1" != *$'\r'* && "$1" != *\\* ]] || return 1
  case "/$1/" in */../*|*/./*|*//*) return 1 ;; esac
}

# 按某个版本自己的规则判断哪些路径是运行文件：stdin 每行一个路径，输出其中的运行文件。
runtime_paths_at() { # 版本
  local lib="$WORK/runtime-files-$1.sh"
  git -C "$REPO" show "$1:bin/lib/dts-runtime-files.sh" > "$lib" || die "版本 $1 没有 bin/lib/dts-runtime-files.sh"
  bash -c '
    source "$1"
    while IFS= read -r path; do
      case "$path" in imgversion*.conf) continue ;; esac  # 镜像版本由 images/ 处理，不覆盖现场配置
      if dts_managed_runtime_file "$path"; then printf "%s\n" "$path"; fi
    done' _ "$lib"
}

ADDED=() REMOVED=()
declare -A STATUS=()
while IFS= read -r -d '' status && IFS= read -r -d '' path; do
  STATUS["$path"]="${status:0:1}"
done < <(git -C "$REPO" diff --name-status --no-renames -z "$FROM_SHA" "$TO_SHA")

mapfile -t ADDED < <(for path in "${!STATUS[@]}"; do [[ "${STATUS[$path]}" != D ]] && printf '%s\n' "$path"; done |
  LC_ALL=C sort | runtime_paths_at "$TO_SHA")
mapfile -t REMOVED < <(for path in "${!STATUS[@]}"; do [[ "${STATUS[$path]}" == D ]] && printf '%s\n' "$path"; done |
  LC_ALL=C sort | runtime_paths_at "$FROM_SHA")

# 目标版本有 macros/dts_platform 时，旧位置的平台宏（可能是平台运行时生成、不在 git 中）一并删除。
if git -C "$REPO" cat-file -e "$TO_SHA:services/dts-dbt/macros/dts_platform" 2>/dev/null; then
  git -C "$REPO" show "$TO_SHA:bin/lib/dts-runtime-files.sh" > "$WORK/to-lib.sh"
  while IFS= read -r name; do
    if bash -c 'source "$1"; dts_legacy_platform_dbt_macro "$2"' _ "$WORK/to-lib.sh" "$name"; then
      REMOVED+=("services/dts-dbt/macros/$name")
    fi
  done < <(git -C "$REPO" ls-tree --name-only "$TO_SHA" services/dts-dbt/macros/dts_platform/ | sed 's|.*/||')
fi
REMOVED+=("${EXTRA_REMOVES[@]}")
for path in "${INCLUDES[@]}"; do
  case "${path##*/}" in .env|.env.*|imgversion*.conf) die "--include 不能用于 $path：现场配置不随包覆盖" ;; esac
  git -C "$REPO" cat-file -e "$TO_SHA:$path" 2>/dev/null || die "目标版本中没有 $path"
  ADDED+=("$path")
done
mapfile -t ADDED < <(printf '%s\n' "${ADDED[@]}" | grep -v '^$' | LC_ALL=C sort -u)
mapfile -t REMOVED < <(printf '%s\n' "${REMOVED[@]}" | grep -v '^$' | LC_ALL=C sort -u)

for path in "${ADDED[@]}" "${REMOVED[@]}"; do
  [[ -n "$path" ]] || continue
  safe_rel "$path" || die "不安全的路径：$path"
done

# dts-stack/：目标版本的文件内容与权限。
for path in "${ADDED[@]}"; do
  [[ -n "$path" ]] || continue
  mode=$(git -C "$REPO" ls-tree "$TO_SHA" -- "$path" | awk '{print $1}')
  case "$mode" in
    100755) perm=755 ;;
    100644) perm=644 ;;
    *) die "不支持的文件类型（$mode）：$path" ;;
  esac
  mkdir -p "$STAGE/dts-stack/$(dirname -- "$path")"
  git -C "$REPO" show "$TO_SHA:$path" > "$STAGE/dts-stack/$path"
  chmod "$perm" "$STAGE/dts-stack/$path"
done

# base.sha256：起点版本中被覆盖或删除的文件，现场 plan 用它判断文件是否被改过。
: > "$STAGE/base.sha256"
for path in "${ADDED[@]}" "${REMOVED[@]}"; do
  [[ -n "$path" ]] || continue
  if git -C "$REPO" cat-file -e "$FROM_SHA:$path" 2>/dev/null; then
    printf '%s  %s\n' "$(git -C "$REPO" show "$FROM_SHA:$path" | sha256sum | cut -d' ' -f1)" "$path" >> "$STAGE/base.sha256"
  fi
done
[[ -s "$STAGE/base.sha256" ]] || rm -f "$STAGE/base.sha256"
if [[ ${#REMOVED[@]} -gt 0 && -n "${REMOVED[0]}" ]]; then
  printf '%s\n' "${REMOVED[@]}" > "$STAGE/remove.list"
fi

if [[ ${#IMAGE_TARS[@]} -gt 0 ]]; then
  mkdir -p "$STAGE/images"
  for tar in "${IMAGE_TARS[@]}"; do
    [[ -f "$tar" && "$tar" == *.tar ]] || die "镜像归档不存在或不是 .tar：$tar"
    tar -tf "$tar" manifest.json >/dev/null 2>&1 || die "不是 docker save 生成的镜像归档：$tar"
    cp -- "$tar" "$STAGE/images/"
  done
fi
if [[ -n "$ENV_ADD" ]]; then
  [[ -f "$ENV_ADD" ]] || die "找不到 $ENV_ADD"
  grep -vE '^[[:space:]]*(#|$)' "$ENV_ADD" | grep -vqE '^[A-Za-z_][A-Za-z0-9_]*=' && die "env.add 每行应为 KEY=VALUE：$ENV_ADD"
  cp -- "$ENV_ADD" "$STAGE/env.add"
fi
for step in "${STEP_FILES[@]}"; do
  [[ -f "$step" && "${step##*/}" =~ ^[0-9]{2}-[A-Za-z0-9._-]+\.sh$ ]] || die "步骤脚本应命名为 NN-说明.sh：$step"
  mkdir -p "$STAGE/steps"
  install -m 755 -- "$step" "$STAGE/steps/${step##*/}"
done
# Crossing the project-entry retirement requires a database rollback snapshot.
legacy_step=opmanager/patch/steps/30-mdm-legacy-rollback.sh
for migration in \
  source/dts-mdm/src/main/resources/config/liquibase/changelog/0008_mdm_object_domain_required.sql \
  source/dts-admin/src/main/resources/config/liquibase/changelog/20261207_02_retire_project_archive_audit.xml; do
  if git -C "$REPO" cat-file -e "$TO_SHA:$migration" 2>/dev/null &&
    ! git -C "$REPO" cat-file -e "$FROM_SHA:$migration" 2>/dev/null; then
    if git -C "$REPO" cat-file -e "$TO_SHA:$legacy_step" 2>/dev/null; then
      mkdir -p "$STAGE/steps"
      git -C "$REPO" show "$TO_SHA:$legacy_step" > "$STAGE/steps/${legacy_step##*/}"
      chmod 755 "$STAGE/steps/${legacy_step##*/}"
    fi
    break
  fi
done
for tool in "${TOOL_FILES[@]}"; do
  [[ -f "$tool" ]] || die "找不到 $tool"
  mkdir -p "$STAGE/tools"
  install -m 755 -- "$tool" "$STAGE/tools/${tool##*/}"
done
install -m 755 "$SCRIPT_DIR/upgrade.sh" "$STAGE/upgrade.sh"

file_count=0
[[ ! -d "$STAGE/dts-stack" ]] || file_count=$(find "$STAGE/dts-stack" -type f | wc -l)
step_count=0
[[ ! -d "$STAGE/steps" ]] || step_count=$(find "$STAGE/steps" -maxdepth 1 -type f | wc -l)
remove_count=$( [[ -f "$STAGE/remove.list" ]] && wc -l < "$STAGE/remove.list" || echo 0)
{
  echo "NAME=$NAME"
  echo "FROM=$FROM_SHA"
  echo "TO=$TO_SHA"
  echo "CREATED=$(date +%Y-%m-%dT%H:%M:%S%z)"
} > "$STAGE/patch.conf"

{
  echo "DTS 补丁 $NAME"
  echo "起点版本：$FROM_SHA"
  echo "目标版本：$TO_SHA"
  echo
  echo "内容："
  echo "  随包提供的镜像：${#IMAGE_TARS[@]} 个（现场可按需换成实际要升级的 tar）"
  [[ ${#IMAGE_TARS[@]} -eq 0 ]] || for tar in "${IMAGE_TARS[@]}"; do echo "    ${tar##*/}"; done
  echo "  覆盖或新增运行文件：$file_count 个；删除旧文件：$remove_count 个"
  [[ -z "$ENV_ADD" ]] || echo "  .env 新增键：$(grep -cE '^[A-Za-z_]' "$STAGE/env.add") 个"
  [[ "$step_count" -eq 0 ]] || echo "  专用处理：$(cd "$STAGE/steps" && ls | tr '\n' ' ')"
  [[ ${#TOOL_FILES[@]} -eq 0 ]] || echo "  手工工具（不自动执行）：$(cd "$STAGE/tools" && ls | tr '\n' ' ')"
  cat <<'EOF'

现场步骤（root，建议先把整个补丁目录拷到硬盘，在该目录执行）：
  0. 在 /data/dts-stack 执行 ./stop.sh 停止服务，按现场流程手工备份 PostgreSQL 数据
  1. 把实际要升级的 Docker 镜像 tar 放入 images/，每个镜像仓库放一个要升级的标签
  2. bash upgrade.sh plan       查看将要做的改动，现场不会被修改
  3. bash upgrade.sh apply      备份同名旧镜像和运行文件，安装补丁并启动全栈
  4. bash upgrade.sh check      检查是否生效，最后一行给出通过或不通过
  需要恢复时：bash upgrade.sh rollback

说明：
  - 部署目录默认 /data/dts-stack，备份在 /data/dtsbackup/stack/<日期>/patch-<补丁名>-<时间>/。
  - 镜像名和标签读取 tar 的内容，文件名可以自定。
  - 本次涉及的旧镜像导出到备份目录的 images/ 下。plan 会检查镜像 tar 是否完整，并列出导出旧镜像、加载新镜像所需和可用空间。
  - 服务等待就绪超时（整栈启动默认 30 分钟）时补丁内容已全部更新：先看日志，服务起来后执行 check，确认是补丁问题再 rollback。
  - 请把本目录和备份目录保留到回滚窗口结束。PostgreSQL 数据仍使用步骤 0 的备份。
  - plan 中标为“现场文件和起点版本不同”的文件，说明现场手工改过；apply 会先备份再覆盖，请确认改动已不再需要。
EOF
} > "$STAGE/README.txt"

# 镜像由现场放入 images/，所以只更新手工工具的补丁也可以生成。
[[ "$file_count" -gt 0 || "$remove_count" -gt 0 || ${#IMAGE_TARS[@]} -gt 0 || -n "$ENV_ADD" || "$step_count" -gt 0 || ${#TOOL_FILES[@]} -gt 0 ]] ||
  die "补丁没有任何内容"

mkdir -p "$OUTPUT"
mv "$STAGE" "$PKG"
tar -czf "$PKG.tar.gz" -C "$OUTPUT" "dts-patch-$NAME"
echo "[make-patch] 已生成 $PKG（运行文件 $file_count 个，删除 $remove_count 个，镜像 ${#IMAGE_TARS[@]} 个）"
echo "[make-patch] 压缩包 $PKG.tar.gz"
