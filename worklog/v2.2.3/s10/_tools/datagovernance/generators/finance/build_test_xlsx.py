#!/usr/bin/env python3
"""Write the finance test workbooks (S10DC-195/196/198) with the Python standard library only.

Values are literal (no formulas). Text cells use the shared string table like files saved by Excel;
numbers are numeric cells so the ingestion reads them the same way as a customer workbook.
An empty value is still written as a blank cell: 06patch Addax drops missing cells and shifts the row left.
The personal-balance workbook (S10DC-197) keeps its original columns and 15 rows, plus a zero balance and
a debit payroll balance so every attention rule has a sample.
The research-contract workbook (科研采购合同执行情况) has one row per statistical year and contract, amounts in
万元; a contract still running next year appears again with that year's figures. One blank 人工成本 cell and one
thousands-separated 合同经费 test the STG number parsing.
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import sys
import zipfile
from pathlib import Path
from xml.sax.saxutils import escape

HERE = ASSETS / "02-ingestion/finance"

# 表头与 Jira S10DC-195/196 一致；金额单位为万元。ODS 预留的研制开始/研制结束不在 Excel 中。
BUDGET_HEADER = ["项目号", "研制周期", "预算编号", "科室", "采购名称/预算内容", "总预算", "账面成本", "是否重大项目"]
# 项目号, 研制周期, 科室, 是否重大项目, [(预算内容, 总预算, 账面成本)]
BUDGET_PROJECTS = [
    ("XM-2024-A01", "2024.03-2026.06", "总体室", "是", [("专用材料采购", 1800, 1710), ("外协加工", 1200, 1086), ("试验验证", 600, 498)]),
    ("XM-2025-A02", "2025.01-2026.12", "动力室", "是", [("专用设备购置", 2200, 1650), ("燃料动力", 800, 520), ("外协加工", 1000, 690)]),
    ("XM-2025-A03", "2025.06-2027.05", "控制室", "是", [("元器件采购", 1500, 1720), ("软件测评", 400, 380), ("试验验证", 600, 520)]),
    ("XM-2025-B04", "2025.09-2026.12", "结构室", "否", [("专用材料采购", 700, 455), ("外协加工", 500, 310)]),
    ("XM-2026-A05", "2026-01-01至2027-12-31", "制导室", "是", [("专用设备购置", 2600, 780), ("元器件采购", 1400, 392), ("试验验证", 1000, 150)]),
    ("XM-2026-B06", "2026.03-2028.02", "电气室", "否", [("专用材料采购", 900, 126), ("差旅会议", 100, 22)]),
    ("XM-2024-B07", "2024.07-2026.03", "总体室", "否", [("外协加工", 650, 611), ("试验验证", 350, 336)]),
    ("XM-2025-B08", "2025.04-2026.10", "动力室", "否", [("燃料动力", 300, 264), ("专用材料采购", 500, 405)]),
    ("XM-2026-A09", "2026年1月~2027年6月", "控制室", "是", [("元器件采购", 1600, 560), ("软件测评", 400, 96), ("外协加工", 1000, 270)]),
    ("XM-2025-B10", "2025.02-2026.08", "结构室", "否", [("专用材料采购", 420, 402.5), ("试验验证", 180, 168)]),
    ("XM-2026-B11", "2026.05-2027.04", "制导室", "否", [("专用设备购置", 760, 98.8), ("差旅会议", 40, 6)]),
    ("XM-2025-B12", "2025.10-2027.09", "电气室", "否", [("专用材料采购", "1,250.00", 437.5), ("外协加工", 550, 165)]),
]

RESEARCH_HEADER = ["科研事业型号", "渠道", "科室", "甲方单位", "项目研制周期", "总经费", "累计收款", "欠拨费用", "总支出", "是否重大项目"]
RESEARCH_ROWS = [
    ["型号A-01", "国防科工局", "总体室", "甲方单位A", "2022.01-2024.12", 4800, 4200, 600, 4650, "是"],
    ["型号A-02", "装备发展部", "动力室", "甲方单位B", "2023.03-2025.06", 3600, 3000, 600, 3580, "否"],
    ["型号B-03", "集团公司", "控制室", "甲方单位C", "2023.07-2025.12", 2200, 2200, 0, 2150, "否"],
    ["型号B-04", "地方政府", "结构室", "甲方单位D", "2024.01-2025.09", 1500, 1100, 400, 1620, "否"],
    ["型号A-14", "自筹", "动力室", "甲方单位E", "2024.05-2025.04", 600, 450, 150, 590, "否"],
    ["型号C-05", "国防科工局", "制导室", "甲方单位A", "2025.01-2026.06", 5200, 4600, 300, 5000, "是"],
    ["型号C-06", "装备发展部", "总体室", "甲方单位B", "2025.01-2026.12", 6800, 4000, 0, 4100, "是"],
    ["型号C-07", "国防科工局", "动力室", "甲方单位A", "2025.06-2027.05", 5600, 2800, 0, 2300, "是"],
    ["型号D-08", "集团公司", "控制室", "甲方单位C", "2025.09-2027.08", 2400, 1200, 0, 900, "否"],
    ["型号D-09", "自筹", "电气室", "甲方单位E", "2026.01-2026.12", 800, 800, 0, 420, "否"],
    ["型号D-10", "地方政府", "结构室", "甲方单位D", "2025.03-2027.02", 1800, 900, 0, 1100, "否"],
    ["型号E-11", "装备发展部", "制导室", "甲方单位F", "2026.02.01—2028.01.31", 7200, 2000, 0, 1500, "是"],
    ["型号E-12", "国防科工局", "总体室", "甲方单位A", "2026年3月至2028年2月", 4500, 1000, 0, 600, "是"],
    ["型号E-13", "集团公司", "电气室", "甲方单位C", "2027.01-2028.12", 1200, 0, 0, 0, "否"],
]

CONTRACT_HEADER = ["科目编号", "科目名称", "部门名称", "合同名称", "合同状态", "余额(元)"]
CONTRACT_ROWS = [
    ["1123.01", "预付账款-材料款", "物资采购科", "钢材采购合同2026-01", "执行中", 286000],
    ["1123.01", "预付账款-材料款", "物资采购科", "铝合金采购合同2026-02", "执行中", 158000],
    ["1123.02", "预付账款-外协费", "工艺室", "机加外协合同2025-07", "执行中", 245000],
    ["1123.02", "预付账款-外协费", "总体室", "结构件外协合同2026-03", "暂停", 120000],
    ["1123.03", "预付账款-试验费", "试验中心", "环境试验合同2026-04", "执行中", 96000],
    ["1123.03", "预付账款-试验费", "动力室", "热试车试验合同2025-11", "已完成", 0],
    ["1123.01", "预付账款-材料款", "质量管理科", "—", "", 18500],
    ["2202.01", "应付账款-材料款", "物资采购科", "元器件采购合同2025-09", "已完成", 432000],
    ["2202.01", "应付账款-材料款", "动力室", "密封件采购合同2026-01", "执行中", 87600],
    ["2202.02", "应付账款-外协费", "工艺室", "热处理外协合同2025-12", "已完成", 168000],
    ["2202.02", "应付账款-外协费", "总体室", "总装外协合同2026-02", "执行中", 512000],
    ["2202.03", "应付账款-技术服务费", "质量管理科", "可靠性评估服务合同2026-01", "执行中", 64000],
    ["2202.03", "应付账款-技术服务费", "试验中心", "测试软件服务合同2025-10", "暂停", 38000],
    ["2202.03", "应付账款-技术服务费", "动力室", "仿真分析服务合同2026-05", "执行中", 156000],
    ["2202.01", "应付账款-材料款", "试验中心", "传感器采购合同2026-03", "执行中", 72400],
    ["2202.02", "应付账款-外协费", "质量管理科", "无损检测外协合同2026-06", "执行中", 45000],
    ["5001.01", "研发支出-材料费", "总体室", "—", "", 23800],
    ["5101.01", "研发支出-外协费", "工艺室", "工装外协合同2026-04", "执行中", 31500],
]

PERSONAL_HEADER = ["科目编号", "科目名称", "职工部门", "职工名称", "余额(元)"]
PERSONAL_ROWS = [
    ["1122.01", "其他应收-备用金", "研发中心", "张明", 12500],
    ["1122.01", "其他应收-备用金", "研发中心", "李浩", 8200],
    ["1122.01", "其他应收-备用金", "工艺室", "王磊", 5600],
    ["1122.01", "其他应收-备用金", "质量管理科", "刘芳", 3200],
    ["1122.02", "其他应收-借款", "研发中心", "陈志远", 25000],
    ["1122.02", "其他应收-借款", "物资采购科", "赵青", 18000],
    ["1122.02", "其他应收-借款", "综合办", "孙立", 9500],
    ["2211.01", "应付职工薪酬-工资", "研发中心", "张明", -12800],
    ["2211.01", "应付职工薪酬-工资", "研发中心", "李浩", -11500],
    ["2211.01", "应付职工薪酬-工资", "工艺室", "王磊", -9800],
    ["2211.01", "应付职工薪酬-工资", "质量管理科", "刘芳", -8600],
    ["2211.02", "应付职工薪酬-奖金", "研发中心", "陈志远", -32000],
    ["2211.02", "应付职工薪酬-奖金", "物资采购科", "赵青", -18500],
    ["2211.02", "应付职工薪酬-奖金", "综合办", "孙立", -9200],
    ["2211.03", "应付职工薪酬-社保", "人力资源科", "吴娜", -45000],
    ["1122.02", "其他应收-借款", "工艺室", "马超", 0],
    ["2211.01", "应付职工薪酬-工资", "综合办", "周凯", 1500],
]


# 年份为统计年度，同一合同每个年度一行；金额全部为万元。
RESEARCH_CONTRACT_HEADER = ["年份", "合同编号", "合同名称", "研究方", "合同经费(万元)", "人工成本", "预付账款", "应付款", "责任人", "责任单位"]
RESEARCH_CONTRACT_ROWS = [
    [2025, "KY-HT-2025-001", "高温合金材料性能研究", "合作高校A", 320, 85, 96, 40, "张明", "总体室"],
    [2025, "KY-HT-2025-002", "燃烧室流场仿真分析", "研究所B", 260, 70, 78, 52, "李浩", "动力室"],
    [2025, "KY-HT-2025-003", "姿态控制算法验证", "合作高校C", 180, 48, 54, 0, "王磊", "控制室"],
    [2025, "KY-HT-2025-004", "复合材料结构试验", "企业D", 450, 120, 135, 90, "刘芳", "结构室"],
    [2025, "KY-HT-2025-005", "导引头标定技术研究", "研究所E", 210, 55, 63, 21, "陈志远", "制导室"],
    [2025, "KY-HT-2025-006", "电缆网可靠性评估", "合作高校A", 95, "", 28.5, 9.5, "赵青", "电气室"],
    [2026, "KY-HT-2025-001", "高温合金材料性能研究", "合作高校A", 320, 150, 160, 64, "张明", "总体室"],
    [2026, "KY-HT-2025-002", "燃烧室流场仿真分析", "研究所B", 260, 132, 104, 78, "李浩", "动力室"],
    [2026, "KY-HT-2025-004", "复合材料结构试验", "企业D", 450, 210, 180, 112.5, "刘芳", "结构室"],
    [2026, "KY-HT-2025-005", "导引头标定技术研究", "研究所E", 210, 98, 84, 42, "陈志远", "制导室"],
    [2026, "KY-HT-2026-007", "热防护涂层工艺研究", "研究所B", "1,250.00", 186, 375, 125, "孙立", "总体室"],
    [2026, "KY-HT-2026-008", "伺服机构寿命试验", "企业D", 380, 64, 114, 38, "马超", "动力室"],
    [2026, "KY-HT-2026-009", "软件测评技术服务", "研究所F", 140, 36, 42, 0, "周凯", "控制室"],
    [2026, "KY-HT-2026-010", "电磁兼容测试方法研究", "合作高校C", 165, 28, 49.5, 16.5, "吴娜", "电气室"],
]
RESEARCH_CONTRACT_COLUMNS = ["contract_year", "contract_no", "contract_name", "research_party", "contract_amount",
                             "labor_cost", "prepaid_amount", "payable_amount", "resp_person", "resp_unit"]

def budget_rows():
    rows = []
    for project, cycle, dept, major, lines in BUDGET_PROJECTS:
        for index, (content, total, cost) in enumerate(lines, 1):
            rows.append([project, cycle, f"YS-{project[3:]}-{index:02d}", dept, content, total, cost, major])
    return rows


def column(index: int) -> str:
    name = ""
    index += 1
    while index:
        index, rest = divmod(index - 1, 26)
        name = chr(65 + rest) + name
    return name


def number(value) -> str:
    text = repr(value) if isinstance(value, float) else str(value)
    return text[:-2] if text.endswith(".0") else text


def write_xlsx(path: Path, sheet: str, rows: list[list]) -> None:
    strings: dict[str, int] = {}
    xml_rows = []
    for r, row in enumerate(rows, 1):
        cells = []
        for c, value in enumerate(row):
            ref = f"{column(c)}{r}"
            if value == "" or value is None:
                cells.append(f'<c r="{ref}"/>')
                continue
            if isinstance(value, (int, float)) and not isinstance(value, bool):
                cells.append(f'<c r="{ref}"><v>{number(value)}</v></c>')
            else:
                idx = strings.setdefault(str(value), len(strings))
                cells.append(f'<c r="{ref}" t="s"><v>{idx}</v></c>')
        xml_rows.append(f'<row r="{r}">{"".join(cells)}</row>')
    main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    parts = {
        "[Content_Types].xml": '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/></Types>',
        "_rels/.rels": f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="{rel}/officeDocument" Target="xl/workbook.xml"/></Relationships>',
        "xl/workbook.xml": f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="{main}" xmlns:r="{rel}"><sheets><sheet name="{escape(sheet)}" sheetId="1" r:id="rId1"/></sheets></workbook>',
        "xl/_rels/workbook.xml.rels": f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="{rel}/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="{rel}/sharedStrings" Target="sharedStrings.xml"/></Relationships>',
        "xl/worksheets/sheet1.xml": f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="{main}"><sheetData>{"".join(xml_rows)}</sheetData></worksheet>',
        "xl/sharedStrings.xml": f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?><sst xmlns="{main}" count="{len(strings)}" uniqueCount="{len(strings)}">' + "".join(f"<si><t>{escape(s)}</t></si>" for s in strings) + "</sst>",
    }
    if path.exists():
        with zipfile.ZipFile(path) as existing:
            if sorted(existing.namelist()) == sorted(parts) and all(existing.read(n) == t.encode("utf-8") for n, t in parts.items()):
                return
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, text in parts.items():
            info = zipfile.ZipInfo(name, date_time=(2026, 10, 25, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, text.encode("utf-8"))


def workbooks() -> dict:
    return {
        "ods_finance_budget": ("项目预算", [BUDGET_HEADER] + budget_rows()),
        "ods_finance_research_fund": ("科研项目经费", [RESEARCH_HEADER] + RESEARCH_ROWS),
        "ods_finance_contract_balance": ("辅助余额表-合同", [CONTRACT_HEADER] + CONTRACT_ROWS),
        "ods_finance_aux_balance_personal": ("辅助余额表-个人维度", [PERSONAL_HEADER] + PERSONAL_ROWS),
        "ods_finance_research_contract": ("科研采购合同执行情况", [RESEARCH_CONTRACT_HEADER] + RESEARCH_CONTRACT_ROWS),
    }


def main() -> None:
    """Usage: build_test_xlsx.py [OUT_DIR] [TABLE ...]

    Without TABLE every workbook is generated. A workbook whose sheet contents are unchanged is left as it is, so
    regenerating does not rewrite the committed files (their bytes differ only by the host's deflate output).
    """
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE
    books = workbooks()
    selected = sys.argv[2:] or list(books)
    unknown = set(selected) - set(books)
    if unknown:
        raise SystemExit("unknown workbook: " + ", ".join(sorted(unknown)))
    for name in selected:
        sheet, rows = books[name]
        write_xlsx(out / (name + ".xlsx"), sheet, rows)


if __name__ == "__main__":
    main()
