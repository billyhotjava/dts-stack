#!/usr/bin/env python3
"""从 v4/pjm 和 202610 的 ODS 测试数据生成 HTML 大屏用的 data.js。

只读 CSV，不连库；所有口径按 ../../../v4/pjm/metric-handbook.md 的公式在本脚本里计算，
数值与 dbt 模型可能存在舍入差异，用途是原型展示。

用法：python3 build_dashboard_data.py  （输出 ./data.js）
"""
from __future__ import annotations

import csv
import json
import re
from collections import Counter, OrderedDict, defaultdict
from datetime import date, timedelta
from pathlib import Path

HERE = Path(__file__).resolve().parent
S10 = HERE.parent.parent.parent  # worklog/v2.2.3/s10
V4_TEST = S10 / "v4" / "pjm" / "test"
EQP_TEST = S10 / "202610" / "test"
AS_OF = date(2026, 10, 14)
OUT = HERE / "data.js"


# ---------- 工具 ----------
def read_csv(path: Path) -> list[dict]:
    with open(path, encoding="utf-8-sig", newline="") as fh:
        return [{k.strip(): (v or "").strip() for k, v in row.items()} for row in csv.DictReader(fh)]


def month_end(y: int, m: int) -> date:
    nxt = date(y + (m == 12), m % 12 + 1, 1)
    return nxt - timedelta(days=1)


def parse_date(text: str) -> date | None:
    """ISO / 斜杠 / 中文 / Excel 序列号 / 只到月份（取月末）。"""
    t = (text or "").strip()
    if not t:
        return None
    if re.fullmatch(r"\d{5}", t):  # Excel 序列号
        return date(1899, 12, 30) + timedelta(days=int(t))
    m = re.fullmatch(r"(\d{4})[-/年](\d{1,2})[-/月](\d{1,2})日?", t)
    if m:
        return date(int(m[1]), int(m[2]), int(m[3]))
    m = re.fullmatch(r"(\d{4})[-/年](\d{1,2})月?", t)
    if m:
        return date(int(m[1]), int(m[2]), 1) if False else month_end(int(m[1]), int(m[2]))
    raise ValueError(f"无法解析日期: {text!r}")


def ym(d: date | None) -> str | None:
    return d.strftime("%Y-%m") if d else None


def iso(d: date | None) -> str | None:
    return d.isoformat() if d else None


def num(text: str) -> float | None:
    t = (text or "").strip().replace(",", "")
    if not t or t in {"—", "-", "/"}:
        return None
    return float(t)


def pct(a: float, b: float) -> float:
    return round(a / b * 100, 1) if b else 0.0


def r1(x: float) -> float:
    return round(x, 1)


def r2(x: float) -> float:
    return round(x, 2)


def counter_rows(counter: Counter, order: list[str] | None = None) -> list[dict]:
    keys = order or sorted(counter)
    return [{"name": k, "value": counter.get(k, 0)} for k in keys]


# ---------- 研究项目域：节点 ----------
nodes = read_csv(V4_TEST / "ods_project_subject_domain_v2.csv")
DONE_ON_TIME = {"按时完成"}
DONE_LATE = {"超期已完成未变更", "超期已完成已变更"}
PENDING = {"正常待完成"}
OVERDUE_OPEN = {"超期未完成未变更", "超期未完成已变更"}
ABNORMAL = {"不正常待变更"}


def node_group(status: str) -> str:
    if status in DONE_ON_TIME:
        return "on_time"
    if status in DONE_LATE:
        return "overdue_done"
    if status in PENDING:
        return "pending"
    if status in OVERDUE_OPEN:
        return "overdue_open"
    if status in ABNORMAL:
        return "abnormal"
    raise ValueError(status)


GROUP_LABEL = OrderedDict(
    on_time="按时完成", overdue_done="超期完成", pending="正常待完成", overdue_open="超期未完成", abnormal="不正常待变更"
)

for n in nodes:
    n["group"] = node_group(n["completion_status"])
    n["plan"] = parse_date(n["plan_date"])
    n["plan_start"] = parse_date(n["plan_start_date"])
    n["actual"] = parse_date(n["actual_date"])
    n["actual_start"] = parse_date(n["actual_start_date"])
    if n["group"] == "overdue_open":
        delay = num(n["delay_days_changed"]) or num(n["delay_days_unchanged"])
        n["delay_days"] = int(delay) if delay else (AS_OF - n["plan"]).days
    elif n["group"] == "overdue_done":
        n["delay_days"] = (n["actual"] - n["plan"]).days
    else:
        n["delay_days"] = 0

