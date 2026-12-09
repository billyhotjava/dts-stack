#!/usr/bin/env python3
"""Markdown → Word (.docx) 构建器（v2.2.5 规范版）。

排版硬性约束：
- 全文字体：微软雅黑（Microsoft YaHei）
- 正文字号：11 号（11pt = w:val="22"）
- 标题样式：全部标题（Heading1–Heading5 及封面/目录标题）均使用粗体 + 微软雅黑
- 页面尺寸：A4，页边距 2.54cm，正文宽度 9026 dxa
- 特性支持：封面元信息表、动态目录域（打开自动刷新）、页眉/动态页码、
  多级列表、引用提示框、代码块、自适应比例表头重复表格、行内粗体/斜体/代码/链接清洗。

用法：
  python3 build_docx.py \
      --src 正文.md --ref style-ref.docx --out dist/xxx-v2.2.5.docx \
      --title "数据管理平台需求规格说明书" --subtitle "v2.2.5" \
      --doc-code "DTS-SPEC-01" --date "2026-12-09"
"""
import argparse
import os
import re
import unicodedata
import zipfile

FONT_YAHEI = '<w:rFonts w:ascii="微软雅黑" w:hAnsi="微软雅黑" w:eastAsia="微软雅黑" w:cs="微软雅黑"/>'
FONT_CODE = '<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas" w:eastAsia="微软雅黑" w:cs="Consolas"/>'
BODY_WIDTH_DXA = 9026

# Clean XML-illegal control characters
_CTRL_RE = re.compile(r'[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]')

HEADING_STYLE_MAP = {
    1: ('Heading1', 36, '1B365D'),
    2: ('Heading2', 28, '1F4E79'),
    3: ('Heading3', 24, '2B547E'),
    4: ('Heading4', 22, '111827'),
    5: ('Heading5', 22, '374151'),
}


def esc(t: str) -> str:
    t = _CTRL_RE.sub('', t)
    return t.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')


def clean_markdown_links(text: str) -> str:
    """将 Markdown 链接 [label](url) 清洗为干净文本，避免原始方括号/路径泄露。"""
    # Images ![alt](url) -> [图示：alt]
    text = re.sub(r'!\[([^\]]*)\]\([^)]+\)', lambda m: f'【图示：{m.group(1) or "配图"}】', text)
    # Links [label](url) -> label
    text = re.sub(r'\[([^\]]+)\]\([^)]+\)', r'\1', text)
    return text


def display_width(text: str) -> int:
    """估算单元格显示宽度（中文宽字符计 2，ASCII 计 1）。"""
    clean = re.sub(r'\*\*|\*|`|\[|\]\([^)]*\)', '', text)
    w = 0
    for ch in clean:
        w += 2 if unicodedata.east_asian_width(ch) in ('F', 'W') else 1
    return max(w, 2)


def make_run(text: str, *, bold=False, italic=False, code=False, sz=22, color=None, shade=False) -> str:
    if not text:
        return ''
    rpr = [FONT_CODE if code else FONT_YAHEI]
    if bold:
        rpr.append('<w:b/><w:bCs/>')
    if italic:
        rpr.append('<w:i/><w:iCs/>')
    if color:
        rpr.append(f'<w:color w:val="{color}"/>')
    elif code:
        rpr.append('<w:color w:val="0F172A"/>')
    code_sz = max(sz - 2, 16) if code else sz
    rpr.append(f'<w:sz w:val="{code_sz}"/><w:szCs w:val="{code_sz}"/>')
    if shade and code:
        rpr.append('<w:shd w:val="clear" w:color="auto" w:fill="F1F5F9"/>')
    return f'<w:r><w:rPr>{"".join(rpr)}</w:rPr><w:t xml:space="preserve">{esc(text)}</w:t></w:r>'


# Inline token pattern: code span, bold (allowing single * inside), italic
_INLINE_TOKEN_RE = re.compile(
    r'(`[^`]+`|\*\*(?:(?!\*\*).)+\*\*|\*(?!\s)(?:(?!\*).)+(?<!\s)\*)'
)


