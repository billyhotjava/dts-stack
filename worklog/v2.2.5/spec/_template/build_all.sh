#!/usr/bin/env bash
# 一键重建 spec/ 下全部或指定交付文档 Word (.docx)（统一产品版本 1.0.0）
# 用法：
#   bash worklog/v2.2.5/spec/_template/build_all.sh          # 构建全部 8 份
#   bash worklog/v2.2.5/spec/_template/build_all.sh 01 05    # 构建指定编号
set -euo pipefail

SPEC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TPL="$SPEC_DIR/_template"
REF="$TPL/style-ref.docx"
VERSION="1.0.0"
DATE="${DOC_DATE:-2026-12-09}"
ORG="${DOC_ORG:-DTS 项目团队}"
STATUS="${DOC_STATUS:-正式发布}"

python3 "$TPL/make_style_ref.py"

# 编号|文档编号|目录名|文档正式名称
DOCS=(
  "01|DTS-SPEC-01-SRS|01-需求规格说明书|数据管理平台需求规格说明书"
  "02|DTS-SPEC-02-DES|02-设计方案|数据管理平台设计方案"
  "03|DTS-SPEC-03-TST|03-测试报告|数据管理平台测试报告"
  "04|DTS-SPEC-04-INT|04-集成接口说明|集成接口说明"
  "05|DTS-SPEC-05-DEP|05-安装部署手册|数据管理平台安装部署手册"
  "06|DTS-SPEC-06-USR|06-用户使用手册|数据管理平台用户使用手册"
  "07|DTS-SPEC-07-OPS|07-三员操作及系统维护手册|数据管理平台三员操作及系统维护手册"
  "08|DTS-SPEC-08-TRN|08-培训计划和培训材料|培训计划和培训材料"
)

WANT=("$@")
want() {
  [ ${#WANT[@]} -eq 0 ] && return 0
  for w in "${WANT[@]}"; do [ "$w" = "$1" ] && return 0; done
  return 1
}

BUILT=()
SRCS=()
for entry in "${DOCS[@]}"; do
  IFS='|' read -r no code dir name <<<"$entry"
  want "$no" || continue
  d="$SPEC_DIR/$dir"
  if [ ! -f "$d/正文.md" ]; then
    echo "[SKIP] $d/正文.md 尚不存在"
    continue
  fi
  mkdir -p "$d/dist"
  out="$d/dist/${name}-${VERSION}.docx"
  echo "[$no] 生成 $name"
  python3 "$TPL/build_docx.py" \
    --src "$d/正文.md" --ref "$REF" --out "$out" \
    --title "$name" --subtitle "$VERSION" --doc-code "$code" \
    --date "$DATE" --org "$ORG" --status "$STATUS"
  BUILT+=("$out")
  SRCS+=("$d/正文.md" "$d/outline.md")
done

if [ ${#SRCS[@]} -gt 0 ]; then
  echo
  echo "执行文档洁净度审查（去 AI 化与去历史版本/开发痕迹）..."
  python3 "$TPL/audit_cleanliness.py" "${SRCS[@]}"
fi

if [ ${#BUILT[@]} -gt 0 ]; then
  echo
  echo "执行 Word 格式与排版校验..."
  python3 "$TPL/verify_docx.py" "${BUILT[@]}"
fi
