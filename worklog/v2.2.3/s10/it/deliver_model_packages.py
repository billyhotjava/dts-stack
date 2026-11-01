"""Register one formal model-package round as the current IT delivery.

Copies the ZIPs, checksums and build evidence produced by the formal builders, replaces each models/current/
snapshot with the byte-for-byte ZIP source (target/ stays inside the ZIP) and updates delivery-manifest.json.
It never overwrites a delivered ZIP or evidence file and never rebuilds anything.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import zipfile
from pathlib import Path

import yaml

IT = Path(__file__).resolve().parent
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
    models_dir = IT / domain / "models"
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

    relative = f"{domain}/models/{name}"
    files = [entry for entry in manifest["files"] if not entry["file"].startswith(f"{domain}/models/current/")]
    if domain in SNAPSHOT_DOMAINS:
        current = models_dir / "current"
        shutil.rmtree(current, ignore_errors=True)
        for item, content in snapshot.items():
            path = current / item
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
            files.append({"file": f"{domain}/models/current/{item}", "sha256": sha(content), "origin": relative + "#" + item})
    files += [
        {"file": relative, "sha256": sha(data), "origin": relative},
        {"file": relative + ".sha256", "sha256": sha((models_dir / (name + ".sha256")).read_bytes()), "origin": "delivery-checksum"},
        {"file": f"{domain}/models/{evidence_name}", "sha256": sha(evidence_bytes), "origin": relative + "#package-build-evidence.json"},
    ]
    manifest["files"] = files
    models = [node for node in nodes.values() if node["resource_type"] == "model"]
    ods = sum(node.get("meta", {}).get("dts", {}).get("modelType") == "SOURCE" for node in models)
    canonical = evidence.get("canonicalModels", contract.get("reverseModeling", {}).get("modelSpecs"))
    manifest["modelPackages"][domain] = {
        "package": relative, "sha256": sha(data), "sourceCommit": evidence["sourceCommit"],
        "currentSourceDirectory": f"{domain}/models/current" if domain in SNAPSHOT_DOMAINS else None,
        "sourceFiles": len(snapshot), "sourceSnapshot": SNAPSHOT if domain in SNAPSHOT_DOMAINS else None,
        "excludedSnapshotPrefixes": ["target/"], "models": len(models), "canonicalModels": canonical,
        "technicalModels": len(models) - canonical, "odsModels": ods, "externalSources": 0,
        "buildEvidence": f"{domain}/models/{evidence_name}", "dbtImageId": evidence["dbtImageId"],
        "ingestionStructureValidation": "PASS" if ods else "NOT_APPLICABLE",
        "platformMacroCopies": evidence["platformMacroCopies"], "renamedBusinessMacros": evidence.get("renamedBusinessMacros", {}),
        "dbtPackageDependencies": evidence["dbtPackageDependencies"],
    }
    return manifest["modelPackages"][domain]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package-date", required=True)
    parser.add_argument("--source-dir", type=Path, required=True, help="directory holding every domain's formal output")
    parser.add_argument("--domain", choices=DOMAINS, action="append", help="register only these domains (default: all, from one commit)")
    args = parser.parse_args()
    if not re.fullmatch(r"20[0-9]{6}(-r[0-9]+)?", args.package_date):
        raise ValueError("--package-date must be YYYYMMDD, optionally with -rN")
    manifest_path = IT / "delivery-manifest.json"
    manifest = json.loads(manifest_path.read_text())
    delivered = {domain: deliver(domain, args.package_date, args.source_dir, manifest) for domain in (args.domain or DOMAINS)}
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
