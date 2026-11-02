"""Generate all 18 ODS structure models and build their offline dbt import ZIPs."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import csv
import hashlib
import json
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

from domain_layout import domain_for

TABLE_NAMES = {
    "ods_project_subject_domain_v2": "项目进度信息", "ods_progress_measure_v2": "项目进度跟进措施",
    "ods_quality_issue_v2": "质量问题信息", "ods_quality_measure_v2": "质量跟进措施",
    "ods_tech_state_v2": "技术状态信息", "ods_tech_state_measure_v2": "技术状态跟进措施",
    "ods_risk_info_v2": "项目风险信息", "ods_risk_measure_v2": "风险跟进措施",
    "ods_material_info_v2": "重要物料信息", "ods_budget_v2": "项目预算快照",
    "ods_eqp_project_info": "设备采购项目基本信息", "ods_eqp_node_plan_import": "设备采购节点计划导入",
    "ods_eqp_payment_plan": "设备采购付款计划", "ods_eqp_risk": "设备风险数据", "ods_finance_budget": "项目预算执行",
    "ods_finance_research_fund": "科研项目经费", "ods_finance_contract_balance": "合同辅助余额",
    "ods_finance_aux_balance_personal": "个人辅助余额",
}
TECHNICAL_COLUMNS = ["_dts_source_system", "_dts_source_table", "_dts_import_time", "_dts_batch_id", "_dts_execution_id", "_dts_task_id", "_dts_source_file", "_dts_source_sheet", "_dts_file_hash", "_dts_row_number"]


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def declaration(package: str, csv_path: Path) -> dict:
    with csv_path.open(encoding="utf-8-sig", newline="") as stream:
        rows = list(csv.reader(stream))
    columns = [{"name": "id", "data_type": "bigint", "nullable": False, "identity": True}]
    columns.extend({"name": name, "data_type": "text", "nullable": True} for name in rows[0])
    for name in TECHNICAL_COLUMNS:
        column = {"name": name, "data_type": "timestamp" if name == "_dts_import_time" else "integer" if name == "_dts_row_number" else "text", "nullable": True}
        if name == "_dts_import_time": column["default"] = "CURRENT_TIMESTAMP"
        if name == "_dts_source_system": column["default"] = "EXCEL_SOURCE"
        columns.append(column)
    return {"name": csv_path.stem, "displayName": TABLE_NAMES[csv_path.stem], "domainPackage": package,
            "dataDomainCode": domain_for(package, csv_path.stem, None), "modelType": "SOURCE", "warehouseLayerCode": "ODS_RAW",
            "materialization": "dts_schema_only", "reuseExisting": True, "primaryKeys": ["id"], "columns": columns,
            "businessColumns": rows[0], "fixtureRows": len(rows) - 1,
            "note": "业务字段按原始文本落地；数值、日期和布尔转换由既有 STG 处理。接入绑定模型表后只追加，不改变结构。"}


def generate(root: Path, macro: Path) -> None:
    previous = json.loads((root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json').read_text()) if (root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json').exists() else {"files": []}
    for item in previous["files"]:
        path = root / item["path"]
        if path.exists() and digest(path.read_bytes()) != item["sha256"]:
            raise ValueError(f"ODS generated file changed manually: {path}")
    files = []
    all_tables = set()

    def write(path: Path, value: str | bytes) -> None:
        data = value.encode() if isinstance(value, str) else value
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        files.append({"path": str(path.relative_to(root)), "sha256": digest(data)})

    for package, count in [("pjm", 14), ("finance", 4)]:
        project = root / "../_tools/datagovernance/legacy-inputs" / package / "models/ods/dbt_model"
        tables = [declaration(package, p) for p in sorted((root / package / "testdata").rglob("ods_*.csv"))]
        if len(tables) != count: raise ValueError(f"{package}: expected {count} ODS tables")
        all_tables.update(t["name"] for t in tables)
        write(project / "dbt_project.yml", f"name: s10_{package}_ods\nversion: '1.0.0'\nconfig-version: 2\nprofile: dts\nmodel-paths: [models]\nmacro-paths: [macros]\n")
        write(project / "macros/dts_schema_only.sql", macro.read_bytes())
        schema = {"version": 2, "models": []}
        for table in tables:
            name = table["name"]
            roles = {c["name"]: "KEY" if c["name"] == "id" else "ATTRIBUTE" for c in table["columns"]}
            meta = {"dts": {"modelType": "SOURCE", "layer": "ODS", "domainCode": table["dataDomainCode"], "grain": {"statement": "每行一条原始接入记录，按批次保留", "keys": ["id"]}, "fieldRoles": roles, "technicalOnly": False}}
            config = {"materialized": "dts_schema_only", "alias": name, "dts_ods_landing": True,
                      "dts_reuse_existing": True, "dts_columns": table["columns"], "dts_primary_keys": ["id"],
                      "tags": ["ODS", package, "domain:" + table["dataDomainCode"]], "meta": meta}
            arguments = ", ".join(f"{k}={v!r}" for k, v in config.items())
            select = ",\n".join(f"  cast(null as {c['data_type']}) as {c['name']}" for c in table["columns"])
            write(project / f"models/{name}.sql", "{{ config(" + arguments + ") }}\n\n-- 仅声明空表结构；接入任务负责写入。\nselect\n" + select + "\nwhere false\n")
            columns = [{"name": c["name"], "description": c["name"], "data_type": c["data_type"], **({"tests": ["not_null", "unique"]} if c["name"] == "id" else {})} for c in table["columns"]]
            schema["models"].append({"name": name, "description": table["displayName"], "meta": meta, "columns": columns})
        # JSON is valid YAML and avoids an installation dependency in the fixture generator.
        write(project / "models/schema.yml", json.dumps(schema, ensure_ascii=False, indent=2) + "\n")
        write(project / "ods-tables.json", json.dumps({"version": 1, "domainPackage": package, "tables": tables}, ensure_ascii=False, indent=2) + "\n")
        write(project / "README.md", f"# {package.upper()} ODS 结构模型\n\n本工程含 {count} 张 SOURCE/ODS 模型，无外部来源依赖。先导入并构建这些表，再在数据接入中选择“已有模型表”。\n\n建表宏随包交付。重复构建只核验并复用兼容表；字段、类型、主键或自增配置不一致时阻断，不删除数据。业务字段保持文本，类型转换继续由下游 STG 完成。\n\n模型包仅创建结构，不灌测试数据。包含全部 `_dts_*` 追溯列和自增 id。已有旧版数值列/serial 表可能与本结构不同，需要明确处理，不自动改列。\n")
    if all_tables != TABLE_NAMES.keys(): raise ValueError("ODS definition coverage differs from the 18 fixtures")
    # Remove files the previous run generated and this run did not (renamed or retired tables).
    current = {f["path"] for f in files}
    for item in previous["files"]:
        if item["path"] not in current and (root / item["path"]).exists():
            (root / item["path"]).unlink()
    (root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json').write_text(json.dumps({"version": 1, "runtimeMacroSha256": digest(macro.read_bytes()), "files": sorted(files, key=lambda f: f["path"])}, ensure_ascii=False, indent=2) + "\n")


def verify(root: Path) -> dict:
    manifest = json.loads((root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json').read_text())
    for item in manifest["files"]:
        assert digest((root / item["path"]).read_bytes()) == item["sha256"], "ODS generated file drift: " + item["path"]
    tables = []
    for package, count in [("pjm", 14), ("finance", 4)]:
        project = root / "../_tools/datagovernance/legacy-inputs" / package / "models/ods/dbt_model"
        declared = json.loads((project / "ods-tables.json").read_text())["tables"]
        assert len(declared) == count
        assert sorted(p.stem for p in (project / "models").glob("*.sql")) == sorted(t["name"] for t in declared), "stale ODS model in " + package
        assert digest((project / "macros/dts_schema_only.sql").read_bytes()) == manifest["runtimeMacroSha256"]
        for table in declared:
            assert table["name"] in TABLE_NAMES and table["modelType"] == "SOURCE"
            assert table["primaryKeys"] == ["id"] and table["columns"][0]["identity"] is True
            assert {c["name"] for c in table["columns"]} == set(table["businessColumns"]) | set(TECHNICAL_COLUMNS) | {"id"}
            assert all(c["data_type"] == "text" for c in table["columns"] if c["name"] in table["businessColumns"])
            tables.append(table["name"])
    assert len(tables) == len(set(tables)) == 18
    return {"odsModels": 18, "pjm": 14, "finance": 4, "buildMode": "SCHEMA_ONLY", "writeMode": "existing model target; append only"}


def build(root: Path, dbt: str, packages: tuple[str, ...] = ("pjm", "finance")) -> None:
    repo = _ASSET_REPO
    if repo != Path("/opt/prod/s10/v2.2.3"): raise ValueError("formal build requires /opt/prod/s10/v2.2.3")
    if subprocess.check_output(["git", "branch", "--show-current"], cwd=repo, text=True).strip() != "v2.2.3": raise ValueError("formal build requires v2.2.3")
    if subprocess.check_output(["git", "status", "--porcelain"], cwd=repo, text=True).strip(): raise ValueError("commit all source changes before formal ZIP build")
    verify(root)
    assert json.loads((root / '../_tools/datagovernance/legacy-inputs/catalog/ods-manifest.json').read_text())["runtimeMacroSha256"] == digest((repo / "services/dts-dbt/macros/dts_schema_only.sql").read_bytes()), "sync generated ODS macros before formal build"
    source_sha = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    outputs = []
    with tempfile.TemporaryDirectory(prefix="s10-ods-package-") as temporary:
        temp = Path(temporary)
        profiles = temp / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text("dts:\n  target: parse\n  outputs:\n    parse:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: schema_parse\n      password: unused\n      dbname: schema_parse\n      schema: public\n      threads: 1\n")
        for package in packages:
            source = root / "../_tools/datagovernance/legacy-inputs" / package / "models/ods/dbt_model"
            project = temp / package
            shutil.copytree(source, project)
            subprocess.run([dbt, "parse", "--project-dir", str(project), "--profiles-dir", str(profiles), "--no-partial-parse", "--no-use-colors"], check=True)
            manifest = json.loads((project / "target/manifest.json").read_text())
            assert manifest["metadata"]["dbt_version"] == "1.10.22", "formal ODS packages require dbt-core 1.10.22"
            expected = 14 if package == "pjm" else 4
            assert sum(n["resource_type"] == "model" for n in manifest["nodes"].values()) == expected
            assert not manifest["sources"]
            (project / "package-contract.json").write_text(json.dumps({"version": 1, "sourceCommit": source_sha, "models": expected, "sources": 0, "buildMode": "SCHEMA_ONLY", "dbtVersion": manifest["metadata"]["dbt_version"], "runtimeMacroSha256": digest((source / "macros/dts_schema_only.sql").read_bytes())}, indent=2) + "\n")
            path = temp / f"{package}-ods-model.zip"
            with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
                for file in sorted(project.rglob("*")):
                    if not file.is_file(): continue
                    relative = file.relative_to(project)
                    if "logs" in relative.parts or ("target" in relative.parts and str(relative) != "target/manifest.json"): continue
                    archive.write(file, str(relative))
            outputs.append((package, path.read_bytes()))
    for package, data in outputs:
        path = root / "../_tools/datagovernance/legacy-inputs" / package / "models/ods" / f"{package}-ods-model.zip"
        path.write_bytes(data)
        path.with_name(path.name + ".sha256").write_text(digest(data) + "  " + path.name + "\n")
    # Each package records its own source commit, so one package can be rebuilt without touching the other's ZIP.
    previous = json.loads((root / '../_tools/datagovernance/legacy-inputs/catalog/ods-release.json').read_text()) if (root / '../_tools/datagovernance/legacy-inputs/catalog/ods-release.json').exists() else {"packages": []}
    entries = {p["domainPackage"]: {**p, "sourceCommit": p.get("sourceCommit", previous.get("sourceCommit"))} for p in previous["packages"]}
    for p, data in outputs:
        entries[p] = {"domainPackage": p, "path": f"{p}/models/ods/{p}-ods-model.zip", "sha256": digest(data), "models": 14 if p == "pjm" else 4, "sourceCommit": source_sha}
    release = {"packages": [entries[p] for p in ("pjm", "finance") if p in entries]}
    (root / '../_tools/datagovernance/legacy-inputs/catalog/ods-release.json').write_text(json.dumps(release, ensure_ascii=False, indent=2) + "\n")


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["build", "check"])
    parser.add_argument("--dbt", default="dbt")
    parser.add_argument("--package", choices=["pjm", "finance"], action="append", help="rebuild only these packages (default: both)")
    args = parser.parse_args()
    root = ASSETS
    if args.command == "build": build(root, args.dbt, tuple(args.package or ("pjm", "finance")))
    else: print(json.dumps(verify(root), ensure_ascii=False, indent=2))
