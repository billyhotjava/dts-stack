"""Write the ODS declaration of 科研采购合同执行情况 (ods_finance_research_contract) from its test CSV header.

The legacy finance ODS archive (legacy-inputs/finance/models/ods/finance-ods-model.zip) is sealed and keeps its four
tables. This table is an extension next to the finance models: the same layout as ods_package.py writes (text business
columns, generated id, _dts_* trace columns), so build_other_domain_packages.py and FileOdsContractTest normalise it
the same way as the other four.

Usage: python3 build_research_contract_ods.py          # rewrites extensions/research-contract/ods/*
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
from asset_paths import ASSETS

import csv
import json

from ods_package import TECHNICAL_COLUMNS

NAME = "ods_finance_research_contract"
DISPLAY = "科研采购合同执行情况"
CSV = ASSETS / "02-ingestion/finance" / (NAME + ".csv")
OUT = ASSETS / "03-modeling/finance/extensions/research-contract/ods"


def columns(header: list[str]) -> list[dict]:
    result = [{"name": "id", "data_type": "bigint", "nullable": False, "identity": True}]
    result.extend({"name": name, "data_type": "text", "nullable": True} for name in header)
    for name in TECHNICAL_COLUMNS:
        column = {"name": name, "data_type": "timestamp" if name == "_dts_import_time" else
                  "integer" if name == "_dts_row_number" else "text", "nullable": True}
        if name == "_dts_import_time":
            column["default"] = "CURRENT_TIMESTAMP"
        if name == "_dts_source_system":
            column["default"] = "EXCEL_SOURCE"
        result.append(column)
    return result


def main() -> None:
    with CSV.open(encoding="utf-8-sig", newline="") as stream:
        rows = list(csv.reader(stream))
    header, fields = rows[0], columns(rows[0])
    roles = {c["name"]: "KEY" if c["name"] == "id" else "ATTRIBUTE" for c in fields}
    meta = {"dts": {"modelType": "SOURCE", "layer": "ODS", "domainCode": "FINANCE",
                    "grain": {"statement": "每行一条原始接入记录，按批次保留", "keys": ["id"]},
                    "fieldRoles": roles, "technicalOnly": False}}
    config = {"materialized": "dts_schema_only", "alias": NAME, "dts_ods_landing": True, "dts_reuse_existing": True,
              "dts_columns": fields, "dts_primary_keys": ["id"], "tags": ["ODS", "finance", "domain:FINANCE"], "meta": meta}
    select = ",\n".join(f"  cast(null as {c['data_type']}) as {c['name']}" for c in fields)
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / (NAME + ".sql")).write_text("{{ config(" + ", ".join(f"{k}={v!r}" for k, v in config.items()) + ") }}\n\n"
                                       "-- 仅声明空表结构；接入任务负责写入。\nselect\n" + select + "\nwhere false\n")
    schema = {"version": 2, "models": [{"name": NAME, "description": DISPLAY, "meta": meta, "columns": [
        {"name": c["name"], "description": c["name"], "data_type": c["data_type"],
         **({"tests": ["not_null", "unique"]} if c["name"] == "id" else {})} for c in fields]}]}
    # JSON is valid YAML, as in the legacy ODS archive's schema.yml.
    (OUT / (NAME + ".yml")).write_text(json.dumps(schema, ensure_ascii=False, indent=2) + "\n")
    table = {"name": NAME, "displayName": DISPLAY, "domainPackage": "finance", "dataDomainCode": "FINANCE",
             "modelType": "SOURCE", "warehouseLayerCode": "ODS_RAW", "materialization": "dts_schema_only",
             "reuseExisting": True, "primaryKeys": ["id"], "columns": fields, "businessColumns": header,
             "fixtureRows": len(rows) - 1,
             "note": "业务字段按原始文本落地；年份、金额转换由 STG 处理。接入绑定模型表后只追加，不改变结构。"}
    (OUT / "ods-tables.json").write_text(json.dumps({"version": 1, "domainPackage": "finance", "tables": [table]},
                                                    ensure_ascii=False, indent=2) + "\n")


if __name__ == "__main__":
    main()
