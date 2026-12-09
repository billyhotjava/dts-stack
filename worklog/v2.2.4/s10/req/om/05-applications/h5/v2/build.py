"""Build the glacier-blue variant (om/index-v2.html style) of the offline OM dashboard.

Data, Excel template and page layout come from the parent folder; colours, text sizes and a few
chart details follow om/index-v2.html.
"""

import importlib.util
import sys
from pathlib import Path


sys.dont_write_bytecode = True
FOLDER = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("om_h5_build", FOLDER.parent / "build.py")
om_build = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(om_build)

# One cool family around the masthead blue: blue, teal and light blue for categories, gold only
# for the fourth slice or things still pending. Every indicator number uses the masthead blue.
BLUE, TEAL, LIGHT_BLUE, GOLD = "#2f6fd6", "#2a9d8f", "#62a6ee", "#e39a2d"
SERIES = {
    "#4169cb": BLUE, "#217b71": TEAL, "#7656bd": LIGHT_BLUE, "#6491ed": GOLD,
    "#6148ab": "#2356c4", "#146a5e": TEAL, "#2d55ac": LIGHT_BLUE,
    "#9eb6eb": "#b9d3f5", "#ad96cf": "#d5dde8",
}
VALUE_COLOR = "#2356c4"
# Surfaces, borders and text → index-v2 light-theme --bs-* tokens and tints.
SURFACES = {
    "#edf3fe": "#eef5ff", "#f1f5fd": "#eef5ff", "#e9f5f1": "#eef5ff", "#f0f9f7": "#eef5ff", "#f2eefc": "#eef5ff",
    "#c8e6df": "#c9dcf5", "#cbe8e2": "#c9dcf5", "#d5e2fa": "#c9dcf5", "#dfd5f7": "#c9dcf5",
    "#e2e8f0": "#dce4ee", "#dce5f2": "#dce4ee",
    "#152642": "#1e2833", "#172a46": "#1e2833", "#0f172a": "#1e2833", "#1e293b": "#1e2833",
    "#4d637f": "#5a6878", "#475569": "#5a6878", "#2563eb": "#2f6fd6",
    "#e8f0fd": "#eaf2fe", "#eff6ff": "#eaf2fe", "#314e79": "#1e4278", "#eaf1fc": "#eef5ff",
}
# Smallest text sizes inside components, so charts and tables read at wall-display distance.
MIN_FONT = {
    "axisFontSize": 15, "legendFontSize": 15, "seriesLabelFontSize": 14,
    "fontSize": 16, "headerFontSize": 16,
}
CHART_TYPES = {"bar-chart", "line-chart", "combo-chart", "pie-chart", "tree-chart"}


def recolor(value, colors):
    if isinstance(value, dict):
        return {key: recolor(item, colors) for key, item in value.items()}
    if isinstance(value, list):
        return [recolor(item, colors) for item in value]
    if isinstance(value, str):
        return colors.get(value.lower(), value)
    return value


def restyle_component(component):
    colors = {**SURFACES, **({} if component["type"] == "number-card" else SERIES)}
    component = {**component, "config": recolor(component["config"], colors)}
    config = component["config"]
    if component["type"] == "number-card":
        config["valueColor"] = VALUE_COLOR
    if component["type"] in CHART_TYPES:
        narrow = component["width"] < 480  # overview mini charts keep every month label
        for key in ("axisFontSize", "legendFontSize", "seriesLabelFontSize"):
            config[key] = max(config.get(key, 0), MIN_FONT[key] - (2 if narrow else 0))
    elif component["type"] == "table":
        for key in ("fontSize", "headerFontSize"):
            config[key] = max(config.get(key, 0), MIN_FONT[key])
    elif component["type"] == "title" and component["id"].endswith("-note"):
        config["fontSize"] = max(config.get("fontSize", 0), 14)
    return component


def research_tree(component):
    """The research tree shows confirmation months and counts on its nodes, as in index-v2."""
    component["_view"] = {
        "kind": "select", "columns": [0, 1, 2, 3, 4],
        "header": ["重大项目", "子课题", "阶段成果", "确认月份", "成果数"],
    }
    component["config"].update({
        "treeDepth": 3, "treeLeafNote": 3, "treeLeafNoteFormat": "{note} 月",
        "treeRootNote": "{children} 个子课题 · {total} 项成果", "treeBranchNote": "{total} 项成果",
        "seriesLabelFontSize": 16,
    })