def runs(text: str, *, bold_all=False, sz=22, color=None, code_shade=True) -> str:
    text = clean_markdown_links(text)
    out = []
    pos = 0
    for m in _INLINE_TOKEN_RE.finditer(text):
        if m.start() > pos:
            out.append(make_run(text[pos:m.start()], bold=bold_all, sz=sz, color=color))
        tok = m.group(0)
        if tok.startswith('`') and tok.endswith('`'):
            out.append(make_run(tok[1:-1], bold=bold_all, code=True, sz=sz, color=color, shade=code_shade))
        elif tok.startswith('**') and tok.endswith('**'):
            inner = tok[2:-2]
            # Handle inline code inside bold
            sub_parts = re.split(r'(`[^`]+`)', inner)
            for sp in sub_parts:
                if not sp:
                    continue
                if sp.startswith('`') and sp.endswith('`'):
                    out.append(make_run(sp[1:-1], bold=True, code=True, sz=sz, color=color, shade=code_shade))
                else:
                    out.append(make_run(sp, bold=True, sz=sz, color=color))
        elif tok.startswith('*') and tok.endswith('*'):
            out.append(make_run(tok[1:-1], bold=bold_all, italic=True, sz=sz, color=color))
        pos = m.end()
    if pos < len(text):
        out.append(make_run(text[pos:], bold=bold_all, sz=sz, color=color))
    return ''.join(out)


def heading_para(level: int, text: str, page_break=False) -> str:
    level = min(max(level, 1), 5)
    style, sz, color = HEADING_STYLE_MAP[level]
    ppr_parts = [f'<w:pStyle w:val="{style}"/>']
    if page_break:
        ppr_parts.append('<w:pageBreakBefore/>')
    ppr = f'<w:pPr>{"".join(ppr_parts)}</w:pPr>'
    return f'<w:p>{ppr}{runs(text, bold_all=True, sz=sz, color=color, code_shade=False)}</w:p>'


def body_para(text: str, keep_next=False) -> str:
    kn = '<w:keepNext/>' if keep_next else ''
    return (
        f'<w:p><w:pPr><w:pStyle w:val="Normal"/>{kn}</w:pPr>'
        f'{runs(text, sz=22)}</w:p>'
    )


CELL_BORDER = (
    '<w:tcBorders>'
    '<w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>'
    '<w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>'
    '<w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>'
    '<w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>'
    '</w:tcBorders>'
)
CELL_MAR = (
    '<w:tcMar>'
    '<w:top w:w="70" w:type="dxa"/><w:left w:w="100" w:type="dxa"/>'
    '<w:bottom w:w="70" w:type="dxa"/><w:right w:w="100" w:type="dxa"/>'
    '</w:tcMar>'
)


def compute_col_widths(rows):
    ncols = max(len(r) for r in rows)
    scores = [4.0] * ncols
    for ri, r in enumerate(rows[:30]):
        for ci in range(ncols):
            txt = r[ci] if ci < len(r) else ''
            w = display_width(txt)
            # Header weight + clamped content length
            val = min(max(w, 4), 48)
            if ri == 0:
                scores[ci] = max(scores[ci], val * 1.15)
            else:
                scores[ci] = max(scores[ci], val * 0.85)
    # Prevent extreme imbalance
    min_share = max(0.08, 0.45 / ncols)
    total = sum(scores)
    ratios = [max(s / total, min_share) for s in scores]
    rsum = sum(ratios)
    widths = [int(round(BODY_WIDTH_DXA * (x / rsum))) for x in ratios]
    widths[-1] += BODY_WIDTH_DXA - sum(widths)
    return widths


