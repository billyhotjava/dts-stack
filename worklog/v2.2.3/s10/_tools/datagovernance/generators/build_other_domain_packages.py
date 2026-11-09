"""Build finance/patent test ZIPs from committed inputs with installed ARM64 images."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import argparse
import csv
import importlib.util
import json
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

import yaml
import sys
sys.dont_write_bytecode = True
from file_ods_contract import normalize_ods_project, require_contract
import platform_macros
import quality_warn

ROOT = ASSETS
spec = importlib.util.spec_from_file_location("pjm_package", ROOT / "../_tools/datagovernance/generators/pjm/build_integrated_package.py")
pjmpack = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pjmpack)
sha = pjmpack.sha
SOURCE_CALL = pjmpack.SOURCE_CALL
DBT_IMAGE = pjmpack.DBT_IMAGE
PG_IMAGE = pjmpack.PG_IMAGE
INPUTS = {
    "finance": {"finance-dbt-model-reverse-import.zip": "bb88be27848f65c648014fc192493a36add263873d910b756ffb1f0b51fae6cb",
                "ods/finance-ods-model.zip": "946d81c9c6b85af3512c56833a358776cbb851898496e499667ea896567b4513"},
}
EXPECTED = {"finance": (29, 24)}
FINANCE_SOURCE_PATCHES = (
    "macros/fin_parse_numeric_safe.sql",
    "models/stg/stg_fin__budget.sql",
    "models/stg/stg_fin__research_fund.sql",
    "models/fin_stg.yml", "models/fin_dwd.yml", "models/fin_dws.yml", "models/fin_ads.yml",
)
FINANCE_PATCH_DIRECTORY = ASSETS / "03-modeling/finance/source-patches"
# 科研采购合同执行情况: new ODS table and models next to the sealed historical inputs (ods/ + models/).
FINANCE_EXTENSION_DIRECTORY = ASSETS / "03-modeling/finance/extensions/research-contract"


def finance_extension_files():
    return sorted(p for p in FINANCE_EXTENSION_DIRECTORY.rglob("*") if p.is_file() and p.suffix in {".sql", ".yml", ".json"})


def add_finance_extension(project, original_sql):
    """Copy the extension models and merge its ODS declaration; business SQL counts as original source."""
    for path in finance_extension_files():
        relative = path.relative_to(FINANCE_EXTENSION_DIRECTORY)
        if relative.parts[0] == "models":
            dest = project / relative
            assert not dest.exists(), "Extension overwrites an existing file: " + str(relative)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(path.read_bytes())
            if path.suffix == ".sql":
                original_sql[str(relative)] = path.read_bytes()
        elif relative.parts[0] == "ods" and path.suffix in {".sql", ".yml"}:
            dest = project / "models/ods" / path.name
            assert not dest.exists(), "Extension overwrites an existing ODS file: " + path.name
            dest.write_bytes(path.read_bytes())
    tables_path = project / "ods-tables.json"
    tables = json.loads(tables_path.read_text())
    extra = json.loads((FINANCE_EXTENSION_DIRECTORY / "ods/ods-tables.json").read_text())["tables"]
    assert not {t["name"] for t in extra} & {t["name"] for t in tables["tables"]}, "Duplicate ODS table in extension"
    tables["tables"].extend(extra)
    tables_path.write_text(json.dumps(tables, ensure_ascii=False, indent=2) + "\n")


def extract(domain, project):
    base = LEGACY / domain / "models"
    original_sql, lookup = {}, {}
    name = next(iter(INPUTS[domain]))
    with zipfile.ZipFile(base / name) as archive:
        for item in archive.namelist():
            relative = item.removeprefix("dbt_model/") if hasattr(item, "removeprefix") else item[10:] if item.startswith("dbt_model/") else item
            if item.endswith("/") or not (relative.startswith(("models/", "macros/", "tests/")) or relative == "dbt_project.yml"):
                continue
            data = archive.read(item)
            if relative.startswith("models/") and relative.endswith(".sql"):
                original_sql[relative] = data
            if relative.endswith((".yml", ".yaml")):
                payload = yaml.safe_load(data)
                if isinstance(payload, dict) and "sources" in payload:
                    for source in payload.pop("sources"):
                        for table in source["tables"]:
                            lookup[(source["name"], table["name"])] = table.get("identifier", table["name"])
                    if set(payload) <= {"version"}:
                        continue
                data = yaml.safe_dump(payload, allow_unicode=True, sort_keys=False).encode()
            dest = project / relative
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
    if domain == "finance":
        assert len(lookup) == 4
        for relative in FINANCE_SOURCE_PATCHES:
            data = (FINANCE_PATCH_DIRECTORY / relative).read_bytes()
            (project / relative).write_bytes(data)
            if relative.startswith("models/") and relative.endswith(".sql"):
                original_sql[relative] = data
        for relative, original in original_sql.items():
            replaced = SOURCE_CALL.sub(lambda m: "{{ ref('" + lookup[(m[2], m[4])] + "') }}", original.decode())
            (project / relative).write_text(replaced)
        with zipfile.ZipFile(base / "ods/finance-ods-model.zip") as archive:
            for name in archive.namelist():
                if name.startswith("models/") and not name.endswith("/"):
                    dest = project / "models/ods" / Path(name).name
                elif name in {"macros/dts_schema_only.sql", "ods-tables.json"}:
                    dest = project / name
                else:
                    continue
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(archive.read(name))
        add_finance_extension(project, original_sql)
        semantics = json.loads((ASSETS / "03-modeling/finance/integrated-model-semantics.json").read_text())["models"]
        for path in (project / "models").glob("*.yml"):
            payload = yaml.safe_load(path.read_text())
            for model in payload.get("models", []):
                if model["name"] in semantics:
                    meta = semantics[model["name"]]
                    model.setdefault("config", {})["meta"] = {"dts": meta}
                    if meta["modelType"] == "DIMENSION":
                        for column in model["columns"]:
                            column.setdefault("config", {}).setdefault("meta", {})["dts"] = {"dimensionAttributeCode": column["name"].upper()}
                else:
                    assert model["name"].startswith("stg_")
                    model.setdefault("config", {})["meta"] = {"dts": {"technicalOnly": True, "domainCode": "FINANCE", "layer": "STG"}}
            path.write_text(yaml.safe_dump(payload, allow_unicode=True, sort_keys=False))
    if domain == "finance": normalize_ods_project(project)
    return original_sql, lookup


def add_internal_semantic_refs(project):
    manifest = json.loads((project / "target/manifest.json").read_text())
    nodes = manifest["nodes"]
    for path in (project / "models").glob("*.yml"):
        payload = yaml.safe_load(path.read_text())
        for model in payload.get("models", []):
            meta = model.get("config", {}).get("meta", {}).get("dts", {})
            if meta.get("modelType") not in {"FACT", "SUMMARY", "APPLICATION"}:
                continue
            node = nodes["model.finance_analytics." + model["name"]]
            refs, pending, seen = {}, list(node["depends_on"]["nodes"]), set()
            while pending:
                key = pending.pop()
                if key in seen:
                    continue
                seen.add(key)
                upstream = nodes[key]
                semantic = upstream.get("meta", {}).get("dts", {})
                if semantic.get("technicalOnly"):
                    pending.extend(upstream["depends_on"]["nodes"])
                elif semantic.get("modelType") != "DIMENSION":
                    refs[key] = {"kind": "DBT_MODEL", "ref": key, "layer": semantic["layer"]}
            meta["sourceRefs"] = [refs[key] for key in sorted(refs)]
            assert meta["sourceRefs"], model["name"]
        path.write_text(yaml.safe_dump(payload, allow_unicode=True, sort_keys=False))


def qa_python(pg_name, work, program, image_id):
    subprocess.run(["docker", "run", "--rm", "--interactive", "--network", "container:" + pg_name, "--security-opt", "seccomp=unconfined",
                    "-v", str(TOOLS) + ":/qa-tools:ro", "-v", str(ROOT / "02-ingestion/finance") + ":/fixtures:ro", "-v", str(work) + ":/qa",
                    "--entrypoint", "python", image_id, "-"], input=program, text=True, check=True)


QA_CONNECTION = """import csv,json,sys
from pathlib import Path
import psycopg2
from psycopg2 import sql
connection=psycopg2.connect(host='127.0.0.1',user='postgres',password='isolated_package_qa',dbname='biadmin')
connection.autocommit=True
"""
LOAD_FIXTURES = QA_CONNECTION + """
results={}
for path in sorted(Path('/fixtures').glob('ods_*.csv')):
    with path.open(encoding='utf-8-sig',newline='') as stream:
        reader=csv.DictReader(stream); fields=reader.fieldnames; rows=[[r[f] or None for f in fields] for r in reader]
    name=path.stem
    with connection.cursor() as cursor:
        contract=json.loads(Path('/qa/project/file-ods-contract.json').read_text())
        for statement in contract['landingSql'][name]['preSql']:
            cursor.execute(statement)
        cursor.executemany(sql.SQL('insert into public.{} ({}) values ({})').format(sql.Identifier(name),sql.SQL(',').join(map(sql.Identifier,fields)),sql.SQL(',').join(sql.Placeholder() for f in fields)),rows)
        for statement in contract['landingSql'][name]['postSql']:
            cursor.execute(statement)
        cursor.execute(sql.SQL("select count(*),count(distinct id),count(_dts_import_time),min(_dts_source_system),md5(string_agg(row_to_json(t)::text,',' order by id)) from public.{} t").format(sql.Identifier(name)))
        actual,ids,timestamps,source,fingerprint=cursor.fetchone()
        assert actual==ids==timestamps==len(rows) and source==name+'.xlsx',name
        results[name]={'rows':actual,'fingerprint':fingerprint}