def build_gantt(page):
    """Projects move into the first column and the legend into the panel heading, so rows can grow.

    The gantt panel ends where the second bottom panel ends, and the quarterly panel takes the
    position and width of the bottom-right panel, so both rows share column edges.
    """
    components = {component["id"]: component for component in page["components"]}
    panel, gantt = components["v3-bd-gantt-p-bg"], components["v3-bd-gantt"]
    gantt["height"] = panel["y"] + panel["height"] - gantt["y"] - 12
    settings = gantt["config"]["annualGantt"]
    settings.update({"rowHeight": 34, "barHeight": 16, "projectColumnWidth": 112})
    settings["columns"] = [column for column in settings["columns"] if column["field"] != "成果类型"]
    settings["tooltipFields"] = ["成果类型", *settings.get("tooltipFields", [])]
    page["components"] = [component for component in page["components"] if component["id"] != "v3-bd-timeline-note"]

    middle, right = components["v3-bd-empower-p-bg"], components["v3-bd-deliv-p-bg"]
    shrink = panel["x"] + panel["width"] - (middle["x"] + middle["width"])
    for key in ("v3-bd-gantt-p-bg", "v3-bd-gantt-p-title", "v3-bd-gantt"):
        components[key]["width"] -= shrink
    combo = components["v3-bd-combo-p-bg"]
    shift, grow = right["x"] - combo["x"], right["width"] - combo["width"]
    for key in ("v3-bd-combo-p-bg", "v3-bd-combo-p-bar", "v3-bd-combo-p-title", "v3-bd-quarter-combo"):
        components[key]["x"] += shift
        if key != "v3-bd-combo-p-bar":
            components[key]["width"] += grow


# Shared column edges (template x coordinates) so the top and bottom rows of a page line up.
COLUMNS = {
    "security": ([("v3-sec-audit-p-bg", "v3-sec-perm-p-bg", "v3-sec-siem-p-bg"),
                  ("v3-sec-trend-p-bg", "v3-sec-break-p-bg", "v3-sec-log-p-bg")],
                 [(20, 760), (776, 1316), (1332, 1900)]),
    "support": ([("v3-ops-patrol-p-bg", "v3-ops-install-p-bg", "v3-ops-sla-p-bg"),
                 ("v3-ops-pct-p-bg", "v3-ops-rent-p-bg", "v3-ops-key-p-bg")],
                [(20, 700), (716, 1308), (1324, 1900)]),
    "research": ([("v3-lan-tree-p-bg", "v3-lan-range-p-bg"), ("v3-lan-gantt-p-bg", "v3-lan-bar-p-bg")],
                 [(20, 1204), (1220, 1900)]),
}


def align_columns(page, rows, edges):
    """Moves each panel onto its column and maps the components inside it along with the panel."""
    components = {component["id"]: component for component in page["components"]}
    for row in rows:
        for panel_id, (left, right) in zip(row, edges, strict=True):
            panel = components[panel_id]
            old_left, old_right = panel["x"], panel["x"] + panel["width"]
            top, bottom = panel["y"], panel["y"] + panel["height"]
            scale = (right - left) / (old_right - old_left)
            inside = [component for component in page["components"]
                      if old_left <= component["x"] < old_right and top <= component["y"] < bottom]
            for component in inside:
                start = left + round((component["x"] - old_left) * scale)
                if component["width"] > 8:  # title colour bars keep their width
                    end = left + round((component["x"] + component["width"] - old_left) * scale)
                    component["width"] = end - start
                component["x"] = start


# The same network colours everywhere: B deep blue, N teal, A light blue.
NETWORK_BNA = ["#2356c4", TEAL, LIGHT_BLUE]
NETWORK_ANB = NETWORK_BNA[::-1]


def retype(component, kind, **config):
    component["type"] = kind
    component["config"].update(config)


def copy_component(component, identifier, **changes):
    return {**component, "config": dict(component["config"]), "id": identifier, **changes}


def rework_security(page, components):
    """Coverage as rings, approvals as per-network cards, checks and re-checks as a two-level donut."""
    retype(components["v3-sec-audit-matrix"], "ring-chart", ringRow="合计", ringMax=100, ringSuffix="%")
    retype(components["v3-sec-perm-butterfly"], "stat-cards", seriesColors=NETWORK_ANB)
    retype(components["v3-sec-break-bar"], "pie-chart", pieNested=True, seriesColors=NETWORK_ANB)
    components["v3-sec-siem-pie"]["config"]["seriesColors"] = [LIGHT_BLUE, BLUE, GOLD]  # low, medium, high


def rework_support(page, components):
    """Network work as a heat table (the overview keeps the stacked bars); Key loans as lines."""
    network = components["v3-ops-network-percent"]
    network["_view"] = {**network["_view"], "kind": "network-table"}
    retype(network, "heat-table", heatColumns=[1, 2, 3], heatTotal=4, fontSize=16, seriesColors=NETWORK_BNA)
    retype(components["v3-ops-key-bar"], "line-chart", smooth=False, showArea=True, axisSeriesLabelStrategy="first")


