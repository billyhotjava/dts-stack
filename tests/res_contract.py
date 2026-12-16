"""Generate the immutable RES-01-v1 resources. The default command only verifies them."""
import argparse
import csv
import hashlib
import json
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "source"
PLATFORM = ROOT / "dts-platform/src/main/resources"
PACKAGE = PLATFORM / "standard-packages/wind-res-01-standards"
INGESTION = ROOT / "dts-ingestion/src/main/resources/wind"
MAPPING = PACKAGE / "res-01-mapping.csv"
ELEMENTS = PACKAGE / "02-data-elements.csv"
DICTIONARY = PLATFORM / "wind/res-01-dictionary.tsv"
PARSER = INGESTION / "res-01.tsv"


def derive():
    with MAPPING.open(encoding="utf-8", newline="") as source:
        rows = list(csv.DictReader(source))
    if Counter(r["status"] for r in rows) != {"DEFINED": 66, "PENDING": 123, "RESERVED": 12}:
        raise SystemExit("RES-01-v1 status counts must be 66/123/12")
    for field in ("code", "standard_field", "physical_field"):
        seen = set()
        for row in rows:
            if field == "physical_field" and row["status"] == "RESERVED":
                continue
            value = row[field]
            if not value or value in seen:
                raise SystemExit(f"{row['code']} {field}: missing or duplicate {value!r}")
            seen.add(value)
    elements = ["field_name_cn field_name_en data_type data_length data_precision data_scale nullable domain description source_system code_set default_value is_pk security_level".split()]
    dictionary = ["seq code unit field in_res01 cn_name group status".split()]
    parser = ["code unit field description group status".split()]
    for seq, row in enumerate(rows, 1):
        code, unit, field, physical, flag, status, name, group, component, discipline = row.values()
        if not unit or not name or not group or (flag, physical) != (("N", "") if status == "RESERVED" else ("Y", field)):
            raise SystemExit(f"{code}: invalid unit, description or physical_field")
        description = "当前批次待业务释义，保留原值入库" if status == "PENDING" else "说明：" + name
        if status == "RESERVED":
            description += "（本算例未提供，预留标准，不生成零值）"
        kind = ["NUMERIC", "", "18", "4", "N"] if code == "Time" else ["DOUBLE", "", "", "", "Y"]
        elements.append([name, field, *kind, "海上风电-" + group,
                         f"RES原始变量：{code}；单位：{unit}；分组：{group}；{description}", "WIND_SIM_RES", "", "", "N", "INTERNAL"])
        dictionary.append([str(seq), code, unit, field, flag, name, group, status])
        parser.append([code, unit, physical, "待释义" if status == "PENDING" else name, group, status])
    return {ELEMENTS: elements, DICTIONARY: dictionary, PARSER: parser}


def check(path, expected, write, codes):
    delimiter = "," if path == ELEMENTS else "\t"
    if write:
        with path.open("w", encoding="utf-8", newline="") as output:
            csv.writer(output, delimiter=delimiter, lineterminator="\n" if path == PARSER else "\r\n").writerows(expected)
    with path.open(encoding="utf-8", newline="") as source:
        actual = list(csv.reader(source, delimiter=delimiter))
    for i, row in enumerate(expected):
        got = actual[i] if i < len(actual) else []
        if row != got:
            col = next((j for j, value in enumerate(row) if j >= len(got) or got[j] != value), len(row))
            code = codes[i][0]
            field = expected[0][col] if col < len(row) else "extra column"
            raise SystemExit(f"{path.name}:{i+1} {code} {field}: expected {row[col:col+1]}, got {got[col:col+1]}")
    if len(actual) != len(expected):
        raise SystemExit(f"{path.name}: expected {len(expected)-1} items, got {len(actual)-1}")


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--write", action="store_true")
    options = args.parse_args()
    # A changed version requires its own mapping and an explicit release decision.
    if hashlib.sha256(MAPPING.read_bytes()).hexdigest() != "8156910fd121f9ceee6623b2d48fc1e1364a81fb302a40f24de31bc0e6b52340":
        raise SystemExit("RES-01-v1 mapping changed. Publish a new dictionary version.")
    outputs = derive()
    for file, data in outputs.items():
        check(file, data, options.write, outputs[PARSER])
    packages = json.loads((PACKAGE.parent / "manifest.json").read_text(encoding="utf-8"))["packages"]
    manifest = next(item for item in packages if item["packageCode"] == PACKAGE.name)
    canonical = ""
    for name, expected in sorted(manifest["files"].items()):
        actual = hashlib.sha256((PACKAGE / name).read_bytes()).hexdigest()
        if actual != expected:
            raise SystemExit(f"{name}: SHA-256 mismatch, check published CSV bytes and line endings")
        canonical += f"{name}:{actual}\n"
    if hashlib.sha256(canonical.encode()).hexdigest() != manifest["contentChecksum"]:
        raise SystemExit("RES-01 package contentChecksum mismatch")
    print("RES-01-v1: verified 201 standards and 189 physical columns")