total_nodes = len(nodes)
grp = Counter(n["group"] for n in nodes)
completed = grp["on_time"] + grp["overdue_done"]
due_nodes = [n for n in nodes if n["plan"] <= AS_OF]  # 已到时间节点
on_time_rate = pct(grp["on_time"], len(due_nodes))
milestones = [n for n in nodes if n["node_type"] == "里程碑"]
ms_done = [n for n in milestones if n["group"] in ("on_time", "overdue_done")]
ms_on_time_rate = pct(sum(1 for n in milestones if n["group"] == "on_time"), len(milestones))
abnormal_rate = pct(grp["abnormal"] + sum(1 for n in nodes if n["completion_status"] == "超期未完成未变更"), len(due_nodes))
prog_health = r1(on_time_rate * 0.4 + ms_on_time_rate * 0.3 + (100 - abnormal_rate) * 0.3)
high_risk_open = [n for n in nodes if n["risk_level"] == "高" and n["group"] not in ("on_time", "overdue_done")]
warning_index = (len(milestones) - len(ms_done)) * 3 + len(high_risk_open) * 2 + grp["overdue_open"] * 1

projects = sorted({n["project_no"] for n in nodes})
project_info = {}
for p in projects:
    rows = [n for n in nodes if n["project_no"] == p]
    g = Counter(n["group"] for n in rows)
    project_info[p] = {
        "project_no": p,
        "subsystem": rows[0]["subsystem"],
        "dept": rows[0]["dept"],
        "manager": rows[0]["project_manager"],
        "owner": rows[0]["owner"],
        "nodes": len(rows),
        "done": g["on_time"] + g["overdue_done"],
        "overdue_open": g["overdue_open"],
        "abnormal": g["abnormal"],
        "high_risk": sum(1 for n in rows if n["risk_level"] == "高"),
        "groups": {k: g.get(k, 0) for k in GROUP_LABEL},
        "plan_start": iso(min(n["plan_start"] for n in rows)),
        "plan_end": iso(max(n["plan"] for n in rows)),
        "progress": pct(g["on_time"] + g["overdue_done"], len(rows)),
    }
    project_info[p]["status"] = (
        "延期" if g["overdue_open"] else ("关注" if g["abnormal"] else ("进行中" if len(rows) > project_info[p]["done"] else "完成"))
    )

depts = []
for d in list(OrderedDict.fromkeys(n["dept"] for n in nodes)):
    rows = [n for n in nodes if n["dept"] == d]
    g = Counter(n["group"] for n in rows)
    depts.append({"dept": d, "nodes": len(rows), "groups": {k: g.get(k, 0) for k in GROUP_LABEL}})

months = sorted({ym(n["plan"]) for n in nodes})
monthly = []
for m in months:
    planned = [n for n in nodes if ym(n["plan"]) == m]
    monthly.append(
        {
            "month": m,
            "planned": len(planned),
            "completed": sum(1 for n in nodes if n["actual"] and ym(n["actual"]) == m),
            "on_time": sum(1 for n in planned if n["group"] == "on_time"),
            "overdue_done": sum(1 for n in planned if n["group"] == "overdue_done"),
            "overdue_open": sum(1 for n in planned if n["group"] == "overdue_open"),
            "abnormal": sum(1 for n in planned if n["group"] == "abnormal"),
        }
    )

delay_top = sorted(
    (n for n in nodes if n["group"] == "overdue_open"), key=lambda n: (-n["delay_days"], n["plan"])
)
delay_rows = [
    {
        "project_no": n["project_no"],
        "subsystem": n["subsystem"],
        "task": n["node_task"],
        "node_type": n["node_type"],
        "dept": n["dept"],
        "owner": n["owner"],
        "plan_date": iso(n["plan"]),
        "delay_days": n["delay_days"],
        "risk_level": n["risk_level"] or "—",
        "reason": n["incomplete_reason"] or n["risk_content"],
        "expected": n["delay_expected_date"] or "—",
    }
    for n in delay_top
]

gantt_rows = []
for p in projects:
    rows = sorted((n for n in nodes if n["project_no"] == p), key=lambda n: n["plan_start"])
    gantt_rows.append(
        {
            "project_no": p,
            "subsystem": rows[0]["subsystem"],
            "dept": rows[0]["dept"],
            "status": project_info[p]["status"],
            "segments": [
                {
                    "task": n["node_task"],
                    "type": n["node_type"],
                    "group": n["group"],
                    "plan_start": iso(n["plan_start"]),
                    "plan_end": iso(n["plan"]),
                    "actual_start": iso(n["actual_start"]),
                    "actual_end": iso(n["actual"]),
                    "delay_days": n["delay_days"],
                    "risk_level": n["risk_level"],
                }
                for n in rows
            ],
        }
    )

upcoming = sorted(
    (n for n in nodes if n["group"] in ("pending", "abnormal") and AS_OF < n["plan"] <= AS_OF + timedelta(days=60)),
    key=lambda n: n["plan"],
)

