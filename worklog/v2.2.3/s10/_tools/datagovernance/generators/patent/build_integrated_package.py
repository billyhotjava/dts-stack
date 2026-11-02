"""Patent formal package entry: committed ARM64 inputs, isolated database, Excel oracle and offline artifacts."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path
import yaml
HERE = ASSETS / "03-modeling/patent"
IT = ASSETSs[1]
REPO = _ASSET_REPO
sys.path.insert(0, str(IT))
import platform_macros
import quality_warn
from file_ods_contract import require_contract

def command(*args, **kwargs):
    return subprocess.run(list(args), check=True, text=True, **kwargs)

def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()

def image_config(repo):
    config = subprocess.check_output(["git", "show", "HEAD:imgversion.conf"], cwd=repo, text=True)
    images = {}
    for key in ("IMAGE_DBT", "IMAGE_POSTGRES"):
        tag = next(line.split("=", 1)[1].strip() for line in config.splitlines() if line.startswith(key + "="))
        value = json.loads(subprocess.check_output(["docker", "image", "inspect", tag], text=True))[0]
        if value["Architecture"] != "arm64":
            raise ValueError("Image architecture must be arm64: " + tag)
        images[key] = {"tag": tag, "id": value["Id"],
                       "sourceCommit": (value["Config"].get("Labels") or {}).get("org.opencontainers.image.revision")}
    return images

def run_acceptance(repo, commit, output, package_date, qa_only=False):
    images = image_config(repo)
    require_contract(None if qa_only else commit)
    source = HERE / "dbt"
    output.mkdir(parents=True, exist_ok=True)
    (repo / "builds/offline").mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="patent-package-", dir=repo / "builds/offline") as tmp:
        work = Path(tmp)
        project = work / "project"
        shutil.copytree(source, project, ignore=shutil.ignore_patterns("target", "logs", "package-build-evidence.json", "package-contract.yml"))
        landing = dict(require_contract())
        landing["landingSql"] = {"ods_patent_register": landing["landingSql"]["ods_patent_register"]}
        definitions = json.loads((project / "ods-tables.json").read_text())
        table = definitions["tables"][0]
        expected_types = {c["name"]: c["data_type"] for c in landing["technicalColumns"]}
        for column in table["columns"]:
            expected = "bigint" if column["name"] == "id" else expected_types.get(column["name"], landing["businessStringType"])
            assert column["data_type"] == expected, column
        (project / "file-ods-contract.json").write_text(json.dumps(landing, ensure_ascii=False, indent=2) + "\n")
        definitions["fileLandingContract"] = {"sourceCommit": landing["sourceCommit"], "sourceHashes": landing["sourceHashes"],
                                               "generatedBy": "FileOdsContractTest", "dynamicSourceDefaults": True}
        (project / "ods-tables.json").write_text(json.dumps(definitions, ensure_ascii=False, indent=2) + "\n")
        platform_copies = platform_macros.check(project)
        severity = quality_warn.downgrade(project)
        profiles = work / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text(
            "dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n"
            "      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 2\n")
        pg = "s10-patent-package-qa-" + str(time.time_ns())
        evidence = {"sourceCommit": commit, "domain": "patent", "domainPackage": "patent",
            "qaOnly": qa_only, "images": images, "imgversionSha256": digest(repo / "imgversion.conf"),
            "dbtImageId": images["IMAGE_DBT"]["id"], "postgresImageId": images["IMAGE_POSTGRES"]["id"],
            "databaseIsolation": "disposable network-none PostgreSQL; no deployed database connection",
            "inputSources": {str(p.relative_to(repo)): digest(p) for folder in [source, ASSETS / "02-ingestion/patent", ASSETS / "05-applications/patent/current"]
                             for p in sorted(folder.rglob("*")) if p.is_file() and "target" not in p.parts},
            "commands": [], "platformMacroCopies": platform_copies, "dbtPackageDependencies": [],
            "testSeverity": dict(policy="ALL_DATA_TESTS_WARN", **severity)}
        def execute(*args):
            log = output / ("dbt-" + str(len(evidence["commands"])) + "-" + args[0] + ".log")
            with log.open("w") as stream:
                result = subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg,
                    "--security-opt", "seccomp=unconfined", "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false",
                    "-v", str(project) + ":/workspace", "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace",
                    "--entrypoint", "dbt", images["IMAGE_DBT"]["tag"], *args,
                    "--project-dir", "/workspace", "--profiles-dir", "/profiles", "--no-use-colors"],
                    stdout=stream, stderr=subprocess.STDOUT)
            item = {"command": "dbt " + " ".join(args), "exitCode": result.returncode}
            results = project / "target/run_results.json"
            if args[0] in {"build", "run"} and results.exists():
                statuses = [r["status"] for r in json.loads(results.read_text())["results"]]
                item["statuses"] = {s: statuses.count(s) for s in sorted(set(statuses))}
            evidence["commands"].append(item)
            print(json.dumps(item), flush=True)
            if result.returncode:
                raise RuntimeError(log.read_text()[-6000:])
        preamble = (
            "import sys,json,csv,hashlib\nfrom pathlib import Path\nimport psycopg2\nfrom psycopg2 import sql\n"
            "sys.path.insert(0," + repr(str(TOOLS / "validators/patent")) + ")\nfrom verify_patent import verify_patent\n"
            "conn=psycopg2.connect(host='127.0.0.1',user='postgres',password='isolated_package_qa',dbname='biadmin')\n"
            "conn.autocommit=True\nwork=Path(" + repr(str(work)) + ")\n"
            "patent=Path(" + repr(str(ASSETS)) + ")\n"
            "screen=patent/'05-applications/patent/current/s10-patent-overview.json'\n"
            "workbook=patent/'02-ingestion/patent/9259_专利测试数据_20260204.xlsx'\n")
        def python(program):
            command("docker", "run", "--rm", "-i", "--network", "container:" + pg,
                    "--security-opt", "seccomp=unconfined", "-v", str(repo) + ":" + str(repo) + ":ro",
                    "-v", str(work) + ":" + str(work), "--entrypoint", "python", images["IMAGE_DBT"]["tag"], "-B", "-",
                    input=preamble + program + "\nconn.close()\n")
        load = (
            "contract=json.loads((work/'project/file-ods-contract.json').read_text())\n"
            "with conn.cursor() as cur:\n"
             " cur.execute(\"select to_regclass('public.ods_patent_register')\")\n"
            " new_table=cur.fetchone()[0] is None\n"
            " for statement in contract['landingSql']['ods_patent_register']['preSql']:\n"
            "  if new_table or not statement.lstrip().lower().startswith('create table '): cur.execute(statement)\n"
            " with (patent/'02-ingestion/patent/ods_patent_register.csv').open(encoding='utf-8-sig',newline='') as f:\n"
            "  reader=csv.DictReader(f); fields=reader.fieldnames; records=list(reader)\n"
            "  names=fields+['_dts_source_file','_dts_source_sheet','_dts_file_hash']\n"
            "  statement=sql.SQL('insert into public.ods_patent_register ({}) values ({})').format("
            "sql.SQL(',').join(map(sql.Identifier,names)),sql.SQL(',').join(sql.Placeholder() for _ in names))\n"
            "  cur.executemany(statement,[[r[k] or None for k in fields]+[workbook.name,'Sheet1',"
            "hashlib.sha256(workbook.read_bytes()).hexdigest()] for r in records])\n"
            " for statement in contract['landingSql']['ods_patent_register']['postSql']: cur.execute(statement)\n")
        verify = (
            "result,fixtures=verify_patent(conn,workbook,screen,ROWS,empty=EMPTY)\n"
            "(work/'CHECK.json').write_text(json.dumps(result,ensure_ascii=False,indent=2))\n"
            "(work/'sql-results.json').write_text(json.dumps(fixtures,ensure_ascii=False,indent=2,default=str))\n")
        try:
            command("docker", "run", "--detach", "--name", pg, "--network", "none", "--memory", "512m",
                    "--security-opt", "seccomp=unconfined", "--tmpfs", "/var/lib/postgresql/data",
                    "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_package_qa",
                    images["IMAGE_POSTGRES"]["tag"], stdout=subprocess.DEVNULL)
            for _ in range(30):
                if subprocess.run(["docker", "exec", pg, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "biadmin"],
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated PostgreSQL did not start")
            execute("parse", "--no-partial-parse")
            python(load + "with conn.cursor() as cur:\n cur.execute(\"select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_patent_register t\")\n (work/'ods-fingerprint').write_text(cur.fetchone()[0])\n")
            execute("build", "--no-partial-parse")
            execute("build", "--no-partial-parse")
            execute("run", "--select", "path:models/ods")
            python("with conn.cursor() as cur:\n cur.execute(\"select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_patent_register t\")\n assert cur.fetchone()[0]==(work/'ods-fingerprint').read_text(),'ODS rebuild changed source data'\n" +
                   verify.replace("ROWS", "100").replace("EMPTY", "False").replace("CHECK", "baseline"))
            python(load)
            execute("build", "--no-partial-parse")
            python(verify.replace("ROWS", "200").replace("EMPTY", "False").replace("CHECK", "reimport"))
            python("with conn.cursor() as cur:\n cur.execute('truncate public.ods_patent_register restart identity')\n")
            execute("build", "--no-partial-parse")
            python(verify.replace("ROWS", "0").replace("EMPTY", "True").replace("CHECK", "empty"))
            python(load + "with conn.cursor() as cur:\n cur.execute(\"insert into public.ods_patent_register (patent_no,patent_name,patent_type,application_date,authorization_date,patent_status) values ('BROKEN','边界记录','未知类型','2025-02-30','not-a-date','未知状态')\")\n")
            execute("build", "--no-partial-parse")
            python("with conn.cursor() as cur:\n cur.execute(\"select patent_type_code,patent_status_code,application_date,authorization_date,is_quality_issue from public.biz_dwd_patent_register where patent_no='BROKEN'\")\n assert cur.fetchone()==('PT-UNKNOWN',None,None,None,True),'Unknown values or invalid dates lost'\n cur.execute('truncate public.ods_patent_register restart identity')\n")
            python(load)
            execute("build", "--no-partial-parse")
            python(verify.replace("ROWS", "100").replace("EMPTY", "False").replace("CHECK", "final"))
            execute("docs", "generate")
            evidence["businessChecks"] = {name: json.loads((work / (name + ".json")).read_text()) for name in ["baseline", "reimport", "empty", "final"]}
            evidence["businessChecks"]["invalidDateAndUnknownEnums"] = "PASS"
            evidence["businessChecks"]["odsRebuildPreservedRawRows"] = True
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            nodes = {k: n for k, n in manifest["nodes"].items() if n["resource_type"] == "model"}
            canonical = {k: n for k, n in nodes.items() if n.get("meta", {}).get("dts", {}).get("modelType")}
            assert len(nodes) == 7 and len(canonical) == 6 and not manifest["sources"] and not catalog["sources"]
            assert set(nodes) == set(catalog["nodes"])
            for key, n in canonical.items():
                assert set(n["columns"]) == set(n["meta"]["dts"]["fieldRoles"]), key
                assert not n["config"].get("database") and not n["config"].get("schema"), key
            evidence.update(models=7, canonicalModels=6, technicalModels=1, externalSources=0, catalogModels=7,
                            tests=quality_warn.require_warn(manifest), dbtVersion=manifest["metadata"]["dbt_version"],
                            modelTypes={kind: sum(n["meta"]["dts"]["modelType"] == kind for n in canonical.values())
                                        for kind in ["SOURCE", "DIMENSION", "FACT", "SUMMARY", "APPLICATION"]})
            assert image_config(repo) == images, "Image tags changed while building"
            (output / "patent-integrated-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            shutil.copyfile(work / "sql-results.json", output / "sql-results.json")
            if qa_only:
                return evidence
            contract = {"version": 1, "package": {"name": "patent-dbt-model-integrated", "dbtProject": "patent_reverse_model",
                         "sourceCommit": commit, "deliveryMode": "SOURCE_AND_OFFLINE_ARTIFACTS"},
                        "inventory": {"models": 7, "modelSpecs": 6, "technicalModels": 1, "sources": 0,
                                      "modelTypes": evidence["modelTypes"], "dbtTests": evidence["tests"]},
                        "reverseModeling": {"domainCodePolicy": "BUSINESS_HINT_NO_TARGET_RECORD_IDS",
                            "planningBindingPolicy": "OPERATOR_MAPPING_SUBJECT_TO_INSTALLED_RUNTIME_CAPABILITY",
                            "governanceMappingPolicy": "EXPLICIT_OPERATOR_CONFIRMATION_NO_INFERENCE",
                            "doesNotExecuteSqlDuringInspection": True}}
            (project / "package-contract.yml").write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            (project / "package-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            path = output / ("patent-dbt-model-" + package_date + "-integrated.zip")
            if path.exists():
                raise FileExistsError(path)
            with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
                for item in sorted(project.rglob("*")):
                    if item.is_file():
                        relative = item.relative_to(project).as_posix()
                        if relative.startswith(("logs/", "dbt_packages/")) or (relative.startswith("target/") and relative not in {"target/manifest.json", "target/catalog.json"}):
                            continue
                        archive.write(item, relative)
            path.with_name(path.name + ".sha256").write_text(digest(path) + "  " + path.name + "\n")
            print(json.dumps({"package": str(path), "sha256": digest(path), "sourceCommit": commit}), flush=True)
            return evidence
        finally:
            subprocess.run(["docker", "rm", "--force", pg], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False)

def build_patent_package(repo, source_commit, output_dir, package_date):
    if not re.fullmatch(r"20[0-9]{6}(-r[0-9]+)?", package_date):
        raise ValueError("Expected package date YYYYMMDD or YYYYMMDD-rN")
    if repo != Path("/opt/prod/s10/v2.2.3") and Path("/opt/prod/s10/v2.2.3") not in repo.parents:
        raise RuntimeError("Use the authorized remote development directory")
    if subprocess.check_output(["git", "branch", "--show-current"], cwd=repo, text=True).strip() != "v2.2.3":
        raise RuntimeError("Final build branch must be v2.2.3")
    if subprocess.check_output(["git", "status", "--porcelain"], cwd=repo, text=True).strip():
        raise RuntimeError("Commit all inputs before packaging")
    return run_acceptance(repo, source_commit, output_dir, package_date)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--qa-only", action="store_true")
    parser.add_argument("--output-dir", required=True, type=Path)
    parser.add_argument("--package-date", default=time.strftime("%Y%m%d"))
    args = parser.parse_args()
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=REPO, text=True).strip()
    if args.qa_only:
        run_acceptance(REPO, commit, args.output_dir, args.package_date, qa_only=True)
    else:
        build_patent_package(REPO, commit, args.output_dir, args.package_date)

if __name__ == "__main__":
    main()