assert sum(t['rows'] for t in results.values())==92
Path('/qa/fixture-load.json').write_text(json.dumps(results,indent=2))
connection.close()
"""
CHECK_BUSINESS = QA_CONNECTION + """
sys.path.insert(0,'/qa-tools')
from business_assertions import verify_business
expected=json.loads(Path('/qa/fixture-load.json').read_text())
for name,value in expected.items():
    with connection.cursor() as cursor:
        cursor.execute(sql.SQL("select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.{} t").format(sql.Identifier(name)))
        assert cursor.fetchone()[0]==value['fingerprint'],'ODS rebuild changed rows: '+name
result=verify_business(connection,Path('/fixtures'),'finance','public')
result['odsRowsPreserved']=True
Path('/qa/business-checks.json').write_text(json.dumps(result,ensure_ascii=False,indent=2))
connection.close()
"""
# The workbook is imported again as a later batch with one corrected amount: the research-contract models must keep
# one row per year and contract, take the later batch and not add the two batches together.
REIMPORT_RESEARCH_CONTRACT = QA_CONNECTION + """
import datetime
from decimal import Decimal
table='ods_finance_research_contract'
with (Path('/fixtures')/(table+'.csv')).open(encoding='utf-8-sig',newline='') as stream:
    reader=csv.DictReader(stream); fields=reader.fieldnames; rows=[dict(r) for r in reader]