progress = {
    "total_nodes": total_nodes,
    "due_nodes": len(due_nodes),
    "completed": completed,
    "incomplete": total_nodes - completed,
    "groups": {k: grp.get(k, 0) for k in GROUP_LABEL},
    "group_labels": dict(GROUP_LABEL),
    "completion_rate": pct(completed, total_nodes),
    "on_time_rate": on_time_rate,
    "overdue_rate": pct(grp["overdue_open"], len(due_nodes)),
    "overdue_completion_rate": pct(grp["overdue_done"], completed),
    "abnormal_rate": abnormal_rate,
    "milestone_total": len(milestones),
    "milestone_done": len(ms_done),
    "milestone_completion_rate": pct(len(ms_done), len(milestones)),
    "milestone_on_time_rate": ms_on_time_rate,
    "high_risk_incomplete": len(high_risk_open),
    "health": prog_health,
    "warning_index": warning_index,
    "node_type_mix": counter_rows(Counter(n["node_type"] for n in nodes), ["里程碑", "重大节点", "重要节点"]),
    "monthly": monthly,
    "by_project": [project_info[p] for p in projects],
    "by_dept": depts,
    "delay_top": delay_rows,
    "gantt": gantt_rows,
    "upcoming": [
        {
            "project_no": n["project_no"],
            "task": n["node_task"],
            "node_type": n["node_type"],
            "dept": n["dept"],
            "owner": n["owner"],
            "plan_date": iso(n["plan"]),
            "days_left": (n["plan"] - AS_OF).days,
            "status": n["completion_status"],
            "risk_level": n["risk_level"] or "—",
        }
        for n in upcoming
    ],
}

# ---------- 研究项目域：风险 ----------
risks = read_csv(V4_TEST / "ods_risk_info_v2.csv")
risk_measures = read_csv(V4_TEST / "ods_risk_measure_v2.csv")
for r in risks:
    r["submit"] = parse_date(r["risk_submit_time"])
    r["release"] = parse_date(r["risk_release_date"])
LEVELS = ["高", "中", "低"]
risk_lvl = Counter(r["risk_level"] for r in risks)
risk_released = sum(1 for r in risks if r["risk_status"] == "已释放")
risk_months = sorted({ym(r["submit"]) for r in risks})
risk = {
    "total": len(risks),
    "high": risk_lvl["高"],
    "mid": risk_lvl["中"],
    "low": risk_lvl["低"],
    "released": risk_released,
    "open": len(risks) - risk_released,
    "release_rate": pct(risk_released, len(risks)),
    "by_level": counter_rows(risk_lvl, LEVELS),
    "by_category": counter_rows(Counter(r["risk_category"] for r in risks)),
    "by_status": counter_rows(Counter(r["risk_status"] for r in risks), ["已释放", "未释放"]),
    "by_project": [
        {
            "project_no": p,
            **{lv: sum(1 for r in risks if r["project_no"] == p and r["risk_level"] == lv) for lv in LEVELS},
            "open": sum(1 for r in risks if r["project_no"] == p and r["risk_status"] == "未释放"),
        }
        for p in projects
    ],
    "by_dept": [
        {
            "dept": d["dept"],
            **{lv: sum(1 for r in risks if r["dept"] == d["dept"] and r["risk_level"] == lv) for lv in LEVELS},
        }
        for d in depts
    ],
    "monthly": [
        {
            "month": m,
            "new": sum(1 for r in risks if ym(r["submit"]) == m),
            "released": sum(1 for r in risks if r["release"] and ym(r["release"]) == m),
        }
        for m in risk_months
    ],
    "list": [
        {
            "project_no": r["project_no"],
            "name": r["risk_name"],
            "category": r["risk_category"],
            "level": r["risk_level"],
            "phase": r["risk_phase"],
            "dept": r["dept"],
            "owner": r["response_owner"],
            "submit": iso(r["submit"]),
            "status": r["risk_status"],
            "measure": r["response_measure"],
            "progress": r["progress_situation"],
            "age_days": max(0, ((r["release"] or AS_OF) - r["submit"]).days),
        }
        for r in sorted(risks, key=lambda r: (r["risk_status"] != "未释放", LEVELS.index(r["risk_level"]), r["submit"]))
    ],
    "measure_closure": {
        "total": len(risk_measures),
        "closed": sum(1 for m in risk_measures if m["closure_status"] == "已闭环"),
    },
}

# ---------- 质量管理域 ----------
issues = read_csv(V4_TEST / "ods_quality_issue_v2.csv")
quality_measures = read_csv(V4_TEST / "ods_quality_measure_v2.csv")
for q in issues:
    q["issued"] = parse_date(q["issue_date"])
    q["zeroed"] = parse_date(q["zero_complete_date"])