def rework_team(page, components):
    """Headcount as a donut, backup posts as a completion ring, and the duty tables in two panels."""
    headcount = components["v3-tm-headcount"]
    headcount["_view"] = {"kind": "select", "columns": [0, 2], "header": ["专业组", "本年末（人）"]}
    retype(headcount, "pie-chart", seriesColors=NETWORK_ANB)
    headcount["height"] = 300
    note = copy_component(components["v3-tm-coverage-note"], "v3-tm-headcount-note", x=48, width=536)
    note["_format"] = {"text": {"template": "上年末 {last} 人 → 本年末 {now} 人", "values": {
        "last": {"dataset": "teamHeadcount", "op": "sum", "column": 1},
        "now": {"dataset": "teamHeadcount", "op": "sum", "column": 2},
    }}}
    components["v3-tm-hc-p-title"]["config"]["text"] = "专业组年末人数构成"
    retype(components["v3-tm-coverage-bullet"], "status-chart",
           statusPendingColumn=2, statusDoneColumn=1, statusCaption="已配齐",
           statusDoneText="已配齐 {done} 岗", statusPendingText="已配 {done} 岗 · 缺 {pending} 岗",
           seriesColors=[TEAL, GOLD])
    coverage_note = components["v3-tm-coverage-note"]["_format"]["text"]["values"]["gaps"]
    coverage_note.update(item="{0}缺 {2} 岗待补齐", missingItem="{0}缺岗数未填报", suffix="。")

    # The backup-post table needs about 1060px, so row 3 splits at 800 and row 2 shares that edge.
    left, right = (20, 800), (816, 1900)
    panel, title, bar = (components[key] for key in ("v3-tm-mat-p-bg", "v3-tm-mat-p-title", "v3-tm-mat-p-bar"))
    offset = right[0] - left[0]
    added = [
        copy_component(panel, "v3-tm-bak-p-bg", x=right[0], width=right[1] - right[0]),
        copy_component(title, "v3-tm-bak-p-title", x=title["x"] + offset, width=right[1] - right[0] - 44),
        copy_component(bar, "v3-tm-bak-p-bar", x=bar["x"] + offset),
    ]
    added[1]["config"]["text"] = "关键系统主备保障"
    panel["width"] = left[1] - left[0]
    title["width"] = left[1] - left[0] - 44
    title["config"]["text"] = "分组职责与保障对象"
    duties, backups = components["om-team-duties-table"], components["om-team-coverage-table"]
    duties["width"] = left[1] - left[0] - 24
    backups["x"], backups["width"] = right[0] + 12, right[1] - right[0] - 24
    for table in (duties, backups):  # start right under the panel title bar
        table["height"] += table["y"] - (panel["y"] + 58)
        table["y"] = panel["y"] + 58
    for column, width in zip(duties["config"]["columns"], (120, 345, 315), strict=True):
        column["width"] = width
    page["components"] += [note, *added]
    align_columns(page, [("v3-tm-hc-p-bg", "v3-tm-bul-p-bg", "v3-tm-eff-p-bg")], [left, (816, 1350), (1366, 1900)])


def rework_research(page, components):
    """The sub-topic comparison repeats the tree's branches, so it becomes one card per sub-topic."""
    cards = components["v3-lan-sub-bar"]
    cards["_view"] = {"kind": "select", "columns": [0, 1, 2], "header": ["子课题", "已完成任务（项）", "已确认成果（项）"]}
    retype(cards, "stat-cards", seriesColors=[BLUE, TEAL, LIGHT_BLUE], cardValueFontSize=40, cardLayout="rows")


def place(components, identifier, x, y, width=None, height=None):
    component = components[identifier]
    component["x"], component["y"] = x, y
    if width is not None:
        component["width"] = width
    if height is not None:
        component["height"] = height


