#!/usr/bin/env python3
"""Generate the dbt contracts of the equipment-procurement (eqp) models.

eqp = equipment: the 设备采购跟踪 domain added for the customer report 项目1014.
Column names and types come from the relations verified by a real ``dbt build``
(``table|column|data_type`` lines, e.g. exported from information_schema), so the
enforced contracts match what the warehouse actually produced. Model semantics
(``meta.dts``) are declared below. 设备编号/名称即任务编号/名称（task_*） and consumed by reverse-modeling import.

Usage: sync_eqp_contracts.py <columns.psv>
"""

from __future__ import annotations

import sys
from collections import OrderedDict
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
STG_FILE = ROOT / "models" / "eqp_stg.yml"
SCHEMA_FILE = ROOT / "models" / "eqp_schema.yml"
OVERRIDE_SOURCE = "PJM dbt package contract v2.2.3 / eqp 2026-10"
SOURCE_PREFIX = "source.pm_analytics_v3.pm_ods_eqp."

MODEL_DESCRIPTIONS = {
    "stg_eqp__project_info": "设备采购任务基本信息 STG：类型转换 + 占位符收敛 + 任务层级还原（最多 6 级，task_path 供子树判断）",
    "stg_eqp__node_plan": "设备采购节点计划 STG：\"项目节点计划-导入\"长表，每行一个任务 × 节点，日期解析与节点名称规范化",
    "stg_eqp__payment_plan": "设备采购付款计划 STG：付款比例统一为百分数，日期解析",
    "dim_eqp_milestone": "设备采购标准节点维度（7 个节点，稳定 ID + 中文标签 + 阶段）",
    "dim_eqp_milestone_status": "设备采购节点执行状态维度（按期完成/逾期完成/逾期未完成/临期/未到期/未排计划）",
    "biz_dwd_eqp_device": "设备采购任务台账 — 设备即任务，层级、责任单位、后墙时间与各任务自己的金额填报值（万元）",
    "biz_dwd_eqp_milestone": "设备采购节点事实表 — 任务 × 7 个标准节点，计划开始/计划完成/实际开始（推算）/实际完成/状态",
    "biz_dwd_eqp_payment": "设备采购付款事实表 — 付款节点、比例、计划/实付金额与状态",
    "biz_dws_eqp_task_rollup": "任务逐级汇总 — 金额从最小节点累加到上级，节点计数按子树合并",
    "biz_dws_eqp_device_monthly": "任务 × 计划月份 节点汇总 — 还原客户原始表按月排节点的格子",
    "biz_dws_eqp_milestone_progress": "节点进度汇总 — 一级任务 × 责任单位 × 标准节点",
    "biz_dws_eqp_payment_monthly": "付款月度汇总 — 一级任务 × 责任单位 × 月份，计划与实付金额",
    "biz_ads_eqp_tracking_board": "设备采购跟踪台账（应用表）— 全层级任务，金额与节点逐级汇总，7 节点计划/实际/状态",
    "biz_ads_eqp_kpi": "设备采购核心指标（应用表）— 全部与每个一级任务各一行",
}

# Dimension definitions are create-only on the platform: keep these two names identical to the published
# definitions (2026-10-14 first import); new status values live in the SQL rows, not in the definition.
DIMENSIONS = {
    # name: (domain, dimensionDefinitionCode, key, grain statement)
    "dim_eqp_milestone": ("Domain_Prj", "dim_3f6c0b8e2a7d4c51b9e04d7a6c2f1e85", "milestone_id", "每行一个设备采购标准节点"),
    "dim_eqp_milestone_status": ("Domain_Prj", "dim_8a1d5e7c3b9f4a26a0c7e5d2b4f61c93", "status_id", "每行一个设备采购节点执行状态"),
}