ZERO_BOTH = "已完成技术和管理归零"
q_total = len(issues)
q_zero_done = sum(1 for q in issues if q["status"] == ZERO_BOTH)
q_open = q_total - q_zero_done
q_plan_submitted = sum(1 for q in issues if q["zero_plan_synced"] == "是")
q_zero_rate = pct(q_zero_done, q_total)
q_remaining = pct(q_open, q_total)
q_plan_rate = pct(q_plan_submitted, q_total)
q_health = r1(q_zero_rate * 0.5 + q_plan_rate * 0.3 + (100 - q_remaining) * 0.2)
q_months = sorted({ym(q["issued"]) for q in issues})
Q_STATUS_ORDER = ["已完成技术和管理归零", "已完成技术归零", "已完成管理归零", "未完成归零"]
quality = {
    "total": q_total,
    "zero_done": q_zero_done,
    "open": q_open,
    "new_this_month": sum(1 for q in issues if ym(q["issued"]) == ym(AS_OF)),
    "zero_rate": q_zero_rate,
    "remaining_ratio": q_remaining,
    "plan_submit_rate": q_plan_rate,
    "health": q_health,
    "by_status": counter_rows(Counter(q["status"] for q in issues), Q_STATUS_ORDER),
    "by_category": sorted(counter_rows(Counter(q["issue_category"] for q in issues)), key=lambda x: -x["value"]),
    "by_project": [
        {
            "project_no": p,
            "total": sum(1 for q in issues if q["project_no"] == p),
            "open": sum(1 for q in issues if q["project_no"] == p and q["status"] != ZERO_BOTH),
        }
        for p in projects
    ],
    "by_dept": [
        {
            "dept": d["dept"],
            "total": sum(1 for q in issues if q["dept"] == d["dept"]),
            "open": sum(1 for q in issues if q["dept"] == d["dept"] and q["status"] != ZERO_BOTH),
        }
        for d in depts
    ],
    "monthly": [
        {
            "month": m,
            "new": sum(1 for q in issues if ym(q["issued"]) == m),
            "zeroed": sum(1 for q in issues if q["zeroed"] and ym(q["zeroed"]) == m),
        }
        for m in q_months
    ],
    "list": [
        {
            "project_no": q["project_no"],
            "name": q["issue_name"],
            "category": q["issue_category"],
            "dept": q["dept"],
            "team": q["team_leader"],
            "issued": iso(q["issued"]),
            "status": q["status"],
            "progress": q["current_progress"],
            "plan_synced": q["zero_plan_synced"],
            "age_days": max(0, ((q["zeroed"] or AS_OF) - q["issued"]).days),
        }
        for q in sorted(issues, key=lambda q: (Q_STATUS_ORDER.index(q["status"]) * -1, q["issued"]))
    ],
    "measure_closure": {
        "total": len(quality_measures),
        "closed": sum(1 for m in quality_measures if m["closure_status"] == "已闭环"),
    },
}

# ---------- 产品技术域 ----------
techs = read_csv(V4_TEST / "ods_tech_state_v2.csv")
tech_measures = read_csv(V4_TEST / "ods_tech_state_measure_v2.csv")
for t in techs:
    t["submitted"] = parse_date(t["change_submit_time"])
    t["signed"] = "已签署" in t["file_signature_status"]
CATS = ["I", "II", "III"]
t_total = len(techs)
t_signed = sum(1 for t in techs if t["signed"])
t_unsigned = t_total - t_signed
t_reform_done = sum(1 for t in techs if t["reform_status"] == "已落实整改")
t_reform_pending = sum(1 for t in techs if t["reform_status"] == "整改中")
t_sign_rate = pct(t_signed, t_total)
t_reform_rate = pct(t_reform_done, t_reform_done + t_reform_pending)
t_unsigned_ratio = pct(t_unsigned, t_total)
t_health = r1(t_sign_rate * 0.4 + t_reform_rate * 0.4 + (100 - t_unsigned_ratio) * 0.2)
t_months = sorted({ym(t["submitted"]) for t in techs})
tech = {
    "total": t_total,
    "signed": t_signed,
    "unsigned": t_unsigned,
    "reform_done": t_reform_done,
    "reform_pending": t_reform_pending,
    "reform_na": t_total - t_reform_done - t_reform_pending,
    "open": sum(1 for t in techs if not t["signed"] or t["reform_status"] == "整改中"),
    "signature_rate": t_sign_rate,
    "reform_rate": t_reform_rate,
    "unsigned_ratio": t_unsigned_ratio,
    "health": t_health,
    "by_category": [
        {
            "name": c,
            "value": sum(1 for t in techs if t["change_category"] == c),
            "signed": sum(1 for t in techs if t["change_category"] == c and t["signed"]),
            "unsigned": sum(1 for t in techs if t["change_category"] == c and not t["signed"]),
        }
        for c in CATS
    ],
    "by_signature": counter_rows(Counter(t["file_signature_status"] for t in techs)),
    "by_reform": counter_rows(Counter(t["reform_status"] for t in techs), ["已落实整改", "整改中", "不涉及"]),
    "by_project": [
        {
            "project_no": p,
            "total": sum(1 for t in techs if t["project_no"] == p),
            "signed": sum(1 for t in techs if t["project_no"] == p and t["signed"]),
            "open": sum(1 for t in techs if t["project_no"] == p and (not t["signed"] or t["reform_status"] == "整改中")),
        }
        for p in projects
    ],
    "by_dept": [
        {
            "dept": d["dept"],
            "total": sum(1 for t in techs if t["dept"] == d["dept"]),
            "signed": sum(1 for t in techs if t["dept"] == d["dept"] and t["signed"]),
            "unsigned": sum(1 for t in techs if t["dept"] == d["dept"] and not t["signed"]),
        }
        for d in depts
    ],
    "monthly": [
        {
            "month": m,
            "new": sum(1 for t in techs if ym(t["submitted"]) == m),
            "signed": sum(1 for t in techs if t["signed"] and ym(t["submitted"]) == m),
        }
        for m in t_months
    ],
    "list": [
        {
            "project_no": t["project_no"],
            "name": t["change_item"],
            "object": t["tech_state_name"],
            "category": t["change_category"],
            "dept": t["dept"],
            "owner": t["owner"],
            "submitted": iso(t["submitted"]),
            "signature": t["file_signature_status"],
            "signed": t["signed"],
            "reform": t["reform_status"],
            "review": t["review_situation"],
        }
        for t in sorted(techs, key=lambda t: (t["signed"], t["submitted"]))
    ],
    "measure_closure": {
        "total": len(tech_measures),
        "closed": sum(1 for m in tech_measures if m["closure_status"] == "已闭环"),
    },
}