def build_table(rows) -> str:
    if not rows:
        return ''
    ncols = max(len(r) for r in rows)
    norm_rows = [r + [''] * (ncols - len(r)) for r in rows]
    has_header = any(c.strip() for c in norm_rows[0])
    if not has_header:
        norm_rows = norm_rows[1:]
    if not norm_rows:
        return ''

    col_widths = compute_col_widths(norm_rows)
    cell_sz = 19 if ncols >= 6 else (20 if ncols >= 4 else 21)
    tbl_grid = '<w:tblGrid>' + ''.join(f'<w:gridCol w:w="{w}"/>' for w in col_widths) + '</w:tblGrid>'

    trs = []
    for ri, r in enumerate(norm_rows):
        is_hdr = has_header and ri == 0
        tr_pr_items = ['<w:cantSplit/>']
        if is_hdr:
            tr_pr_items.append('<w:tblHeader/>')
        tr_pr = f'<w:trPr>{"".join(tr_pr_items)}</w:trPr>'
        fill = 'E8EEF5' if is_hdr else ('F8FAFC' if ri % 2 == 0 else None)
        shd = f'<w:shd w:val="clear" w:color="auto" w:fill="{fill}"/>' if fill else ''
        tcs = []
        for ci, cell_txt in enumerate(r):
            # Support <br> line breaks inside markdown table cells
            cell_lines = re.split(r'<br\s*/?>', cell_txt, flags=re.I)
            ps = []
            for cl in cell_lines:
                ps.append(
                    '<w:p><w:pPr><w:spacing w:before="20" w:after="20" w:line="250" w:lineRule="auto"/></w:pPr>'
                    f'{runs(cl.strip(), bold_all=is_hdr, sz=cell_sz, color=("1B365D" if is_hdr else "1F2937"))}</w:p>'
                )
            tc_w = col_widths[ci]
            tcs.append(
                f'<w:tc><w:tcPr><w:tcW w:w="{tc_w}" w:type="dxa"/><w:vAlign w:val="center"/>'
                f'{CELL_BORDER}{shd}{CELL_MAR}</w:tcPr>{"".join(ps)}</w:tc>'
            )
        trs.append(f'<w:tr>{tr_pr}{"".join(tcs)}</w:tr>')

    return (
        '<w:tbl><w:tblPr>'
        f'<w:tblW w:w="{BODY_WIDTH_DXA}" w:type="dxa"/>'
        '<w:tblLayout w:type="fixed"/>'
        '<w:tblLook w:val="04A0" w:firstRow="1" w:lastRow="0" w:firstColumn="0" '
        'w:lastColumn="0" w:noHBand="0" w:noVBand="1"/>'
        '</w:tblPr>'
        + tbl_grid
        + ''.join(trs)
        + '</w:tbl>'
        '<w:p><w:pPr><w:spacing w:before="0" w:after="80"/></w:pPr></w:p>'
    )


def build_codeblock(lines) -> str:
    shd = '<w:shd w:val="clear" w:color="auto" w:fill="F8FAFC"/>'
    out = []
    total = len(lines)
    if total == 0:
        lines = [' ']
        total = 1
    for idx, ln in enumerate(lines):
        bdr_top = '<w:top w:val="single" w:sz="4" w:space="4" w:color="CBD5E1"/>' if idx == 0 else ''
        bdr_bot = '<w:bottom w:val="single" w:sz="4" w:space="4" w:color="CBD5E1"/>' if idx == total - 1 else ''
        bd = (
            '<w:pBdr>'
            f'{bdr_top}'
            '<w:left w:val="single" w:sz="12" w:space="8" w:color="64748B"/>'
            f'{bdr_bot}'
            '<w:right w:val="single" w:sz="4" w:space="6" w:color="CBD5E1"/>'
            '</w:pBdr>'
        )
        sp_before = 80 if idx == 0 else 0
        sp_after = 100 if idx == total - 1 else 0
        r = (
            f'<w:r><w:rPr>{FONT_CODE}<w:color w:val="0F172A"/>'
            '<w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>'
            f'<w:t xml:space="preserve">{esc(ln) if ln else " "}</w:t></w:r>'
        )
        out.append(
            f'<w:p><w:pPr>{bd}{shd}<w:spacing w:before="{sp_before}" w:after="{sp_after}" '
            'w:line="240" w:lineRule="auto"/>'
            f'<w:ind w:left="160" w:right="120"/></w:pPr>{r}</w:p>'
        )
    return ''.join(out)


