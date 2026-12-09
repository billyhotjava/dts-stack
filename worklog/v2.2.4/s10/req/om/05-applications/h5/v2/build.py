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

# Chart series of the default build → the series colours drawn in index-v2
# (#38bdf8 sky, #10b981 emerald, #818cf8 indigo, #fbbf24 amber).
SERIES = {
    "#4169cb": "#38bdf8", "#217b71": "#10b981", "#7656bd": "#818cf8", "#6491ed": "#fbbf24",
    "#6148ab": "#818cf8", "#146a5e": "#10b981", "#2d55ac": "#38bdf8",
    "#9eb6eb": "#bae6fd", "#ad96cf": "#c7cbfb",
}
# Indicator numbers → the light-theme --c-* tokens of index-v2.
VALUES = {"#4169cb": "#2f6fd6", "#217b71": "#2fae5e", "#7656bd": "#4f6bed", "#4f6684": "#2a9d8f"}
# Surfaces, borders and text → index-v2 light-theme --bs-* tokens and tints.
SURFACES = {
    "#edf3fe": "#eaf2fe", "#f1f5fd": "#eef5ff", "#e9f5f1": "#ecfaf4", "#f0f9f7": "#ecfaf4", "#f2eefc": "#eff0fe",
    "#c8e6df": "#bdebd8", "#cbe8e2": "#bdebd8", "#d5e2fa": "#c9dcf5", "#dfd5f7": "#d6d9fc",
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
    colors = {**SURFACES, **(VALUES if component["type"] == "number-card" else SERIES)}
    component = {**component, "config": recolor(component["config"], colors)}
    config = component["config"]
    if component["type"] in CHART_TYPES:
        narrow = component["width"] < 480  # overview mini charts keep every month label
        for key in ("axisFontSize", "legendFontSize", "seriesLabelFontSize"):
            config[key] = max(config.get(key, 0), MIN_FONT[key] - (2 if narrow else 0))
        if component["id"] == "v3-lan-sub-bar":  # legend and the tallest bar label need room at 15px
            config["chartPaddingTop"] = 46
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
    """Projects move into the first column and the legend into the panel heading, so rows can grow."""
    components = {component["id"]: component for component in page["components"]}
    panel, gantt = components["v3-bd-gantt-p-bg"], components["v3-bd-gantt"]
    gantt["height"] = panel["y"] + panel["height"] - gantt["y"] - 12
    gantt["config"]["annualGantt"].update({"rowHeight": 34, "barHeight": 16, "projectColumnWidth": 112})
    page["components"] = [component for component in page["components"] if component["id"] != "v3-bd-timeline-note"]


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
    if found != {"v3-lan-tree", "build"}:
        raise KeyError(f"v2 layout targets missing: {sorted({'v3-lan-tree', 'build'} - found)}")
    return {**payload, "screen": recolor(payload["screen"], SURFACES), "pages": pages}


if __name__ == "__main__":
    om_build.build(FOLDER / "portal.html", FOLDER / "index.html", restyle)
