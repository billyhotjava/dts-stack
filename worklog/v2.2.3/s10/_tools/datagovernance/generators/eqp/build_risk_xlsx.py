#!/usr/bin/env python3
"""Write the equipment risk test workbook (S10DC-191) and its CSV with the Python standard library only.

The workbook carries the 12 columns of the customer's template 设备风险数据.xlsx; 项目编号 is the device number
of the equipment tracking screen. People are written as 王某某 / 李某, never real names. Dates are text in the
usual customer spellings. 36 risks cover every completion status as of 2026-10-26; statuses move with the date.
The CSV uses the ODS column names and is written next to each workbook. An empty value is still a blank cell:
06patch Addax drops missing cells and shifts the row left.

Usage: python3 build_risk_xlsx.py <dir> [<dir> ...]
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import csv
import io
import sys
import zipfile
from pathlib import Path
from xml.sax.saxutils import escape

HEADER = ["序号", "项目编号", "项目名称", "风险名称", "风险描述", "风险分类", "管控完成时间", "实际完成时间", "牵头领导", "牵头部门", "责任人", "风险级别"]
COLUMNS = ["seq_no", "project_no", "project_name", "risk_name", "risk_desc", "risk_category", "control_finish_date", "actual_finish_date", "lead_leader", "lead_dept", "resp_person", "risk_level"]
NAMES = {
    "EQP-01": "XX测控系统设备", "EQP-01-01-001": "高精度测量雷达", "EQP-01-01-002": "光电跟踪仪",
    "EQP-01-01-003": "数据处理服务器集群", "EQP-01-01-004-01-01": "GPS授时天线单元", "EQP-01-01-004-02": "北斗时统接收机",
    "EQP-01-02": "通信分系统", "EQP-01-02-001": "卫星通信终端", "EQP-01-02-002": "光传输设备",
    "EQP-02": "XX试验保障设备", "EQP-02-01-001": "温湿度试验箱", "EQP-02-01-002": "振动试验台",
    "EQP-02-01-003": "电磁兼容测试系统", "EQP-02-02-001": "标准信号源", "EQP-02-02-002": "频谱分析仪",
}
# 项目编号, 风险名称, 风险描述, 风险分类, 管控完成时间, 实际完成时间, 牵头领导, 牵头部门, 责任人, 风险级别
RISKS = [
    ("EQP-01-01-001", "发射机核心器件进口受限", "行波管供应商受出口管制影响，交付周期由 6 个月延长至 10 个月以上", "进度", "2026-08-31", "", "王某某", "物资采购部", "李某", "高"),
    ("EQP-01-01-001", "测距精度指标可能不达标", "厂所联调中测距随机误差 0.8 米，指标要求 0.5 米", "技术", "2026-11-20", "", "王某某", "测控总体部", "李某", "高"),
    ("EQP-01-01-001", "天线座安装基础需要加固", "现有基础承重核算余量不足，需在设备到货前完成加固施工", "设计", "2026-07-15", "2026-07-10", "张某", "测控总体部", "孙某某", "中"),
    ("EQP-01-01-002", "国产探测器替代方案未验证", "红外探测器改用国产型号，需补充环境适应性试验", "技术", "2026年12月31日", "", "刘某某", "光电研究室", "周某", "高"),
    ("EQP-01-01-002", "招标文件技术条款有争议", "两家潜在供应商对跟踪精度测试方法提出质疑，可能重新招标", "进度", "2026-06-30", "2026-07-22", "刘某某", "物资采购部", "周某", "中"),
    ("EQP-01-01-002", "进口镜头汇率波动", "进口镜头以欧元计价，汇率上涨可能超出合同预算 5%", "成本", "2026-09-30", "2026-09-18", "陈某", "科研计划处", "吴某某", "低"),
    ("EQP-01-01-003", "服务器芯片供货紧张", "国产服务器 CPU 供货排期延后，影响 11 月到货节点", "进度", "2026-11-10", "", "赵某某", "信息中心", "郑某", "中"),
    ("EQP-01-01-003", "机房供电容量不足", "集群满负荷功耗 120kW，现有机房 UPS 容量 100kW", "设计", "2026-10-15", "", "赵某某", "信息中心", "郑某", "高"),
    ("EQP-01-01-003", "软件适配工作量超出预期", "处理软件迁移到国产操作系统，兼容性问题较多", "技术", "2027-01-31", "", "赵某某", "信息中心", "郑某", "中"),
    ("EQP-01-01-004-01-01", "天线到货抽检不合格", "首批 4 套中 1 套驻波比超差，已退回厂家", "质量", "2026-08-20", "2026-09-05", "张某", "质量管理部", "冯某", "中"),
    ("EQP-01-01-004-01-01", "授时天线安装位置有遮挡", "楼顶新增设备可能遮挡卫星信号，需要重新选址", "其他", "2026-12-15", "", "张某", "测控总体部", "冯某", "低"),
    ("EQP-01-01-004-02", "北斗接收模块需升级固件", "厂家要求升级接收模块固件，需重新做授时精度测试", "技术", "2026-11-25", "", "张某", "测控总体部", "冯某", "中"),
    ("EQP-01-01-004-02", "合同付款条件变更", "供应商要求预付款比例由 30% 提高到 50%", "成本", "2026-07-31", "2026-07-28", "陈某", "科研计划处", "吴某某", "低"),
    ("EQP-01-02", "分系统接口协议尚未确定", "卫星通信与光传输之间的接口协议仍在协调，影响两台设备的设计", "设计", "2026-09-30", "", "王某某", "通信研究室", "何某", "高"),
    ("EQP-01-02-001", "卫星频率使用许可未获批", "频率申请材料已报送，审批时间不确定", "其他", "2027-03-31", "", "王某某", "通信研究室", "何某", "高"),
    ("EQP-01-02-001", "终端功放散热余量不足", "高温试验中功放温升超出设计值 8℃", "设计", "2026-10-31", "", "王某某", "通信研究室", "何某", "中"),
    ("EQP-01-02-001", "招标流标导致进度滞后", "第一次招标仅两家投标，已流标，需要重新组织", "进度", "2026/9/15", "", "刘某某", "物资采购部", "李某", "高"),
    ("EQP-01-02-002", "光模块批次一致性差", "到货光模块发射功率离散度大，需厂家筛选更换", "质量", "2026-08-31", "2026-08-25", "刘某某", "质量管理部", "孙某某", "中"),
    ("EQP-01-02-002", "到货延期扣款有争议", "因到货延期按合同扣款 12.5 万元，供应商提出异议", "成本", "2026-10-20", "", "陈某", "科研计划处", "吴某某", "低"),
    ("EQP-02-01-001", "试验箱制冷剂需要更换", "原设计制冷剂列入淘汰目录，需更换为环保型制冷剂", "技术", "2026-06-30", "2026-06-20", "赵某某", "试验保障部", "钱某某", "低"),
    ("EQP-02-01-001", "验收标准不明确", "合同未写明温度均匀度测点数量，验收时可能有分歧", "质量", "2026-11-30", "", "赵某某", "质量管理部", "钱某某", "中"),
    ("EQP-02-01-002", "振动台推力余量偏紧", "最大试件质量增加后，现选型号推力余量不足 10%", "技术", "2026年12月31日", "", "赵某某", "试验保障部", "钱某某", "高"),
    ("EQP-02-01-002", "隔振地基施工与厂房改造冲突", "厂房改造工期与隔振地基施工时间重叠", "进度", "2027-02-28", "", "张某", "试验保障部", "卫某", "中"),
    ("EQP-02-01-002", "进口功放关税调整", "功率放大器关税税率可能上调，采购成本约增加 30 万元", "成本", "2026-05-31", "2026-06-15", "陈某", "科研计划处", "吴某某", "中"),
    ("EQP-02-01-003", "暗室屏蔽效能不达标", "暗室改造后低频屏蔽效能实测低于要求 5dB", "质量", "2026-11-15", "", "刘某某", "电磁兼容实验室", "褚某某", "高"),
    ("EQP-02-01-003", "测试软件授权方式变更", "厂商改为按年订阅授权，后续运维费用增加", "成本", "2027-04-30", "", "陈某", "电磁兼容实验室", "褚某某", "低"),
    ("EQP-02-01-003", "配套天线校准排期长", "系统配套天线需外送校准，校准机构排期较长", "其他", "2026-09-30", "2026-10-12", "刘某某", "计量站", "褚某某", "中"),
    ("EQP-02-02-001", "信号源相位噪声接近上限", "样机相位噪声在 10kHz 偏移处接近指标上限", "技术", "2026-08-15", "2026-08-10", "王某某", "计量站", "卫某", "中"),
    ("EQP-02-02-001", "新增频段计量溯源不完整", "新增频段缺少上级计量机构的溯源能力", "其他", "2027-06-30", "", "王某某", "计量站", "卫某", "中"),
    ("EQP-02-02-002", "招标清单遗漏选件", "招标清单遗漏实时分析选件，需要补充采购", "设计", "2026-07-31", "2026-07-30", "张某", "计量站", "卫某", "低"),
    ("EQP-02-02-002", "到货可能错过年度检定窗口", "设备到货若晚于 12 月，将错过年度计量检定窗口", "进度", "", "", "张某", "计量站", "卫某", "低"),
    ("EQP-02", "试验保障设备总体预算紧张", "多台设备报价高于概算，总体预算缺口约 120 万元", "成本", "2026-10-10", "", "王某某", "科研计划处", "吴某某", "高"),
    ("EQP-01", "测控系统联调场地冲突", "联调期与其他型号试验共用场地，时间重叠", "进度", "2027-01-15", "", "王某某", "测控总体部", "李某", "中"),
    ("EQP-01-01-001", "雷达标校塔租赁需续签", "标校塔租赁合同 9 月到期，需要续签", "其他", "2026-09-10", "2026-09-08", "张某", "物资采购部", "孙某某", "低"),
    ("EQP-01-01-003", "存储硬盘批次质量问题", "首批硬盘存在批次性坏道问题，已要求厂家更换", "质量", "2026-09-20", "2026-09-19", "赵某某", "质量管理部", "郑某", "中"),
    ("EQP-02-01-001", "试验箱超高运输需办证", "设备超高，运输需特种车辆并办理通行证", "其他", "", "2026-10-22", "赵某某", "物资采购部", "钱某某", "低"),
]


def rows() -> list[list]:
    return [[i, no, NAMES[no], *rest] for i, (no, *rest) in enumerate(RISKS, 1)]


def column(index: int) -> str:
    name = ""
    index += 1
    while index:
        index, rem = divmod(index - 1, 26)
        name = chr(65 + rem) + name
    return name


def write_xlsx(path: Path, sheet: str, table: list[list]) -> None:
    strings: dict[str, int] = {}
    xml_rows = []
    for r, row in enumerate(table, 1):
        cells = []
        for c, value in enumerate(row):
            ref = f"{column(c)}{r}"
            if value == "" or value is None:
                cells.append(f'<c r="{ref}"/>')
            elif isinstance(value, int) and not isinstance(value, bool):
                cells.append(f'<c r="{ref}"><v>{value}</v></c>')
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
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, text in parts.items():
            info = zipfile.ZipInfo(name, date_time=(2026, 10, 26, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, text.encode("utf-8"))


def write_csv(path: Path, table: list[list]) -> None:
    stream = io.StringIO(newline="")
    writer = csv.writer(stream)
    writer.writerow(COLUMNS)
    writer.writerows([str(value) for value in row] for row in table)
    path.write_bytes(stream.getvalue().encode("utf-8-sig"))


def main() -> None:
    table = rows()
    assert len(table) == 36 and all(len(row) == len(HEADER) for row in table)
    for directory in [Path(arg) for arg in sys.argv[1:]] or [ASSETS / "02-ingestion/eqp"]:
        write_xlsx(directory / "ods_eqp_risk.xlsx", "设备风险数据", [HEADER] + table)
        write_csv(directory / "ods_eqp_risk.csv", table)


if __name__ == "__main__":
    main()
