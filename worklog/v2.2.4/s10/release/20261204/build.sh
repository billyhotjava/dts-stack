#!/usr/bin/env bash
# 生成 1204 Word 文档与源代码变更包。
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(git -C "$HERE" rev-parse --show-toplevel)"
TPL="$REPO/worklog/v2.2.3/spec/_template"
BASE=9f627d97bd4ee5ccc1380d59cd866ec3ccc5737c
HEAD_COMMIT=edc853290859a4e633d9adf643ddf254578185bc
DATE=2026-12-04
SUB="v2.2.4 · 2026-12-01 至 2026-12-04 变更"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cd "$REPO"

python3 "$HERE/gen_source_md.py" "$BASE" "$HEAD_COMMIT" "$HERE/md/04-源代码说明-提交清单.md"
{
  cat "$HERE/md/04-源代码说明-概要.md"
  printf '\n'
  cat "$HERE/md/04-源代码说明-提交清单.md"
} > "$HERE/md/04-源代码说明.md"

build_doc() {
  local title="$2"
  python3 "$TPL/build_docx.py" --src "$HERE/md/$1.md" --ref "$TPL/style-ref.docx" \
    --out "$WORK/$title.docx" --title "$title" --subtitle "$SUB" --date "$DATE" --org "DTS 项目组"
}
build_doc 01-升级操作手册 "DTS数据管理平台升级操作手册"
build_doc 02-测试报告 "DTS数据管理平台测试报告"
build_doc 03-试用报告 "DTS数据管理平台试用报告"
build_doc 04-源代码说明 "DTS数据管理平台源代码说明"

# 保持历史模板封面、目录和表格结构，同时统一文字和行距。
python3 - "$WORK" "$HERE" <<'PY'
from pathlib import Path
import re
from shutil import move
import sys
from xml.dom import minidom
from zipfile import ZipFile

WORD_NS = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main'
FONT = '微软雅黑'
CONTENT_PART = re.compile(r'word/(?:document|styles|numbering|header\d*|footer\d*|footnotes|endnotes)\.xml')
AFTER_SPACING = {
    'ind', 'contextualSpacing', 'mirrorIndents', 'suppressOverlap', 'jc',
    'textDirection', 'textAlignment', 'textboxTightWrap', 'outlineLvl',
    'divId', 'cnfStyle', 'rPr', 'sectPr', 'pPrChange',
}


def direct_child(element, name):
    return next((child for child in element.childNodes
                 if child.namespaceURI == WORD_NS and child.localName == name), None)


def add_child(element, name, before=None):
    child = element.ownerDocument.createElementNS(WORD_NS, f'w:{name}')
    element.insertBefore(child, before)
    return child


def edit_part(data):
    document = minidom.parseString(data)
    for run in document.getElementsByTagNameNS(WORD_NS, 'r'):
        properties = direct_child(run, 'rPr')
        if properties is None:
            properties = add_child(run, 'rPr', run.firstChild)
        if direct_child(properties, 'rFonts') is None:
            style = direct_child(properties, 'rStyle')
            before = style.nextSibling if style else properties.firstChild
            add_child(properties, 'rFonts', before)
    for font in document.getElementsByTagNameNS(WORD_NS, 'rFonts'):
        for attribute in list(font.attributes.values()):
            if attribute.localName.lower().endswith('theme'):
                font.removeAttributeNode(attribute)
        for key in ('ascii', 'hAnsi', 'eastAsia', 'cs'):
            font.setAttributeNS(WORD_NS, f'w:{key}', FONT)

    for paragraph in document.getElementsByTagNameNS(WORD_NS, 'p'):
        if direct_child(paragraph, 'pPr') is None:
            add_child(paragraph, 'pPr', paragraph.firstChild)
    for properties in document.getElementsByTagNameNS(WORD_NS, 'pPr'):
        spacing = direct_child(properties, 'spacing')
        if spacing is None:
            before = next((node for node in properties.childNodes
                           if node.namespaceURI == WORD_NS and node.localName in AFTER_SPACING), None)
            spacing = add_child(properties, 'spacing', before)
        spacing.setAttributeNS(WORD_NS, 'w:line', '360')
        spacing.setAttributeNS(WORD_NS, 'w:lineRule', 'auto')

    for table in document.getElementsByTagNameNS(WORD_NS, 'tbl'):
        rows = [row for row in table.childNodes if row.namespaceURI == WORD_NS and row.localName == 'tr']
        for index, row in enumerate(rows):
            properties = direct_child(row, 'trPr')
            if properties is None:
                properties = add_child(row, 'trPr', direct_child(row, 'tc'))
            if direct_child(properties, 'cantSplit') is None:
                add_child(properties, 'cantSplit')
            if index == 0 and direct_child(properties, 'tblHeader') is None:
                add_child(properties, 'tblHeader')
    return document.toxml(encoding='utf-8')


def edit_metadata(data, title):
    document = minidom.parseString(data)
    fields = {
        'dc:title': title,
        'dc:subject': 'DTS v2.2.4 · 20261204',
        'dc:creator': 'DTS 项目组',
        'cp:lastModifiedBy': 'DTS 项目组',
        'cp:revision': '1',
        'dcterms:created': '2026-12-03T16:00:00Z',
        'dcterms:modified': '2026-12-03T16:00:00Z',
    }
    for key, value in fields.items():
        field = document.getElementsByTagName(key)[0]
        for child in list(field.childNodes):
            field.removeChild(child)
        field.appendChild(document.createTextNode(value))
    return document.toxml(encoding='utf-8')


working_dir, output_dir = map(Path, sys.argv[1:])
for draft in sorted(working_dir.glob('*.docx')):
    formatted = working_dir / f'{draft.stem}-20261204.docx'
    with ZipFile(draft) as source, ZipFile(formatted, 'w') as output:
        for part in source.infolist():
            data = source.read(part.filename)
            if CONTENT_PART.fullmatch(part.filename):
                data = edit_part(data)
            elif part.filename == 'docProps/core.xml':
                data = edit_metadata(data, draft.stem)
            output.writestr(part, data)
    move(formatted, output_dir / formatted.name)
PY

bash "$HERE/make_source_zip.sh" "$BASE" "$HEAD_COMMIT" "$HERE/DTS数据管理平台源代码-20261204.zip"
