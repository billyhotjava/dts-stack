#!/usr/bin/env python3
"""生成设备采购跟踪（eqp）三张 ODS 表的测试数据：CSV + 可直接执行的 INSERT SQL。

数据按客户原始表的层级组织（一 / （一） / 1 / 4.1 / 4.1.1，共 5 级），设备编号即任务编号，基准日 2026-10-14。
节点计划按"项目节点计划-导入"长表输出：每行一个任务 × 节点，日期混用多种写法（含 Excel 序列号、只到月份的"2026年11月"）。
刻意覆盖的口径样例：
- 不需要的节点：数据处理服务器集群（单一来源）没有发布公示、完成招标的计划；
- 数据异常：温湿度试验箱的档案归档没有计划却有实际完成；
- 上级任务自己的节点：时统设备只排了设备验收；
- 金额逐级汇总：4.1 填报批复 96 与下级 4.1.1 汇总一致；时统设备填报合同 230 与下级汇总 128 不一致（以汇总为准并告警）；
  环境试验分系统自己填了扣款 3、下级都没填（取自身值）；
- 后墙冲突：卫星通信终端后墙 2027-07-31 晚于上级 2027-06-30。
固定随机种子，重复运行结果一致。
"""
import csv, datetime as dt, random, sys
from pathlib import Path

random.seed(20261014)
OUT = Path(__file__).resolve().parent
TODAY = dt.date(2026, 10, 14)

# (seq_no, parent, device_no, name, unit, person, deadline, approved)
DEVICES = [
    ("一", "", "EQP-01", "XX测控系统设备", "测控总体部", "王建国", "2027-06-30", None),
    ("（一）", "EQP-01", "EQP-01-01", "测量分系统", "测控总体部", "李明", "2027-06-30", None),
    ("1", "EQP-01-01", "EQP-01-01-001", "高精度测量雷达", "测控总体部", "李明", "2027-05-31", 1180),
    ("2", "EQP-01-01", "EQP-01-01-002", "光电跟踪仪", "光电研究室", "赵磊", "2027-04-30", 860),
    ("3", "EQP-01-01", "EQP-01-01-003", "数据处理服务器集群", "信息中心", "孙婷", "2027-03-31", 420),
    ("4", "EQP-01-01", "EQP-01-01-004", "时统设备", "测控总体部", "周强", "2027-03-31", None),
    ("4.1", "EQP-01-01-004", "EQP-01-01-004-01", "GPS时统接收机", "测控总体部", "周强", "2027-02-28", None),
    ("4.1.1", "EQP-01-01-004-01", "EQP-01-01-004-01-01", "GPS授时天线单元", "测控总体部", "周强", "2027-02-28", 96),
    ("4.2", "EQP-01-01-004", "EQP-01-01-004-02", "北斗时统接收机", "测控总体部", "周强", "2027-02-28", 128),
    ("（二）", "EQP-01", "EQP-01-02", "通信分系统", "通信研究室", "吴昊", "2027-06-30", None),
    ("1", "EQP-01-02", "EQP-01-02-001", "卫星通信终端", "通信研究室", "吴昊", "2027-07-31", 650),
    ("2", "EQP-01-02", "EQP-01-02-002", "光传输设备", "通信研究室", "郑洁", "2027-01-31", 310),
    ("二", "", "EQP-02", "XX试验保障设备", "试验保障部", "钱伟", "2027-09-30", None),
    ("（一）", "EQP-02", "EQP-02-01", "环境试验分系统", "试验保障部", "钱伟", "2027-09-30", None),
    ("1", "EQP-02-01", "EQP-02-01-001", "温湿度试验箱", "试验保障部", "冯静", "2027-03-31", 185),
    ("2", "EQP-02-01", "EQP-02-01-002", "振动试验台", "试验保障部", "冯静", "2027-06-30", 540),
    ("3", "EQP-02-01", "EQP-02-01-003", "电磁兼容测试系统", "电磁兼容实验室", "陈晨", "2027-08-31", 980),
    ("（二）", "EQP-02", "EQP-02-02", "计量校准分系统", "计量站", "褚红", "2027-09-30", None),
    ("1", "EQP-02-02", "EQP-02-02-001", "标准信号源", "计量站", "褚红", "2027-04-30", 145),
    ("2", "EQP-02-02", "EQP-02-02-002", "频谱分析仪", "计量站", "卫东", "2027-05-31", 230),
]
MILESTONES = ["publish", "bid", "contract", "arrival", "test", "accept", "archive"]
# 每台设备的首个节点月份偏移（相对 2026-06），节点间隔（月）与执行表现
PROFILE = {
    "EQP-01-01-001": (0, [1, 1, 3, 2, 1, 1], "late"),
    "EQP-01-01-002": (1, [1, 1, 3, 1, 1, 1], "ontime"),
    "EQP-01-01-003": (-2, [1, 1, 2, 1, 1, 1], "ontime"),
    "EQP-01-01-004-01-01": (0, [1, 1, 2, 1, 1, 1], "overdue"),
    "EQP-01-01-004-02": (1, [1, 1, 2, 1, 1, 1], "ontime"),
    "EQP-01-02-001": (2, [1, 2, 3, 1, 1, 1], "overdue"),
    "EQP-01-02-002": (-3, [1, 1, 2, 1, 1, 2], "late"),
    "EQP-02-01-001": (-1, [1, 1, 2, 1, 1, 1], "ontime"),
    "EQP-02-01-002": (3, [1, 1, 3, 1, 1, 1], "ontime"),
    "EQP-02-01-003": (4, [1, 2, 4, 2, 1, 1], "pending"),
    "EQP-02-02-001": (2, [1, 1, 2, 1, 1, 1], "overdue"),
    "EQP-02-02-002": (3, [1, 1, 2, 1, 1, 1], "ontime"),
}
FORMATS = ["iso", "slash", "month_cn", "serial", "month_dash", "iso", "cn_day"]
MILESTONE_LABELS = ["发布公示", "完成招标", "合同签署", "设备到货", "设备测试投入使用", "设备验收", "档案归档"]
NOT_REQUIRED = {"EQP-01-01-003": {0, 1}}          # 单一来源采购：不需要发布公示、完成招标
DATA_ERROR = {"EQP-02-01-001": 6}                # 档案归档：没有计划却有实际完成
# 上级任务自己的节点（只排设备验收）
PARENT_NODES = [("EQP-01-01-004", "时统设备", 5, dt.date(2027, 3, 15), None)]
# 上级行自己的金额填报（用于校验逐级汇总与冲突告警）
PARENT_AMOUNTS = {"EQP-01-01-004-01": {"approved_amount": "96"}, "EQP-01-01-004": {"contract_amount": "230"},
                  "EQP-02-01": {"deduction_amount": "3"}}


