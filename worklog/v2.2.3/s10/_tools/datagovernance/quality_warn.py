"""Every dbt data test in the IT model packages warns instead of failing the build.

Aligned with 06patch (2026-10-19, f8e8a5434): data anomalies are reported and the build continues. ODS structure
checks of the dts_schema_only materialization and SQL errors still stop the build. The severity is written on each
test, not in dbt_project.yml, because platforms that import a package copy its YAML into their own project and never
read the package's dbt_project.yml. A warning does not correct data: duplicates, missing parents or non-standard
values still change downstream counts, exactly as before the downgrade.
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import re
from pathlib import Path

import yaml

TEST_KEYS = ("tests", "data_tests")
SINGULAR_CONFIG = re.compile(r"\{\{\s*config\(\s*severity\s*=\s*['\"][A-Za-z]+['\"]\s*\)\s*\}\}")


def _warn(test):
    """Return the test entry with severity warn and whether it changed."""
    if isinstance(test, str):
        return {test: {"config": {"severity": "warn"}}}, True
    if isinstance(test, dict) and len(test) == 1:
        name, arguments = next(iter(test.items()))
        arguments = dict(arguments or {})
        config = dict(arguments.get("config") or {})
        changed = str(config.get("severity", "error")).lower() != "warn" or "severity" in arguments
        arguments.pop("severity", None)
        config["severity"] = "warn"
        arguments["config"] = config
        return {name: arguments}, changed
    raise ValueError("Unsupported dbt test entry: " + repr(test))


def _warn_all(node, counts):
    for key in TEST_KEYS:
        if isinstance(node.get(key), list):
            updated = []
            for test in node[key]:
                entry, changed = _warn(test)
                counts["downgraded" if changed else "alreadyWarn"] += 1
                updated.append(entry)
            node[key] = updated


def warn_document(document, counts: dict):
    """Downgrade every test of a parsed schema YAML document in place."""
    if isinstance(document, dict) and isinstance(document.get("models"), list):
        for model in document["models"]:
            _warn_all(model, counts)
            for column in model.get("columns") or []:
                _warn_all(column, counts)
    return document


def downgrade(project: Path) -> dict:
    counts = {"downgraded": 0, "alreadyWarn": 0, "singularTests": 0}
    for path in sorted((project / "models").rglob("*.yml")) + sorted((project / "models").rglob("*.yaml")):
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
        before = counts["downgraded"]
        warn_document(document, counts)
        if counts["downgraded"] != before:
            path.write_text(yaml.safe_dump(document, allow_unicode=True, sort_keys=False), encoding="utf-8")
    tests = project / "tests"
    for path in sorted(tests.glob("*.sql")) if tests.is_dir() else []:
        text = path.read_text(encoding="utf-8")
        warned = "{{ config(severity='warn') }}"
        updated = SINGULAR_CONFIG.sub(warned, text, count=1) if SINGULAR_CONFIG.search(text) else warned + "\n" + text
        if updated != text:
            counts["downgraded"] += 1
            path.write_text(updated, encoding="utf-8")
        else:
            counts["alreadyWarn"] += 1
        counts["singularTests"] += 1
    return counts


def require_warn(manifest: dict) -> int:
    """Assert the parsed project carries no erroring data test; return the number of tests."""
    tests = [node for node in manifest["nodes"].values() if node["resource_type"] == "test"]
    erroring = sorted(node["unique_id"] for node in tests if str(node["config"].get("severity", "")).lower() != "warn")
    if erroring:
        raise ValueError("dbt tests still fail the build: " + ", ".join(erroring[:5]))
    return len(tests)
