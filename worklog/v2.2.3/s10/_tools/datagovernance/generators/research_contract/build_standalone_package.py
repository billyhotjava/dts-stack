"""Formal standalone package for 科研采购合同执行情况; never connects to the deployed database."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

sys.dont_write_bytecode = True
TOOLS = next(p for p in Path(__file__).resolve().parents if (p / "asset_paths.py").is_file())
sys.path.insert(0, str(TOOLS))
from asset_paths import ASSETS, REPO
from file_ods_contract import normalize_ods_project, require_contract
import platform_macros
import quality_warn
import yaml

SOURCE = ASSETS / "03-modeling/research-contract/dbt"
FIXTURE = ASSETS / "02-ingestion/finance/ods_finance_research_contract.csv"
SCREEN = ASSETS / "05-applications/finance/current/s10-fin-research-contract.json"
MODELS = {"ods_finance_research_contract", "stg_fin__research_contract", "biz_dwd_research_contract", "biz_dws_research_contract_by_unit"}
PROJECT = "research_contract_analytics"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def prepare(project):
    shutil.copytree(SOURCE, project)
    names = {p.stem for p in (project / "models").rglob("*.sql")}
    if names != MODELS:
        raise ValueError("Standalone package must contain only the four research-contract models: " + str(sorted(names)))
    if yaml.safe_load((project / "dbt_project.yml").read_text())["name"] != PROJECT:
        raise ValueError("Standalone package requires its own dbt project identity")
    normalize_ods_project(project)
    return platform_macros.check(project)


def build(output, package_date):
    if not re.fullmatch(r"20[0-9]{6}(?:-r[0-9]+)?", package_date):
        raise ValueError("Expected YYYYMMDD or YYYYMMDD-rN")
    if REPO != Path("/opt/prod/s10/v2.2.3"):
        raise RuntimeError("Use the authorized remote development/build directory")
    if subprocess.check_output(["git", "branch", "--show-current"], cwd=REPO, text=True).strip() != "v2.2.3":
        raise RuntimeError("Final build branch must be v2.2.3")
    if subprocess.check_output(["git", "status", "--porcelain"], cwd=REPO, text=True).strip():
        raise RuntimeError("Commit all package inputs before the formal build")
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip()
    require_contract(commit)
    spec = importlib.util.spec_from_file_location("patent_package_images", TOOLS / "generators/patent/build_integrated_package.py")
    patent = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(patent)
    images = patent.image_config(REPO)
    # Verify with the already deployed 1107 release, without starting another application service.
    platform = json.loads(subprocess.check_output(["docker", "inspect", "dts-stack_dts-platform_1"], text=True))[0]
    platform_image = platform["Image"]
    platform_revision = platform["Config"]["Labels"]["org.opencontainers.image.revision"]
    if platform_revision != "643b9e5b4e0acac22ffcc3bbfe8456a172fd17ae":
        raise RuntimeError("Standalone acceptance must use the confirmed 1107 platform baseline")
    output.mkdir(parents=True, exist_ok=True)
    archive_path = output / ("research-contract-dbt-model-" + package_date + "-standalone.zip")
    if archive_path.exists():
        raise FileExistsError(archive_path)
    evidence = {"sourceCommit": commit, "domainPackage": "research-contract", "dbtProject": PROJECT,
                "databaseIsolation": "disposable network-none PostgreSQL; no deployed database connection",
                "images": images, "platform1107ImageId": platform_image, "platform1107SourceCommit": platform_revision,
                "inputSources": {str(p.relative_to(REPO)): digest(p) for p in sorted(SOURCE.rglob("*")) if p.is_file()},
                "fixtureSha256": digest(FIXTURE), "workbookSha256": digest(FIXTURE.with_suffix(".xlsx")),
                "screenSha256": digest(SCREEN), "commands": [], "businessChecks": {}}
    with tempfile.TemporaryDirectory(prefix="research-contract-package-", dir=REPO / "builds/offline") as tmp:
        work = Path(tmp)
        project = work / "project"
        evidence["platformMacroCopies"] = prepare(project)
        evidence["testSeverity"] = quality_warn.downgrade(project)
        profiles = work / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text("dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 2\n")
        pg = "s10-research-contract-qa-" + str(time.time_ns())

        def execute(*args):
            log = output / ("dbt-" + str(len(evidence["commands"])) + "-" + args[0] + ".log")
            with log.open("w") as stream:
                subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg, "--security-opt", "seccomp=unconfined",
                                "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false", "-v", str(project) + ":/workspace",
                                "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace", "--entrypoint", "dbt",
                                images["IMAGE_DBT"]["id"], *args, "--profiles-dir", "/profiles", "--no-use-colors"],
                               stdout=stream, stderr=subprocess.STDOUT, check=True)
            item = {"command": "dbt " + " ".join(args), "exitCode": 0}
            if args[0] in {"build", "run"}:
                results = json.loads((project / "target/run_results.json").read_text())["results"]
                item["statuses"] = {s: sum(r["status"] == s for r in results) for s in sorted({r["status"] for r in results})}
            evidence["commands"].append(item)
            print(json.dumps(item), flush=True)

        def qa(program):
            preamble = "import sys,json,csv,datetime\nfrom pathlib import Path\nfrom decimal import Decimal\nimport psycopg2\nfrom psycopg2 import sql\n"
            preamble += "sys.path[:0]=" + repr([str(TOOLS / "validators/research_contract"), str(TOOLS / "validators/finance")]) + "\n"
            preamble += "from verify_research_contract import verify\nconn=psycopg2.connect(host='127.0.0.1',user='postgres',password='isolated_package_qa',dbname='biadmin')\nconn.autocommit=True\n"
            preamble += "work=Path(" + repr(str(work)) + ")\nfixture=Path(" + repr(str(FIXTURE)) + ")\nscreen=Path(" + repr(str(SCREEN)) + ")\n"
            subprocess.run(["docker", "run", "--rm", "-i", "--network", "container:" + pg, "--security-opt", "seccomp=unconfined",
                            "-v", str(REPO) + ":" + str(REPO) + ":ro", "-v", str(work) + ":" + str(work),
                            "--entrypoint", "python", images["IMAGE_DBT"]["id"], "-B", "-"],
                           input=preamble + program + "\nconn.close()\n", text=True, check=True)

        load = """