def month_end(y, m):
    nxt = dt.date(y + (m == 12), 1 if m == 12 else m + 1, 1)
    return nxt - dt.timedelta(days=1)


def add_months(d, n):
    y, m = divmod(d.month - 1 + n, 12)
    return month_end(d.year + y, m + 1)


def fmt(d, style):
    if d is None:
        return ""
    return {
        "iso": d.isoformat(),
        "slash": f"{d.year}/{d.month}/{d.day}",
        "month_cn": f"{d.year}年{d.month}月",
        "month_dash": f"{d.year}-{d.month:02d}",
        "cn_day": f"{d.year}年{d.month}月{d.day}日",
        "serial": str((d - dt.date(1899, 12, 30)).days),
    }[style]


def main():
    info, plans, pays = [], [], []
    for seq, parent, no, name, unit, person, deadline, approved in DEVICES:
        row = dict(seq_no=seq, parent_device_no=parent, device_no=no, device_name=name, resp_unit=unit,
                   resp_person=person, capability_deadline=deadline, approved_amount="", contract_amount="",
                   paid_amount="", unpaid_amount="", deduction_amount="")
        if no in PROFILE:
            start, gaps, perf = PROFILE[no]
            plan = [add_months(dt.date(2026, 6, 30), start)]
            for g in gaps:
                plan.append(add_months(plan[-1], g))
            actual = []
            for i, p in enumerate(plan):
                slip = {"ontime": random.choice([-6, -3, 0]), "late": random.choice([5, 12, 20]),
                        "overdue": random.choice([-2, 0]), "pending": 0}[perf]
                done = p + dt.timedelta(days=slip)
                if perf == "overdue" and i >= 2:
                    done = None  # 合同签署起卡住：逾期未完成
                if done is not None and done > TODAY:
                    done = None
                if actual and actual[-1] is None:
                    done = None
                actual.append(done)
            for i, label in enumerate(MILESTONE_LABELS):
                if i in NOT_REQUIRED.get(no, ()):
                    continue
                style = FORMATS[(i + len(no)) % len(FORMATS)]
                plan_text = "" if DATA_ERROR.get(no) == i else fmt(plan[i], style)
                actual_value = actual[i] if DATA_ERROR.get(no) != i else dt.date(2026, 9, 30)
                plans.append(dict(seq_no=str(len(plans) + 1), device_no=no, device_name="", node_name=label,
                                  plan_finish_date=plan_text,
                                  actual_finish_date=fmt(actual_value, "serial" if i % 3 == 0 else "slash")))
            contract = round(approved * random.choice([0.92, 0.95, 0.98, 1.0]), 2) if actual[2] else None
            paid = 0.0
            for k, (pname, cond, ratio, ms_idx) in enumerate([
                ("预付款", "合同签署后15日内", "30%", 2), ("到货款", "设备到货并清点后", "40%", 3),
                ("验收款", "设备验收合格后", "25%", 5), ("质保金", "质保期满无质量问题", "5%", 6)]):
                pd = plan[ms_idx] + dt.timedelta(days=15 if k < 3 else 365)
                ad = actual[ms_idx] + dt.timedelta(days=random.choice([7, 12, 30])) if actual[ms_idx] else None
                if ad and ad > TODAY:
                    ad = None
                if ad and contract:
                    paid += contract * int(ratio.rstrip('%')) / 100
                pays.append(dict(seq_no=str(k + 1), device_no=no, device_name=name, payment_node_name=pname,
                                 payment_condition=cond, payment_ratio=ratio if k != 1 else "0.4",
                                 plan_payment_date=pd.isoformat(), actual_payment_date=ad.isoformat() if ad else ""))
            row.update(approved_amount=str(approved), contract_amount="" if contract is None else f"{contract:g}",
                       paid_amount=f"{paid:.2f}" if contract else "",
                       unpaid_amount="" if no.endswith("2") or contract is None else f"{contract - paid:.2f}",
                       deduction_amount="12.5" if no == "EQP-01-02-002" else "")
        row.update(PARENT_AMOUNTS.get(no, {}))
        info.append(row)
    for no, name, idx, plan_date, actual_date in PARENT_NODES:
        plans.append(dict(seq_no=str(len(plans) + 1), device_no=no, device_name=name, node_name=MILESTONE_LABELS[idx],
                          plan_finish_date=fmt(plan_date, "iso"), actual_finish_date=fmt(actual_date, "iso")))
    write("ods_eqp_project_info", info)
    write("ods_eqp_node_plan_import", plans)
    write("ods_eqp_payment_plan", pays)