# ---------- 财务管理域 ----------
budgets = read_csv(V4_TEST / "ods_budget_v2.csv")
for b in budgets:
    b["budget"] = num(b["budget_amount_adjusted"]) or 0.0
    b["prepaid"] = num(b["prepaid_amount"]) or 0.0
    b["book"] = num(b["book_cost_amount"]) or 0.0
    b["payable"] = num(b["payable_amount"]) or 0.0
    b["executed"] = b["prepaid"] + b["book"] + b["payable"]
    b["remaining"] = b["budget"] - b["executed"]
    b["rate"] = pct(b["executed"], b["budget"])
b_total = sum(b["budget"] for b in budgets)
b_exec = sum(b["executed"] for b in budgets)
b_prepaid = sum(b["prepaid"] for b in budgets)
b_book = sum(b["book"] for b in budgets)
b_payable = sum(b["payable"] for b in budgets)
b_overrun = [b for b in budgets if b["executed"] > b["budget"]]
b_payable_ratio = pct(b_payable, b_exec)
b_health = r1(100 * (1 - len(b_overrun) / len(budgets)) * 0.7 + (100 - b_payable_ratio) * 0.3)
labs = list(OrderedDict.fromkeys(b["research_lab"] for b in budgets))
budget = {
    "snapshot_date": budgets[0]["snapshot_date"],
    "total": r2(b_total),
    "executed": r2(b_exec),
    "prepaid": r2(b_prepaid),
    "book": r2(b_book),
    "payable": r2(b_payable),
    "remaining": r2(b_total - b_exec),
    "execution_rate": pct(b_exec, b_total),
    "book_rate": pct(b_book, b_exec),
    "payable_ratio": b_payable_ratio,
    "item_cnt": len(budgets),
    "overrun_cnt": len(b_overrun),
    "overrun_amount": r2(sum(b["executed"] - b["budget"] for b in b_overrun)),
    "health": b_health,
    "composition": [
        {"name": "预付账款", "value": r2(b_prepaid)},
        {"name": "账面成本", "value": r2(b_book)},
        {"name": "应付账款", "value": r2(b_payable)},
    ],
    "by_lab": [
        {
            "lab": lab,
            "budget": r2(sum(b["budget"] for b in budgets if b["research_lab"] == lab)),
            "executed": r2(sum(b["executed"] for b in budgets if b["research_lab"] == lab)),
            "rate": pct(
                sum(b["executed"] for b in budgets if b["research_lab"] == lab),
                sum(b["budget"] for b in budgets if b["research_lab"] == lab),
            ),
        }
        for lab in labs
    ],
    "by_project": [
        {
            "project_no": p,
            "budget": r2(sum(b["budget"] for b in budgets if b["project_no"] == p)),
            "executed": r2(sum(b["executed"] for b in budgets if b["project_no"] == p)),
            "rate": pct(
                sum(b["executed"] for b in budgets if b["project_no"] == p),
                sum(b["budget"] for b in budgets if b["project_no"] == p),
            ),
        }
        for p in projects
    ],
    "items": [
        {
            "project_no": b["project_no"],
            "budget_no": b["budget_no"],
            "subtopic": b["subtopic"],
            "lab": b["research_lab"],
            "budget": r2(b["budget"]),
            "prepaid": r2(b["prepaid"]),
            "book": r2(b["book"]),
            "payable": r2(b["payable"]),
            "executed": r2(b["executed"]),
            "remaining": r2(b["remaining"]),
            "rate": b["rate"],
            "overrun": b["executed"] > b["budget"],
        }
        for b in sorted(budgets, key=lambda b: -b["rate"])
    ],
}

# ---------- 物料供应域 ----------
materials = read_csv(V4_TEST / "ods_material_info_v2.csv")
for m in materials:
    m["contract_delivery"] = parse_date(m["contract_delivery_date"])
    m["actual_delivery"] = parse_date(m["actual_delivery_date"])
    m["inspected"] = parse_date(m["complete_inspect_date"])
    m["installed"] = parse_date(m["install_date"])
    m["dept"] = m["dept_owner"].split("/")[-1]
    if m["installed"]:
        m["stage"] = "已上装"
    elif m["inspected"]:
        m["stage"] = "已检验"
    elif m["actual_delivery"]:
        m["stage"] = "已到货"
    elif m["contract_delivery"] < AS_OF:
        m["stage"] = "逾期未到货"
    else:
        m["stage"] = "待到货"
