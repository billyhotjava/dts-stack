"""Normalize package ODS declarations using the tested ingestion implementation."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import ast
import hashlib
import json
import re
from pathlib import Path
import yaml

ROOT = next(p for p in Path(__file__).resolve().parents if (p / ".git").exists())

def require_contract(expected_commit=None):
    path = ROOT / "source/dts-ingestion/target/file-ods-contract.json"
    if not path.exists():
        raise RuntimeError("Run the official ingestion FileOdsContractTest before building model packages")
    data = json.loads(path.read_text())
    for name, expected in data["sourceHashes"].items():
        if hashlib.sha256((ROOT / name).read_bytes()).hexdigest() != expected:
            raise RuntimeError("Ingestion contract is stale: " + name)
    if expected_commit is not None and data["sourceCommit"] != expected_commit:
        raise RuntimeError("Regenerate the ingestion contract from the committed package build SHA")
    return data

def normalize_ods_project(project):
    contract = require_contract()
    technical = {c["name"]: c for c in contract["technicalColumns"]}
    shapes = {}
    for path in sorted((project / "models/ods").glob("*.sql")):
        header, newline, body = path.read_text().partition("\n")
        call = ast.parse(header[3:-3].strip(), mode="eval").body
        if not isinstance(call, ast.Call) or call.func.id != "config" or call.args:
            raise ValueError("Expected literal ODS config: " + str(path))
        config = {k.arg: ast.literal_eval(k.value) for k in call.keywords}
        if config.get("materialized") != "dts_schema_only":
            raise ValueError("Unexpected ODS materialization")
        columns = []
        for original in config["dts_columns"]:
            column = dict(original)
            name = column["name"]
            if name == "id":
                column.update(data_type="bigint", nullable=False, identity=True)
            elif name in technical:
                column["data_type"] = technical[name]["data_type"]
                # File, execution and source defaults belong to the ingestion run.
                if column.get("default") == "EXCEL_SOURCE":
                    column.pop("default")
            else:
                column["data_type"] = contract["businessStringType"]
            columns.append(column)
        config["dts_columns"] = columns
        if config["dts_primary_keys"] != ["id"]:
            raise ValueError("File landing models require the generated id primary key")
        shapes[path.stem] = {c["name"]: c for c in columns}
        for column in columns:
            pattern = r"cast\(null as [^)]+\) as " + re.escape(column["name"]) + r"\b"
            body, count = re.subn(pattern, "cast(null as " + column["data_type"] + ") as " + column["name"], body)
            if count != 1:
                raise ValueError("Expected one structural SQL column: " + path.stem + "." + column["name"])
        path.write_text("{{ config(" + ", ".join(k + "=" + repr(v) for k, v in config.items()) + ") }}" + newline + body)
    for path in (project / "models/ods").glob("*.yml"):
        data = yaml.safe_load(path.read_text())
        for model in data.get("models", []):
            for column in model.get("columns", []):
                column["data_type"] = shapes[model["name"]][column["name"]]["data_type"]
        path.write_text(yaml.safe_dump(data, allow_unicode=True, sort_keys=False))
    path = project / "ods-tables.json"
    data = json.loads(path.read_text())
    for table in data["tables"]:
        table["columns"] = [shapes[table["name"]][c["name"]] for c in table["columns"]]
    data["fileLandingContract"] = {
        "sourceCommit": contract["sourceCommit"], "generatedBy": "FileOdsContractTest",
        "sourceHashes": contract["sourceHashes"], "dynamicSourceDefaults": True
    }
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n")
    # Carry the exact production DDL used by isolated acceptance with each package.
    contract = dict(contract)
    contract["landingSql"] = {name: contract["landingSql"][name] for name in shapes}
    (project / "file-ods-contract.json").write_text(json.dumps(contract, ensure_ascii=False, indent=2) + "\n")
    # New packages use the reviewed runtime macro, not the immutable source archive's old copy.
    (project / "macros").mkdir(exist_ok=True)
    (project / "macros/dts_schema_only.sql").write_bytes(
        (ROOT / "services/dts-dbt/macros/dts_schema_only.sql").read_bytes())
