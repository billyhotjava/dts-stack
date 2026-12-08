#!/usr/bin/env bash
# 从两个已提交版本生成源码增量包，附文件清单和业务模型文件。
# 用法：make_source_zip.sh <起点> <终点> <输出.zip>
set -euo pipefail
BASE=$1 HEAD_COMMIT=$2 OUT=$3
REPO="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)"
NAME=dts-source-20261204-20261208
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
g() { git -C "$REPO" "$@"; }
describe_commit() {
  TZ=Asia/Shanghai g log -1 --date=format-local:'%Y-%m-%d %H:%M:%S' --format='%H  %cd  %s' "$1"
}
in_scope() {
  case "$1" in
    worklog/v2.2.4/s10/datagovernance/*|worklog/v2.2.4/s10/req/erp/model/*|worklog/v2.2.4/s10/req/om/*) return 0 ;;
    worklog/*) return 1 ;;
    *) return 0 ;;
  esac
}

# 用 -z 读取，避免中文路径被 git 转义
STATUS=() KEEP=()
while IFS= read -r -d '' st && IFS= read -r -d '' path; do
  in_scope "$path" || continue
  STATUS+=("$st"$'\t'"$path")
  [[ "$st" == D ]] || KEEP+=("$path")
done < <(g diff --name-status --no-renames -z "$BASE" "$HEAD_COMMIT")
code=0 pkg=0
for path in "${KEEP[@]}"; do
  if [[ "$path" == worklog/* ]]; then pkg=$((pkg + 1)); else code=$((code + 1)); fi
done

mkdir -p "$WORK/$NAME"
g archive --format=tar "$HEAD_COMMIT" -- "${KEEP[@]/#/:(literal)}" | tar -x -C "$WORK/$NAME"
{
  echo "DTS 数据管理平台 v2.2.4 源代码变更包"
  echo "范围：2026-12-04 至 2026-12-07（$BASE .. $HEAD_COMMIT，北京时间）"
  echo "起点：$(describe_commit "$BASE")"
  echo "终点：$(describe_commit "$HEAD_COMMIT")"
  echo "内容取自终点提交，包括 worklog 之外的源码变更，以及数仓治理、ERP 模型和运维工单目录中的相关源文件、模型包、大屏定义与校验记录。"
  echo "已删除文件仅在下方清单登记（标记 D）。"
  echo "文件数：源码 $code，业务内容 $pkg"
  echo
  echo "== 文件变更清单（A 新增 / M 修改 / D 删除）"
  printf '%s\n' "${STATUS[@]}"
} > "$WORK/$NAME/CHANGES.txt"
commit_time=$(g log -1 --format=%ct "$HEAD_COMMIT")
find "$WORK/$NAME" -exec touch -h -d "@$commit_time" {} +
rm -f "$OUT"
(cd "$WORK" && find "$NAME" -print | LC_ALL=C sort | TZ=UTC zip -q -X "$OUT" -@)
echo "  $OUT  源码 $code  业务内容 $pkg"