def rework_overview(page, components):
    """Three rows like the topic pages: KPIs; build, network and team; security, support and research.

    Column edges follow the topic pages' thirds. The build panel drops its quarterly bars (the build
    page has them) and the team strip becomes the third panel of row 2.
    """
    edges = [(20, 636), (652, 1268), (1284, 1900)]
    top, top_bottom, low, low_bottom = 228, 614, 630, 1060

    def panel(prefix, left, y, height):
        place(components, f"{prefix}-bg", left, y, 616, height)
        place(components, f"{prefix}-title", left + 28, y + 12, 560)
        place(components, f"{prefix}-accent", left + 18, y + 19)

    # Row 2, build: the donut on the left, the three delivered systems stacked on the right.
    left = edges[0][0]
    panel("v3-ov-range", left, top, top_bottom - top)
    place(components, "v3-ov-build-range", left + 12, 280, 240, 290)
    place(components, "v3-ov-range-note", left + 16, 576, 236, 24)
    for index in range(3):
        y, x = 285 + 105 * index, left + 262
        place(components, f"v3-ov-outcome-bg-{index}", x, y, 342, 96)
        place(components, f"v3-ov-outcome-{index}", x + 14, y + 12, 104, 72)
        place(components, f"v3-ov-outcome-note-{index}", x + 124, y + 4, 208, 48)
        place(components, f"v3-ov-outcome-application-{index}", x + 124, y + 52, 208, 40)

    # Row 2, network shares.
    left = edges[1][0]
    panel("v3-ov-network", left, top, top_bottom - top)
    place(components, "v3-ov-network-share", left + 12, 275, 592, 289)
    components["v3-ov-network-share"]["config"]["seriesColors"] = NETWORK_BNA
    place(components, "v3-ov-network-definitions", left + 20, 562, 580, 20)
    place(components, "v3-ov-network-note", left + 20, 584, 580, 22)

    # Row 2, team: six figures in two rows of cards.
    left = edges[2][0]
    panel("v3-ov-team", left, top, top_bottom - top)
    components["v3-ov-team-title"]["height"] = 36
    figures = ["v3-ov-team-people", "v3-ov-team-change", "v3-ov-team-coverage",
               "om-ov-team-group-0", "om-ov-team-group-1", "om-ov-team-group-2"]
    for index, identifier in enumerate(figures):
        row, column = divmod(index, 3)
        place(components, identifier, left + 12 + 200 * column, 286 + 142 * row, 192, 130)
        components[identifier]["config"].update(titleFontSize=15, valueFontSize=30)
    place(components, "v3-ov-team-groups", left + 20, 584, 580, 22)
    components["v3-ov-team-groups"]["config"].update(fontSize=13)

    # Row 3: the security, support and research summaries grow from 458×334 into the thirds.
    page["components"] = [component for component in page["components"]
                          if not component["id"].startswith(("v3-ov-build-topic-", "v3-ov-build-quarter"))]
    for prefix, (left, right) in zip(("security", "support", "research"), edges, strict=True):
        old = components[f"v3-ov-{prefix}-topic-bg"]
        old_left, old_top = old["x"], old["y"]
        scale_x, scale_y = (right - left) / old["width"], (low_bottom - low) / old["height"]
        for component in page["components"]:
            if not (old_left <= component["x"] < old_left + old["width"] and old_top <= component["y"] < old_top + old["height"]):
                continue
            component["x"] = left + round((component["x"] - old_left) * scale_x)
            component["y"] = low + round((component["y"] - old_top) * scale_y)
            if component["width"] > 8:
                component["width"] = round(component["width"] * scale_x)
            if component["type"] in CHART_TYPES or component["type"] == "shape" and component["width"] > 8:
                component["height"] = round(component["height"] * scale_y)


REWORK = {"overview": rework_overview, "security": rework_security, "support": rework_support, "team": rework_team, "research": rework_research}


HEADER_BAND = 46  # panel title bar height in portal.html (.report-panel)


def align_panel_headings(page):
    """Centres every panel title and its accent marks in the panel's title bar."""
    components = page["components"]
    panels = [component for component in components
              if component["type"] == "shape" and component["id"].endswith("-bg") and component["height"] >= 260]
    for panel in panels:
        def heading(component, kinds, depth):
            return (component["type"] in kinds and panel["x"] <= component["x"] < panel["x"] + panel["width"]
                    and 0 <= component["y"] - panel["y"] <= depth)
        for component in components:
            if heading(component, {"title"}, 20) and component["id"].endswith("-title"):
                component["y"], component["height"] = panel["y"] + (HEADER_BAND - 32) // 2, 32
                component["x"] = panel["x"] + 34
            elif heading(component, {"shape"}, 30) and component["id"].endswith(("-accent", "-p-bar")):
                component["x"], component["y"], component["height"] = panel["x"] + 15, panel["y"] + 14, 18


def restyle(payload):
    pages = [{**page, "components": [restyle_component(component) for component in page["components"]]}
             for page in payload["pages"]]
    found = set()
    for page in pages:
        for component in page["components"]:
            if component["id"] == "v3-lan-tree":
                research_tree(component)
                found.add(component["id"])
        if page["id"] == "build":
            build_gantt(page)
            found.add("build")
        if page["id"] in COLUMNS:
            align_columns(page, *COLUMNS[page["id"]])
        if page["id"] in REWORK:
            REWORK[page["id"]](page, {component["id"]: component for component in page["components"]})
            found.add(page["id"])
        align_panel_headings(page)
    expected = {"v3-lan-tree", "build", *REWORK}
    if found != expected:
        raise KeyError(f"v2 layout targets missing: {sorted(expected - found)}")
    return {**payload, "screen": recolor(payload["screen"], SURFACES), "pages": pages}


if __name__ == "__main__":
    om_build.build(FOLDER / "portal.html", FOLDER / "index.html", restyle)
