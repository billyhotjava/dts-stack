"""Build the self-contained offline OM dashboard from the checked-in screen templates."""

import json
import re
import subprocess
import sys
from pathlib import Path


FOLDER = Path(__file__).resolve().parent
REPOSITORY = next(parent for parent in FOLDER.parents if (parent / "source/dts-platform-webapp").is_dir())
ECHARTS = REPOSITORY / "source/dts-platform-webapp/node_modules/echarts"
XLSX = REPOSITORY / "source/dts-platform-webapp/node_modules/xlsx"
MAX_DTS_IMPORT_BYTES = 2 * 1024 * 1024


def encode_json(value, *, pretty=False):
    options = {"indent": 2} if pretty else {"separators": (",", ":")}
    return json.dumps(value, ensure_ascii=False, **options).replace("<", "\\u003c")


def script(code, attributes=""):
    if re.search(r"</script", code, re.IGNORECASE):
        raise ValueError("Inline script contains a closing script tag.")
    return f"<script{attributes}>\n{code}\n</script>"


def build(portal, output, adjust_payload=None):
    """Writes portal.html with every block inlined; adjust_payload may restyle the generated screen."""
    generated = subprocess.run(
        [sys.executable, str(FOLDER / "generate_payload.py")], check=True, stdout=subprocess.PIPE, text=True,
    )
    payload = json.loads(generated.stdout)
    if adjust_payload:
        payload = adjust_payload(payload)
    html = Path(portal).read_text(encoding="utf-8")
    chart_library = (ECHARTS / "dist/echarts.common.min.js").read_text(encoding="utf-8")
    chart_library = re.sub(r"\n//# sourceMappingURL=.*\Z", "", chart_library)
    license_text = (ECHARTS / "LICENSE").read_text(encoding="utf-8")
    license_notice = (ECHARTS / "NOTICE").read_text(encoding="utf-8")
    workbook_library = (XLSX / "dist/xlsx.mini.min.js").read_text(encoding="utf-8")
    workbook_library = re.sub(r"\n//# sourceMappingURL=.*\Z", "", workbook_library)
    workbook_license = (XLSX / "LICENSE").read_text(encoding="utf-8")
    readable_data = {key: payload[key] for key in ("report", "datasets")}
    native_layout = {key: payload[key] for key in ("screen", "pages")}
    blocks = {
        "DATA": script(encode_json(readable_data, pretty=True), ' id="om-data" type="application/json"'),
        "TEMPLATE": script(encode_json(native_layout), ' id="om-template" type="application/json"'),
        "ECHARTS": script(f"/*\n{license_notice}\n{license_text}\n*/\n{chart_library}"),
        "CHARTS": script((FOLDER / "render-charts.js").read_text(encoding="utf-8")),
        "XLSX": script(f"/*\n{workbook_license}\n*/\n{workbook_library}"),
        "WORKBOOK": script((FOLDER / "workbook.js").read_text(encoding="utf-8")),
        "APP": script((FOLDER / "render-portal.js").read_text(encoding="utf-8")),
    }
    for marker, block in blocks.items():
        html = html.replace(f"<!--OM_{marker}-->", block)
    source = {"components": [{"config": {"html": html}}]}
    package_bytes = len(json.dumps(source, ensure_ascii=False).encode("utf-8"))
    if package_bytes + 4096 > MAX_DTS_IMPORT_BYTES:
        raise ValueError(f"Standalone H5 exceeds the DTS import budget ({package_bytes:,} bytes).")
    output = Path(output)
    output.write_text(html, encoding="utf-8")
    print(f"{output.name}: {len(html.encode('utf-8')):,} bytes; DTS import source {package_bytes:,} bytes.")


def main():
    build(FOLDER / "portal.html", FOLDER / "index.html")


if __name__ == "__main__":
    main()
