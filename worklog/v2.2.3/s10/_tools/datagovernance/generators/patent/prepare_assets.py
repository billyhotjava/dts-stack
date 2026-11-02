"""Generate the patent Excel landing definitions and data-bound screen from committed source."""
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
import importlib.util
import io
import json
import shutil
import sys
from pathlib import Path
import yaml
HERE = ASSETS
IT = ASSETS
REPO = _ASSET_REPO
sys.path.insert(0, str(IT))
from manage import read_xlsx
from file_ods_contract import require_contract
HEADERS = ["序号", "专利名称（中文）", "专利类型", "专利号", "申请日", "授权日",
           "首次公开日", "专利权人", "发明人", "部门", "代理公司", "状态"]
FIELDS = ["seq_no", "patent_name", "patent_type", "patent_no", "application_date", "authorization_date",
          "first_publication_date", "patentee", "inventors", "department_name", "agency_name", "patent_status"]

def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")

def prepare_landing():
    source = HERE / "02-ingestion/patent/9259_专利测试数据_20260204.xlsx"
    rows = read_xlsx(source, "Sheet1")
    if rows[0] != HEADERS:
        raise ValueError("Sheet1 columns changed; review the file mapping")
    csv_data = io.StringIO(newline="")
    writer = csv.writer(csv_data)
    writer.writerow(FIELDS)
    writer.writerows(rows[1:])
    (HERE / "02-ingestion/patent/ods_patent_register.csv").write_bytes(csv_data.getvalue().encode("utf-8-sig"))
    write_json(HERE / "02-ingestion/patent/excel-mapping.json", {
        "version": 1, "fileName": source.name, "sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "sheetName": "Sheet1", "headerRow": 1, "targetTable": "ods_patent_register",
        "autoId": True, "loadMode": "APPEND", "rowCount": len(rows) - 1,
        "columns": [{"source": s, "target": t, "type": "string"} for s, t in zip(HEADERS, FIELDS)],
        "excludedSheets": ["Sheet2"], "note": "保留原始文本；Sheet2 无业务表头，不重复接入。"})
    contract = require_contract()
    cols = [{"name": "id", "data_type": "bigint", "nullable": False, "identity": True}]
    cols += [{"name": f, "data_type": contract["businessStringType"], "nullable": True} for f in FIELDS]
    cols += [dict(c, **({"default": "CURRENT_TIMESTAMP"} if c["name"] == "_dts_import_time" else {}))
             for c in contract["technicalColumns"]]
    return cols

def model_meta(name, kind, layer, columns, key, upstream=()):
    dts = {"domainCode": "PATENT", "layer": layer, "technicalOnly": kind == "TECHNICAL"}
    if kind != "TECHNICAL":
        dts.update(modelType=kind, grain={"statement": {
            "ods_patent_register": "每行一条文件接入记录，保留原始批次",
            "dim_patent_lifecycle_status": "每个专利生命周期状态编码一行",
            "dim_patent_type": "每个专利类型稳定编码一行",
            "biz_dwd_patent_register": "每个专利号保留最新接入记录；缺号记录独立保留并提示",
            "biz_dws_patent_monthly": "每月、申请年度、部门、专利类型一行",
            "biz_ads_patent_board": "每件专利一行的大屏查询数据"}[name], "keys": [key]},
            fieldRoles={c["name"]: "KEY" if c["name"] == key else
                        "MEASURE" if c["name"].endswith("_count") else "ATTRIBUTE" for c in columns})
        if upstream:
            dts["sourceRefs"] = [{"kind": "DBT_MODEL", "ref": "model.patent_reverse_model." + n, "layer": l}
                                 for n, l in upstream]
        if kind == "DIMENSION":
            dts.update(dimensionStrategy="STATIC_VALUES",
                       dimensionDefinitionCode="dim_" + hashlib.md5(name.encode()).hexdigest(),
                       dimensionDefinition={"name": "专利类型", "abbreviation": "专利类型",
                                            "definition": "按正式 Excel 原表四类分别统计，不推断合并。",
                                            "attributes": [
                                                {"code": c["name"].upper(), "name": c["description"],
                                                 "definition": c["description"], "primaryKey": c["name"] == key,
                                                 "standardRef": None, "standardVersion": None, "order": i + 1}
                                                for i, c in enumerate(columns)]})
    return {"dts": dts}