def build_blockquote(bq_lines) -> str:
    shd = '<w:shd w:val="clear" w:color="auto" w:fill="F1F5F9"/>'
    out = []
    total = len(bq_lines)
    for idx, text in enumerate(bq_lines):
        bd = '<w:pBdr><w:left w:val="single" w:sz="18" w:space="8" w:color="2B547E"/></w:pBdr>'
        sp_before = 100 if idx == 0 else 20
        sp_after = 100 if idx == total - 1 else 20
        out.append(
            f'<w:p><w:pPr>{bd}{shd}<w:ind w:left="200" w:right="120"/>'
            f'<w:spacing w:before="{sp_before}" w:after="{sp_after}" w:line="290" w:lineRule="auto"/>'
            f'</w:pPr>{runs(text, sz=22, color="334155")}</w:p>'
        )
    return ''.join(out)


def build_list_item(text: str, indent_level=0, marker='•') -> str:
    left = 420 + indent_level * 320
    hanging = 220 if len(marker) <= 2 else 280
    mark_run = make_run(f'{marker} ', bold=bool(marker != '•' and marker != '◦'), sz=22, color='1F4E79')
    return (
        f'<w:p><w:pPr><w:pStyle w:val="Normal"/>'
        f'<w:ind w:left="{left}" w:hanging="{hanging}"/>'
        f'<w:spacing w:before="30" w:after="50" w:line="290" w:lineRule="auto"/></w:pPr>'
        f'{mark_run}{runs(text, sz=22)}</w:p>'
    )


def centered_para(text: str, sz: int, bold=False, color='1F2937', before=0, after=0) -> str:
    return (
        f'<w:p><w:pPr><w:jc w:val="center"/>'
        f'<w:spacing w:before="{before}" w:after="{after}" w:line="280" w:lineRule="auto"/></w:pPr>'
        f'{make_run(text, bold=bold, sz=sz, color=color)}</w:p>'
    )


def build_cover(title: str, subtitle: str, doc_code: str, date: str, org: str, baseline: str) -> str:
    parts = [
        # Top decorative navy accent line
        '<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="24" w:space="6" w:color="1B365D"/></w:pBdr>'
        '<w:spacing w:before="0" w:after="600"/></w:pPr>'
        + make_run('DTS 数据管理平台交付文档套件', bold=True, sz=22, color='1F4E79')
        + '</w:p>',
        '<w:p><w:pPr><w:spacing w:before="600" w:after="200"/></w:pPr></w:p>',
        centered_para(title, 52, bold=True, color='1B365D', before=200, after=220),
    ]
    if subtitle:
        parts.append(centered_para(f'版本：{subtitle}', 30, bold=True, color='2B547E', before=40, after=120))
    parts.append(
        '<w:p><w:pPr><w:jc w:val="center"/><w:spacing w:before="80" w:after="900"/></w:pPr>'
        + make_run('━━━━━━━━━━━━━━━━━━━━━━', bold=False, sz=22, color='94A3B8')
        + '</w:p>'
    )

    meta_rows = [
        ['文档属性', '内容说明'],
        ['文档编号', doc_code or 'DTS-SPEC-v2.2.5'],
        ['适用系统', 'DTS 数据管理平台（Data Management Platform）'],
        ['文档版本', subtitle or 'v2.2.5'],
        ['源码基线', baseline or 'v2.2.5 分支'],
        ['编制单位', org or 'DTS 项目研发与交付团队'],
        ['编制日期', date or '2026-12-09'],
        ['文档状态', '阶段 1 正式文档定稿（待阶段 2–4 现场签收补充实测归档）'],
    ]
    # Narrow centered metadata table
    col_w = [2400, 5600]
    grid = f'<w:tblGrid><w:gridCol w:w="{col_w[0]}"/><w:gridCol w:w="{col_w[1]}"/></w:tblGrid>'
    trs = []
    for ri, r in enumerate(meta_rows):
        is_hdr = ri == 0
        fill = '1B365D' if is_hdr else ('F8FAFC' if ri % 2 == 1 else 'FFFFFF')
        shd = f'<w:shd w:val="clear" w:color="auto" w:fill="{fill}"/>'
        tcs = []
        for ci, val in enumerate(r):
            txt_color = 'FFFFFF' if is_hdr else ('1B365D' if ci == 0 else '1F2937')
            tcs.append(
                f'<w:tc><w:tcPr><w:tcW w:w="{col_w[ci]}" w:type="dxa"/><w:vAlign w:val="center"/>'
                f'{CELL_BORDER}{shd}{CELL_MAR}</w:tcPr>'
                '<w:p><w:pPr><w:spacing w:before="40" w:after="40"/></w:pPr>'
                f'{make_run(val, bold=(is_hdr or ci == 0), sz=21, color=txt_color)}</w:p></w:tc>'
            )
        trs.append(f'<w:tr><w:trPr><w:cantSplit/></w:trPr>{"".join(tcs)}</w:tr>')
    parts.append(
        '<w:tbl><w:tblPr><w:tblW w:w="8000" w:type="dxa"/><w:jc w:val="center"/>'
        '<w:tblLayout w:type="fixed"/></w:tblPr>' + grid + ''.join(trs) + '</w:tbl>'
    )
    return ''.join(parts)