FACTS = {
    "biz_dwd_eqp_device": {
        "domain": "Domain_Prj",
        "source": "eqp_project_info",
        "keys": ["task_id"],
        "grain": "每行代表一个设备采购任务（设备即任务，含设备类别、分系统、设备、子设备各层级）",
        "shape": "ACCUMULATING_SNAPSHOT",
        "time_type": "MILESTONE_DATES",
        "time_fields": ["capability_deadline"],
        "measures": ["days_to_deadline", "approved_amount", "contract_amount", "paid_amount", "unpaid_amount",
                     "deduction_amount", "payment_rate", "contract_to_approved_rate"],
    },
    "biz_dwd_eqp_milestone": {
        "domain": "Domain_Prj",
        "source": ["eqp_node_plan_import", "eqp_project_info"],
        "keys": ["milestone_record_id"],
        "grain": "每行代表一个任务的一个标准采购节点（每个任务固定 7 行）",
        "shape": "ACCUMULATING_SNAPSHOT",
        "time_type": "MILESTONE_DATES",
        "time_fields": ["plan_start_date", "plan_finish_date", "actual_start_date", "actual_finish_date"],
        "measures": ["delay_days", "days_to_plan"],
    },
    "biz_dwd_eqp_payment": {
        "domain": "FINANCE",
        "source": ["eqp_payment_plan", "eqp_project_info"],
        "keys": ["payment_id"],
        "grain": "每行代表一个任务的一个付款节点",
        "shape": "ACCUMULATING_SNAPSHOT",
        "time_type": "MILESTONE_DATES",
        "time_fields": ["plan_payment_date", "actual_payment_date"],
        "measures": ["payment_ratio_pct", "contract_amount", "plan_payment_amount", "actual_payment_amount", "delay_days"],
    },
}

SUMMARIES = {
    "biz_dws_eqp_task_rollup": ("Domain_Prj", ["task_no"], "每行代表一个任务及其全部下级的逐级汇总"),
    "biz_dws_eqp_device_monthly": ("Domain_Prj", ["period_month", "task_no"], "每行代表一个任务在一个计划月份的节点汇总"),
    "biz_dws_eqp_milestone_progress": ("Domain_Prj", ["root_task_no", "resp_unit", "milestone_code"], "每行代表一个一级任务、责任单位在一个标准节点上的进度汇总"),
    "biz_dws_eqp_payment_monthly": ("FINANCE", ["period_month", "root_task_no", "resp_unit"], "每行代表一个一级任务、责任单位在一个月份的付款汇总"),
}

APPLICATIONS = {
    "biz_ads_eqp_tracking_board": ("Domain_Prj", ["task_id"], "设备采购跟踪大屏 — 分层甘特与跟踪明细"),
    "biz_ads_eqp_kpi": ("Domain_Prj", ["scope_code"], "设备采购跟踪大屏 — 核心指标"),
}

# Data rules beyond grain keys: a NULL level means a missing parent or a hierarchy deeper than the 6 levels unfolded.
EXTRA_TESTS = {
    ("stg_eqp__project_info", "task_no"): [{"unique": {"config": {"severity": "error"}}}],
    ("biz_dwd_eqp_device", "level_no"): [{"not_null": {"config": {"severity": "error"}}}],
    ("biz_dwd_eqp_milestone", "status_code"): [{"accepted_values": {"arguments": {"values": ["DONE_ON_TIME", "DONE_LATE", "OVERDUE", "DUE_SOON", "PENDING", "NOT_REQUIRED", "DATA_ERROR"]}, "config": {"severity": "error"}}}],
    ("stg_eqp__node_plan", "node_name"): [{"accepted_values": {"arguments": {"values": ["发布公示", "完成招标", "合同签署", "设备到货", "设备测试投入使用", "设备验收", "档案归档"]}, "config": {"severity": "error"}}}],
}

# Integer columns that order or classify rows rather than measure anything.
ORDINAL_ATTRIBUTES = {"level_no", "display_order", "milestone_seq", "status_rank", "source_row_id", "source_row_num", "payment_seq",
                      "child_cnt", "import_row_cnt"}