corrected=[r for r in rows if (r['contract_year'],r['contract_no'])==('2026','KY-HT-2026-009')]
assert len(corrected)==1
corrected[0]['contract_amount']=str(Decimal(corrected[0]['contract_amount'])+10)
with connection.cursor() as cursor:
    cursor.execute(sql.SQL('select max(id),max(_dts_import_time),count(*) from public.{}').format(sql.Identifier(table)))
    first_max_id,first_time,first_rows=cursor.fetchone()
    later=first_time+datetime.timedelta(minutes=1)
    columns=fields+['_dts_batch_id','_dts_execution_id','_dts_import_time']
    cursor.executemany(sql.SQL('insert into public.{} ({}) values ({})').format(sql.Identifier(table),sql.SQL(',').join(map(sql.Identifier,columns)),sql.SQL(',').join(sql.Placeholder() for c in columns)),
                       [[r[f] or None for f in fields]+['package-fixture-reimport','package-fixture-reimport',later] for r in rows])
Path('/qa/reimport.json').write_text(json.dumps({'firstBatchRows':first_rows,'firstBatchMaxId':first_max_id,'secondBatchRows':len(rows),
    'correction':'2026 KY-HT-2026-009 contract_amount +10'}))
connection.close()
"""
CHECK_REIMPORT = QA_CONNECTION + """
from decimal import Decimal
plan=json.loads(Path('/qa/reimport.json').read_text())
with (Path('/fixtures')/'ods_finance_research_contract.csv').open(encoding='utf-8-sig',newline='') as stream:
    rows=list(csv.DictReader(stream))
