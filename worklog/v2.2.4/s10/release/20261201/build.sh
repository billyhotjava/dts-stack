#!/usr/bin/env bash
# 由 md/ 下的正文生成本目录的四份 Word 文档和源代码变更包。
# 复用 worklog/v2.2.3/spec/_template 的 build_docx.py 与样式模板（只读引用）。
# 用法：bash worklog/v2.2.4/s10/release/20261201/build.sh
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(git -C "$HERE" rev-parse --show-toplevel)"
TPL="$REPO/worklog/v2.2.3/spec/_template"
BASE=783bf38a9
HEAD_COMMIT=9f627d97b
SUB="v2.2.4 · 2026-11-26 至 2026-12-01 变更"
DATE=2026-12-01
ORG="DTS 项目组"
cd "$REPO"   # gen_source_md.py 的 git 路径按仓库根目录解析

python3 "$HERE/gen_source_md.py" "$BASE" "$HEAD_COMMIT" "$HERE/md/04-源代码说明-提交清单.md"
cat "$HERE/md/04-源代码说明-概要.md" <(echo) "$HERE/md/04-源代码说明-提交清单.md" > "$HERE/md/04-源代码说明.md"

build() {
  python3 "$TPL/build_docx.py" --src "$HERE/md/$1.md" --ref "$TPL/style-ref.docx" \
    --out "$HERE/$2-20261201.docx" --title "$2" --subtitle "$SUB" --date "$DATE" --org "$ORG"
}
build 01-升级操作手册 "DTS数据管理平台升级操作手册"
build 02-测试报告 "DTS数据管理平台测试报告"
build 03-试用报告 "DTS数据管理平台试用报告"
build 04-源代码说明 "DTS数据管理平台源代码说明"

bash "$HERE/make_source_zip.sh" "$BASE" "$HEAD_COMMIT" "$HERE/DTS数据管理平台源代码-20261201.zip"