LABELS = {
    "source_row_id": "源记录行标识", "source_table": "源表", "source_system": "源系统", "imported_at": "源导入时间",
    "source_imported_at": "源导入时间", "source_row_num": "源 Excel 行号", "etl_time": "加工时间", "as_of_date": "统计基准日",
    "seq_no": "序号", "parent_task_no": "父任务编号（父设备编号）", "task_no": "任务编号（设备编号）", "task_name": "任务名称（设备名称）",
    "task_id": "任务标识", "level_no": "层级（1 设备类别 / 2 分系统 / 3 设备 / 4~6 子设备）", "level_label": "层级名称",
    "is_leaf": "是否叶子任务", "child_cnt": "直接下级数", "task_path": "任务层级路径（编号）", "task_name_path": "任务层级路径（名称）",
    "root_task_no": "一级任务编号", "root_task_name": "一级任务名称",
    "subsystem_no": "分系统编号", "subsystem_name": "分系统名称", "parent_task_name": "父任务名称",
    "display_order": "原表显示顺序", "resp_unit": "责任单位", "resp_person": "责任人",
    "capability_deadline": "科工局形成能力要求时间（项目后墙时间）", "days_to_deadline": "距后墙时间天数",
    "parent_capability_deadline": "上级后墙时间", "is_deadline_after_parent": "后墙时间是否晚于上级",
    "approved_amount": "批复金额（万元）", "contract_amount": "合同金额（万元）", "paid_amount": "已付款金额（万元）",
    "unpaid_amount": "未付款金额（万元）", "deduction_amount": "扣款金额（万元）", "is_unpaid_derived": "未付款是否为补算值",
    "payment_rate": "付款进度（%）", "contract_to_approved_rate": "合同占批复比例（%）",
    "approved_amount_reported": "批复金额上级填报值（万元）", "contract_amount_reported": "合同金额上级填报值（万元）",
    "paid_amount_reported": "已付款金额上级填报值（万元）", "unpaid_amount_reported": "未付款金额上级填报值（万元）",
    "deduction_amount_reported": "扣款金额上级填报值（万元）", "approved_amount_diff": "批复金额填报与汇总差额（万元）",
    "contract_amount_diff": "合同金额填报与汇总差额（万元）", "paid_amount_diff": "已付款金额填报与汇总差额（万元）",
    "unpaid_amount_diff": "未付款金额填报与汇总差额（万元）", "deduction_amount_diff": "扣款金额填报与汇总差额（万元）",
    "has_amount_conflict": "上级填报金额是否与下级汇总不一致",
    "approved_contrib": "批复金额贡献值（万元，本任务计入汇总的部分）", "contract_contrib": "合同金额贡献值（万元）",
    "paid_contrib": "已付款金额贡献值（万元）", "unpaid_contrib": "未付款金额贡献值（万元）", "deduction_contrib": "扣款金额贡献值（万元）", "has_data_issue": "是否存在数据问题",
    "milestone_id": "节点标识", "code": "标准编码", "label": "标准名称", "milestone_seq": "节点顺序",
    "stage_code": "阶段编码", "stage_label": "阶段名称", "is_contract_gate": "是否合同关口", "is_delivery_gate": "是否交付关口",
    "status_id": "状态标识", "is_completed": "是否已完成", "is_overdue": "是否逾期", "status_rank": "严重程度序号",
    "color_hint": "展示色", "milestone_record_id": "节点记录标识", "milestone_code": "节点编码", "milestone_label": "节点名称",
    "node_name": "节点名称（规范化）", "node_name_raw": "节点名称（原值）", "is_required": "是否需要该节点（有计划完成时间）",
    "plan_start_date": "计划开始时间（上一需要节点计划完成；首节点为计划完成前 30 天）", "plan_finish_date": "计划完成时间",
    "actual_start_date": "实际开始时间（推算：上一需要节点实际完成）", "actual_finish_date": "实际完成时间",
    "plan_month": "计划完成月份", "actual_month": "实际完成月份", "status_code": "状态编码", "status_label": "状态名称",
    "is_overdue_completed": "是否逾期完成", "is_overdue_open": "是否逾期未完成", "is_open": "是否未完成",
    "is_in_progress": "是否进行中", "is_next_milestone": "是否下一待完成节点", "is_data_error": "是否数据异常（无计划有实际）",
    "is_sequence_anomaly": "是否顺序异常（上一节点未完成本节点已完成）", "is_plan_order_anomaly": "计划完成是否早于上一节点",
    "import_row_cnt": "导入行数（大于 1 为重复导入）", "delay_days": "延期天数", "days_to_plan": "距计划完成天数",
    "payment_id": "付款记录标识", "payment_seq": "付款序号", "payment_node_name": "付款节点名称",
    "payment_condition": "付款条件", "payment_ratio_pct": "付款比例（%）", "plan_payment_amount": "计划付款金额（万元）",
    "actual_payment_amount": "实付金额（万元）", "plan_payment_date": "计划付款日期", "actual_payment_date": "实际付款日期",
    "plan_payment_month": "计划付款月份", "actual_payment_month": "实际付款月份", "payment_status_code": "付款状态编码",
    "payment_status_label": "付款状态", "is_paid": "是否已付",
    "period_month": "统计月份", "planned_milestone_cnt": "需要的节点数", "completed_cnt": "已完成节点数",
    "done_late_cnt": "逾期完成节点数", "overdue_open_cnt": "逾期未完成节点数", "milestone_labels": "当月节点",
    "worst_status_code": "最严重状态编码", "worst_status_label": "最严重状态", "planned_cnt": "需要的节点数",
    "on_time_cnt": "按期完成节点数", "due_soon_cnt": "临期节点数", "pending_cnt": "未到期节点数",
    "plan_amount": "计划付款金额（万元）", "actual_amount": "实付金额（万元）", "plan_item_cnt": "计划付款笔数",
    "paid_item_cnt": "实付笔数", "leaf_task_cnt": "叶子任务数", "completed_milestone_cnt": "已完成节点数",
    "overdue_milestone_cnt": "逾期未完成节点数", "due_soon_milestone_cnt": "临期节点数",
    "done_late_milestone_cnt": "逾期完成节点数", "data_error_milestone_cnt": "数据异常节点数", "milestone_progress_rate": "节点完成率（%）",
    "current_stage_label": "当前阶段（最近完成节点）", "next_milestone_label": "下一节点",
    "next_milestone_plan_date": "下一节点计划完成时间", "health_code": "健康状态编码", "health_label": "健康状态",
    "scope_code": "统计范围编码", "scope_label": "统计范围", "task_cnt": "任务数（叶子）",
    "contract_signed_cnt": "已签合同任务数", "arrived_cnt": "已到货任务数", "accepted_cnt": "已验收任务数",
    "archived_cnt": "已归档任务数", "lagging_task_cnt": "滞后任务数", "watch_task_cnt": "关注任务数",
    "contract_sign_rate": "合同签署率（%）", "on_time_completion_rate": "节点按期完成率（%）",
}
MILESTONE_NAMES = {"publish": "发布公示", "bid": "完成招标", "contract": "合同签署", "arrival": "设备到货",
                   "test": "设备测试投入使用", "accept": "设备验收", "archive": "档案归档"}