money=lambda v: Decimal(v.replace(',','')) if v else Decimal(0)
expected={}
for r in rows:
    key=(int(r['contract_year']),r['contract_no'])
    expected[key]=money(r['contract_amount'])+(10 if key==(2026,'KY-HT-2026-009') else 0)
with connection.cursor() as cursor:
    cursor.execute('select count(*) from public.ods_finance_research_contract')
    ods_rows=cursor.fetchone()[0]
    cursor.execute('select contract_year,contract_no,contract_amount,source_row_id from public.biz_dwd_research_contract')
    detail=cursor.fetchall()
    cursor.execute('select contract_year,sum(contract_count),sum(contract_amount),sum(record_count) from public.biz_dws_research_contract_by_unit group by contract_year')
    summary={r[0]:r[1:] for r in cursor.fetchall()}
assert ods_rows==plan['firstBatchRows']+plan['secondBatchRows'],ods_rows
assert len(detail)==len(expected)==len({(r[0],r[1]) for r in detail}),len(detail)
assert all(r[3]>plan['firstBatchMaxId'] for r in detail),'older batch row kept'
assert {(r[0],r[1]):r[2] for r in detail}==expected
for year in {k[0] for k in expected}:
    keys=[k for k in expected if k[0]==year]
    assert summary[year]==(len(keys),sum(expected[k] for k in keys),len(keys)),(year,summary[year])
Path('/qa/reimport-check.json').write_text(json.dumps({'status':'PASS','odsRows':ods_rows,'detailRows':len(detail),
    'detailFromLatestBatch':True,'correctedAmountApplied':True,
    'yearTotals':{str(y):{'contracts':int(v[0]),'contractAmount':str(v[1])} for y,v in sorted(summary.items())},
    'plan':plan},ensure_ascii=False,indent=2))
connection.close()
"""
CHECK_PATENT = QA_CONNECTION + """
with connection.cursor() as cursor:
    cursor.execute('select patent_status_code,patent_status_name,status_stage_order,is_active_status from public.dim_patent_lifecycle_status order by status_stage_order')
    rows=cursor.fetchall()