STAGES = ["已上装", "已检验", "已到货", "待到货", "逾期未到货"]
material = {
    "total": len(materials),
    "delivered": sum(1 for m in materials if m["actual_delivery"]),
    "installed": sum(1 for m in materials if m["installed"]),
    "overdue": sum(1 for m in materials if m["stage"] == "逾期未到货"),
    "long_cycle": sum(1 for m in materials if m["is_long_cycle"] == "是"),
    "outsourced": sum(1 for m in materials if m["self_or_outsource"] == "外协"),
    "affects_major": sum(1 for m in materials if m["affects_major_node"] == "是"),
    "by_stage": counter_rows(Counter(m["stage"] for m in materials), STAGES),
    "by_risk": counter_rows(Counter(m["risk_level"] for m in materials), LEVELS),
    "by_dept": [
        {
            "dept": d["dept"],
            "total": sum(1 for m in materials if m["dept"] == d["dept"]),
            "delivered": sum(1 for m in materials if m["dept"] == d["dept"] and m["actual_delivery"]),
        }
        for d in depts
    ],
    "list": [
        {
            "project_no": m["project_no"],
            "pbs_no": m["pbs_no"],
            "name": m["pbs_name"],
            "source": m["self_or_outsource"],
            "supplier": m["supplier_name"],
            "long_cycle": m["is_long_cycle"],
            "contract_delivery": iso(m["contract_delivery"]),
            "actual_delivery": iso(m["actual_delivery"]),
            "stage": m["stage"],
            "risk_level": m["risk_level"],
            "affects_major": m["affects_major_node"],
            "progress": m["weekly_progress"],
            "dept": m["dept"],
        }
        for m in sorted(materials, key=lambda m: (STAGES.index(m["stage"]) * -1, m["contract_delivery"]))
    ],
}

# ---------- 设备采购域（202610） ----------
devices = read_csv(EQP_TEST / "ods_eqp_project_info.csv")
node_plans = read_csv(EQP_TEST / "ods_eqp_node_plan_import.csv")
payments = read_csv(EQP_TEST / "ods_eqp_payment_plan.csv")
MILESTONES = ["发布公示", "完成招标", "合同签署", "设备到货", "设备测试投入使用", "设备验收", "档案归档"]
PAY_NODES = ["预付款", "到货款", "验收款", "质保金"]

by_no = {d["device_no"]: d for d in devices}
children = defaultdict(list)
for d in devices:
    children[d["parent_device_no"]].append(d["device_no"])
    d["level"] = 0
    p = d["parent_device_no"]
    while p:
        d["level"] += 1
        p = by_no[p]["parent_device_no"]
    d["is_leaf"] = False
for d in devices:
    d["is_leaf"] = not children[d["device_no"]]
    top = d["device_no"]
    while by_no[top]["parent_device_no"]:
        top = by_no[top]["parent_device_no"]
    d["top"] = top
    for key, col in [
        ("approved", "approved_amount"),
        ("contract", "contract_amount"),
        ("paid", "paid_amount"),
        ("unpaid", "unpaid_amount"),
        ("deduction", "deduction_amount"),
    ]:
        d[key + "_raw"] = num(d[col])
    if d["is_leaf"] and d["unpaid_raw"] is None and d["contract_raw"] is not None:
        d["unpaid_raw"] = r2(d["contract_raw"] - (d["paid_raw"] or 0))  # 未付款补算


def rollup(no: str, key: str) -> float:
    kids = children[no]
    if not kids:
        return by_no[no][key + "_raw"] or 0.0
    return sum(rollup(k, key) for k in kids)


for d in devices:
    for key in ("approved", "contract", "paid", "unpaid", "deduction"):
        d[key] = r2(rollup(d["device_no"], key))
    d["amount_conflict"] = any(
        not d["is_leaf"] and d[key + "_raw"] is not None and abs(d[key + "_raw"] - d[key]) > 0.005
        for key in ("approved", "contract", "paid")
    )

# 节点
plans_by_dev = defaultdict(dict)
for row in node_plans:
    plans_by_dev[row["device_no"]][row["node_name"]] = row


def milestone_status(plan: date | None, actual: date | None) -> str:
    if plan is None and actual is None:
        return "不需要"
    if plan is None:
        return "数据异常"
    if actual:
        return "按期完成" if actual <= plan else "逾期完成"
    if plan < AS_OF:
        return "逾期未完成"
    if plan <= AS_OF + timedelta(days=30):
        return "临期未完成"
    return "未到期"