with fixture.open(encoding='utf-8-sig',newline='') as f:
 reader=csv.DictReader(f);fields=reader.fieldnames;rows=list(reader)
contract=json.loads((work/'project/file-ods-contract.json').read_text())['landingSql']['ods_finance_research_contract']
with conn.cursor() as cur:
 cur.execute("select to_regclass('public.ods_finance_research_contract')")
 new_table=cur.fetchone()[0] is None
 for statement in contract['preSql']:
  if new_table or not statement.lstrip().lower().startswith('create table '):cur.execute(statement)
 cur.executemany(sql.SQL('insert into public.ods_finance_research_contract ({}) values ({})').format(sql.SQL(',').join(map(sql.Identifier,fields)),sql.SQL(',').join(sql.Placeholder() for _ in fields)),[[r[k] or None for k in fields] for r in rows])
 for statement in contract['postSql']:cur.execute(statement)
 cur.execute("select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_finance_research_contract t")
 (work/'ods-fingerprint').write_text(cur.fetchone()[0])
"""

        def verify_phase(name, count, corrected=False):
            qa("result=verify(conn,fixture,screen," + str(count) + ",corrected=" + repr(corrected) +
               ",minimum_source_id=" + ("14" if corrected else "0") + ")\n(work/" + repr(name + ".json") +
               ").write_text(json.dumps(result,ensure_ascii=False,indent=2))")
            evidence["businessChecks"][name] = json.loads((work / (name + ".json")).read_text())

        try:
            subprocess.run(["docker", "run", "--detach", "--name", pg, "--network", "none", "--security-opt", "seccomp=unconfined",
                            "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_package_qa",
                            images["IMAGE_POSTGRES"]["id"]], check=True, stdout=subprocess.DEVNULL)
            for _ in range(30):
                if subprocess.run(["docker", "exec", pg, "pg_isready", "-U", "postgres"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated PostgreSQL did not start")
            execute("parse", "--no-partial-parse")
            qa(load)
            execute("build", "--no-partial-parse")
            execute("build", "--no-partial-parse")
            execute("run", "--select", "path:models/ods")
            qa("with conn.cursor() as cur:\n cur.execute(\"select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_finance_research_contract t\")\n assert cur.fetchone()[0]==(work/'ods-fingerprint').read_text(),'ODS rebuild changed source rows'")
            verify_phase("baseline", 14)
            qa("""
with fixture.open(encoding='utf-8-sig',newline='') as f:
 reader=csv.DictReader(f);fields=reader.fieldnames;rows=list(reader)
with conn.cursor() as cur:
 cur.execute('select max(_dts_import_time) from public.ods_finance_research_contract')
 later=cur.fetchone()[0]+datetime.timedelta(minutes=1)
 for r in rows:
  if (r['contract_year'],r['contract_no'])==('2026','KY-HT-2026-009'):r['contract_amount']=str(Decimal(r['contract_amount'])+10)
 names=fields+['_dts_import_time']
 cur.executemany(sql.SQL('insert into public.ods_finance_research_contract ({}) values ({})').format(sql.SQL(',').join(map(sql.Identifier,names)),sql.SQL(',').join(sql.Placeholder() for _ in names)),[[r[k] or None for k in fields]+[later] for r in rows])
