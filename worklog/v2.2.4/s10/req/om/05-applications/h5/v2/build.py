"""Build the glacier-blue variant (om/index-v2.html style) of the offline OM dashboard.

Data, Excel template and page layout come from the parent folder; only colours and chrome differ.
"""

import importlib.util
import sys
from pathlib import Path


sys.dont_write_bytecode = True
FOLDER = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("om_h5_build", FOLDER.parent / "build.py")
om_build = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(om_build)

# Template colours of the default build mapped to the index-v2 glacier-blue palette.
COLORS = {
    "#4169cb": "#2f6fd6", "#217b71": "#1d9a7c", "#7656bd": "#6a5fe0", "#6491ed": "#38a3e8",
    "#6148ab": "#5146c4", "#146a5e": "#16806a", "#2d55ac": "#2459bd",
    "#9eb6eb": "#9cc4f2", "#ad96cf": "#a9a3ef", "#4f6684": "#0e8fb8",
    "#edf3fe": "#eaf2fd", "#e9f5f1": "#e6f5f0", "#f2eefc": "#efeefe", "#f1f5fd": "#eef4fc", "#f0f9f7": "#ecf7f3",
    "#e2e8f0": "#dce4ee", "#dce5f2": "#dce4ee", "#d5e2fa": "#cddcf3",
    "#152642": "#1e2833", "#172a46": "#1e2833", "#4d637f": "#5a6878", "#475569": "#5a6878", "#2563eb": "#2f6fd6",
    "#e8f0fd": "#e6effb", "#314e79": "#2a4a78",
}


def recolor(value):
    if isinstance(value, dict):
        return {key: recolor(item) for key, item in value.items()}
    if isinstance(value, list):
        return [recolor(item) for item in value]
    if isinstance(value, str):
        return COLORS.get(value.lower(), value)
    return value


def restyle(payload):
    """Recolours the layout only; report and dataset values stay as generated."""
    return {**payload, "screen": recolor(payload["screen"]), "pages": recolor(payload["pages"])}


if __name__ == "__main__":
    om_build.build(FOLDER / "portal.html", FOLDER / "index.html", restyle)
