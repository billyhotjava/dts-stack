"""Refresh split-package inventories without changing dbt SQL or generated dbt artifacts."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import argparse
import copy
import hashlib
import json
import subprocess
import zipfile
from collections import Counter
from pathlib import Path

import yaml

BUSINESS_TYPES = {"dimensions": "DIMENSION", "facts": "FACT", "summaries": "SUMMARY", "applications": "APPLICATION"}


def refresh_contract(contract: dict, manifest: dict) -> dict:
    result = copy.deepcopy(contract)
    models = [node for node in manifest["nodes"].values() if node["resource_type"] == "model"]
    canonical = [node for node in models if node.get("meta", {}).get("dts", {}).get("modelType") in
                 set(BUSINESS_TYPES.values()) | {"SOURCE"} and not node.get("meta", {}).get("dts", {}).get("technicalOnly", False)]
    counts = Counter(node["meta"]["dts"]["modelType"] for node in canonical)
    technical = len(models) - len(canonical)
    business = {name: counts[kind] for name, kind in BUSINESS_TYPES.items()}
    business["total"] = len(canonical) - counts["SOURCE"]
    inventory = result.setdefault("inventory", {})
    inventory.update(sources=len(manifest.get("sources", {})),
                     sourceColumns=sum(len(node.get("columns", {})) for node in manifest.get("sources", {}).values()),
                     models=len(models), modelColumns=sum(len(node.get("columns", {})) for node in models),
                     dbtTests=sum(node["resource_type"] == "test" for node in manifest["nodes"].values()),
                     technicalNodes={"total": technical}, businessModels=business)
    if "odsModels" in inventory:
        inventory["odsModels"] = counts["SOURCE"]
    result.setdefault("reverseModeling", {}).update(modelSpecs=len(canonical), technicalNodes=technical)
    result.setdefault("package", {})["dbtProject"] = manifest["metadata"]["project_name"]
    return result


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    root = ASSETS
    repo = _ASSET_REPO
    if repo != Path("/opt/prod/s10/v2.2.3") and Path("/opt/prod/s10/v2.2.3") not in repo.parents:
        raise RuntimeError("Run the formal package refresh in /opt/prod/s10/v2.2.3")
    def git(*arguments):
        return subprocess.check_output(["git", *arguments], cwd=repo, text=True).strip()
    if git("branch", "--show-current") != "v2.2.3" or git("status", "--porcelain"):
        raise RuntimeError("Package refresh requires clean, committed v2.2.3 source")
    commit = git("rev-parse", "HEAD")
    args.output_dir.mkdir(parents=True, exist_ok=True)
    records = []
    for domain in ("eqp", "pjm"):
        source = LEGACY / domain / "models" / (domain + "-dbt-model-20261018-integrated.zip")
        output = args.output_dir / (domain + "-dbt-model-20261019-integrated.zip")
        if output.exists():
            raise FileExistsError(output)
        with zipfile.ZipFile(source) as before:
            manifest = json.loads(before.read("target/manifest.json"))
            contract = refresh_contract(yaml.safe_load(before.read("package-contract.yml")), manifest)
            contract["package"]["sourceCommit"] = commit
            content = yaml.safe_dump(contract, allow_unicode=True, sort_keys=False).encode()
            with output.open("xb") as stream, zipfile.ZipFile(stream, "w", zipfile.ZIP_DEFLATED) as after:
                for entry in before.infolist():
                    after.writestr(copy.copy(entry), content if entry.filename == "package-contract.yml" else before.read(entry.filename))
            with zipfile.ZipFile(output) as after:
                assert before.namelist() == after.namelist()
                assert all(before.read(name) == after.read(name) for name in before.namelist() if name != "package-contract.yml")
        checksum = hashlib.sha256(output.read_bytes()).hexdigest()
        output.with_name(output.name + ".sha256").write_text(checksum + "  " + output.name + "\n")
        records.append({"domain": domain, "sourceCommit": commit, "inputSha256": hashlib.sha256(source.read_bytes()).hexdigest(),
                        "output": output.name, "sha256": checksum, "changedEntries": ["package-contract.yml"],
                        "modelSpecs": contract["reverseModeling"]["modelSpecs"], "technicalNodes": contract["reverseModeling"]["technicalNodes"],
                        "sqlManifestCatalogAndAllOtherEntriesUnchanged": True})
    (args.output_dir / "inventory-refresh-evidence.json").write_text(json.dumps(records, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(records, ensure_ascii=False))


if __name__ == "__main__":
    main()