""")
            execute("build", "--no-partial-parse")
            verify_phase("reimport", 28, corrected=True)
            qa("with conn.cursor() as cur:cur.execute('truncate public.ods_finance_research_contract restart identity')")
            execute("build", "--no-partial-parse")
            verify_phase("empty", 0)
            qa(load)
            execute("build", "--no-partial-parse")
            verify_phase("final", 14)
            with (output / "screen-sql.log").open("w") as stream:
                subprocess.run([sys.executable, "-B", str(TOOLS / "validators/finance/run_screen_sql.py"), pg, "biadmin",
                                str(output / "screen-sql-results.json"), str(SCREEN)], check=True, stdout=stream)
            execute("docs", "generate")
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            nodes = {k: n for k, n in manifest["nodes"].items() if n["resource_type"] == "model"}
            assert {n["name"] for n in nodes.values()} == MODELS
            assert not manifest["sources"] and not catalog["sources"] and set(nodes) == set(catalog["nodes"])
            assert all(set(n["depends_on"]["nodes"]) <= set(nodes) for n in nodes.values())
            canonical = [n for n in nodes.values() if n.get("meta", {}).get("dts", {}).get("modelType")]
            assert len(canonical) == 3 and all(set(n["columns"]) == set(n["meta"]["dts"]["fieldRoles"]) for n in canonical)
            assert all(not n["config"].get("database") and not n["config"].get("schema") for n in nodes.values())
            evidence.update(models=4, canonicalModels=3, technicalModels=1, externalSources=0,
                            dbtVersion=manifest["metadata"]["dbt_version"], tests=quality_warn.require_warn(manifest),
                            odsRebuildPreservedRawRows=True, imgversionSha256=digest(REPO / "imgversion.conf"))
            assert patent.image_config(REPO) == images, "Image configuration changed during package build"
            contract = {"version": 1, "package": {"name": "research-contract-dbt-model-standalone", "dbtProject": PROJECT,
                        "sourceCommit": commit, "deliveryMode": "SOURCE_AND_OFFLINE_ARTIFACTS"},
                        "inventory": {"models": 4, "modelSpecs": 3, "technicalModels": 1, "sources": 0, "dbtTests": evidence["tests"]},
                        "reverseModeling": {"domainCodePolicy": "BUSINESS_HINT_NO_TARGET_RECORD_IDS",
                        "planningBindingPolicy": "OPERATOR_MAPPING_SUBJECT_TO_INSTALLED_RUNTIME_CAPABILITY",
                        "governanceMappingPolicy": "EXPLICIT_OPERATOR_CONFIRMATION_NO_INFERENCE", "doesNotExecuteSqlDuringInspection": True}}
            (project / "package-contract.yml").write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            (project / "package-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            with zipfile.ZipFile(archive_path, "w", zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(project.rglob("*")):
                    if path.is_file():
                        relative = path.relative_to(project).as_posix()
                        if relative.startswith(("logs/", "dbt_packages/")) or (relative.startswith("target/") and relative not in {"target/manifest.json", "target/catalog.json"}):
                            continue
                        archive.write(path, relative)
            with archive_path.open("rb") as stream, (output / "platform-1107-offline-check.json").open("w") as report:
                subprocess.run(["docker", "run", "--rm", "-i", "--network", "none", "--security-opt", "seccomp=unconfined",
                                "-e", "DTS_MODEL_CHECK_HEAP=512m", "--entrypoint", "/usr/local/bin/dts-model-check", platform_image,
                                "--format", "json", "-"], stdin=stream, stdout=report, check=True)
            check = json.loads((output / "platform-1107-offline-check.json").read_text())
            assert check["models"] == 3 and check["errors"] == 0
            archive_path.with_name(archive_path.name + ".sha256").write_text(digest(archive_path) + "  " + archive_path.name + "\n")
            (output / "research-contract-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            print(json.dumps({"package": str(archive_path), "sha256": digest(archive_path), "models": 4, "importableModels": 3,
                              "platform1107Errors": check["errors"]}), flush=True)
        finally:
            subprocess.run(["docker", "rm", "--force", pg], check=True, stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--package-date", default=time.strftime("%Y%m%d"))
    args = parser.parse_args()
    build(args.output_dir, args.package_date)


if __name__ == "__main__":
    main()