M_STATUS = ["按期完成", "逾期完成", "逾期未完成", "临期未完成", "未到期", "数据异常", "不需要"]
leaf_devices = [d for d in devices if d["is_leaf"]]
for d in leaf_devices:
    plan_rows = plans_by_dev.get(d["device_no"], {})
    prev_plan_end = None
    prev_actual_end = None
    d["milestones"] = []
    for name in MILESTONES:
        row = plan_rows.get(name, {})
        plan = parse_date(row.get("plan_finish_date", ""))
        actual = parse_date(row.get("actual_finish_date", ""))
        st = milestone_status(plan, actual)
        needed = plan is not None
        plan_start = (prev_plan_end if prev_plan_end else (plan - timedelta(days=30))) if plan else None
        actual_start = prev_actual_end if needed and prev_actual_end else plan_start
        d["milestones"].append(
            {
                "name": name,
                "needed": needed,
                "plan_start": iso(plan_start),
                "plan_end": iso(plan),
                "actual_start": iso(actual_start) if actual or (needed and plan_start and plan_start <= AS_OF) else None,
                "actual_end": iso(actual),
                "status": st,
                "delay_days": ((actual or AS_OF) - plan).days if plan and st in ("逾期完成", "逾期未完成") else 0,
            }
        )
        if needed:
            prev_plan_end = plan
            prev_actual_end = actual or prev_actual_end
    sts = [m["status"] for m in d["milestones"]]
    d["health"] = "滞后" if "逾期未完成" in sts or "数据异常" in sts else ("关注" if "临期未完成" in sts or "逾期完成" in sts else "正常")
    d["needed_cnt"] = sum(1 for m in d["milestones"] if m["needed"])
    d["done_cnt"] = sum(1 for m in d["milestones"] if m["status"] in ("按期完成", "逾期完成"))
    d["overdue_cnt"] = sts.count("逾期未完成")
    d["due_soon_cnt"] = sts.count("临期未完成")
    d["contract_signed"] = any(m["name"] == "合同签署" and m["actual_end"] for m in d["milestones"])
    d["arrived"] = any(m["name"] == "设备到货" and m["actual_end"] for m in d["milestones"])
    d["accepted"] = any(m["name"] == "设备验收" and m["actual_end"] for m in d["milestones"])

HEALTH_ORDER = {"滞后": 0, "关注": 1, "正常": 2}


def agg_health(no: str) -> str:
    d = by_no[no]
    if d["is_leaf"]:
        return d["health"]
    return min((agg_health(k) for k in children[no]), key=lambda h: HEALTH_ORDER[h])


for d in devices:
    if not d["is_leaf"]:
        leaves = [x for x in leaf_devices if x["top"] == d["top"] and x["device_no"].startswith(d["device_no"] + "-")]
        d["health"] = agg_health(d["device_no"])
        d["needed_cnt"] = sum(x["needed_cnt"] for x in leaves)
        d["done_cnt"] = sum(x["done_cnt"] for x in leaves)
        d["overdue_cnt"] = sum(x["overdue_cnt"] for x in leaves)
        d["due_soon_cnt"] = sum(x["due_soon_cnt"] for x in leaves)
        d["leaf_cnt"] = len(leaves)
    else:
        d["leaf_cnt"] = 1

# 付款
for p in payments:
    dev = by_no[p["device_no"]]
    ratio_text = p["payment_ratio"].replace("%", "")
    ratio = float(ratio_text)
    ratio = ratio * 100 if ratio <= 1 else ratio
    p["ratio"] = ratio
    p["amount"] = r2((dev["contract_raw"] or 0) * ratio / 100)
    p["plan"] = parse_date(p["plan_payment_date"])
    p["actual"] = parse_date(p["actual_payment_date"])
    p["status"] = "已支付" if p["actual"] else ("逾期未付" if p["plan"] < AS_OF else "未到期")
pay_months = sorted({ym(p["plan"]) for p in payments} | {ym(p["actual"]) for p in payments if p["actual"]})
pay_months = [m for m in pay_months if m <= "2027-12"]

