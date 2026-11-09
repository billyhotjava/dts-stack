#!/usr/bin/env python3
"""Seal and verify the S10 integration fixtures; Python standard library only.

it/ is the only source: `sync` regenerates the finance CSVs, reseals manifest.json and regenerates the planning
maps and ODS structures after a deliberate change; `check` verifies hashes and cross-file consistency.
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import argparse
import csv
import hashlib
import io
import json
import posixpath
import re
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

import domain_layout
import ods_package

IT = ASSETS
REPO = _ASSET_REPO
NS = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main"}
# S10DC-195/196/197/198. FINANCE lists the ODS columns; the Excel carries exactly the Jira headers, so the reserved
# cycle_start/cycle_end columns (研制开始/研制结束, for a later two-field Excel) are added to the CSV as empty values.
FINANCE = {
    "ods_finance_budget": ["project_no", "cycle", "cycle_start", "cycle_end", "budget_no", "dept_name", "budget_content", "total_budget", "book_cost", "is_major_project"],
    "ods_finance_research_fund": ["project_model", "channel", "dept_name", "client_unit", "cycle", "cycle_start", "cycle_end", "total_fund", "received_fund", "arrears_fund", "total_spent", "is_major_project"],
    "ods_finance_contract_balance": ["subject_code", "subject_name", "dept_name", "contract_name", "contract_status", "balance"],
    "ods_finance_aux_balance_personal": ["subject_code", "subject_name", "employee_dept", "employee_name", "balance"],
    "ods_finance_research_contract": ["contract_year", "contract_no", "contract_name", "research_party", "contract_amount", "labor_cost", "prepaid_amount", "payable_amount", "resp_person", "resp_unit"],
}
FINANCE_HEADERS = {
    "ods_finance_budget": ["项目号", "研制周期", "预算编号", "科室", "采购名称/预算内容", "总预算", "账面成本", "是否重大项目"],
    "ods_finance_research_fund": ["科研事业型号", "渠道", "科室", "甲方单位", "项目研制周期", "总经费", "累计收款", "欠拨费用", "总支出", "是否重大项目"],
    "ods_finance_contract_balance": ["科目编号", "科目名称", "部门名称", "合同名称", "合同状态", "余额(元)"],
    "ods_finance_aux_balance_personal": ["科目编号", "科目名称", "职工部门", "职工名称", "余额(元)"],
    "ods_finance_research_contract": ["年份", "合同编号", "合同名称", "研究方", "合同经费(万元)", "人工成本", "预付账款", "应付款", "责任人", "责任单位"],
}
# Finance ODS tables added after the legacy DDL: their columns are declared by the extension package.
FINANCE_EXTENSION_ODS = ["03-modeling/finance/extensions/research-contract/ods/ods-tables.json"]
FINANCE_RESERVED = {"cycle_start", "cycle_end"}
EQP_HEADERS = {
    "ods_eqp_project_info": ["序号", "父设备编号", "设备编号", "设备名称", "责任单位", "责任人", "科工局形成能力要求时间（项目后墙时间）", "批复金额", "合同金额（万元）", "已付款金额（万元）", "未付款金额", "扣款金额"],
    "ods_eqp_node_plan_import": ["序号", "设备编号", "设备名称", "节点名称", "计划完成时间", "实际完成时间"],
    "ods_eqp_payment_plan": ["序号", "设备编号", "设备名称", "付款节点名称", "付款条件", "付款比例", "计划付款日期", "实际付款日期"],
}
# S10DC-191: the risk workbook carries the 12 columns of the customer's template 设备风险数据.xlsx; the CSV and ODS use
# these names. Both files come from ../_tools/datagovernance/generators/eqp/build_risk_xlsx.py and live in 02-ingestion/eqp and 02-ingestion/eqp.
EQP_RISK = ["seq_no", "project_no", "project_name", "risk_name", "risk_desc", "risk_category", "control_finish_date", "actual_finish_date", "lead_leader", "lead_dept", "resp_person", "risk_level"]
EQP_RISK_HEADER = ["序号", "项目编号", "项目名称", "风险名称", "风险描述", "风险分类", "管控完成时间", "实际完成时间", "牵头领导", "牵头部门", "责任人", "风险级别"]
EXPECTED_ROWS = {
    "ods_project_subject_domain_v2": 50, "ods_progress_measure_v2": 10,
    "ods_quality_issue_v2": 10, "ods_quality_measure_v2": 10,
    "ods_tech_state_v2": 10, "ods_tech_state_measure_v2": 10,
    "ods_risk_info_v2": 10, "ods_risk_measure_v2": 10,
    "ods_material_info_v2": 10, "ods_budget_v2": 25,
    "ods_eqp_project_info": 20, "ods_eqp_node_plan_import": 83, "ods_eqp_payment_plan": 48, "ods_eqp_risk": 36,
    "ods_finance_budget": 29, "ods_finance_research_fund": 14,
    "ods_finance_contract_balance": 18, "ods_finance_aux_balance_personal": 17,
    "ods_finance_research_contract": 14,
}


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def encoded(value: object) -> bytes:
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode()


def read_xlsx(path: Path, sheet: str | None = None) -> list[list[str]]:
    """Read literal XLSX values, retaining empty cells and identifiers as text."""
    with zipfile.ZipFile(path) as archive:
        strings = []
        if "xl/sharedStrings.xml" in archive.namelist():
            strings = ["".join(x.itertext()) for x in ET.fromstring(archive.read("xl/sharedStrings.xml")).findall("s:si", NS)]
        sheets = ET.fromstring(archive.read("xl/workbook.xml")).findall("s:sheets/s:sheet", NS)
        selected = next((s for s in sheets if sheet is None or s.attrib["name"] == sheet), None)
        if selected is None:
            raise ValueError(f"{path}: missing sheet {sheet}")
        rid = selected.attrib["{http://schemas.openxmlformats.org/officeDocument/2006/relationships}id"]
        rels = ET.fromstring(archive.read("xl/_rels/workbook.xml.rels"))
        target = next(r.attrib["Target"] for r in rels if r.attrib["Id"] == rid)
        target = target.lstrip("/") if target.startswith("/") else posixpath.normpath("xl/" + target)
        rows = []
        for row in ET.fromstring(archive.read(target)).findall("s:sheetData/s:row", NS):
            values = {}
            for cell in row.findall("s:c", NS):
                if cell.find("s:f", NS) is not None:
                    raise ValueError(f"{path}: formula in {cell.attrib['r']}; literal fixtures required")
                letters = re.match(r"[A-Z]+", cell.attrib["r"])[0]
                col = 0
                for letter in letters:
                    col = col * 26 + ord(letter) - 64
                kind = cell.attrib.get("t")
                value = cell.findtext("s:v", "", NS)
                if kind == "s":
                    value = strings[int(value)]
                elif kind == "inlineStr":
                    value = "".join(t.text or "" for t in cell.findall("s:is//s:t", NS))
                elif kind == "b":
                    value = "true" if value == "1" else "false"
                elif kind == "e":
                    raise ValueError(f"{path}: Excel error in {cell.attrib['r']}")
                values[col - 1] = value
            if any(values.values()):
                rows.append([values.get(i, "") for i in range(max(values, default=-1) + 1)])
        width = max(map(len, rows), default=0)
        return [r + [""] * (width - len(r)) for r in rows]


# Directories whose files also live in a ZIP. pjm keeps the original ZIP byte for byte and may carry extra
# hand-maintained files; the finance ZIP is rebuilt from its directory by build-deploy.sh, so the two must match exactly.
PACKAGED = [
    ("../_tools/datagovernance/legacy-inputs/pjm/models/dbt_model", "../_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-20261014.zip", "", False),
    ("../_tools/datagovernance/legacy-inputs/finance/models/dbt_model", "../_tools/datagovernance/legacy-inputs/finance/models/finance-dbt-model-reverse-import.zip", "dbt_model/", True),
]
SEALED = [
    "../_tools/datagovernance/legacy-inputs/pjm/models/metric-handbook.md", "../_tools/datagovernance/legacy-inputs/pjm/models/metric-registry.json", "../_tools/datagovernance/legacy-inputs/pjm/models/pjm-dbt-model-20261014.zip.sha256",
    "02-ingestion/pjm", "02-ingestion/eqp", "02-ingestion/finance",
    "05-applications/pjm/current", "05-applications/pjm/drafts", "pjm/screens/prototypes",
]


def finance_excel_columns(table: str) -> list[str]:
    return [column for column in FINANCE[table] if column not in FINANCE_RESERVED]


def files_under(root: Path, relative: str, readme: bool = True) -> list[str]:
    path = root / relative
    if path.is_file():
        return [relative]
    return sorted(str(p.relative_to(root)) for p in path.rglob("*")
                  if p.is_file() and (readme or p.name != "README.md") and "__pycache__" not in p.parts)


def zip_members(root: Path, package: str, prefix: str) -> dict[str, str]:
    with zipfile.ZipFile(root / package) as archive:
        return {name.removeprefix(prefix): name for name in archive.namelist()
                if not name.endswith("/") and name.startswith(prefix)}


def assemble() -> None:
    """Regenerate derived files and reseal manifest.json after a deliberate change inside it/."""
    for table, columns in FINANCE.items():
        rows = read_xlsx(IT / "02-ingestion/finance" / (table + ".xlsx"))
        if rows[0] != FINANCE_HEADERS[table]:
            raise ValueError(f"{table}: unexpected XLSX columns")
        stream = io.StringIO(newline="")
        writer = csv.writer(stream)
        writer.writerow(columns)
        excel_columns = finance_excel_columns(table)
        writer.writerows([dict(zip(excel_columns, row)).get(column, "") for column in columns] for row in rows[1:])
        (IT / "02-ingestion/finance" / (table + ".csv")).write_bytes(stream.getvalue().encode("utf-8-sig"))

    previous = json.loads((IT / '../_tools/datagovernance/legacy-inputs/catalog/manifest.json').read_text()) if (IT / '../_tools/datagovernance/legacy-inputs/catalog/manifest.json').exists() else {"assets": []}
    statuses = {a["path"]: a["status"] for a in previous["assets"]}
    assets = []

    def seal(path: str, status: str, origin: str | None = None) -> None:
        asset = {"path": path, "sha256": sha((IT / path).read_bytes()), "status": status}
        if origin:
            asset["origin"] = origin
        assets.append(asset)

    for directory, package, prefix, exact in PACKAGED:
        members = zip_members(IT, package, prefix)
        seal(package, "existing-package")
        local = {path.removeprefix(directory + "/"): path for path in files_under(IT, directory)}
        missing = members.keys() - local.keys()
        extra = local.keys() - members.keys()
        if missing or (exact and extra):
            raise ValueError(f"{directory} differs from {package}: missing {sorted(missing)}, extra {sorted(extra)}; rerun build-deploy.sh or restore the files")
        with zipfile.ZipFile(IT / package) as archive:
            for relative, path in sorted(local.items()):
                if relative in members:
                    if archive.read(members[relative]) != (IT / path).read_bytes():
                        raise ValueError(f"{path} differs from {package}#{members[relative]}")
                    seal(path, statuses.get(path, "fixture"), package + "#" + members[relative])
                else:
                    seal(path, statuses.get(path, "fixture"))
    for entry in SEALED:
        for path in files_under(IT, entry, readme=False):
            if path.startswith("02-ingestion/finance/") and path.endswith(".csv"):
                seal(path, "generated", path.removesuffix(".csv") + ".xlsx")
            else:
                seal(path, statuses.get(path, "fixture"))
    (IT / '../_tools/datagovernance/legacy-inputs/catalog/manifest.json').write_bytes(encoded({"version": 2, "purpose": "integration-fixtures", "assets": sorted(assets, key=lambda a: a["path"])}))
    domain_layout.generate(IT)
    ods_package.generate(IT, REPO / "services/dts-dbt/macros/dts_schema_only.sql")
    print(f"sync: sealed {len(assets)} assets")


def check(root: Path = IT) -> dict:
    manifest = json.loads((root / '../_tools/datagovernance/legacy-inputs/catalog/manifest.json').read_text())
    record = root / '06-delivery/provenance/screens-from-06patch.json'
    synced = json.loads(record.read_text())["files"] if record.is_file() else {}
    for asset in manifest["assets"]:
        assert sha((root / asset["path"]).read_bytes()) == asset["sha256"], f"asset drift: {asset['path']}"
        package, _, member = asset.get("origin", "").partition("#")
        if member:
            with zipfile.ZipFile(root / package) as archive:
                assert (root / asset["path"]).read_bytes() == archive.read(member), f"ZIP extraction drift: {asset['path']}"
    for directory, package, prefix, exact in PACKAGED:
        local = {path.removeprefix(directory + "/") for path in files_under(root, directory)}
        members = zip_members(root, package, prefix).keys()
        assert members <= local, f"ZIP extraction drift: {directory} lacks {sorted(members - local)}"
        assert not exact or local == members, f"ZIP extraction drift: {package} lacks {sorted(local - members)}; rerun build-deploy.sh"
    pjm = root / "../_tools/datagovernance/legacy-inputs/pjm/models/dbt_model"
    parsed = json.loads((pjm / "target/manifest.json").read_text())
    models = {v["name"]: v for v in parsed["nodes"].values() if v["resource_type"] == "model"}
    assert len(models) == 77 and len(parsed["sources"]) == 13
    assert {str(p.relative_to(pjm)) for p in (pjm / "models").rglob("*.sql")} == {v["original_file_path"] for v in models.values()}
    assert "biz_dws_eqp_task_rollup" in models
    assert "ods_eqp_node_plan_import" in {v["identifier"] for v in parsed["sources"].values()}
    assert "ods_eqp_node_plan" not in {v["identifier"] for v in parsed["sources"].values()}
    for model in models.values():
        assert (pjm / model["original_file_path"]).read_text().strip() == model["raw_code"].strip(), f"manifest SQL drift: {model['name']}"
        assert all(x in parsed["nodes"] or x in parsed["sources"] for x in model["depends_on"]["nodes"])
    assert len(json.loads((pjm / "target/catalog.json").read_text())["nodes"]) == 77
    with (pjm / "models.tsv").open() as stream:
        assert {r["name"] for r in csv.DictReader(stream, delimiter="\t")} == models.keys()
    finance = root / "../_tools/datagovernance/legacy-inputs/finance/models/dbt_model"
    assert len(list((finance / "models").rglob("*.sql"))) == 21
    assert not (finance / "target").exists(), "placeholder finance target must be excluded"
    assert len(list((root / "../_tools/datagovernance/legacy-inputs/patent/models/dbt_model/models").glob("*.sql"))) == 1
    registry = json.loads((root / "../_tools/datagovernance/legacy-inputs/pjm/models/metric-registry.json").read_text())["metrics"]
    assert len(registry) == 93 and {r["code"] for r in registry.values()} == registry.keys()

    row_counts = {}
    source_columns = {v["identifier"]: set(v["columns"]) for v in parsed["sources"].values()}
    csv_files = list((root / "02-ingestion/pjm").rglob("ods_*.csv")) + list((root / "02-ingestion/eqp").glob("ods_*.csv")) + list((root / "02-ingestion/finance").glob("ods_*.csv"))
    for csv_path in sorted(csv_files):
        table = csv_path.stem
        with csv_path.open(encoding="utf-8-sig", newline="") as stream:
            rows = list(csv.reader(stream))
        xlsx = read_xlsx(csv_path.with_suffix(".xlsx"))
        if table in FINANCE_HEADERS:
            assert xlsx[0] == FINANCE_HEADERS[table], f"finance Excel header mismatch: {table}"
        if table == "ods_eqp_risk":
            assert xlsx[0] == EQP_RISK_HEADER, "risk Excel header mismatch"
        expected_header = EQP_RISK if table == "ods_eqp_risk" else FINANCE.get(table, xlsx[0])
        assert rows[0] == expected_header, f"header mismatch: {table}"
        values = rows[1:]
        if table in FINANCE:
            kept = [rows[0].index(column) for column in finance_excel_columns(table)]
            reserved = [rows[0].index(column) for column in FINANCE[table] if column in FINANCE_RESERVED]
            assert all(row[i] == "" for row in values for i in reserved), f"reserved finance columns must stay empty: {table}"
            values = [[row[i] for i in kept] for row in values]
        assert values == xlsx[1:], f"CSV/XLSX mismatch: {table}"
        assert len(rows) - 1 == EXPECTED_ROWS[table], f"unexpected rows: {table}"
        assert all(len(row) == len(rows[0]) for row in rows)
        if table in source_columns:
            assert set(rows[0]) <= source_columns[table], f"missing ODS columns: {table}"
        elif table in FINANCE and table in (declared := {t["name"]: [c["name"] for c in t["columns"] if c["name"] != "id" and not c["name"].startswith("_dts_")]
                                                          for p in FINANCE_EXTENSION_ODS for t in json.loads((root / p).read_text())["tables"]}):
            assert rows[0] == declared[table], f"finance extension ODS columns mismatch: {table}"
        elif table in FINANCE:
            ddl = (finance / "ods_ddl/create_finance_tables.sql").read_text()
            block = re.search(r"CREATE TABLE\s+" + table + r"\s*\((.*?)\);", ddl, re.S)[1]
            columns = [m[1] for line in block.splitlines() if (m := re.match(r"\s*([a-z_]+)\s+[A-Z]+", line))]
            assert rows[0] == columns, f"finance DDL columns mismatch: {table}"
        row_counts[table] = len(rows) - 1
    assert row_counts.keys() == EXPECTED_ROWS.keys()
    for table, sheet in [("ods_eqp_project_info", "项目基本信息"), ("ods_eqp_node_plan_import", "项目节点计划-导入"), ("ods_eqp_payment_plan", "项目付款计划")]:
        customer = read_xlsx(root / "02-ingestion/eqp/原始信息表.xlsx", sheet)
        assert customer[0] == EQP_HEADERS[table], f"customer sheet header mismatch: {sheet}"
        assert customer[1:] == read_xlsx(root / f"02-ingestion/eqp/{table}.xlsx")[1:], f"customer sheet data mismatch: {sheet}"

    screens = []
    query_count = 0
    for path in sorted((root / "05-applications/pjm").rglob("gpmc-*.json")) + [root / "05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"]:
        spec = json.loads(path.read_text())
        # screens copied from 06patch (sync_screens_from_06patch.py) keep its schema version 1
        expected = synced.get(path.relative_to(root).as_posix(), {}).get("schemaVersion", 2)
        assert spec["schemaVersion"] == expected, f"unsupported schema: {path}"
        ids = [c["id"] for c in spec["components"]]
        assert len(ids) == len(set(ids)), f"duplicate component ids: {path}"
        relations = set()
        for component in spec["components"]:
            sql = component.get("dataSource", {}).get("sqlConfig", {})
            if sql:
                assert sql["databaseId"] == "{{DATABASE_ID}}", f"environment-bound database: {path}"
                query_count += 1
                relations.update(re.findall(r"\b(?:FROM|JOIN)\s+(?:public\.)?((?:biz_|dim_|stg_|ods_)[a-z0-9_]+)", sql["query"], re.I))
        assert relations <= models.keys(), f"unknown screen tables: {path}: {relations - models.keys()}"
        screens.append({"file": str(path.relative_to(root)), "queries": sum(bool(c.get("dataSource", {}).get("sqlConfig")) for c in spec["components"]), "relations": sorted(relations)})
    assert len(screens) == 15
    tool = root / "02-ingestion/eqp/preparation/node-plan/项目节点计划转换.html"
    assert sha(tool.read_bytes()) == json.loads(tool.with_name(tool.name + ".manifest.json").read_text())["sha256"]
    assert not list(root.rglob("profiles.yml"))
    return {"assets": len(manifest["assets"]), "modelCounts": {"pjmIncludingEqp": 77, "finance": 21, "patent": 1}, "metricCount": 93, "fixtureRows": row_counts, "screens": screens, "sqlQueryCount": query_count, "warehousePlanning": domain_layout.verify(root), "odsStructure": ods_package.verify(root), "scope": "static artifact consistency; runtime results are recorded separately"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["sync", "check"])
    args = parser.parse_args()
    if args.command == "sync":
        assemble()
    else:
        print(json.dumps(check(), ensure_ascii=False, indent=2))
