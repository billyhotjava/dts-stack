#!/usr/bin/env python3
"""审查交付文档 Markdown / Word 的两项质量红线：
1. 清除版本演化信息与内部开发历史信息（整个 DTS 统一为单一版本 1.0.0）
2. 消除 AI 化腔调、互联网咨询套话以及研发内部审校元话术

用法：
  python3 audit_cleanliness.py <file1.md|docx> [file2 ...]
"""
import os
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

W = '{http://schemas.openxmlformats.org/wordprocessingml/2006/main}'

# 规则分类：(类别名, 正则表达式, 说明)
RULES = [
    (
        '历史版本信息',
        r'(?i)(?:(?<![0-9.])v?2\.2\.[0-9x]+|V22[0-9]|(?<![0-9.])v2\.2\b|(?<![0-9.])v2\.1\b|06patch|-r[1-9]-integrated|model-2026\d+-r\d+|（r[1-9]）|\(r[1-9]\))',
        '整个 DTS 仅保留单一版本 1.0.0，禁止出现 v2.2.x / V225 / 历史版本号或内部修订包号',
    ),
    (
        'Git提交哈希与开发批次',
        r'\b(?:bcd7fe91a|066c2e8b9|409761173|ab2ab9163|b226dfb35|5653d35e3|9bb2c8bf4|190af3ddd|8e2337879|d9b617551|7421d6df9|c9d73f664|63d01ef55|5bf4b7308|0f2201ee0|092bb8992|4f6238c41|a3f9ebb94|f47a5f25e|5f8ee964d|0e0df46c8|96d1e7b9a|8924551d0|4cfd63680|c6fcc9eab|d413da9a8|fbd17d995|f5e0ddae3|01d6180f1|be80e13cf|0eea49d7c|40692b133|094155972|9a090c7c4|7a9248784|19752f364|d870afcf7|319e899ae|b0f3ab004|41d938711|3691c5f58|65a35c533|c8bd2ce77|3d38e596a|38a3b6608|56b5a815c|5f39faea9|756fc327b)\b',
        '禁止在正式交付文档中暴露 Git Commit SHA',
    ),
    (
        '内部敏捷与缺陷跟踪编号',
        r'(?:Sprint\s*\d+|Batch\s*R\d|Wave\s*R?\d|GAP-\d+[A-Z]?|PG-\d+|S10DC-\d+|R3-\d+|KB-\d+|ADR-\d+|D-MDM-\d+|D-0[1-6]|F[1-9][–\-～]F[1-9]|(?<![A-Za-z0-9])F[1-9]\s*(?:独立|协议|模型|大屏|数据集成|全平台|通用|OpenMetadata|PostgreSQL|PG|主数据|部门)|(?<![A-Za-z0-9])S(?:[0-9]|1[0-9]|2[01])(?:/S|–S|-S|～S|/T\d+)|(?<![A-Za-z0-9])S(?:1[1-9]|2[01])\b|(?<![A-Za-z0-9])T0\d{2}\b|ModelSpec\s*v2)',
        '禁止出现 Sprint/Wave/Batch/GAP/PG/Jira/R3/KB/ADR/Feature/Story/Task 等研发内部编号',
    ),
    (
        '四阶段与代理审校元话术',
        r'(?:四阶段|阶段\s*[1-4](?:（|\(|：|:|已|待|未|为|完|正|的|至|–|-)|阶段一|阶段二|阶段三|阶段四|诚实交付|诚实边界|诚实声明|诚实报告|诚实标注|诚实口径|STAGE1_DONE|PENDING_STAGE|PENDING|NOT_RUN|验收欠条|严禁混淆|绝不伪造|绝不冒充|严禁以.*冒充|严禁编造|对抗审计|三轮复核|二轮复核|一轮复核|首轮复核|Gate\s*G[0-4]|G[0-4]\s*门禁|（G[234]）|\(G[234]\)|—\s*G[234]|（待阶段|待阶段)',
        '清除 AI 代理规则与四阶段自辩元话术，改用平实客观的国标交付表述',
    ),
    (
        '内部仓库路径与测试机地址',
        r'(?:worklog/|docs/delivery-v|docs/req/dts\.pdf|protocol-gap-review|protocol-gap-task-matrix|116\.204\.25\.38|116\.204\.84\.99|(?<![0-9.])25\.38\b|/opt/s10-stack|/opt/prod/s10|source/dts-|source-contract|Liquibase.*2026\d{4}|20261202_\d{2}|0013_mdm_|legacy-dist|portal-menu-seed\.json|helpTopics\.ts)',
        '禁止暴露研发内部仓库路径、测试机 IP、Liquibase 日期迁移号或内部源码文件名',
    ),
    (
        '开发演进与历史对比措辞',
        r'(?:相较于?旧版|较旧版|旧版|历史基线|历史形态|历史批次|前期基线|演进历程|版本演进|升级自|本次升级|版本升级|原\s*dts-metrics|dts-metrics.*退出|dts-metrics.*移除|dts-analytics-webapp-modern|已退出默认|已退场|退场右侧|右侧抽屉退场|原.*原型入口|历史遗留|历史手工|首期/跨期|重打包|回归闭环|新增独立主数据|新增的独立|升级为独立|已全面去除|清理旧版|历史\s*\?tab=|前期版本|过往版本|迭代批次)',
        '将平台作为完整统一的 1.0.0 产品直接描述，不提及旧版对比、移除历史或重构过程',
    ),
    (
        'AI化高频套话与咨询腔',
        r'(?:赋能|痛点|抓手|拉齐|收口|底座|退场|兜底|保驾护航|一网打尽|硬核|全景式|双轮驱动|降本增效|提质增效|纵深防御|强有力|全栈|打通|沉淀|深度融合|无缝衔接|破局|重塑|跃升|全面升级|真闭环|闭环落地|闭环工程|闭环追溯|形成闭环|真正实现|全方位保障|彻底解决|硬约束|红线|防线|值得特别指出的是|尤为关键的是|核心亮点在于|标志着.*迈入|全链路|补齐.*差距|差距补齐)',
        '消除 AI 腔与互联网咨询套话，使用简明、平实、客观的工程技术语言',
    ),
]