def label(column: str) -> str:
    if column in LABELS:
        return LABELS[column]
    for code, name in MILESTONE_NAMES.items():
        for suffix, text in (("_plan_date", "计划完成时间"), ("_actual_date", "实际完成时间"), ("_status", "状态")):
            if column == code + suffix:
                return f"{name}{text}"
    raise SystemExit(f"missing label for column {column}")


def semantic_spec(name: str) -> dict:
    base = {"overrideSource": OVERRIDE_SOURCE, "technicalOnly": False}
    if name.startswith("stg_eqp__"):
        return {**base, "modelType": "STG", "layer": "STG", "technicalOnly": True}
    if name in DIMENSIONS:
        domain, definition, key, statement = DIMENSIONS[name]
        return {**base, "modelType": "DIMENSION", "layer": "DWD", "grain": {"statement": statement, "keys": [key]},
                "domainCode": domain, "consumptionScenarios": ["设备采购节点标准化与事实关联"], "fieldRoles": {},
                "dimensionStrategy": "STATIC_DBT_SQL_TYPE_1", "dimensionDefinitionCode": definition}
    if name in FACTS:
        spec = FACTS[name]
        return {**base, "modelType": "FACT", "layer": "DWD", "grain": {"statement": spec["grain"], "keys": spec["keys"]},
                "factShape": spec["shape"], "timeSemantics": {"type": spec["time_type"], "fields": spec["time_fields"]},
                "domainCode": spec["domain"], "sourceRefs": [{"kind": "TABLE", "ref": SOURCE_PREFIX + src, "layer": "ODS"}
                               for src in ([spec["source"]] if isinstance(spec["source"], str) else spec["source"])],
                "fieldRoles": {}}
    if name in SUMMARIES:
        domain, keys, statement = SUMMARIES[name]
        return {**base, "modelType": "SUMMARY", "layer": "DWS", "grain": {"statement": statement, "keys": keys},
                "domainCode": domain, "fieldRoles": {}}
    if name in APPLICATIONS:
        domain, keys, scenario = APPLICATIONS[name]
        return {**base, "modelType": "APPLICATION", "layer": "ADS",
                "grain": {"statement": " + ".join(keys) + " 唯一确定一行输出", "keys": keys},
                "domainCode": domain, "consumptionScenarios": [scenario], "fieldRoles": {}}
    raise SystemExit(f"missing semantic specification for {name}")


