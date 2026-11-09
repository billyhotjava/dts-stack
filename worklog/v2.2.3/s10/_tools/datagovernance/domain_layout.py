"""Business package layout and warehouse-planning cross references."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import csv
import json
import re
from pathlib import Path

import yaml

CATALOGS = ["business-categories-and-domains", "business-processes", "warehouse-layers", "data-marts", "subject-domains"]
PROCESS_SUBJECTS = {
    "PRJ_OVERSIGHT": "PJM_OVERVIEW", "PATENT_REGISTER": "PATENT_OVERVIEW",
    "PRJ_PROGRESS": "PJM_PROGRESS", "PRJ_FOLLOWUP": "PJM_FOLLOWUP", "PRJ_RISK": "PJM_RISK",
    "EQP_PROCUREMENT": "EQP_TRACKING", "QUALITY_ISSUE": "PJM_QUALITY", "QUALITY_MEASURE": "PJM_QUALITY",
    "TECH_CHANGE": "PJM_TECH", "TECH_MEASURE": "PJM_TECH", "MATERIAL_DELIVERY": "PJM_MATERIAL",
    "PRJ_BUDGET": "PJM_BUDGET", "EQP_PAYMENT": "EQP_PAYMENT", "budget-execution": "FIN_BUDGET",
    "project-fund-accounting": "FIN_PROJECT_FUND", "contract-aux-accounting": "FIN_CONTRACT_BALANCE",
    "personal-aux-accounting": "FIN_PERSONAL_BALANCE", "research-contract-execution": "FIN_RESEARCH_CONTRACT",
}


def process_for(package: str, name: str) -> str | None:
    if name.startswith("dim_"):
        return None
    if package == "patent":
        return "PATENT_REGISTER"
    if "composite" in name:
        return "PRJ_OVERSIGHT"
    if package == "finance":
        for part, code in [("research_contract", "research-contract-execution"), ("aux_balance_personal", "personal-aux-accounting"), ("contract_balance", "contract-aux-accounting"), ("research_fund", "project-fund-accounting"), ("budget", "budget-execution")]:
            if part in name:
                return code
    for part, code in [("eqp_payment", "EQP_PAYMENT"), ("eqp_", "EQP_PROCUREMENT"), ("quality_measure", "QUALITY_MEASURE"), ("quality", "QUALITY_ISSUE"), ("tech_state_measure", "TECH_MEASURE"), ("tech_state", "TECH_CHANGE"), ("material", "MATERIAL_DELIVERY"), ("budget", "PRJ_BUDGET"), ("risk", "PRJ_RISK"), ("follow_up", "PRJ_FOLLOWUP"), ("progress_measure", "PRJ_FOLLOWUP"), ("progress", "PRJ_PROGRESS"), ("project_node", "PRJ_PROGRESS"), ("project_subject", "PRJ_PROGRESS")]:
        if part in name:
            return code
    return None


def domain_for(package: str, name: str, authored: str | None) -> str:
    if package == "eqp":
        return "EQP"
    if authored:
        return authored
    if package == "finance":
        return "FINANCE"
    if package == "patent":
        return "PATENT"
    process = process_for(package, name)
    if process in ("PRJ_BUDGET", "EQP_PAYMENT"):
        return "FINANCE"
    if "quality" in name:
        return "QUALITY"
    if "tech_state" in name or "signature" in name or "change_category" in name or "reform" in name:
        return "PRODUCT_TECH"
    if "material" in name:
        return "MATERIAL_SUPPLY"
    return "Domain_Prj"


def models_for(root: Path, package: str) -> list[dict]:
    # Immutable combined source snapshot; delivered projects are split by the integrated builder.
    project = root / "../_tools/datagovernance/legacy-inputs" / ("pjm" if package == "eqp" else package) / "models/dbt_model"
    if package == "patent" and (root / "03-modeling/patent/dbt").is_dir():
        project = root / "03-modeling/patent/dbt"
    manifest_path = project / "target/manifest.json"
    manifest = json.loads(manifest_path.read_text()) if manifest_path.exists() else None
    if manifest:
        nodes = [v for v in manifest["nodes"].values() if v["resource_type"] == "model"]
    else:
        metadata = {m["name"]: m.get("config", {}).get("meta", m.get("meta", {}))
                    for y in (project / "models").rglob("*.yml") for m in (yaml.safe_load(y.read_text()) or {}).get("models", [])}
        nodes = [{"name": p.stem, "original_file_path": str(p.relative_to(project)), "meta": metadata.get(p.stem, {})} for p in sorted((project / "models").rglob("*.sql"))]
    if package in {"pjm", "eqp"}:
        nodes = [node for node in nodes if ("eqp" in node["name"]) == (package == "eqp")]
    if package == "finance":
        # 科研采购合同执行情况 models are editable source next to the finance delivery; the finance builder adds them.
        extension = root / "03-modeling/finance/extensions/research-contract"
        for path in sorted((extension / "models").rglob("*.sql")):
            nodes.append({"name": path.stem, "original_file_path": str(path.relative_to(extension)), "meta": {},
                          "file": str(path.relative_to(root))})
    if package == "eqp":
        # S10DC-191 risk models are editable source next to the EQP delivery; the integrated builder adds them.
        extension = root / "03-modeling/eqp/extensions/risk"
        metas = {m["name"]: m.get("meta", {}) for p in sorted(extension.rglob("*.yml")) for m in yaml.safe_load(p.read_text())["models"]}
        for path in sorted((extension / "models").rglob("*.sql")):
            nodes.append({"name": path.stem, "original_file_path": str(path.relative_to(extension)), "meta": metas.get(path.stem, {}),
                          "file": str(path.relative_to(root))})
    records = []
    for node in sorted(nodes, key=lambda n: n["name"]):
        name = node["name"]
        meta = node.get("meta", {}).get("dts", {})
        layer = meta.get("layer") or node["original_file_path"].split("/")[1].upper()
        technical = meta.get("technicalOnly", layer == "STG" or name.endswith("_alias"))
        model_type = meta.get("modelType") or ("TECHNICAL" if technical else "DIMENSION" if name.startswith("dim_") else {"DWD": "FACT", "DWS": "SUMMARY", "ADS": "APPLICATION"}[layer])
        process = process_for(package, name) if model_type in ("FACT", "SUMMARY", "APPLICATION") else None
        domain = domain_for(package, name, meta.get("domainCode"))
        mart = {"pjm": "PJM_MART", "eqp": "EQP_MART", "finance": "FINANCE_MART", "patent": "PATENT_MART"}.get(package) if model_type == "APPLICATION" else None
        subject = (PROCESS_SUBJECTS.get(process) or "PJM_OVERVIEW") if mart else None
        records.append({"name": name, "file": node.get("file") or str((project / node["original_file_path"]).relative_to(root)), "businessCategoryCode": "S10_PRJ", "dataDomainCode": domain, "authoredDomainCode": meta.get("domainCode"), "warehouseLayerCode": "ODS_RAW" if model_type == "SOURCE" and layer == "ODS" else layer, "modelType": model_type, "technicalOnly": bool(technical), "businessProcessCode": process, "dataMartCode": mart, "subjectDomainCode": subject, "planningStatus": "TEST_BASELINE_NOT_APPLIED", "semanticEvidence": "package-meta.dts" if meta else "source-path-and-governance-guide"})
    return records


def generate(root: Path) -> None:
    for package in ("pjm", "eqp", "finance", "patent"):
        records = models_for(root, package)
        fixtures = []
        fixture_root = root / ("02-ingestion/eqp" if package == "eqp" else package + "/testdata")
        for path in sorted(fixture_root.rglob("ods_*.csv")):
            if package == "pjm" and "eqp" in path.relative_to(root / "02-ingestion/pjm").parts:
                continue
            with path.open(encoding="utf-8-sig", newline="") as stream:
                rows = list(csv.reader(stream))
            fixtures.append({"table": path.stem, "file": str(path.relative_to(root)), "excelFile": str(path.with_suffix(".xlsx").relative_to(root)), "rows": len(rows) - 1, "columns": rows[0], "warehouseLayerCode": "ODS_RAW", "modelType": "SOURCE", "dataDomainCode": domain_for(package, path.stem, None), "businessProcessCode": process_for(package, path.stem)})
        screens = []
        by_name = {r["name"]: r for r in records}
        screen_root = root / ("05-applications/eqp/current" if package == "eqp" else package + "/screens")
        extra = sorted((root / "05-applications/eqp").glob("gpmc-eqp-risk-*.json")) if package == "eqp" else []
        pattern = "s10-patent-*.json" if package == "patent" else "gpmc-*.json"
        for path in sorted(screen_root.rglob(pattern)) + extra:
            if package == "pjm" and "eqp" in path.relative_to(root / "pjm/screens").parts:
                continue
            screen = json.loads(path.read_text())
            refs = set()
            for component in screen["components"]:
                query = component.get("dataSource", {}).get("sqlConfig", {}).get("query", "")
                refs.update(re.findall(r"\b(?:FROM|JOIN)\s+(?:public\.)?((?:biz_|dim_|stg_)[a-z0-9_]+)", query, re.I))
            screens.append({"name": screen["name"], "file": str(path.relative_to(root)), "modelNames": sorted(refs), "dataDomainCodes": sorted({by_name[n]["dataDomainCode"] for n in refs if n in by_name}), "dataMartCode": "EQP_MART" if package == "eqp" else "PATENT_MART" if package == "patent" else "PJM_MART", "status": "CANDIDATE" if "candidates" in path.parts else "PENDING_PAGE_ACCEPTANCE"})
        target = root / "01-planning" / package
        target.mkdir(parents=True, exist_ok=True)
        payload = {"version": 1, "domainPackage": package, "status": "TEST_BASELINE_NOT_APPLIED", "catalogs": [f"../../planning/{c}.json" for c in CATALOGS], "models": records, "odsTables": fixtures, "screens": screens}
        (target / "asset-map.json").write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n")
        with (target / "model-map.csv").open("w", encoding="utf-8-sig", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=list(records[0]))
            writer.writeheader()
            writer.writerows(records)


def verify(root: Path) -> dict:
    catalogs = {c: json.loads((root / '01-planning' / (c + ".json")).read_text()) for c in CATALOGS}
    domains = {r["code"] for r in catalogs[CATALOGS[0]]["dataDomains"]}
    processes = {r["code"]: r for r in catalogs[CATALOGS[1]]["items"]}
    layers = {r["code"] for r in catalogs[CATALOGS[2]]["items"]}
    marts = {r["code"] for r in catalogs[CATALOGS[3]]["items"]}
    subjects = {r["code"]: r for r in catalogs[CATALOGS[4]]["items"]}
    assert len(domains) == len(catalogs[CATALOGS[0]]["dataDomains"]), "duplicate data domain"
    for row in processes.values():
        assert row["dataDomainCode"] in domains, "process domain missing"
    for row in subjects.values():
        assert row["dataMartCode"] in marts, "subject mart missing"
    counts = {}
    for package, expected in [("pjm", 63), ("eqp", 19), ("finance", 24), ("patent", 7)]:
        mapping = json.loads((root / "01-planning" / package / "asset-map.json").read_text())
        assert mapping["models"] == models_for(root, package), "model planning map changed or stale"
        assert len(mapping["models"]) == expected
        for row in mapping["models"]:
            assert row["dataDomainCode"] in domains and row["warehouseLayerCode"] in layers
            process = row["businessProcessCode"]
            if process:
                assert process in processes and processes[process]["dataDomainCode"] == row["dataDomainCode"], "model process/domain mismatch"
            if row["modelType"] in ("FACT", "SUMMARY"):
                assert process, "fact/summary process missing"
            if row["modelType"] == "APPLICATION":
                assert row["dataMartCode"] in marts and row["subjectDomainCode"] in subjects
                assert subjects[row["subjectDomainCode"]]["dataMartCode"] == row["dataMartCode"]
        for row in mapping["odsTables"]:
            assert (root / row["file"]).is_file() and row["dataDomainCode"] in domains
        for row in mapping["screens"]:
            assert all(n in {m["name"] for p in ("pjm", "eqp", "finance", "patent") for m in models_for(root, p)} for n in row["modelNames"]), "unknown screen model"
        counts[package] = {"models": len(mapping["models"]), "odsTables": len(mapping["odsTables"]), "screens": len(mapping["screens"])}
    assert sum(r["odsTables"] for r in counts.values()) == 20
    return {"menus": 5, "dataDomains": len(domains), "businessProcesses": len(processes), "dataMarts": len(marts), "subjectDomains": len(subjects), "packages": counts}