def extract_text(path: str) -> str:
    if path.lower().endswith('.docx'):
        with zipfile.ZipFile(path, 'r') as z:
            chunks = []
            for part in ('word/document.xml', 'word/header1.xml', 'word/footer1.xml'):
                if part in z.namelist():
                    root = ET.fromstring(z.read(part))
                    for p in root.findall(f'.//{W}p'):
                        t = ''.join(el.text or '' for el in p.findall(f'.//{W}t'))
                        if t.strip():
                            chunks.append(t)
            return '\n'.join(chunks)
    with open(path, encoding='utf-8') as fh:
        return fh.read()


def audit_file(path: str) -> bool:
    txt = extract_text(path)
    lines = txt.splitlines()
    total_hits = 0
    details = []
    for cat, pat, desc in RULES:
        rx = re.compile(pat)
        cat_hits = []
        for idx, ln in enumerate(lines, 1):
            for m in rx.finditer(ln):
                cat_hits.append((idx, m.group(0), ln.strip()[:90]))
        if cat_hits:
            total_hits += len(cat_hits)
            details.append((cat, len(cat_hits), cat_hits[:5]))

    label = os.path.relpath(path)
    if total_hits == 0:
        print(f'[CLEAN] {label} | 0 hits')
        return True

    print(f'[DIRTY] {label} | 共 {total_hits} 处待清理')
    for cat, cnt, samples in details:
        print(f'   - {cat}: {cnt} 处')
        for lno, matched, snippet in samples:
            print(f'       L{lno} [{matched}] -> {snippet}')
    return False


def main():
    if len(sys.argv) < 2:
        print('Usage: audit_cleanliness.py <file1> [file2 ...]')
        sys.exit(1)
    all_clean = True
    for p in sys.argv[1:]:
        if not audit_file(p):
            all_clean = False
    sys.exit(0 if all_clean else 1)


if __name__ == '__main__':
    main()