TOC_BLOCK = (
    '<w:p><w:pPr><w:pageBreakBefore/><w:jc w:val="center"/>'
    '<w:spacing w:before="200" w:after="280"/></w:pPr>'
    + make_run('目  录', bold=True, sz=34, color='1B365D')
    + '</w:p>'
    '<w:p><w:pPr><w:spacing w:before="40" w:after="120"/></w:pPr>'
    '<w:r><w:fldChar w:fldCharType="begin" w:dirty="true"/></w:r>'
    '<w:r><w:instrText xml:space="preserve"> TOC \\o "1-3" \\h \\z \\u </w:instrText></w:r>'
    '<w:r><w:fldChar w:fldCharType="separate"/></w:r>'
    + make_run('（在 Word / WPS 中打开文档后将自动提示更新目录；如未自动刷新，请右键目录选择“更新域”或按 F9）', sz=20, color='6B7280')
    + '<w:r><w:fldChar w:fldCharType="end"/></w:r></w:p>'
)


def split_table_row(line: str):
    """Split a Markdown table row, respecting escaped pipes \\|."""
    s = line.strip()
    if s.startswith('|'):
        s = s[1:]
    if s.endswith('|') and not s.endswith('\\|'):
        s = s[:-1]
    cells = re.split(r'(?<!\\)\|', s)
    return [c.replace('\\|', '|').strip() for c in cells]