def write(table, rows):
    cols = list(rows[0].keys())
    with open(OUT / f"{table}.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=cols)
        w.writeheader()
        w.writerows(rows)
    with open(OUT / "load_eqp_test_data.sql", "a" if table != "ods_eqp_project_info" else "w", encoding="utf-8") as f:
        if table == "ods_eqp_project_info":
            f.write("-- 由 generate_eqp_test_data.py 生成；先执行 ods_eqp_create_tables.sql\n")
        f.write(f"TRUNCATE {table};\n")
        for i, r in enumerate(rows, 1):
            vals = ", ".join("NULL" if r[c] == "" else "'" + r[c].replace("'", "''") + "'" for c in cols)
            f.write(f"INSERT INTO {table} ({', '.join(cols)}, _dts_source_system, _dts_source_table, _dts_source_file, "
                    f"_dts_source_sheet, _dts_row_number) VALUES ({vals}, '项目1014.xlsx', '{table}', '项目1014.xlsx', "
                    f"'{ {'ods_eqp_project_info': '项目基本信息', 'ods_eqp_node_plan_import': '项目节点计划-导入', 'ods_eqp_payment_plan': '项目付款计划'}[table] }', {i + 1});\n")
    print(f"{table}: {len(rows)} rows", file=sys.stderr)


if __name__ == "__main__":
    main()
