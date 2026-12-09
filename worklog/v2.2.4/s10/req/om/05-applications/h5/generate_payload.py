"""Prepare the editable data and the native DTS layout for the offline H5."""

import copy
import json
import re
from pathlib import Path


CURRENT = Path(__file__).resolve().parent.parent / "current"
SOURCES = (
    ("overview", "全域总览", "01-om-overview.json"),
    ("build", "系统建设", "02-om-build-detail.json"),
    ("security", "信息安全", "03-om-security-detail.json"),
    ("support", "运维与技术支撑", "04-om-support-detail.json"),
    ("research", "科研项目", "05-om-research-detail.json"),
    ("team", "队伍保障", "06-om-team-detail.json"),
)
DECIMAL = re.compile(r"^-?[0-9]+(?:\.[0-9]+)?$")
NETWORK_NAMES = ["B 网", "N 网", "A 网"]


def read(version, filename):
    return json.loads((CURRENT / version / filename).read_text(encoding="utf-8"))


def find_component(spec, identifier):
    return next(component for component in spec["components"] if component["id"] == identifier)


def number(value):
    return float(value) if "." in str(value) else int(value)


def dataset(label, headers, rows, *, fields=None, group=None):
    columns = []
    typed_rows = [list(row) for row in rows]
    for index, header in enumerate(headers):
        values = [row[index] for row in rows if row[index] not in (None, "")]
        if header in {"开始月份", "验收月份", "确认月份"}:
            kind = "month"
        elif values and all(DECIMAL.fullmatch(str(value)) for value in values):
            kind = "number"
        else:
            kind = "text"
        if kind in {"month", "number"}:
            for row in typed_rows:
                row[index] = None if row[index] in (None, "") else number(row[index])
        columns.append({"key": fields[index] if fields else header, "label": header, "type": kind})
    result = {"label": label, "columns": columns, "rows": typed_rows}
    if group:
        result["group"] = group
    return result


def extract_data(component, *, label=None, group=None):
    config = component["config"]
    return dataset(label or component["name"], config["header"], config["data"], group=group)


def bind(component, key, **view):
    component["_dataset"] = key
    if view:
        component["_view"] = view


def metric(component, key, columns, rows=None, *, match=None, op=None, equals=None):
    config = component["config"]
    view = {"kind": "metric", "header": config["header"], "label": config["data"][0][0], "columns": columns}
    if rows is not None:
        view["rows"] = rows
    if match is not None:
        view["match"] = match
    if op is not None:
        view["op"] = op
    if equals is not None:
        view["equals"] = equals
    bind(component, key, **view)


def template(component, field, text, **values):
    """Compute a config text from the editable data so the page never carries stale numbers."""
    component.setdefault("_format", {})[field] = {"template": text, "values": values}


def remove(pages, page_id, *identifiers):
    items = pages[page_id]["components"]
    missing = set(identifiers) - {component["id"] for component in items}
    if missing:
        raise KeyError(f"{page_id} has no component {sorted(missing)}")
    pages[page_id]["components"] = [component for component in items if component["id"] not in identifiers]


def strip_count(label):
    return re.sub(r"\s*·?\s*\d+\s*(?:项|起|单|台|个)$", "", label)


def place(component, x, y, width, height):
    component.update(x=x, y=y, width=width, height=height)


def set_text(component, text):
    component["name"] = text
    component["config"]["text"] = text


def table_from(spec, source, target_id, widths, rectangle):
    component = copy.deepcopy(find_component(spec, source))
    component["id"] = target_id
    place(component, *rectangle)
    for column, width in zip(component["config"]["columns"], widths, strict=True):
        column["width"] = width
    return component


def replace(pages, page_id, identifier, replacement):
    items = pages[page_id]["components"]
    index = next(index for index, component in enumerate(items) if component["id"] == identifier)
    items[index] = replacement