eqp_contract_signed = sum(1 for d in leaf_devices if d["contract_signed"])
eqp_needed = sum(d["needed_cnt"] for d in leaf_devices)
eqp_done = sum(d["done_cnt"] for d in leaf_devices)
eqp_on_time = sum(1 for d in leaf_devices for m in d["milestones"] if m["status"] == "按期完成")
eqp_approved = r2(sum(d["approved"] for d in leaf_devices))
eqp_contract = r2(sum(d["contract"] for d in leaf_devices))
eqp_paid = r2(sum(d["paid"] for d in leaf_devices))
eqp_unpaid = r2(sum(d["unpaid"] for d in leaf_devices))
eqp = {
    "milestone_names": MILESTONES,
    "status_names": M_STATUS,
    "device_cnt": len(leaf_devices),
    "top_cnt": sum(1 for d in devices if d["level"] == 0),
    "contract_signed_cnt": eqp_contract_signed,
    "contract_sign_rate": pct(eqp_contract_signed, len(leaf_devices)),
    "arrived_cnt": sum(1 for d in leaf_devices if d["arrived"]),
    "accepted_cnt": sum(1 for d in leaf_devices if d["accepted"]),
    "milestone_needed": eqp_needed,
    "milestone_done": eqp_done,
    "milestone_progress_rate": pct(eqp_done, eqp_needed),
    "on_time_rate": pct(eqp_on_time, eqp_done),
    "overdue_milestone_cnt": sum(d["overdue_cnt"] for d in leaf_devices),
    "due_soon_cnt": sum(d["due_soon_cnt"] for d in leaf_devices),
    "lagging_device_cnt": sum(1 for d in leaf_devices if d["health"] == "滞后"),
    "watch_device_cnt": sum(1 for d in leaf_devices if d["health"] == "关注"),
    "approved_amount": eqp_approved,
    "contract_amount": eqp_contract,
    "paid_amount": eqp_paid,
    "unpaid_amount": eqp_unpaid,
    "payment_rate": pct(eqp_paid, eqp_contract),
    "by_health": counter_rows(Counter(d["health"] for d in leaf_devices), ["正常", "关注", "滞后"]),
    "milestone_matrix": [
        {"name": name, **{st: sum(1 for d in leaf_devices if d["milestones"][i]["status"] == st) for st in M_STATUS}}
        for i, name in enumerate(MILESTONES)
    ],
    "by_unit": [
        {
            "unit": u,
            "devices": sum(1 for d in leaf_devices if d["resp_unit"] == u),
            "contract": r2(sum(d["contract"] for d in leaf_devices if d["resp_unit"] == u)),
            "paid": r2(sum(d["paid"] for d in leaf_devices if d["resp_unit"] == u)),
            "overdue": sum(d["overdue_cnt"] for d in leaf_devices if d["resp_unit"] == u),
        }
        for u in list(OrderedDict.fromkeys(d["resp_unit"] for d in leaf_devices))
    ],
    "payment_monthly": [
        {
            "month": m,
            "planned": r2(sum(p["amount"] for p in payments if ym(p["plan"]) == m)),
            "paid": r2(sum(p["amount"] for p in payments if p["actual"] and ym(p["actual"]) == m)),
        }
        for m in pay_months
    ],
    "payment_by_node": [
        {
            "name": n,
            "planned": r2(sum(p["amount"] for p in payments if p["payment_node_name"] == n)),
            "paid": r2(sum(p["amount"] for p in payments if p["payment_node_name"] == n and p["actual"])),
            "overdue": sum(1 for p in payments if p["payment_node_name"] == n and p["status"] == "逾期未付"),
        }
        for n in PAY_NODES
    ],
    "tree": [
        {
            "seq": d["seq_no"],
            "device_no": d["device_no"],
            "parent": d["parent_device_no"] or None,
            "name": d["device_name"],
            "level": d["level"],
            "is_leaf": d["is_leaf"],
            "top": d["top"],
            "unit": d["resp_unit"],
            "person": d["resp_person"],
            "deadline": d["capability_deadline"],
            "approved": d["approved"],
            "contract": d["contract"],
            "paid": d["paid"],
            "unpaid": d["unpaid"],
            "leaf_cnt": d["leaf_cnt"],
            "needed": d["needed_cnt"],
            "done": d["done_cnt"],
            "overdue": d["overdue_cnt"],
            "due_soon": d["due_soon_cnt"],
            "health": d["health"],
            "conflict": d["amount_conflict"],
            "milestones": d.get("milestones"),
        }
        for d in devices
    ],
}

# ---------- 汇总 ----------
composite_health = r1(prog_health * 0.4 + q_health * 0.3 + t_health * 0.3)
summary = {
    "as_of": AS_OF.isoformat(),
    "project_total": len(projects),
    "project_active": sum(1 for p in projects if project_info[p]["done"] < project_info[p]["nodes"]),
    "project_delayed": sum(1 for p in projects if project_info[p]["overdue_open"]),
    "project_watch": sum(1 for p in projects if project_info[p]["status"] == "关注"),
    "dept_total": len(depts),
    "composite_health": composite_health,
    "health_parts": [
        {"name": "进度", "score": prog_health, "weight": 40},
        {"name": "质量", "score": q_health, "weight": 30},
        {"name": "技术状态", "score": t_health, "weight": 30},
    ],
    "warning_index": warning_index,
    "project_status_mix": counter_rows(Counter(project_info[p]["status"] for p in projects), ["进行中", "关注", "延期", "完成"]),
    "projects": [project_info[p] for p in projects],
}

data = {
    "meta": {
        "generated_from": [
            "v4/pjm/test/ods_*_v2.csv",
            "202610/test/ods_eqp_*.csv",
        ],
        "as_of": AS_OF.isoformat(),
        "note": "测试数据原型；口径按 v4/pjm/metric-handbook.md 的公式在 build_dashboard_data.py 中实现。",
    },
    "summary": summary,
    "progress": progress,
    "risk": risk,
    "quality": quality,
    "tech": tech,
    "budget": budget,
    "material": material,
    "eqp": eqp,
}

OUT.write_text(
    "// 由 build_dashboard_data.py 生成，请勿手改。\nwindow.DASH_DATA = "
    + json.dumps(data, ensure_ascii=False, indent=1)
    + ";\n",
    encoding="utf-8",
)
print(f"written {OUT} ({OUT.stat().st_size // 1024} KB)")
print(
    "summary:",
    json.dumps(
        {
            "nodes": total_nodes,
            "completion_rate": progress["completion_rate"],
            "prog_health": prog_health,
            "q_health": q_health,
            "t_health": t_health,
            "composite": composite_health,
            "warning_index": warning_index,
            "budget_rate": budget["execution_rate"],
            "eqp_devices": eqp["device_cnt"],
            "eqp_contract": eqp_contract,
            "eqp_approved": eqp_approved,
            "eqp_paid": eqp_paid,
        },
        ensure_ascii=False,
    ),
)
