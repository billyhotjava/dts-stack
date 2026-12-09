#!/usr/bin/env python3
"""校验生成的 .docx 文件：
1. ZIP 结构与核心 XML 合法性
2. 字体是否为 微软雅黑（docDefaults、Normal、Heading1-4、theme1、fontTable）
3. 正文字号是否为 11 号（w:val="22"）
4. 所有标题样式（Heading1-4）及文档中标题段落均为粗体（<w:b/>）
5. 内容体量（总字符数、段落数、一级/二级标题数、表格数）及残留原始 Markdown 语法检测
"""
import os
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

W = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'


def check_docx(path: str) -> bool:
    ok = True
    errors = []
    warnings = []
    if not os.path.isfile(path):
        print(f'[FAIL] 不存在: {path}')
        return False

    with zipfile.ZipFile(path, 'r') as z:
        bad = z.testzip()
        if bad:
            errors.append(f'ZIP 损坏成员: {bad}')

        # Parse all XML files
        for name in z.namelist():
            if name.endswith('.xml') or name.endswith('.rels'):
                try:
                    ET.fromstring(z.read(name))
                except Exception as e:
                    errors.append(f'XML 解析失败 {name}: {e}')

        styles_root = ET.fromstring(z.read('word/styles.xml'))
        doc_root = ET.fromstring(z.read('word/document.xml'))
        font_table = z.read('word/fontTable.xml').decode('utf-8')
        theme_xml = z.read('word/theme/theme1.xml').decode('utf-8')

        # 1. Check font = 微软雅黑 in docDefaults, Normal, fontTable, theme
        dd_rpr = styles_root.find(f'{W}docDefaults/{W}rPrDefault/{W}rPr')
        if dd_rpr is None:
            errors.append('缺少 docDefaults/rPrDefault/rPr')
        else:
            rf = dd_rpr.find(f'{W}rFonts')
            sz = dd_rpr.find(f'{W}sz')
            if rf is None or rf.attrib.get(f'{W}eastAsia') != '微软雅黑':
                errors.append(f'docDefaults 字体非微软雅黑: {rf.attrib if rf is not None else None}')
            if sz is None or sz.attrib.get(f'{W}val') != '22':
                errors.append(f'docDefaults 字号非 11 号(22): {sz.attrib if sz is not None else None}')

        if '微软雅黑' not in font_table:
            errors.append('fontTable.xml 未声明微软雅黑')
        if '微软雅黑' not in theme_xml:
            errors.append('theme1.xml 未设置微软雅黑')

        # 2. Check Normal & Heading1..4 styles
        style_map = {st.attrib.get(f'{W}styleId'): st for st in styles_root.findall(f'{W}style')}
        normal = style_map.get('Normal')
        if normal is None:
            errors.append('缺少 Normal 样式')
        else:
            rpr = normal.find(f'{W}rPr')
            rf = rpr.find(f'{W}rFonts') if rpr is not None else None
            sz = rpr.find(f'{W}sz') if rpr is not None else None
            if rf is None or rf.attrib.get(f'{W}eastAsia') != '微软雅黑':
                errors.append('Normal 样式字体非微软雅黑')
            if sz is None or sz.attrib.get(f'{W}val') != '22':
                errors.append('Normal 样式字号非 11 号(22)')

        for hid in ('Heading1', 'Heading2', 'Heading3', 'Heading4'):
            hst = style_map.get(hid)
            if hst is None:
                errors.append(f'缺少样式 {hid}')
                continue
            rpr = hst.find(f'{W}rPr')
            if rpr is None or rpr.find(f'{W}b') is None:
                errors.append(f'{hid} 样式未设置粗体 <w:b/>')
            rf = rpr.find(f'{W}rFonts') if rpr is not None else None
            if rf is None or rf.attrib.get(f'{W}eastAsia') != '微软雅黑':
                errors.append(f'{hid} 样式字体非微软雅黑')

        # 3. Inspect body paragraphs, headings, tables, content richness
        body = doc_root.find(f'{W}body')
        paras = body.findall(f'.//{W}p')
        tables = body.findall(f'.//{W}tbl')
        h1_cnt = h2_cnt = h3_cnt = non_bold_headings = 0
        total_chars = 0
        raw_md_hits = []
        for p in paras:
            ppr = p.find(f'{W}pPr')
            pstyle = ppr.find(f'{W}pStyle') if ppr is not None else None
            sid = pstyle.attrib.get(f'{W}val') if pstyle is not None else None
            texts = [t.text or '' for t in p.findall(f'.//{W}t')]
            full_t = ''.join(texts)
            total_chars += len(full_t.strip())
            if sid == 'Heading1':
                h1_cnt += 1
            elif sid == 'Heading2':
                h2_cnt += 1
            elif sid == 'Heading3':
                h3_cnt += 1
            if sid in ('Heading1', 'Heading2', 'Heading3', 'Heading4', 'Heading5'):
                for r in p.findall(f'{W}r'):
                    rpr = r.find(f'{W}rPr')
                    if rpr is None or rpr.find(f'{W}b') is None:
                        non_bold_headings += 1
                        break
            if re.search(r'\*\*[^*]+\*\*', full_t) and '`' not in full_t:
                raw_md_hits.append(full_t[:80])

        if non_bold_headings > 0:
            errors.append(f'存在 {non_bold_headings} 个标题段落未显式加粗')
        if h1_cnt < 3:
            warnings.append(f'一级标题偏少 ({h1_cnt})')
        if total_chars < 5000:
            warnings.append(f'正文字数偏少 ({total_chars} 字符)')
        if raw_md_hits:
            warnings.append(f'疑似残留未解析 ** 语法 {len(raw_md_hits)} 处，示例: {raw_md_hits[0]}')

    size_kb = os.path.getsize(path) / 1024.0
    status = 'PASS' if not errors else 'FAIL'
    print(
        f'[{status}] {os.path.basename(path)} ({size_kb:.1f} KB) | '
        f'字符={total_chars:,} | 段落={len(paras)} | 表格={len(tables)} | '
        f'H1={h1_cnt} H2={h2_cnt} H3={h3_cnt}'
    )
    for e in errors:
        print(f'   [ERROR] {e}')
        ok = False
    for w in warnings:
        print(f'   [WARN]  {w}')
    return ok


def main():
    if len(sys.argv) < 2:
        print('Usage: verify_docx.py <file1.docx> [file2.docx ...]')
        sys.exit(1)
    all_ok = True
    for p in sys.argv[1:]:
        if not check_docx(p):
            all_ok = False
    sys.exit(0 if all_ok else 1)


if __name__ == '__main__':
    main()