def make_payload():
    native = {page_id: read("v3", filename) for page_id, _, filename in SOURCES}
    v2 = {page_id: read("v2", filename) for page_id, _, filename in SOURCES}
    pages = {
        page_id: {
            "id": page_id,
            "name": name,
            "backgroundColor": native[page_id]["backgroundColor"],
            "components": native[page_id]["components"],
        }
        for page_id, name, _ in SOURCES
    }
    components = {
        component["id"]: component for page in pages.values() for component in page["components"]
    }
    screen = {key: value for key, value in native["overview"].items() if key != "components"}
    screen.update(
        id="om-annual-h5",
        name="运维年度工作成果",
        description="六页年度工作成果汇报，使用离线静态数据。",
        carouselConfig={
            "enabled": False,
            "intervalSeconds": 30,
            "transition": "fade",
            "transitionDuration": 250,
            "loop": True,
            "autoPlay": False,
        },
    )

    network_rows = [
        ["审计报告", "份", 6, 10, 8],
        ["权限审批", "单", 18, 35, 12],
        ["设备升级", "台次", 10, 23, 9],
        ["配置变更", "单", 9, 18, 9],
        ["设备入网", "台", 6, 14, 7],
        ["巡检保养", "单", 52, 89, 42],
        ["装机作业", "台次", 46, 178, 44],
    ]
    datasets = {
        "networkWorks": dataset(
            "B／N／A 三网年度工作完成量",
            ["工作项", "单位", *NETWORK_NAMES],
            network_rows,
            fields=["work", "unit", "b", "n", "a"],
            group="跨页业务数据",
        ),
        "annualTickets": dataset(
            "按工作类别归集的年度办结工单",
            ["工作类别", "办结工单（单）"],
            [["建设配套", 138], ["安全检查", 135], ["整改复核", 53], ["运维服务", 585]],
            fields=["category", "closed"],
            group="跨页业务数据",
        ),
        "buildAcceptedBySystem": extract_data(components["v3-ov-build-range"], group="跨页业务数据"),
        "buildAcceptedByQuarter": extract_data(components["v3-ov-build-quarter"], group="跨页业务数据"),
        "buildDeliveries": extract_data(components["v3-bd-deliv-table"], group="跨页业务数据"),
        "teamHeadcount": dataset(
            "各专业组年末人数",
            ["专业组", "上年末（人）", "本年末（人）"],
            components["v3-tm-headcount"]["config"]["data"],
            fields=["team", "previousYear", "currentYear"],
            group="跨页业务数据",
        ),
        "assetRental": extract_data(components["v3-ops-rental-butterfly"], group="运维与技术支撑"),
        "keyRental": extract_data(components["v3-ops-key-bar"], group="运维与技术支撑"),
        "installation": extract_data(components["v3-ops-install-breakdown"], group="运维与技术支撑"),
    }

    overview_network_labels = [row[0] for row in network_rows[:6]]
    support_network_labels = ["权限审批", "装机作业", "设备升级", "配置变更", "设备入网", "巡检保养"]
    bind(components["v3-ov-network-share"], "networkWorks", kind="network-chart", labels=overview_network_labels)
    bind(components["v3-ops-network-percent"], "networkWorks", kind="network-chart", labels=support_network_labels)
    network_table = table_from(
        v2["support"], "ops-network", "om-support-network-table",
        [138, 55, 55, 55, 64], (480, 274, 378, 289),
    )
    network_table["name"] = "三网年度完成量核对表"
    network_table["config"].update(rowHeight=36, headerRowHeight=35, fontSize=13, headerFontSize=13, minColumnWidth=40)
    bind(network_table, "networkWorks", kind="network-table", labels=support_network_labels)
    pages["support"]["components"].append(network_table)
    place(components["v3-ops-patrol-annual"], 37, 274, 426, 295)
    set_text(components["v3-ops-patrol-p-title"], "年度巡检保养与三网作业明细")
    set_text(components["v3-ops-patrol-note"], "左图按维护对象登记，右表按 B／N／A 三网汇总。")

    for identifier, key, columns, rows, match, op in [
        ("v3-ov-kpi-5", "buildAcceptedBySystem", [1], None, None, None),
        ("v3-ov-kpi-6", "annualTickets", [1], None, None, None),
        ("v3-ov-kpi-4", "networkWorks", [2, 3, 4], None, "审计报告", None),
        ("v3-ov-kpi-access", "networkWorks", [2, 3, 4], None, "设备入网", None),
        ("v3-ov-build-topic-metric", "buildAcceptedBySystem", [0], None, None, "count"),
        ("v3-ov-security-topic-metric", "annualTickets", [1], [1, 2], None, None),
        ("v3-ov-support-topic-metric", "annualTickets", [1], [3], None, None),
        ("v3-ov-security-count-0", "annualTickets", [1], [1], None, None),
        ("v3-ov-security-count-1", "annualTickets", [1], [2], None, None),
        ("v3-bd-kpi-1", "buildAcceptedBySystem", [0], None, None, "count"),
        ("v3-bd-kpi-2", "buildAcceptedBySystem", [1], None, None, None),
        ("v3-bd-kpi-6", "annualTickets", [1], [0], None, None),
        ("v3-sec-kpi-1", "annualTickets", [1], [1, 2], None, None),
        ("v3-sec-kpi-2", "networkWorks", [2, 3, 4], None, "审计报告", None),
        ("v3-sec-kpi-5", "networkWorks", [2, 3, 4], None, "权限审批", None),
        ("v3-ops-kpi-1", "annualTickets", [1], [3], None, None),
        ("v3-ops-kpi-2", "networkWorks", [2, 3, 4], None, "巡检保养", None),
        ("v3-ops-kpi-4", "assetRental", [1], None, None, None),
        ("v3-ops-kpi-5", "keyRental", [1, 2], None, None, None),
        ("v3-ops-install-new", "installation", [1], [0], None, None),
        ("v3-ops-install-reload", "installation", [1], [1], None, None),
        ("v3-tm-kpi-1", "teamHeadcount", [2], None, None, None),
        ("v3-tm-kpi-2", "teamHeadcount", [2, 1], None, None, "subtract"),
        ("v3-tm-kpi-3", "teamHeadcount", [2], [1], None, None),
        ("v3-tm-kpi-4", "teamHeadcount", [2], [0], None, None),
        ("v3-tm-kpi-5", "teamHeadcount", [2], [2], None, None),
        ("v3-ov-team-people", "teamHeadcount", [2], None, None, None),
        ("v3-ov-team-change", "teamHeadcount", [2, 1], None, None, "subtract"),
    ]:
        metric(components[identifier], key, columns, rows, match=match, op=op)

    for index in range(3):
        for identifier in (f"v3-ov-outcome-{index}", f"v3-bd-kpi-{index + 3}"):
            metric(components[identifier], "buildAcceptedBySystem", [1], [index])
        for stem, column in (("note", 1), ("application", 2)):
            bind(components[f"v3-ov-outcome-{stem}-{index}"], "buildDeliveries", kind="text", row=index, column=column)

    for identifier, key in {
        "v3-ov-build-range": "buildAcceptedBySystem",
        "v3-ov-build-quarter": "buildAcceptedByQuarter",
        "v3-bd-deliv-table": "buildDeliveries",
        "v3-ops-rental-butterfly": "assetRental",
        "v3-ops-key-bar": "keyRental",
        "v3-ops-install-breakdown": "installation",
        "v3-tm-headcount": "teamHeadcount",
    }.items():
        bind(components[identifier], key)
    cumulative = components["v3-bd-quarter-combo"]
    bind(cumulative, "buildAcceptedByQuarter", kind="cumulative", header=cumulative["config"]["header"])
    security_pie = components["v3-ov-security-structure"]
    bind(security_pie, "annualTickets", kind="select", rows=[1, 2], header=security_pie["config"]["header"])

    audit_table = table_from(
        v2["security"], "sec-audit", "om-security-audit-table",
        [68, 112, 112, 130, 130], (1324, 692, 564, 356),
    )
    datasets["auditDetails"] = extract_data(audit_table, group="信息安全")
    bind(audit_table, "auditDetails")
    audit_counts = components["v3-sec-audit-counts"]
    bind(audit_counts, "auditDetails", kind="select", columns=[0, 1, 2], header=audit_counts["config"]["header"])
    replace(pages, "security", "v3-sec-records-table", audit_table)
    set_text(components["v3-sec-log-p-title"], "定期审计明细 · 报告、复核与覆盖口径")

    coverage_table = table_from(
        v2["team"], "team-coverage", "om-team-coverage-table",
        [140, 155, 280, 280, 198], (835, 707, 1053, 340),
    )
    duty_table = table_from(
        v2["team"], "team-duties", "om-team-duties-table",
        [147, 360, 276], (32, 707, 783, 340),
    )
    replace(pages, "team", "v3-tm-duty-table", duty_table)
    pages["team"]["components"].append(coverage_table)
    set_text(components["v3-tm-mat-p-title"], "分组职责及关键系统主备保障")

    research_table = copy.deepcopy(find_component(v2["research"], "research-summary-table"))
    source_research = find_component(v2["research"], "research-gantt")["config"]["data"]
    research_table.update(
        id="om-research-confirmations",
        name="阶段成果确认记录",
    )
    place(research_table, 1208, 270, 680, 294)
    research_table["config"].update(
        header=["子课题", "阶段成果", "确认月份"],
        columns=[
            {"key": "子课题", "label": "子课题", "width": 183},
            {"key": "阶段成果", "label": "阶段成果", "width": 352},
            {"key": "确认月份", "label": "确认月份", "width": 141, "align": "center"},
        ],
        data=[[row[0], row[1], row[3]] for row in source_research],
    )
    research_tree = components["v3-lan-tree"]
    datasets["researchOutcomes"] = dataset(
        "科研项目阶段成果",
        ["重大项目", "子课题", "阶段成果", "确认月份", "成果数"],
        [["协作管理研究", row[0], row[1], row[3], 1] for row in source_research],
        fields=["project", "topic", "outcome", "confirmedMonth", "count"],
        group="科研项目",
    )
    bind(research_table, "researchOutcomes", kind="select", columns=[1, 2, 3], header=research_table["config"]["header"])
    bind(research_tree, "researchOutcomes", kind="select", columns=[0, 1, 2, 4], header=research_tree["config"]["header"])
    confirmations_by_month = components["v3-lan-gantt"]
    bind(
        confirmations_by_month, "researchOutcomes", kind="monthly-count", columns=[3, 4],
        header=confirmations_by_month["config"]["header"],
    )
    for identifier in ("v3-ov-research-topic-metric", "v3-lan-kpi-4"):
        metric(components[identifier], "researchOutcomes", [4])
    replace(pages, "research", "v3-lan-range", research_table)

    # Research figures are rolled up from the per-subtopic table instead of being typed twice.
    subtopics = components["v3-lan-sub-bar"]
    datasets["researchSubtopics"] = extract_data(subtopics, label="子课题已完成任务与已确认成果", group="科研项目")
    bind(subtopics, "researchSubtopics")
    bind(components["v3-ov-research-stages"], "researchSubtopics", kind="rollup-tree", column=1, root="项阶段任务", unit="项")
    metric(components["v3-lan-kpi-1"], "researchOutcomes", [0], op="distinct")
    metric(components["v3-lan-kpi-2"], "researchSubtopics", [0], op="count")
    metric(components["v3-lan-kpi-3"], "researchSubtopics", [1])
    metric(components["v3-lan-kpi-5"], "researchSubtopics", [1], match="成果归档")
    metric(components["v3-lan-kpi-6"], "researchSubtopics", [2], match="成果归档")
    template(
        components["v3-ov-research-topic-note"], "text", "{project} · {projects} 项重大项目 · {topics} 个子课题",
        project={"dataset": "researchOutcomes", "op": "first", "column": 0},
        projects={"dataset": "researchOutcomes", "op": "distinct", "column": 0},
        topics={"dataset": "researchSubtopics", "op": "count"},
    )
    components["v3-lan-range-p-title"]["_text"] = "阶段成果确认时间（1–{throughMonth} 月）"

    # Audit totals are calculated; the separate summary table repeated the detail table.
    audit_rows = datasets["auditDetails"]["rows"]
    datasets["auditDetails"]["rows"] = [row for row in audit_rows if row[0] != "合计"]
    bind(audit_table, "auditDetails", kind="append-total")
    metric(components["v3-sec-kpi-3"], "auditDetails", [2])
    remove(pages, "security", "v3-sec-audit-counts", "v3-sec-audit-count-label")
    place(components["v3-sec-audit-matrix"], 36, 296, 728, 282)
    set_text(components["v3-sec-audit-coverage-note"], "覆盖率 = 纳入定期审计的对象数 ÷ 纳管对象数，不含办公终端。")

    # Approvals and executions share one grouped chart.
    approvals = components["v3-sec-perm-butterfly"]
    executions = find_component(native["security"], "v3-sec-perm-executions")["config"]["data"]
    executions_by_network = {row[0]: row[1] for row in executions}
    datasets["permissionByNetwork"] = dataset(
        "分网络权限审批与执行",
        ["网络", "审批办结（单）", "权限执行（次）"],
        [[row[0], row[1], executions_by_network[row[0]]] for row in approvals["config"]["data"]],
        group="信息安全",
    )
    bind(approvals, "permissionByNetwork")
    approvals["config"].update(
        legendDisplay="show", legendPosition="top", legendFontSize=13, seriesColors=["#4169CB", "#217B71"],
        barWidth=15, seriesLabelFontSize=14, chartPaddingTop=40, chartPaddingRight=40,
    )
    place(approvals, 808, 272, 516, 290)
    remove(pages, "security", "v3-sec-perm-executions", "v3-sec-perm-approvals-title", "v3-sec-perm-executions-title")

    # The support page keeps one three-network view; the patrol chart gets the whole panel.
    remove(pages, "support", "om-support-network-table")
    place(components["v3-ops-patrol-annual"], 37, 272, 826, 304)
    set_text(components["v3-ops-patrol-p-title"], "年度巡检保养完成量（按维护对象）")
    set_text(components["v3-ops-patrol-note"], "按维护对象登记全年巡检保养单；三网分布见下方。")
    set_text(components["v3-ops-asset-note"], "核心设备与安全产品按定期审计口径统计；办公终端另行纳管。")

    # Pie categories carry names only; counts and shares are drawn from the values.
    for identifier, header, name in (
        ("v3-bd-type-pie", "已验收里程碑（项）", "已验收里程碑按工作类型分布"),
        ("v3-sec-siem-pie", "已结案（起）", "SIEM 已结案事件等级构成"),
    ):
        components[identifier]["name"] = name
        config = components[identifier]["config"]
        config["header"] = [config["header"][0], header]
        config["data"] = [[strip_count(row[0]), row[1]] for row in config["data"]]
    remove(pages, "overview", "v3-ov-build-ring-label")
    datasets["buildDeliveries"]["rows"] = [
        ["BI 平台" if row[0] == "BI 决策平台" else row[0], *row[1:]] for row in datasets["buildDeliveries"]["rows"]
    ]

    # Headline figures read the same rows as the chart beside them, so one edit updates both.
    metric(components["v3-sec-kpi-6"], "v3-sec-siem-pie", [1])
    metric(components["v3-sec-kpi-4"], "v3-sec-monthly-combo", [3])
    metric(components["v3-ov-kpi-install"], "v3-ops-kpi-3", [1])

    # Primary/backup coverage is counted from the per-system configuration chart.
    coverage = components["v3-tm-coverage-bullet"]
    datasets["backupCoverage"] = extract_data(coverage, label="关键系统主备岗位配置", group="队伍保障")
    bind(coverage, "backupCoverage")
    complete = {"dataset": "backupCoverage", "op": "countWhere", "column": 2, "equals": 0}
    total = {"dataset": "backupCoverage", "op": "count"}
    for identifier in ("v3-tm-kpi-6", "v3-ov-team-coverage"):
        card = components[identifier]
        metric(card, "backupCoverage", [2], op="countWhere", equals=0)
        card["config"].update(title="关键系统主备配齐", precision=0)
        card["_view"]["label"] = "关键系统主备配齐"
        template(card, "suffix", " / {total}", total=total)
    template(components["v3-tm-bul-p-title"], "text", "主备岗位配置 · {complete} 个系统已配齐", complete=complete)
    template(
        components["v3-tm-coverage-note"], "text", "每个关键系统按主岗、备岗共 2 岗配置；{gaps}",
        gaps={
            "dataset": "backupCoverage", "op": "list", "column": 2, "greaterThan": 0,
            "item": "{0}缺 {2} 岗", "separator": "、", "suffix": "待补齐。", "empty": "全部已配齐。",
        },
    )

    # The overview team strip shows each group's year-end headcount.
    group_card = components["v3-ov-team-people"]
    for index, row in enumerate(components["v3-tm-headcount"]["config"]["data"]):
        card = copy.deepcopy(group_card)
        card["id"] = f"om-ov-team-group-{index}"
        card["name"] = row[0]
        card["config"].update(title=row[0], valueColor="#4f6684")
        card["config"]["data"] = [[row[0], row[2]]]
        place(card, 724 + 170 * index, 985, 160, 69)
        metric(card, "teamHeadcount", [2], [index])
        pages["overview"]["components"].append(card)
    place(components["v3-ov-team-groups"], 1250, 1000, 620, 44)
    set_text(components["v3-ov-team-groups"], "各组职责与关键系统主备配置见队伍保障专题")

    neutral_terms = {
        "专网科研与局域网安全": "科研项目",
        "专网科研": "科研项目",
        "专网课题": "科研课题",
        "装备系统配套局域网": "协作管理研究",
        "装备配套局域网": "协作管理研究",
        "局域网安全验收": "成果确认与归档",
        "安全验收确认单": "成果确认记录",
        "安全验收方向": "成果归档方向",
        "安全验收": "成果归档",
    }

    def neutralize(value):
        if isinstance(value, str):
            for before, after in neutral_terms.items():
                value = value.replace(before, after)
        if isinstance(value, list):
            return [neutralize(child) for child in value]
        if isinstance(value, dict):
            return {key: neutralize(child) for key, child in value.items()}
        return value

    for identifier, text in {
        "v3-bd-gantt-p-title": "三大系统代表性建设与验收甘特图（按月）",
        "v3-bd-pie-p-title": "已验收里程碑按工作类型分布",
        "v3-ov-support-topic-note": "分项工作量见运维与技术支撑专题",
        "v3-ov-security-topic-note": "安全中心结案、防火墙日志与审计记录见专题",
        "v3-ops-install-p-title": "全年终端装机作业构成",
        "v3-ops-rent-p-title": "设备借出与归还",
        "v3-ops-rent-note": "比较本年借出与归还；年末在借量需要期初在借数据。",
        "v3-ops-key-p-title": "终端登录 Key 月度借还（件次）",
        "v3-sec-perm-note": "审批按办结单计，权限执行按操作次数计。",
        "v3-sec-perm-approvals-title": "审批办结（单）",
        "v3-sec-perm-executions-title": "权限执行（次）",
        "v3-lan-header-subtitle": "年度课题成果 · 阶段任务与确认记录",
        "v3-lan-timeline-note": "确认月份按年度业务记录填写。",
        "v3-tm-header-subtitle": "专业组人员、职责和主备配置",
        "v3-tm-hc-p-title": "专业组年末人数同比",
    }.items():
        set_text(components[identifier], text)
    components["v3-ov-team-change"]["config"]["title"] = "较上年末人数变化"
    components["v3-ov-team-change"]["_view"]["label"] = "较上年末人数变化"

    for page in pages.values():
        for component in page["components"]:
            for action in component.get("actions", []):
                target = action.get("jumpUrlTemplate", "")
                if target.startswith("screen-ref:"):
                    target_id = next(key for key, spec in native.items() if target == f"screen-ref:{spec['name']}")
                    action.clear()
                    action.update(
                        type="drill-view",
                        label=f"切换至{pages[target_id]['name']}",
                        drillViewId=target_id,
                        drillViewLabel=pages[target_id]["name"],
                    )
            if component["id"].endswith("-header-date"):
                component["_text"] = "{year} 年度 · 1–{throughMonth} 月 · 示例数据"
            elif component["id"].endswith("-header-subtitle"):
                text = component["config"].get("text", "")
                if text.startswith("1–12 月"):
                    component["_text"] = text.replace("1–12 月", "1–{throughMonth} 月")

            config = component["config"]
            if "header" not in config or "data" not in config:
                continue
            if "_dataset" not in component:
                key = component["id"]
                datasets[key] = extract_data(component, group=page["name"])
                bind(component, key)
            del config["header"], config["data"]
            if component["type"] == "number-card":
                config.pop("value", None)
            config["staticEditMode"] = "json"
            component["dataSource"] = {"type": "static", "sourceType": "static"}

    return neutralize({
        "report": {"year": 2026, "throughMonth": 12},
        "datasets": datasets,
        "pages": list(pages.values()),
        "screen": screen,
    })


if __name__ == "__main__":
    print(json.dumps(make_payload(), ensure_ascii=False, indent=2, allow_nan=False))