def md_to_body(lines):
    body = []
    i = 0
    n = len(lines)
    while i < n:
        ln = lines[i]
        stripped = ln.strip()

        # Fenced code block
        if stripped.startswith('```'):
            block = []
            i += 1
            while i < n and not lines[i].strip().startswith('```'):
                block.append(lines[i])
                i += 1
            body.append(build_codeblock(block))
            i += 1
            continue

        # Markdown table
        if (
            stripped.startswith('|')
            and i + 1 < n
            and re.match(r'^\|[\s\-:|]+\|?\s*$', lines[i + 1].strip())
        ):
            rows = [split_table_row(ln)]
            i += 2
            while i < n and lines[i].strip().startswith('|'):
                rows.append(split_table_row(lines[i]))
                i += 1
            body.append(build_table(rows))
            continue

        # Headings (# .. #####)
        hm = re.match(r'^(#{1,5})\s+(.*)$', stripped)
        if hm:
            lvl = len(hm.group(1))
            htxt = hm.group(2).strip()
            body.append(heading_para(lvl, htxt, page_break=(lvl == 1)))
            i += 1
            continue

        # Multi-line blockquote grouped together
        if stripped.startswith('>'):
            bq_lines = []
            while i < n and lines[i].strip().startswith('>'):
                txt = re.sub(r'^>\s?', '', lines[i].strip())
                if txt:
                    bq_lines.append(txt)
                i += 1
            if bq_lines:
                body.append(build_blockquote(bq_lines))
            continue

        # Unordered list item (- or *, supports nesting via leading spaces)
        um = re.match(r'^(\s*)([-*+])\s+(.*)$', ln)
        if um and not re.match(r'^[-*_]{3,}\s*$', stripped):
            spaces = len(um.group(1).replace('\t', '  '))
            lvl = min(spaces // 2, 2)
            marker = '•' if lvl == 0 else ('◦' if lvl == 1 else '▪')
            body.append(build_list_item(um.group(3).strip(), indent_level=lvl, marker=marker))
            i += 1
            continue

        # Ordered list item (1. / 2) )
        om = re.match(r'^(\s*)(\d+[.)])\s+(.*)$', ln)
        if om:
            spaces = len(om.group(1).replace('\t', '  '))
            lvl = min(spaces // 2, 2)
            body.append(build_list_item(om.group(3).strip(), indent_level=lvl, marker=om.group(2)))
            i += 1
            continue

        # Horizontal rule or blank line
        if not stripped or re.match(r'^[-*_]{3,}\s*$', stripped):
            i += 1
            continue

        # Normal paragraph (keep with next if it's a short bold caption preceding a table/codeblock)
        next_nonempty = ''
        k = i + 1
        while k < n and not lines[k].strip():
            k += 1
        if k < n:
            next_nonempty = lines[k].strip()
        is_caption = (
            len(stripped) <= 90
            and (next_nonempty.startswith('|') or next_nonempty.startswith('```'))
            and (stripped.startswith('**') or stripped.endswith('：') or stripped.endswith(':'))
        )
        body.append(body_para(stripped, keep_next=is_caption))
        i += 1

    return body


def main():
    ap = argparse.ArgumentParser(description='Markdown → Word (.docx) 微软雅黑 11pt 粗体标题构建器')
    ap.add_argument('--src', required=True, help='源 Markdown 文件路径')
    ap.add_argument('--ref', required=True, help='样式模板 style-ref.docx 路径')
    ap.add_argument('--out', required=True, help='输出 .docx 路径')
    ap.add_argument('--title', default='', help='文档正式标题')
    ap.add_argument('--subtitle', default='v2.2.5', help='版本号/副标题')
    ap.add_argument('--doc-code', default='', help='文档编号')
    ap.add_argument('--date', default='2026-12-09', help='编制日期')
    ap.add_argument('--org', default='DTS 数据管理平台研发与交付团队', help='编制单位')
    ap.add_argument('--baseline', default='v2.2.5（Sprint 113 协议补齐与核心能力收口）', help='源码/版本基线说明')
    ap.add_argument('--no-cover', action='store_true')
    ap.add_argument('--no-toc', action='store_true')
    args = ap.parse_args()

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.src, encoding='utf-8') as fh:
        lines = fh.read().splitlines()

    parts = []
    if not args.no_cover and args.title:
        parts.append(build_cover(args.title, args.subtitle, args.doc_code, args.date, args.org, args.baseline))
    if not args.no_toc:
        parts.append(TOC_BLOCK)
    parts.extend(md_to_body(lines))

    with zipfile.ZipFile(args.ref, 'r') as refz:
        refdoc = refz.read('word/document.xml').decode('utf-8')
        header_xml = refz.read('word/header1.xml').decode('utf-8')
        settings = refz.read('word/settings.xml').decode('utf-8')

    root_open = refdoc[:refdoc.index('<w:body>') + len('<w:body>')]
    sectpr = re.search(r'<w:sectPr.*?</w:sectPr>', refdoc, re.S).group(0)
    newdoc = root_open + ''.join(parts) + sectpr + '</w:body></w:document>'

    header_right = f'{args.title}（{args.subtitle}）' if args.title else args.subtitle
    header_xml = header_xml.replace('__HEADER_RIGHT__', esc(header_right))

    if 'updateFields' not in settings:
        settings = re.sub(r'(<w:settings[^>]*>)', r'\1<w:updateFields w:val="true"/>', settings, 1)

    with zipfile.ZipFile(args.ref, 'r') as zin, \
            zipfile.ZipFile(args.out, 'w', zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            if item.filename == 'word/document.xml':
                zout.writestr(item, newdoc.encode('utf-8'))
            elif item.filename == 'word/header1.xml':
                zout.writestr(item, header_xml.encode('utf-8'))
            elif item.filename == 'word/settings.xml':
                zout.writestr(item, settings.encode('utf-8'))
            else:
                zout.writestr(item, zin.read(item.filename))

    print(
        f'OK: {args.out} | 段落 {newdoc.count("<w:p>")} | 表格 {newdoc.count("<w:tbl>")} '
        f'| 大小 {os.path.getsize(args.out):,} bytes'
    )


if __name__ == '__main__':
    main()