def prepare_models(columns):
    project = HERE / "03-modeling/patent/dbt"
    for folder in ["models/ods", "models/stg", "models/dim", "models/dwd", "models/dws", "models/ads", "macros", "tests"]:
        (project / folder).mkdir(parents=True, exist_ok=True)
    config = {"materialized": "dts_schema_only", "alias": "ods_patent_register", "dts_ods_landing": True,
              "dts_reuse_existing": True, "dts_columns": columns, "dts_primary_keys": ["id"],
              "tags": ["ODS", "patent", "domain:PATENT"],
              "meta": model_meta("ods_patent_register", "SOURCE", "ODS", columns, "id")}
    body = "{{ config(" + ", ".join(k + "=" + repr(v) for k, v in config.items()) + ") }}\n\n"
    body += "-- 接入层仅声明空表结构；数据由文件接入写入，重复构建不得清空。\nselect\n"
    body += ",\n".join("  cast(null as " + c["data_type"] + ") as " + c["name"] for c in columns) + "\nwhere false\n"
    (project / "models/ods/ods_patent_register.sql").write_text(body)
    write_json(project / "ods-tables.json", {"version": 1, "domainPackage": "patent", "tables": [{
        "name": "ods_patent_register", "displayName": "专利离线台账", "domainPackage": "patent",
        "dataDomainCode": "PATENT", "modelType": "SOURCE", "warehouseLayerCode": "ODS_RAW",
        "materialization": "dts_schema_only", "reuseExisting": True, "primaryKeys": ["id"],
        "columns": columns, "businessColumns": FIELDS, "fixtureRows": 100,
        "note": "Sheet1 全部 12 列按原始文本落地，保留接入技术字段。"}]})
    for name in ["dts_schema_only.sql", "ensure_date_helpers.sql"]:
        shutil.copyfile(REPO / "services/dts-dbt/macros" / name, project / "macros" / name)
    old = HERE / "../_tools/datagovernance/legacy-inputs/patent/models/dbt_model/models/dim_patent_lifecycle_status.sql"
    shutil.copyfile(old, project / "models/dim" / old.name)
    old_schema = yaml.safe_load((old.parent / "patent_models.yml").read_text())["models"][0]
    # Keep the existing lifecycle definition identity and column bindings.
    models = [old_schema]
    definitions = {
        "ods_patent_register": ("SOURCE", "ODS", "id", columns, []),
        "stg_patent__register": ("TECHNICAL", "STG", "ods_id", STG_COLS, []),
        "dim_patent_type": ("DIMENSION", "DWD", "patent_type_code", TYPE_COLS, []),
        "biz_dwd_patent_register": ("FACT", "DWD", "patent_key", DWD_COLS, [("ods_patent_register", "ODS")]),
        "biz_dws_patent_monthly": ("SUMMARY", "DWS", "patent_month_key", MONTH_COLS, [("biz_dwd_patent_register", "DWD")]),
        "biz_ads_patent_board": ("APPLICATION", "ADS", "patent_key", ADS_COLS, [("biz_dwd_patent_register", "DWD")]),
    }
    for name, (kind, layer, key, cols, upstream) in definitions.items():
        annotated = []
        for c in cols:
            c = dict(c)
            if c["name"] == key:
                c["data_tests"] = ["unique", "not_null"]
            if kind == "DIMENSION":
                c["config"] = {"meta": {"dts": {"dimensionAttributeCode": c["name"].upper()}}}
            annotated.append(c)
        models.append({"name": name, "description": DESCRIPTIONS[name],
                       "config": {"meta": model_meta(name, kind, layer, cols, key, upstream)},
                       "columns": annotated})
    import quality_warn
    quality_warn.warn_document({"models": models}, {"downgraded": 0, "alreadyWarn": 0})
    (project / "models/schema.yml").write_text(yaml.safe_dump({"version": 2, "models": models}, allow_unicode=True, sort_keys=False))
    project_config = {"name": "patent_reverse_model", "version": "2.0.0", "config-version": 2, "profile": "dts",
                      "model-paths": ["models"], "macro-paths": ["macros"], "test-paths": ["tests"],
                      "clean-targets": ["target", "dbt_packages"], "on-run-start": ["{{ ensure_date_helpers() }}"],
                      "models": {"patent_reverse_model": {"+tags": ["domain:PATENT", "patent"], "+materialized": "table",
                                                          "stg": {"+materialized": "view"}, "ads": {"+materialized": "view"}}}}
    (project / "dbt_project.yml").write_text(yaml.safe_dump(project_config, allow_unicode=True, sort_keys=False))

