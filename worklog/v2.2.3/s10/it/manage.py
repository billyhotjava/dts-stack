#!/usr/bin/env python3
"""Assemble and verify the S10 integration fixtures; Python standard library only."""
from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import posixpath
import re
import subprocess
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

import domain_layout
import ods_package

IT = Path(__file__).resolve().parent
S10 = IT.parent
REPO = S10.parents[2]
NS = {"s": "http://schemas.openxmlformats.org/spreadsheetml/2006/main"}
FINANCE = {
    "ods_finance_own_fund": ["year_num", "fund_source", "fund_category", "amount", "note"],
    "ods_finance_project_fund": ["row_no", "project_id", "cycle", "total_fund", "is_major_project", "research_dept", "project_status", "direct_ctrl", "reserve_indirect", "direct_spent", "direct_rate", "indirect_spent", "received_fund", "receivable_fund"],
    "ods_finance_aux_balance": ["subject_code", "subject_name", "dept_name", "contract_name", "balance"],
    "ods_finance_aux_balance_personal": ["subject_code", "subject_name", "employee_dept", "employee_name", "balance"],
}
FINANCE_HEADERS = {
    "ods_finance_own_fund": ["年度", "基金来源", "基金类别", "金额(万元)", "备注"],
    "ods_finance_project_fund": ["行号", "项目编号", "研制周期", "总经费(万元)", "是否重大项目", "研究室", "项目状态", "直接成本控制数(万元)", "预留间接费用和收益(万元)", "直接成本账面支出总额(万元)", "直接成本执行率(%)", "间接费用支出和收益总额(万元)", "已收款(万元)", "待收经费(万元)"],
    "ods_finance_aux_balance": ["科目编号", "科目名称", "部门名称", "合同名称", "余额(元)"],
    "ods_finance_aux_balance_personal": ["科目编号", "科目名称", "职工部门", "职工名称", "余额(元)"],
}
EQP_HEADERS = {
    "ods_eqp_project_info": ["序号", "父设备编号", "设备编号", "设备名称", "责任单位", "责任人", "科工局形成能力要求时间（项目后墙时间）", "批复金额", "合同金额（万元）", "已付款金额（万元）", "未付款金额", "扣款金额"],
    "ods_eqp_node_plan_import": ["序号", "设备编号", "设备名称", "节点名称", "计划完成时间", "实际完成时间"],
    "ods_eqp_payment_plan": ["序号", "设备编号", "设备名称", "付款节点名称", "付款条件", "付款比例", "计划付款日期", "实际付款日期"],
}
EXPECTED_ROWS = {
    "ods_project_subject_domain_v2": 50, "ods_progress_measure_v2": 10,
    "ods_quality_issue_v2": 10, "ods_quality_measure_v2": 10,
    "ods_tech_state_v2": 10, "ods_tech_state_measure_v2": 10,
    "ods_risk_info_v2": 10, "ods_risk_measure_v2": 10,
    "ods_material_info_v2": 10, "ods_budget_v2": 25,
    "ods_eqp_project_info": 20, "ods_eqp_node_plan_import": 83, "ods_eqp_payment_plan": 48,
    "ods_finance_own_fund": 18, "ods_finance_project_fund": 8,
    "ods_finance_aux_balance": 17, "ods_finance_aux_balance_personal": 15,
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


def tracked_sources() -> list[str]:
    raw = subprocess.check_output(["git", "ls-files", "-z", "--", str(S10)], cwd=REPO)
    paths = [str((REPO / p.decode()).relative_to(S10)) for p in raw.split(b"\0") if p]
    return sorted(p for p in paths if p.split("/")[0] in ("v3", "v4", "202610"))


def assemble() -> None:
    if REPO != Path("/opt/prod/s10/v2.2.3"):
        raise ValueError("sync must run in /opt/prod/s10/v2.2.3")
    branch = subprocess.check_output(["git", "branch", "--show-current"], cwd=REPO, text=True).strip()
    if branch != "v2.2.3":
        raise ValueError("sync requires branch v2.2.3")
    subprocess.run(["git", "diff", "--exit-code", "HEAD", "--", str(S10 / "v3"), str(S10 / "v4"), str(S10 / "202610")], cwd=REPO, check=True)
    baseline = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip()
    sources = tracked_sources()
    assets = []
    previous = json.loads((IT / "manifest.json").read_text()) if (IT / "manifest.json").exists() else {"assets": []}
    previous_assets = {a["path"]: a for a in previous["assets"]}
    for old in previous["assets"]:
        path = IT / old["path"]
        if path.exists() and sha(path.read_bytes()) != old["sha256"]:
            raise ValueError(f"manual asset change; review before sync: {path}")

    def emit(dest: str, data: bytes, origin: str, transform: str = "copy", status: str = "fixture") -> None:
        dest = domain_layout.destination(dest)
        path = IT / dest
        if path.exists() and dest not in previous_assets and path.read_bytes() != data:
            raise ValueError(f"refusing to overwrite unmanaged file: {path}")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        source_file, _, member = origin.partition("#")
        original = (S10 / source_file).read_bytes()
        source_bytes = zipfile.ZipFile(io.BytesIO(original)).read(member) if member else original
        assets.append({"path": dest, "origin": origin, "originSha256": sha(source_bytes), "sha256": sha(data), "transform": transform, "status": status})

    def copy(src: str, dest: str, status: str = "fixture") -> None:
        if src not in sources:
            raise ValueError(f"untracked input: {src}")
        emit(dest, (S10 / src).read_bytes(), src, status=status)

    def project(src: str, dest: str, strip: str = "") -> None:
        copy(src, str(Path(dest).parent / Path(src).name), "existing-package")
        with zipfile.ZipFile(S10 / src) as archive:
            for name in sorted(archive.namelist()):
                if name.endswith("/"):
                    continue
                rel = name.removeprefix(strip)
                if Path(rel).is_absolute() or ".." in Path(rel).parts:
                    raise ValueError(f"unsafe ZIP member: {name}")
                emit(str(Path(dest) / rel), archive.read(name), src + "#" + name)

    project("202610/pjm-dbt-model-20261014.zip", "models/pjm/dbt_model")
    copy("202610/pjm-dbt-model-20261014.zip.sha256", "models/pjm/pjm-dbt-model-20261014.zip.sha256")
    for name in ["metric-handbook.md", "metric-registry.json"]:
        copy("v4/pjm/" + name, "models/pjm/" + name)
    for src in sources:
        prefix = "v4/pjm/dbt_model/"
        rel = src.removeprefix(prefix)
        if src.startswith(prefix) and (rel.startswith("ods_ddl/") or rel in ["scripts/build_import_zip.sh", "scripts/sync_eqp_contracts.py", "scripts/test_progress_monthly.py"]):
            copy(src, "models/pjm/dbt_model/" + rel)
    project("v4/finance/finance-dbt-model-reverse-import.zip", "models/finance/dbt_model", "dbt_model/")
    copy("v4/finance/dbt_model/reverse-modeling-import-guide.md", "models/finance/reverse-modeling-import-guide.md", "historical-instructions")
    project("v4/patent-model-import-20260907.zip", "models/patent/dbt_model")

    for domain, prefix in [("pjm", "v4/pjm/test/"), ("eqp", "202610/test/"), ("finance", "v4/finance/test/")]:
        for src in sources:
            if src.startswith(prefix) and Path(src).suffix in (".csv", ".xlsx"):
                copy(src, "testdata/" + domain + "/" + Path(src).name)
    copy("202610/项目1014.xlsx", "testdata/eqp/templates/项目1014.xlsx", "customer-template")
    for table, columns in FINANCE.items():
        src = "v4/finance/test/" + table + ".xlsx"
        rows = read_xlsx(S10 / src)
        if rows[0] != FINANCE_HEADERS[table]:
            raise ValueError(f"{table}: unexpected XLSX columns")
        stream = io.StringIO(newline="")
        writer = csv.writer(stream)
        writer.writerow(columns)
        writer.writerows(rows[1:])
        emit("testdata/finance/" + table + ".csv", stream.getvalue().encode("utf-8-sig"), src, "finance-header-mapping")
    for src in sources:
        prefix = "202610/offline-node-plan/"
        if src.startswith(prefix) and ("chrome95-evidence/" in src or Path(src).name in ["verification.md", "LICENSE.sheetjs"]):
            copy(src, "testdata/eqp/tools/node-plan/" + src.removeprefix(prefix), "prior-verification")
    for suffix in ["", ".manifest.json"]:
        copy("202610/项目节点计划转换.html" + suffix, "testdata/eqp/tools/node-plan/项目节点计划转换.html" + suffix, "existing-tool")

    for src in sources:
        if src.startswith("v4/pjm/screen-instances/") and src.endswith(".json"):
            screen = json.loads((S10 / src).read_text())
            screen["schemaVersion"] = 2
            emit("screens/pjm/" + Path(src).name, encoded(screen), src, "screen-schema-v2", "pending-page-acceptance")
    copy("202610/screen-instances/gpmc-eqp-tracking-1014.json", "screens/eqp/gpmc-eqp-tracking-1014.json", "pending-environment-acceptance")
    for src in sources:
        if src.startswith("202610/screen-redesign/gpmc-") and src.endswith(".json"):
            copy(src, "screens/candidates/" + Path(src).name, "candidate")
        if src.startswith("202610/screen-redesign/html/") and Path(src).suffix in (".html", ".js", ".png"):
            copy(src, "screens/prototypes/202610/" + src.removeprefix("202610/screen-redesign/html/"), "prototype")
    copy("v4/bi/demo/index.html", "screens/prototypes/v4/index.html", "prototype")
    copy("v4/pjm/bi/demo/preview1.html", "screens/prototypes/v4/preview1.html", "prototype")

    # Remove only previously generated, unchanged assets; preserve unknown/manual files.
    current = {a["path"] for a in assets}
    for old in previous["assets"]:
        path = IT / old["path"]
        if old["path"] not in current and path.exists():
            if sha(path.read_bytes()) != old["sha256"]:
                raise ValueError(f"manual change in obsolete generated asset: {path}")
            path.unlink()
    manifest = {"version": 1, "sourceCommit": baseline, "purpose": "integration-fixtures", "assets": sorted(assets, key=lambda a: a["path"])}
    (IT / "manifest.json").write_bytes(encoded(manifest))
    selected = {a["origin"].partition("#")[0] for a in assets}
    inventory = []
    for src in sources:
        disposition = "reference"
        if src in selected:
            disposition = "selected-input"
        elif src.startswith("v3/") or src.endswith("pjm-dbt-model.zip") or src.endswith("finance-dbt-model.zip"):
            disposition = "historical"
        elif "/target/" in src or "/logs/" in src or Path(src).suffix in (".bak", ".pyc", ".gpickle", ".msgpack"):
            disposition = "stale-or-runtime-output"
        elif src.endswith(".test-db1.json"):
            disposition = "environment-bound"
        elif Path(src).suffix in (".py", ".sh", ".js", ".cjs"):
            disposition = "generator-or-test-source"
        elif src.startswith("v4/pjm/dbt_model/") or src.startswith("v4/finance/dbt_model/"):
            disposition = "model-source-reference"
        inventory.append({"path": src, "sha256": sha((S10 / src).read_bytes()), "disposition": disposition})
    (IT / "source-inventory.json").write_bytes(encoded({"sourceCommit": baseline, "files": inventory}))
    domain_layout.generate(IT)
    ods_package.generate(IT, REPO / "services/dts-dbt/macros/dts_schema_only.sql")
    print(f"sync: {len(assets)} assets; reviewed {len(inventory)} original files")


def check(root: Path = IT, origins: bool = False) -> dict:
    manifest = json.loads((root / "manifest.json").read_text())
    packages = {a["origin"]: root / a["path"] for a in manifest["assets"] if a["status"] == "existing-package"}
    for asset in manifest["assets"]:
        assert sha((root / asset["path"]).read_bytes()) == asset["sha256"], f"asset drift: {asset['path']}"
        src, _, member = asset["origin"].partition("#")
        if member:
            with zipfile.ZipFile(packages[src]) as archive:
                assert sha(archive.read(member)) == asset["originSha256"], f"ZIP member drift: {asset['origin']}"
                assert (root / asset["path"]).read_bytes() == archive.read(member), f"ZIP extraction drift: {asset['path']}"
        if origins:
            data = (root.parent / src).read_bytes()
            if member:
                data = zipfile.ZipFile(io.BytesIO(data)).read(member)
            assert sha(data) == asset["originSha256"], f"origin drift: {asset['origin']}"
    pjm = root / "pjm/models/dbt_model"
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
    finance = root / "finance/models/dbt_model"
    assert len(list((finance / "models").rglob("*.sql"))) == 24
    assert not (finance / "target").exists(), "placeholder finance target must be excluded"
    assert len(list((root / "patent/models/dbt_model/models").glob("*.sql"))) == 1
    registry = json.loads((root / "pjm/models/metric-registry.json").read_text())["metrics"]
    assert len(registry) == 93 and {r["code"] for r in registry.values()} == registry.keys()

    row_counts = {}
    source_columns = {v["identifier"]: set(v["columns"]) for v in parsed["sources"].values()}
    csv_files = list((root / "pjm/testdata").rglob("ods_*.csv")) + list((root / "finance/testdata").glob("ods_*.csv"))
    for csv_path in sorted(csv_files):
        table = csv_path.stem
        with csv_path.open(encoding="utf-8-sig", newline="") as stream:
            rows = list(csv.reader(stream))
        xlsx = read_xlsx(csv_path.with_suffix(".xlsx"))
        if table in FINANCE_HEADERS:
            assert xlsx[0] == FINANCE_HEADERS[table], f"finance Excel header mismatch: {table}"
        expected_header = FINANCE.get(table, xlsx[0])
        assert rows[0] == expected_header, f"header mismatch: {table}"
        assert rows[1:] == xlsx[1:], f"CSV/XLSX mismatch: {table}"
        assert len(rows) - 1 == EXPECTED_ROWS[table], f"unexpected rows: {table}"
        assert all(len(row) == len(rows[0]) for row in rows)
        if table in source_columns:
            assert set(rows[0]) <= source_columns[table], f"missing ODS columns: {table}"
        elif table in FINANCE:
            ddl = (finance / "ods_ddl/create_finance_tables.sql").read_text()
            block = re.search(r"CREATE TABLE\s+" + table + r"\s*\((.*?)\);", ddl, re.S)[1]
            columns = [m[1] for line in block.splitlines() if (m := re.match(r"\s*([a-z_]+)\s+[A-Z]+", line))]
            assert rows[0] == columns, f"finance DDL columns mismatch: {table}"
        row_counts[table] = len(rows) - 1
    assert row_counts.keys() == EXPECTED_ROWS.keys()
    for table, sheet in [("ods_eqp_project_info", "项目基本信息"), ("ods_eqp_node_plan_import", "项目节点计划-导入"), ("ods_eqp_payment_plan", "项目付款计划")]:
        customer = read_xlsx(root / "pjm/testdata/eqp/原始信息表.xlsx", sheet)
        assert customer[0] == EQP_HEADERS[table], f"customer sheet header mismatch: {sheet}"
        assert customer[1:] == read_xlsx(root / f"pjm/testdata/eqp/{table}.xlsx")[1:], f"customer sheet data mismatch: {sheet}"

    screens = []
    query_count = 0
    for path in sorted((root / "pjm/screens").rglob("gpmc-*.json")):
        spec = json.loads(path.read_text())
        assert spec["schemaVersion"] == 2, f"unsupported schema: {path}"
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
    tool = root / "pjm/testdata/eqp/tools/node-plan/项目节点计划转换.html"
    assert sha(tool.read_bytes()) == json.loads(tool.with_name(tool.name + ".manifest.json").read_text())["sha256"]
    assert not list(root.rglob("profiles.yml"))
    if origins:
        for source in json.loads((root / "source-inventory.json").read_text())["files"]:
            assert sha((root.parent / source["path"]).read_bytes()) == source["sha256"], f"inventory drift: {source['path']}"
    return {"assets": len(manifest["assets"]), "modelCounts": {"pjmIncludingEqp": 77, "finance": 24, "patent": 1}, "metricCount": 93, "fixtureRows": row_counts, "screens": screens, "sqlQueryCount": query_count, "warehousePlanning": domain_layout.verify(root), "odsStructure": ods_package.verify(root), "scope": "static artifact consistency; runtime results are recorded separately"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["sync", "check"])
    parser.add_argument("--origins", action="store_true", help="also verify original source bytes in s10")
    args = parser.parse_args()
    if args.command == "sync":
        assemble()
    else:
        print(json.dumps(check(origins=args.origins), ensure_ascii=False, indent=2))