assert [r[0] for r in rows]==['APPLICATION_SUBMITTED','FORMALLY_ACCEPTED','UNDER_EXAMINATION','AUTHORIZED','MAINTAINED','EXPIRED']
assert [r[2] for r in rows]==[10,20,30,40,50,60]
assert [r[3] for r in rows]==[False,False,False,True,True,False]
Path('/qa/business-checks.json').write_text(json.dumps({'status':'PASS','staticRows':6,'codesOrderingAndActiveFlags':'PASS'},indent=2))
connection.close()
"""


def validate_and_package(domain, repo, source_commit, output_dir, package_date):
    if domain == "patent":
        spec = importlib.util.spec_from_file_location("patent_package", ROOT / "../_tools/datagovernance/generators/patent/build_integrated_package.py")
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        return module.build_patent_package(repo, source_commit, output_dir, package_date)
    base = LEGACY / domain / "models"
    if domain == "finance":
        image_lines = (repo / "imgversion.conf").read_text().splitlines()
        image_tags, image_ids = {}, {}
        for key in ("IMAGE_DBT", "IMAGE_POSTGRES"):
            declared = [line.split("=", 1)[1].strip() for line in image_lines if line.startswith(key + "=")]
            if len(declared) != 1 or not declared[0]:
                raise ValueError("imgversion.conf must declare exactly one nonempty " + key)
            image_tags[key] = declared[0]
        for key, tag in image_tags.items():
            image = json.loads(subprocess.check_output(["docker", "image", "inspect", tag], text=True))[0]
            if image.get("Os") != "linux" or image.get("Architecture") != "arm64":
                raise ValueError("Finance package image must be linux/arm64: " + tag)
            image_ids[key] = image["Id"]
        dbt_image_id, postgres_image_id = image_ids["IMAGE_DBT"], image_ids["IMAGE_POSTGRES"]
        require_contract(source_commit)
    inputs = {name: sha((base / name).read_bytes()) for name in INPUTS[domain]}
    assert inputs == INPUTS[domain], "Committed input ZIP checksum drift"
    with tempfile.TemporaryDirectory(prefix=domain + "-package-", dir=repo / "builds/offline") as tmp:
        work = Path(tmp)
        project = work / "project"
        project.mkdir()
        originals, lookup = extract(domain, project)
        platform_copies = platform_macros.check(project)
        severity = quality_warn.downgrade(project)
        profiles = work / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text("dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 4\n")
        evidence = {"sourceCommit": source_commit, "domain": domain, "inputPackages": inputs, "dbtImageTag": image_tags["IMAGE_DBT"], "dbtImageId": dbt_image_id,
                    "postgresImageTag": image_tags["IMAGE_POSTGRES"], "postgresImageId": postgres_image_id,
                    "databaseIsolation": "disposable network-none PostgreSQL; no deployed database connection", "commands": [],
                    "platformMacroCopies": platform_copies, "dbtPackageDependencies": [],
                    "testSeverity": dict(policy="ALL_DATA_TESTS_WARN", **severity)}
        if domain == "finance":
            evidence["sourcePatches"] = {
                str((FINANCE_PATCH_DIRECTORY / path).relative_to(repo)):
                    sha((FINANCE_PATCH_DIRECTORY / path).read_bytes())
                for path in FINANCE_SOURCE_PATCHES
            }
            evidence["extensionSources"] = {
                str(path.relative_to(_ASSET_REPO)): sha(path.read_bytes()) for path in finance_extension_files()
            }
        pg_name = "s10-" + domain + "-package-qa-" + str(time.time_ns())

        def execute(*args):
            log = output_dir / (domain + "-" + "-".join(args).replace(":", "-").replace("/", "-") + ".log")
            with log.open("w") as stream:
                result = subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg_name, "--security-opt", "seccomp=unconfined", "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false",
                    "-v", str(project) + ":/workspace", "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace", "--entrypoint", "dbt", dbt_image_id, *args,
                    "--project-dir", "/workspace", "--profiles-dir", "/profiles", "--no-use-colors"], stdout=stream, stderr=subprocess.STDOUT)
            item = {"command": "dbt " + " ".join(args), "exitCode": result.returncode}
            if args[0] in {"build", "run"} and (project / "target/run_results.json").exists():
                results = json.loads((project / "target/run_results.json").read_text())["results"]
                item["statuses"] = {status: sum(r["status"] == status for r in results) for status in sorted({r["status"] for r in results})}
            evidence["commands"].append(item)
            print(json.dumps(item), flush=True)
            if result.returncode:
                print(log.read_text()[-6000:], flush=True)
                raise RuntimeError("Failed QA command; see " + str(log))

        try:
            subprocess.run(["docker", "run", "--detach", "--name", pg_name, "--network", "none", "--security-opt", "seccomp=unconfined", "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_package_qa", postgres_image_id], check=True, stdout=subprocess.DEVNULL)
            for attempt in range(30):
                if subprocess.run(["docker", "exec", pg_name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "biadmin"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated QA database not ready")
            execute("parse", "--no-partial-parse")
            if domain == "finance":
                add_internal_semantic_refs(project)
            if domain == "finance":
                qa_python(pg_name, work, LOAD_FIXTURES, dbt_image_id)
                evidence["odsLandingValidation"] = "ACTUAL_JDBC_AND_ADDAX_SQL_BEFORE_DBT"
            execute("build", "--no-partial-parse")
            if domain == "finance":
                execute("build", "--no-partial-parse")
                execute("run", "--select", "path:models/ods")
                qa_python(pg_name, work, CHECK_BUSINESS, dbt_image_id)
                qa_python(pg_name, work, REIMPORT_RESEARCH_CONTRACT, dbt_image_id)
                execute("build", "--no-partial-parse", "--select", "stg_fin__research_contract+")
                qa_python(pg_name, work, CHECK_REIMPORT, dbt_image_id)
                evidence["reimportCheck"] = json.loads((work / "reimport-check.json").read_text())
                evidence["fixtures"] = json.loads((work / "fixture-load.json").read_text())
                evidence["fixtureSha256"] = {p.name: sha(p.read_bytes()) for p in sorted((ROOT / "02-ingestion/finance").glob("ods_*.csv"))}
                evidence["semanticContractSha256"] = sha((ASSETS / "03-modeling/finance/integrated-model-semantics.json").read_bytes())
                evidence["businessOracleSha256"] = sha((TOOLS / "business_assertions.py").read_bytes())
            else:
                qa_python(pg_name, work, CHECK_PATENT, dbt_image_id)
            evidence["businessChecks"] = json.loads((work / "business-checks.json").read_text())
            execute("docs", "generate")
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            models = {key: n for key, n in manifest["nodes"].items() if n["resource_type"] == "model"}
            canonical = {key: n for key, n in models.items() if n.get("meta", {}).get("dts", {}).get("modelType") and not n.get("meta", {}).get("dts", {}).get("technicalOnly")}
            assert (len(models), len(canonical)) == EXPECTED[domain]
            assert not manifest["sources"] and not catalog["sources"] and set(models) == set(catalog["nodes"])
            assert all(dep in models for n in models.values() for dep in n["depends_on"]["nodes"])
            assert all(not n["config"].get("database") and not n["config"].get("schema") for n in models.values())
            assert manifest["metadata"]["dbt_version"] == "1.10.22"
            evidence["testSeverity"]["tests"] = quality_warn.require_warn(manifest)
            assert {n["original_file_path"] for n in models.values() if not n["name"].startswith("ods_")} == set(originals)
            changes = []
            for path, original in originals.items():
                expected = SOURCE_CALL.sub(lambda m: "{{ ref('" + lookup[(m[2], m[4])] + "') }}", original.decode())
                assert (project / path).read_text() == expected, "Business SQL changed: " + path
                if expected.encode() != original:
                    changes.append(path)
            for key, n in canonical.items():
                meta = n["meta"]["dts"]
                assert meta["domainCode"] and set(meta["fieldRoles"]) == set(n["columns"]), key
                assert not any(meta.get(name) for name in ["domainId", "planId", "businessProcessId", "dataMartId", "subjectDomainId", "tenantId", "ownerId"])
            if domain == "patent":
                with zipfile.ZipFile(base / next(iter(inputs))) as old:
                    expected_yaml = quality_warn.warn_document(yaml.safe_load(old.read("models/patent_models.yml")), {"downgraded": 0, "alreadyWarn": 0})
                    assert expected_yaml == yaml.safe_load((project / "models/patent_models.yml").read_text())
            counts = {kind: sum(n["meta"]["dts"]["modelType"] == kind for n in canonical.values()) for kind in ["SOURCE", "DIMENSION", "FACT", "SUMMARY", "APPLICATION"]}
            evidence.update(models=len(models), canonicalModels=len(canonical), technicalModels=len(models)-len(canonical), externalSources=0, catalogModels=len(catalog["nodes"]), modelTypes=counts,
                tests=sum(n["resource_type"] == "test" for n in manifest["nodes"].values()), dbtVersion=manifest["metadata"]["dbt_version"], sourceRefOnlySqlChanges=changes, originalSqlUnchanged=len(originals)-len(changes))
            contract = {"version": 1, "package": {"name": domain + "-dbt-model-integrated", "dbtProject": manifest["metadata"]["project_name"], "sourceCommit": source_commit, "deliveryMode": "SOURCE_AND_OFFLINE_ARTIFACTS", "purpose": "EXISTING_IMAGE_IMPORT_TEST"},
                "inventory": {"models": len(models), "modelSpecs": len(canonical), "technicalModels": len(models)-len(canonical), "sources": 0, "modelTypes": counts, "dbtTests": evidence["tests"]},
                "reverseModeling": {"domainCodePolicy": "BUSINESS_HINT_NO_TARGET_RECORD_IDS", "planningBindingPolicy": "OPERATOR_MAPPING_SUBJECT_TO_INSTALLED_RUNTIME_CAPABILITY", "governanceMappingPolicy": "EXPLICIT_OPERATOR_CONFIRMATION_NO_INFERENCE", "doesNotExecuteSqlDuringInspection": True}}
            (project / "package-contract.yml").write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            (project / "package-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2)+"\n")
            (project / "README.md").write_text("# " + domain + " 导入测试包（" + package_date[:4] + "-" + package_date[4:6] + "-" + package_date[6:8] + "）\n\n" + str(len(models)) + " 个 dbt 模型、" + str(len(canonical)) + " 个可选业务/ODS 模型、0 个外部来源。保留原项目名与模型名称；" + ("财务金额精度和科研经费单位采用已提交源码补丁；科研采购合同执行情况（ods_finance_research_contract 及其 STG/DWD/DWS，统计年度×合同，金额万元；同一年度同一合同重复导入时以最近一次导入为准）为新增扩展模型。输入路径和哈希见 package-build-evidence.json。" if domain == "finance" else "只改来源关系和明确的导入语义，不修改业务 SQL 计算。") + "财务 ODS 声明与平台文件接入规则一致；开启自动 ID，动态来源信息由接入生成。先接入 Excel，再导入本包并构建；包内 file-ods-contract.json 记录程序生成的 DDL。测试数据没有打入 ZIP。专利包保留原维度定义编码及静态 SQL。\n\n全部 dbt 数据质量测试为 WARN（与 06patch 一致），数据异常记录告警并继续构建；ODS 结构检查和 SQL 执行错误仍会阻止构建，降级不会修正数据。\n\n本包不声明 dbt 依赖包，也不携带 dbt_packages/。" + ("随包的 " + "、".join(sorted(platform_copies)) + " 与平台运行时逐字节一致，只供隔离构建使用。" if platform_copies else "") + "\n\n域代码和维度定义编码属于可复用的业务建议/逻辑定义，不是客户规划记录 ID。目标 database/schema 由 profile 决定；manifest/catalog 的 biadmin/public 是隔离构建快照。导入时仍由操作者确认规划映射、维度冲突和字段发布密级；无规划草稿能力取决于当前程序，ZIP 不伪造规划记录或发布状态。\n\n通过“逆向建模”上传 ZIP 并检查预览。导入仅生成/更新草稿，后续建表、发布、文件接入分别验收。不执行旧版参考 DDL，不删除既有数据。该包是测试候选，真实页面应用及运行环境认证不是隔离 dbt 验证的一部分，详见同目录验收记录。\n\n包内 package-build-evidence.json 记录输入提交、哈希、镜像 ID、实际 dbt 及独立业务对账结果；不代表完整客户业务验收。\n")
            output = output_dir / (domain + "-dbt-model-" + package_date + "-integrated.zip")
            if output.exists():
                raise FileExistsError(output)
            with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(project.rglob("*")):
                    if not path.is_file():
                        continue
                    relative = path.relative_to(project)
                    if relative.parts[0] in {"logs", "dbt_packages"} or (relative.parts[0] == "target" and str(relative) not in {"target/manifest.json", "target/catalog.json"}):
                        continue
                    archive.write(path, str(relative))
            output.with_name(output.name + ".sha256").write_text(sha(output.read_bytes()) + "  " + output.name + "\n")
            output.with_name(domain + "-integrated-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2)+"\n")
            print(json.dumps({"output": str(output), "sha256": sha(output.read_bytes()), "evidence": evidence}, ensure_ascii=False), flush=True)
        except Exception:
            subprocess.run(["docker", "logs", "--tail", "40", pg_name])
            raise
        finally:
            subprocess.run(["docker", "rm", "--force", pg_name], check=True, stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--domain", choices=["finance", "patent", "all"], default="all")
    parser.add_argument("--evidence-dir", type=Path, required=True)
    parser.add_argument("--package-date", required=True, help="YYYYMMDD used in the delivered file names")
    args = parser.parse_args()
    if not pjmpack.PACKAGE_DATE.match(args.package_date):
        raise ValueError("--package-date must be the YYYYMMDD of this formal build, optionally with -rN")
    repo = next(p for p in ROOT.parents if (p / ".git").exists())
    if repo != Path("/opt/prod/s10/v2.2.3") and Path("/opt/prod/s10/v2.2.3") not in repo.parents:
        raise RuntimeError("Use authorized remote development/build directory")
    assert subprocess.check_output(["git", "branch", "--show-current"], cwd=repo, text=True).strip() == "v2.2.3"
    assert not subprocess.check_output(["git", "status", "--porcelain"], cwd=repo, text=True).strip(), "Commit all inputs before packaging"
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    args.evidence_dir.mkdir(parents=True, exist_ok=True)
    for domain in ["finance", "patent"] if args.domain == "all" else [args.domain]:
        validate_and_package(domain, repo, commit, args.evidence_dir, args.package_date)


if __name__ == "__main__":
    main()
