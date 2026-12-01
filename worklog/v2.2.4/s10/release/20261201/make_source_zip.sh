#!/usr/bin/env bash
# 源代码变更包：范围内新增或修改、且终点仍存在的产品代码（worklog 之外）
# 和 worklog/v2.2.4/s10/datagovernance 下的模型包，取终点版本；附 CHANGES.txt。
# 用法：make_source_zip.sh <起点> <终点> <输出.zip>
set -euo pipefail
BASE=$1 HEAD_COMMIT=$2 OUT=$3
REPO="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)"
NAME=dts-source-20261126-20261201
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
g() { git -C "$REPO" "$@"; }
in_scope() { [[ "$1" != worklog/* || "$1" == worklog/v2.2.4/s10/datagovernance/* ]]; }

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
  echo "范围：2026-11-26 至 2026-12-01（$BASE .. $HEAD_COMMIT）"
  echo "起点：$(g log -1 --format='%H  %ci %s' "$BASE")"
  echo "终点：$(g log -1 --format='%H  %ci %s' "$HEAD_COMMIT")"
  echo "内容：范围内新增或修改、且终点仍存在的产品代码（worklog 之外的全部文件）和 worklog/v2.2.4/s10/datagovernance 下的模型包，取终点版本。"
  echo "不含：worklog 下的方案、计划和报告文档。已删除的文件只在下方清单列出（标记 D）。"
  echo "文件数：代码 $code，模型包 $pkg"
  echo
  echo "== 文件变更清单（A 新增 / M 修改 / D 删除），worklog 只列 datagovernance"
  printf '%s\n' "${STATUS[@]}"
} > "$WORK/$NAME/CHANGES.txt"
rm -f "$OUT"
(cd "$WORK" && zip -qr -X "$OUT" "$NAME")
echo "  $OUT  代码 $code  模型包 $pkg"