def cols(items):
    return [{"name": name, "data_type": typ, "description": description} for name, typ, description in items]
TYPE_COLS = cols([("patent_type_code", "text", "专利类型稳定编码"), ("patent_type_name", "text", "原表类型显示名称"),
                  ("source_value", "text", "原始类型映射值"), ("type_order", "integer", "类型显示顺序")])
STG_COLS = cols([("ods_id", "bigint", "原始接入记录 ID")] +
    [(f, "text", h) for f, h in zip(FIELDS, HEADERS) if f not in {"application_date", "authorization_date", "first_publication_date"}] +
    [(f + "_raw", "text", h + "原始值") for f, h in [("application_date", "申请日"), ("authorization_date", "授权日"), ("first_publication_date", "首次公开日")]] +
    [(f, "date", h) for f, h in [("application_date", "申请日"), ("authorization_date", "授权日"), ("first_publication_date", "首次公开日")]] +
    [("import_time", "timestamp", "接入时间"), ("source_file", "text", "来源文件"), ("source_sheet", "text", "来源工作表")])
DWD_COLS = cols([("patent_key", "text", "专利稳定键"), ("ods_id", "bigint", "最新原始记录 ID"),
 ("patent_no", "text", "专利号"), ("patent_name", "text", "专利名称"), ("patent_type_code", "text", "专利类型稳定编码"),
 ("patent_type_name", "text", "专利类型名称"), ("patent_type_raw", "text", "原始专利类型"),
 ("patent_status_code", "text", "生命周期状态稳定编码"), ("patent_status_name", "text", "生命周期状态名称"),
 ("patent_status_raw", "text", "原始专利状态"), ("department_name", "text", "部门"),
 ("patentee", "text", "专利权人"), ("inventors", "text", "发明人原始名单"), ("agency_name", "text", "代理公司"),
 ("application_date", "date", "申请日"), ("authorization_date", "date", "授权日"),
 ("first_publication_date", "date", "首次公开日"), ("is_authorized", "boolean", "授权日有效且非空"),
 ("is_accepted_pending", "boolean", "当前已受理且未填授权日"), ("is_quality_issue", "boolean", "是否存在待核对事项"),
 ("quality_issue", "text", "待核对事项说明"), ("source_record_count", "bigint", "同专利号原始记录数"),
 ("import_time", "timestamp", "接入时间"), ("source_file", "text", "来源文件"), ("source_sheet", "text", "来源工作表")])
MONTH_COLS = cols([("patent_month_key", "text", "月度汇总稳定键"), ("event_month", "date", "事件月份"),
 ("application_year", "integer", "申请年度"), ("department_name", "text", "部门"), ("patent_type_code", "text", "专利类型编码"),
 ("application_count", "bigint", "当月申请数量"), ("authorization_count", "bigint", "当月授权数量"),
 ("publication_count", "bigint", "当月首次公开日期数量")])
ADS_COLS = DWD_COLS + cols([("application_year", "integer", "申请年度"), ("authorization_year", "integer", "授权年度"),
                           ("publication_year", "integer", "首次公开年度")])
DESCRIPTIONS = {"ods_patent_register": "专利离线 Excel 原始接入表", "stg_patent__register": "专利文本与日期清洗，保留原值",
 "dim_patent_type": "专利类型：按原表四类分别统计", "biz_dwd_patent_register": "专利最新台账与待核对事项",
 "biz_dws_patent_monthly": "按实际事件日期汇总申请、授权和首次公开数量",
 "biz_ads_patent_board": "专利大屏查询明细；年度表示申请年度，不表示历史状态快照"}

def main():
    prepare_models(prepare_landing())

if __name__ == "__main__":
    main()
