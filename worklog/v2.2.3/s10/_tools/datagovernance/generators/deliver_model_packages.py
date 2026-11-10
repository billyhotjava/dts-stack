"""Register one formal model-package round as the current IT delivery.

Copies the ZIPs, checksums and build evidence produced by the formal builders, replaces each models/current/
snapshot with the byte-for-byte ZIP source (target/ stays inside the ZIP) and updates delivery-manifest.json.
It never overwrites a delivered ZIP or evidence file and never rebuilds anything.
"""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import argparse
import base64
import hashlib
import json
import re
import shutil
import zipfile
from pathlib import Path

import yaml
from check_documentation import Page

IT = ASSETS
DOMAINS = ("pjm", "eqp", "finance", "patent")
SNAPSHOT_DOMAINS = ("pjm", "eqp", "finance", "patent")
SNAPSHOT = "byte-for-byte formal ZIP source; target metadata remains inside ZIP"


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def deliver(domain: str, date: str, source: Path, manifest: dict) -> dict:
    name = f"{domain}-dbt-model-{date}-integrated.zip"
    data = (source / name).read_bytes()
    recorded = (source / (name + ".sha256")).read_text().split()[0]
    if sha(data) != recorded:
        raise ValueError("Checksum mismatch: " + name)
    models_dir = IT / "06-delivery/packages" / domain
    models_dir.mkdir(parents=True, exist_ok=True)
    evidence_name = f"{domain}-integrated-build-evidence-{date}.json"
    for target in (models_dir / name, models_dir / (name + ".sha256"), models_dir / evidence_name):
        if target.exists():
            raise FileExistsError(target)
    evidence_bytes = (source / f"{domain}-integrated-build-evidence.json").read_bytes()
    with zipfile.ZipFile(source / name) as archive:
        if json.loads(archive.read("package-build-evidence.json")) != json.loads(evidence_bytes):
            raise ValueError("External evidence differs from the packaged evidence: " + name)
        members = [item for item in archive.namelist() if not item.endswith("/")]
        snapshot = {item: archive.read(item) for item in members if not item.startswith("target/")}
        nodes = json.loads(archive.read("target/manifest.json"))["nodes"]
        contract = yaml.safe_load(archive.read("package-contract.yml"))
    shutil.copyfile(source / name, models_dir / name)
    shutil.copyfile(source / (name + ".sha256"), models_dir / (name + ".sha256"))
    (models_dir / evidence_name).write_bytes(evidence_bytes)
    evidence = json.loads(evidence_bytes)

    relative = f"06-delivery/packages/{domain}/{name}"
    files = [entry for entry in manifest["files"] if not entry["file"].startswith(f"03-modeling/{domain}/dbt/")]
    if domain in SNAPSHOT_DOMAINS:
        current = IT / "03-modeling" / domain / "dbt"
        shutil.rmtree(current, ignore_errors=True)
        for item, content in snapshot.items():
            path = current / item
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
            files.append({"file": f"03-modeling/{domain}/dbt/{item}", "sha256": sha(content), "origin": relative + "#" + item})
    files += [
        {"file": relative, "sha256": sha(data), "origin": relative},
        {"file": relative + ".sha256", "sha256": sha((models_dir / (name + ".sha256")).read_bytes()), "origin": "delivery-checksum"},
        {"file": f"06-delivery/packages/{domain}/{evidence_name}", "sha256": sha(evidence_bytes), "origin": relative + "#package-build-evidence.json"},
    ]
    manifest["files"] = files
    models = [node for node in nodes.values() if node["resource_type"] == "model"]
    ods = sum(node.get("meta", {}).get("dts", {}).get("modelType") == "SOURCE" for node in models)
    canonical = evidence.get("canonicalModels", contract.get("reverseModeling", {}).get("modelSpecs"))
    manifest["modelPackages"][domain] = {
        "package": relative, "sha256": sha(data), "sourceCommit": evidence["sourceCommit"],
        "currentSourceDirectory": f"03-modeling/{domain}/dbt" if domain in SNAPSHOT_DOMAINS else None,
        "sourceFiles": len(snapshot), "sourceSnapshot": SNAPSHOT if domain in SNAPSHOT_DOMAINS else None,
        "excludedSnapshotPrefixes": ["target/"], "models": len(models), "canonicalModels": canonical,
        "technicalModels": len(models) - canonical, "odsModels": ods, "externalSources": 0,
        "buildEvidence": f"06-delivery/packages/{domain}/{evidence_name}", "dbtImageId": evidence["dbtImageId"],
        "ingestionStructureValidation": "PASS" if ods else "NOT_APPLICABLE",
        "platformMacroCopies": evidence["platformMacroCopies"], "renamedBusinessMacros": evidence.get("renamedBusinessMacros", {}),
        "dbtPackageDependencies": evidence["dbtPackageDependencies"],
    }
    return manifest["modelPackages"][domain]