def field_role(model: str, column: str, data_type: str, semantics: dict) -> str:
    if column in semantics.get("grain", {}).get("keys", []):
        return "KEY"
    if model in DIMENSIONS or column in ORDINAL_ATTRIBUTES:
        return "ATTRIBUTE"
    if model in FACTS:
        spec = FACTS[model]
        if column in spec["time_fields"]:
            return "TIME"
        return "MEASURE" if column in spec["measures"] else "ATTRIBUTE"
    if data_type in {"smallint", "integer", "bigint", "numeric", "real", "double precision"}:
        return "MEASURE"
    if data_type.startswith("timestamp") or data_type == "date":
        return "TIME"
    return "ATTRIBUTE"


def build_model(name: str, columns: list[tuple[str, str]]) -> dict:
    semantics = semantic_spec(name)
    keys = semantics.get("grain", {}).get("keys", [])
    out_columns = []
    for column, data_type in columns:
        entry: dict = {"name": column}
        if column in keys or (name.startswith("stg_") and column == "source_row_id"):
            tests = [{"not_null": {"config": {"severity": "warn"}}}]
            if len(keys) == 1 or name.startswith("stg_"):
                tests.insert(0, {"unique": {"config": {"severity": "warn"}}})
            entry["tests"] = tests
        if (name, column) in EXTRA_TESTS:
            entry["tests"] = entry.get("tests", []) + EXTRA_TESTS[(name, column)]
        entry["description"] = label(column)
        entry["data_type"] = data_type
        if name in DIMENSIONS:
            entry["meta"] = {"dts": {"dimensionAttributeCode": column.upper()}}
        out_columns.append(entry)
    if name not in (*DIMENSIONS, *FACTS, *SUMMARIES, *APPLICATIONS) and not name.startswith("stg_eqp__"):
        raise SystemExit(f"unexpected model {name}")
    if not name.startswith("stg_"):
        semantics["fieldRoles"] = {c: field_role(name, c, t, semantics) for c, t in columns}
    if name in DIMENSIONS:
        semantics["dimensionDefinition"] = {
            "name": MODEL_DESCRIPTIONS[name],
            "abbreviation": name,
            "definition": semantics["grain"]["statement"],
            "attributes": [
                {"code": c.upper(), "name": label(c), "definition": label(c), "primaryKey": c in keys, "order": i}
                for i, (c, _) in enumerate(columns, 1)
            ],
        }
    return {"name": name, "description": MODEL_DESCRIPTIONS[name], "columns": out_columns,
            "config": {"contract": {"enforced": True}}, "meta": {"dts": semantics}}


def main() -> None:
    if len(sys.argv) != 2:
        raise SystemExit(__doc__)
    relations: "OrderedDict[str, list[tuple[str, str]]]" = OrderedDict()
    for line in Path(sys.argv[1]).read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        table, column, data_type = line.split("|")
        relations.setdefault(table, []).append((column, data_type))
    missing = set(MODEL_DESCRIPTIONS) - set(relations)
    if missing:
        raise SystemExit(f"relations missing from verified build: {sorted(missing)}")
    order = list(MODEL_DESCRIPTIONS)
    stg = [build_model(n, relations[n]) for n in order if n.startswith("stg_")]
    rest = [build_model(n, relations[n]) for n in order if not n.startswith("stg_")]
    for path, models in ((STG_FILE, stg), (SCHEMA_FILE, rest)):
        with path.open("w", encoding="utf-8") as handle:
            yaml.safe_dump({"version": 2, "models": models}, handle, allow_unicode=True, sort_keys=False, width=200)
        print(f"wrote {path.relative_to(ROOT)}: {len(models)} models")


if __name__ == "__main__":
    main()