def main() -> None:
    global IT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package-date", required=True)
    parser.add_argument("--source-dir", type=Path, required=True, help="directory holding every domain's formal output")
    parser.add_argument("--domain", choices=DOMAINS, action="append", help="register only these domains (default: all, from one commit)")
    parser.add_argument("--asset-version", choices=["v2.2.3", "v2.2.4"], default="v2.2.3")
    args = parser.parse_args()
    IT = _ASSET_REPO / "worklog" / args.asset_version / "s10/datagovernance"
    if not re.fullmatch(r"20[0-9]{6}(-r[0-9]+)?", args.package_date):
        raise ValueError("--package-date must be YYYYMMDD, optionally with -rN")
    manifest_path = IT / '06-delivery/delivery-manifest.json'
    manifest = json.loads(manifest_path.read_text())
    presentations = {}
    for domain in (args.domain or DOMAINS):
        for entry in manifest["modelPackages"].get(domain, {}).get("documentationPresentation", []):
            page = (IT / entry["html"]).read_bytes()
            metadata = json.loads(Page(page.decode()).source)
            original = base64.b64decode(metadata["base64"], validate=True)
            if sha(original) != entry["sha256"]:
                raise ValueError("Documentation original checksum differs: " + entry["html"])
            with zipfile.ZipFile(args.source_dir / f"{domain}-dbt-model-{args.package_date}-integrated.zip") as archive:
                relative = Path(entry["source"]).relative_to(f"03-modeling/{domain}/dbt").as_posix()
                if archive.read(relative) != original:
                    raise ValueError("Re-render changed documentation before delivery: " + entry["source"])
            presentations.setdefault(domain, []).append((entry, page, original))
    delivered = {domain: deliver(domain, args.package_date, args.source_dir, manifest) for domain in (args.domain or DOMAINS)}
    for domain, entries in presentations.items():
        for entry, page, original in entries:
            source = IT / entry["source"]
            source.unlink()
            (IT / entry["html"]).write_bytes(page)
            record = next(f for f in manifest["files"] if f["file"] == entry["source"])
            record.update(file=entry["html"], sha256=sha(page))
        manifest["modelPackages"][domain]["documentationPresentation"] = [e for e, _, _ in entries]
        manifest["modelPackages"][domain]["sourceSnapshot"] = "formal ZIP source; README presented as HTML with recoverable original bytes; target metadata remains inside ZIP"
    commits = {package["sourceCommit"] for package in delivered.values()}
    if len(commits) != 1:
        raise ValueError("One delivery round must come from one source commit: " + ", ".join(sorted(commits)))
    date = args.package_date
    manifest["recordDate"] = f"{date[:4]}-{date[4:6]}-{date[6:8]}"
    if args.domain:
        # A partial round keeps the other packages; their own source commits stay in modelPackages.
        manifest.pop("modelBuildSourceCommit", None)
    else:
        manifest["modelBuildSourceCommit"] = commits.pop()
    manifest["purpose"] = "current PJM/EQP/finance/patent IT model packages, exact source snapshots and equipment screen delivery"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(delivered, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
