"""Build independent PJM and EQP integrated projects from immutable source ZIPs plus the editable EQP risk models."""
from __future__ import annotations

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO


import ast
import base64
import hashlib
import importlib.util
import json
import re
import shutil
import subprocess
import tempfile
import time
import zipfile
from pathlib import Path

import yaml
import sys
sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from file_ods_contract import normalize_ods_project, require_contract
import platform_macros
import quality_warn
from check_documentation import Page
from refresh_integrated_inventory import refresh_contract
_image_spec = importlib.util.spec_from_file_location("model_package_images", TOOLS / "generators/patent/build_integrated_package.py")
_image_module = importlib.util.module_from_spec(_image_spec)
_image_spec.loader.exec_module(_image_module)
image_config = _image_module.image_config

INPUTS = {
    "pjm-dbt-model-20261014.zip": "0ce54d5f6e9288fa19a5d0a381cc9c8c3e4218f26f1199dfc9bef058b25ab8f7",
    "ods/pjm-ods-model.zip": "a8c926f3d33798d92521e6a910faa670d37a8b958b58de7b7ca1dc46493b4558",
}
# Historical exports consumed by the other domain builders; PJM build resolves imgversion.conf below.
DBT_IMAGE = "sha256:a2406e7623651c4ea0c96a5dd6c2d211f9809fb55e4e20a323ca5b328fe31b22"
PG_IMAGE = "sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608"
SOURCE_CALL = re.compile(r"\{\{\s*source\(\s*(['\"])([^'\"]+)\1\s*,\s*(['\"])([^'\"]+)\3\s*\)\s*\}\}")
PROJECTS = {"pjm": "pm_analytics_v3", "eqp": "eqp_analytics_v1"}
MODEL_COUNTS = {"pjm": (73, 53, 10), "eqp": (23, 19, 4)}
# Editable model source added to a scope after the split (S10DC-191 equipment risk); it may ref the split models and ODS.
EXTENSIONS = {"eqp": "03-modeling/eqp/extensions/risk"}
# Business macros must not reuse a platform macro name (platform_macros.py). PJM keeps the identical
# parse_date_safe body under a business prefix; EQP never called it, so its copy is dropped.
RENAMED_MACROS = {"pjm": {"parse_date_safe": "pjm_parse_date"}, "eqp": {}}
MACRO_FILES = {"pjm": {"macros/parse_date_safe.sql": "macros/pjm_parse_date.sql"}, "eqp": {"macros/parse_date_safe.sql": None}}
PACKAGE_DATE = re.compile(r"^20[0-9]{6}(-r[0-9]+)?$")
BINDING_KEYS = {"domainCode", "domainId", "dataDomainCode", "dataDomainId", "dataMartCode", "dataMartId",
                "businessProcessCode", "businessProcessId", "subjectDomainCode", "subjectDomainId"}


def run(*args: str, **kwargs):
    return subprocess.run(args, check=True, **kwargs)


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def rewrite_refs(value, source_map, project_name="pm_analytics_v3"):
    """Rebind internal dbt references and omit optional runtime ownership hints."""
    if isinstance(value, list):
        return [rewrite_refs(item, source_map, project_name) for item in value]
    if isinstance(value, dict):
        result = {key: rewrite_refs(item, source_map, project_name) for key, item in value.items() if key not in BINDING_KEYS}
        ref = value.get("ref")
        if ref in source_map:
            result.update(kind="DBT_MODEL", ref="model." + project_name + "." + source_map[ref])
        return result
    if isinstance(value, str) and value.startswith("model.pm_analytics_v3."):
        return "model." + project_name + "." + value[len("model.pm_analytics_v3."):]
    return value


def prepare_project(base: Path, project: Path, scope: str, source_project: Path | None = None):
    """Split the verified manifest graph; never include an inferred cross-domain dependency."""
    project_name = PROJECTS[scope]
    if source_project is not None:
        shutil.copytree(source_project, project,
                        ignore=shutil.ignore_patterns("target", "logs", "dbt_packages", "index.html",
                                                    "package-build-evidence.json"))
        if yaml.safe_load((project / "dbt_project.yml").read_text())["name"] != project_name:
            raise ValueError("Current project identity differs from the requested domain")
        original = {"nodes": {p.stem: {"name": p.stem, "resource_type": "model"}
                              for p in (project / "models").rglob("*.sql")}}
        contract = yaml.safe_load((project / "package-contract.yml").read_text())
        documentation = json.loads(Page((source_project / "index.html").read_text()).source)
        (project / "README.md").write_bytes(base64.b64decode(documentation["base64"], validate=True))
        # Current sources already contain normalized ODS SQL. Refresh build evidence without re-normalizing SQL.
        landing = dict(require_contract())
        definitions = json.loads((project / "ods-tables.json").read_text())
        landing["landingSql"] = {table["name"]: landing["landingSql"][table["name"]] for table in definitions["tables"]}
        (project / "file-ods-contract.json").write_text(json.dumps(landing, ensure_ascii=False, indent=2) + "\n")
        definitions["fileLandingContract"].update(sourceCommit=landing["sourceCommit"], sourceHashes=landing["sourceHashes"])
        (project / "ods-tables.json").write_text(json.dumps(definitions, ensure_ascii=False, indent=2) + "\n")
        (project / "macros/dts_schema_only.sql").write_bytes((_ASSET_REPO / "services/dts-dbt/macros/dts_schema_only.sql").read_bytes())
        return original, contract, [], []
    with zipfile.ZipFile(base / "pjm-dbt-model-20261014.zip") as business, zipfile.ZipFile(base / "ods/pjm-ods-model.zip") as ods:
        original = json.loads(business.read("target/manifest.json"))
        original_models = {key: node for key, node in original["nodes"].items() if node["resource_type"] == "model"}
        selected = {key: node for key, node in original_models.items() if ("eqp" in node["name"]) == (scope == "eqp")}
        for key, node in selected.items():
            for dependency in node["depends_on"]["nodes"]:
                if dependency in original_models and dependency not in selected:
                    raise ValueError("cross-domain dependency: " + key + " -> " + dependency)
        source_map = {key: value["identifier"] for key, value in original["sources"].items()}
        lookup = {(value["source_name"], value["name"]): value["identifier"] for value in original["sources"].values()}
        if len(source_map) != 13:
            raise ValueError("Expected 13 original external ODS sources")
        selected_paths = {node["original_file_path"] for node in selected.values()}
        selected_names = {node["name"] for node in selected.values()}
        changed_sql, renamed_macro_files = [], []
        for name in business.namelist():
            if name.endswith("/") or not (name.startswith(("models/", "macros/", "tests/", "docs/")) or name == "dbt_project.yml"):
                continue
            if name.startswith("models/") and name.endswith(".sql") and name not in selected_paths:
                continue
            if name.startswith("tests/") and ("eqp" in Path(name).name) != (scope == "eqp") and not name.startswith("tests/generic/"):
                continue
            if name == "macros/eqp_parse_date.sql" and scope != "eqp":
                continue
            target_name = MACRO_FILES[scope].get(name, name)
            if target_name is None:
                continue
            data = business.read(name)
            if name.endswith((".yml", ".yaml")):
                document = yaml.safe_load(data)
                if isinstance(document, dict) and "sources" in document:
                    document.pop("sources")
                    if set(document) <= {"version"}:
                        continue
                if isinstance(document, dict) and isinstance(document.get("models"), list):
                    document["models"] = [model for model in document["models"] if model["name"] in selected_names]
                    if not document["models"]:
                        continue
                document = rewrite_refs(document, source_map, project_name)
                if name == "dbt_project.yml":
                    document["name"] = project_name
                    settings = document["models"].pop("pm_analytics_v3")
                    if scope == "eqp": settings["stg"]["+tags"] = ["equipment-v1", "stg", "eqp"]
                    document["models"][project_name] = settings
                data = yaml.safe_dump(document, allow_unicode=True, sort_keys=False).encode()
            elif name.endswith(".sql"):
                text = data.decode()
                replaced = SOURCE_CALL.sub(lambda match: "{{ ref('" + lookup[(match[2], match[4])] + "') }}", text)
                if scope == "eqp": replaced = replaced.replace("'project-management-v3'", "'equipment-v1'")
                if text != replaced: changed_sql.append(name)
                for old, new in RENAMED_MACROS[scope].items():
                    renamed = re.sub(r"\b" + old + r"\b", new, replaced)
                    if renamed != replaced: renamed_macro_files.append(target_name)
                    replaced = renamed
                data = replaced.encode()
            elif name == "docs/metric-registry.json":
                registry = json.loads(data)
                registry["metrics"] = {key: value for key, value in registry["metrics"].items() if ("eqp" in str(value.get("dbtField", ""))) == (scope == "eqp")}
                registry["freezeNote"] = "按独立设备/项目管理业务边界分包；指标编码、定义和计算口径保持原基线。"
                data = (json.dumps(registry, ensure_ascii=False, indent=2) + "\n").encode()
            elif name == "docs/metric-handbook.md":
                # The scoped registry is authoritative; avoid shipping the other business's handbook.
                continue
            dest = project / target_name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
        for name in ods.namelist():
            if name.startswith("models/") and name.endswith(".sql"):
                if ("eqp" in Path(name).stem) != (scope == "eqp"): continue
                dest = project / "models/ods" / Path(name).name
                # The immutable ODS generator also writes meta into a literal inline config.
                # Read its literal values safely; preserve the SQL body and structural options.
                header, newline, body = ods.read(name).decode().partition("\n")
                if not (header.startswith("{{ config(") and header.endswith(") }}")):
                    raise ValueError("Unexpected ODS config: " + name)
                call = ast.parse(header[3:-3].strip(), mode="eval").body
                if not (isinstance(call, ast.Call) and isinstance(call.func, ast.Name)
                        and call.func.id == "config" and not call.args and all(item.arg for item in call.keywords)):
                    raise ValueError("Expected literal ODS config: " + name)
                config = rewrite_refs({item.arg: ast.literal_eval(item.value) for item in call.keywords}, source_map, project_name)
                config["tags"] = [scope if tag == "pjm" else tag for tag in config["tags"] if not tag.startswith("domain:")]
                data = ("{{ config(" + ", ".join(key + "=" + repr(value) for key, value in config.items()) + ") }}" + newline + body).encode()
            elif name.startswith("models/") and name.endswith(".yml"):
                document = yaml.safe_load(ods.read(name))
                document["models"] = [model for model in document["models"] if ("eqp" in model["name"]) == (scope == "eqp")]
                data = yaml.safe_dump(rewrite_refs(document, source_map, project_name), allow_unicode=True, sort_keys=False).encode()
                dest = project / "models/ods" / Path(name).name
            elif name == "ods-tables.json":
                document = json.loads(ods.read(name)); document["domainPackage"] = scope
                document["tables"] = [table for table in document["tables"] if ("eqp" in table["name"]) == (scope == "eqp")]
                for table in document["tables"]: table["domainPackage"] = scope
                data = (json.dumps(rewrite_refs(document, source_map, project_name), ensure_ascii=False, indent=2) + "\n").encode()
                dest = project / name
            elif name == "macros/dts_schema_only.sql":
                dest = project / name; data = ods.read(name)
            else:
                continue
            dest.parent.mkdir(parents=True, exist_ok=True); dest.write_bytes(data)
        contract = rewrite_refs(yaml.safe_load(business.read("package-contract.yml")), source_map, project_name)
    if scope in EXTENSIONS:
        source = ASSETS / EXTENSIONS[scope] / "models"
        for path in sorted(p for p in source.rglob("*") if p.is_file()):
            dest = project / "models" / path.relative_to(source)
            if dest.exists():
                raise ValueError("Extension would overwrite a split file: " + str(dest.relative_to(project)))
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(path.read_bytes())
    normalize_ods_project(project)
    return original, contract, changed_sql, renamed_macro_files


def extension_files(base: Path, scope: str) -> dict:
    if scope not in EXTENSIONS:
        return {}
    root = ASSETS
    return {str(p.relative_to(root)): sha(p.read_bytes()) for p in sorted((root / EXTENSIONS[scope]).rglob("*")) if p.is_file()}


def fixture_qa(pg_name, project, work, scope, dbt_image, root, verify=False, model_owned_targets=False):
    program = """import csv,json,sys
from pathlib import Path
import psycopg2
from psycopg2 import sql
connection=psycopg2.connect(host='127.0.0.1',user='postgres',password='isolated_package_qa',dbname='biadmin')
connection.autocommit=True
"""
    fixture_dir = "02-ingestion/eqp" if scope == "eqp" else "02-ingestion/pjm"
    if not verify:
        program += """results={}
for path in sorted(Path('/fixtures/""" + fixture_dir + """').glob('ods_*.csv')):
    with path.open(encoding='utf-8-sig',newline='') as stream:
        reader=csv.DictReader(stream); fields=reader.fieldnames; rows=[[r[f] or None for f in fields] for r in reader]
    with connection.cursor() as cursor:
        contract=json.loads(Path('/qa/project/file-ods-contract.json').read_text())
        statements=contract['landingSql'][path.stem]['preSql']
        if """ + repr(model_owned_targets) + """:
            # Bound model targets already exist; the first exported statement provisions a new JDBC table.
            assert statements[0].lstrip().lower().startswith('create table '),path.stem
            statements=statements[1:]
        for statement in statements:
            cursor.execute(statement)
        cursor.executemany(sql.SQL('insert into public.{} ({}) values ({})').format(sql.Identifier(path.stem),sql.SQL(',').join(map(sql.Identifier,fields)),sql.SQL(',').join(sql.Placeholder() for f in fields)),rows)
        for statement in contract['landingSql'][path.stem]['postSql']:
            cursor.execute(statement)
        cursor.execute(sql.SQL("select count(*),md5(string_agg(row_to_json(t)::text,',' order by id)) from public.{} t").format(sql.Identifier(path.stem)))
        actual,fingerprint=cursor.fetchone();assert actual==len(rows),path.stem
    results[path.stem]={'rows':actual,'fingerprint':fingerprint}
Path('/qa/fixture-load.json').write_text(json.dumps(results,indent=2))
"""
    else:
        program += """sys.path.insert(0,'/asset-tools')
from business_assertions import verify_business
expected=json.loads(Path('/qa/fixture-load.json').read_text())
for name,value in expected.items():
    with connection.cursor() as cursor:
        cursor.execute(sql.SQL("select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.{} t").format(sql.Identifier(name)))
        assert cursor.fetchone()[0]==value['fingerprint'],'ODS rebuild changed rows: '+name
result=verify_business(connection,Path('/fixtures/""" + fixture_dir + """'),""" + repr("eqp" if scope == "eqp" else "pjm-separated") + """,'public')
result['odsRowsPreserved']=True
if """ + repr(model_owned_targets) + """:
    definitions=json.loads(Path('/qa/project/ods-tables.json').read_text())['tables']
    tested_fields=0
    for table in definitions:
        columns=[column for column in table['columns']
                 if column['name']!='id' and (not column['name'].startswith('_dts_') or column['name']=='_dts_source_file')]
        assert all(column['data_type']=='text' for column in columns),table['name']
        names=[column['name'] for column in columns]
        with connection.cursor() as cursor:
            cursor.execute("SELECT column_name,data_type FROM information_schema.columns WHERE table_schema='public' AND table_name=%s",(table['name'],))
            actual=dict(cursor.fetchall())
            assert all(actual[name]=='text' for name in names),table['name']
            cursor.execute('BEGIN')
            try:
                statement=sql.SQL('INSERT INTO public.{} ({}) VALUES ({}) RETURNING {}').format(
                    sql.Identifier(table['name']),sql.SQL(',').join(map(sql.Identifier,names)),
                    sql.SQL(',').join(sql.Placeholder() for name in names),
                    sql.SQL(',').join(sql.SQL('length({})').format(sql.Identifier(name)) for name in names))
                cursor.execute(statement,['长文本验证'*1024 for name in names])
                assert all(length==5120 for length in cursor.fetchone()),table['name']
                tested_fields+=len(names)
            finally:
                cursor.execute('ROLLBACK')
            cursor.execute(sql.SQL("select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.{} t").format(sql.Identifier(table['name'])))
            assert cursor.fetchone()[0]==expected[table['name']]['fingerprint'],table['name']
    result['longTextValidation']={'tables':len(definitions),'fields':tested_fields,'characters':5120,'testRowsRolledBack':True}
Path('/qa/business-checks.json').write_text(json.dumps(result,ensure_ascii=False,indent=2))
"""
    program += "connection.close()\n"
    run("docker", "run", "--rm", "--interactive", "--network", "container:" + pg_name, "--security-opt", "seccomp=unconfined",
        "-v", str(TOOLS) + ":/asset-tools:ro", "-v", str(root) + ":/fixtures:ro", "-v", str(work) + ":/qa", "--entrypoint", "python", dbt_image, "-", input=program, text=True)


def build(scope="pjm", output_dir=None, package_date=None, asset_version="v2.2.3"):
    if not package_date or not PACKAGE_DATE.match(package_date):
        raise ValueError("--package-date must be the YYYYMMDD of this formal build, optionally with -rN")
    base = LEGACY / "pjm/models"
    expected_models, expected_canonical, expected_ods = MODEL_COUNTS[scope]
    project_name = PROJECTS[scope]
    repo = next(path for path in base.parents if (path / ".git").exists())
    authorized = Path("/opt/prod/s10") / asset_version
    if repo != authorized and authorized not in repo.parents:
        raise RuntimeError("Build inside the authorized development directory")
    branch = subprocess.check_output(["git", "branch", "--show-current"], cwd=repo, text=True).strip()
    if branch not in (asset_version, ""):
        raise RuntimeError("Build branch must match --asset-version")
    if not branch:
        run("git", "merge-base", "--is-ancestor", "HEAD", asset_version, cwd=repo)
    if subprocess.check_output(["git", "status", "--porcelain"], cwd=repo, text=True).strip():
        raise RuntimeError("Build inputs must be committed and worktree clean")
    commit = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
    require_contract(commit)
    assets = repo / "worklog" / asset_version / "s10/datagovernance"
    source_project = assets / "03-modeling/pjm/dbt" if asset_version == "v2.2.4" and scope == "pjm" else None
    images = image_config(repo)
    dbt_image, pg_image = images["IMAGE_DBT"]["id"], images["IMAGE_POSTGRES"]["id"]
    if source_project is None:
        for name, expected in INPUTS.items():
            if sha((base / name).read_bytes()) != expected:
                raise RuntimeError("Base ZIP checksum changed: " + name)
    with tempfile.TemporaryDirectory(prefix="pjm-integrated-", dir=repo / "builds/offline") as tmp:
        work = Path(tmp)
        project = work / "project"
        original, contract, changed_sql, renamed_macro_files = prepare_project(base, project, scope, source_project)
        platform_copies = platform_macros.check(project)
        severity = quality_warn.downgrade(project)
        profiles = work / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text("dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 4\n")
        pg_name = "s10-" + scope + "-package-qa-" + str(time.time_ns())
        commands = []
        evidence = {"sourceCommit": commit, "domainPackage": scope, "projectName": project_name, "inputs": INPUTS, "dbtImageId": dbt_image, "postgresImageId": pg_image,
                    "images": images, "imgversionSha256": sha((repo / "imgversion.conf").read_bytes()),
                    "inputSources": {str(p.relative_to(repo)): sha(p.read_bytes()) for p in sorted(source_project.rglob("*")) if p.is_file()} if source_project else {},
                    "databaseIsolation": "temporary network-none PostgreSQL; no deployment database connection", "changedBusinessSql": changed_sql, "odsLandingValidation": "ACTUAL_ADDAX_SQL_WITH_MODEL_OWNED_ODS_STRUCTURE" if source_project else "ACTUAL_JDBC_AND_ADDAX_SQL_BEFORE_DBT",
                    "renamedBusinessMacros": RENAMED_MACROS[scope], "renamedMacroFiles": renamed_macro_files,
                    "platformMacroCopies": platform_copies, "dbtPackageDependencies": [],
                    "extensionSources": extension_files(base, scope),
                    "testSeverity": dict(policy="ALL_DATA_TESTS_WARN", **severity)}
        if source_project:
            evidence["inputs"] = contract["package"]["inputPackages"]
        try:
            run("docker", "run", "--detach", "--name", pg_name, "--network", "none", "--security-opt", "seccomp=unconfined", "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_package_qa", pg_image, stdout=subprocess.DEVNULL)
            for attempt in range(30):
                ready = subprocess.run(["docker", "exec", pg_name, "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "biadmin"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                if ready.returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated QA database not ready")
            if source_project is None:
                fixture_qa(pg_name, project, work, scope, dbt_image, assets)
            steps = [("parse", "--no-partial-parse"), ("build",), ("build",), ("run", "--select", "path:models/ods"), ("docs", "generate")]
            if source_project:
                steps.insert(0, ("run", "--select", "path:models/ods"))
            for args in steps:
                label = "-".join(args).replace(":", "-").replace("/", "-")
                log = work / (label + ".log")
                with log.open("w") as stream:
                    result = subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg_name, "--security-opt", "seccomp=unconfined", "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false", "-v", str(project) + ":/workspace", "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace", "--entrypoint", "dbt", dbt_image, *args, "--project-dir", "/workspace", "--profiles-dir", "/profiles", "--no-use-colors"], stdout=stream, stderr=subprocess.STDOUT)
                commands.append({"command": "dbt " + " ".join(args), "exitCode": result.returncode})
                print(log.read_text()[-3500:], flush=True)
                if args[0] == "build" and (project / "target/run_results.json").exists():
                    results = json.loads((project / "target/run_results.json").read_text())["results"]
                    evidence["buildResults"] = {status: sum(item["status"] == status for item in results) for status in sorted({item["status"] for item in results})}
                if result.returncode:
                    raise RuntimeError("QA command failed: " + " ".join(args))
                if source_project and args[0] == "parse":
                    fixture_qa(pg_name, project, work, scope, dbt_image, assets, model_owned_targets=True)
            fixture_qa(pg_name, project, work, scope, dbt_image, assets, verify=True, model_owned_targets=bool(source_project))
            evidence["businessChecks"] = json.loads((work / "business-checks.json").read_text())
            evidence["fixtures"] = json.loads((work / "fixture-load.json").read_text())
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            models = {key: node for key, node in manifest["nodes"].items() if node["resource_type"] == "model"}
            canonical = {key: node for key, node in models.items() if node.get("meta", {}).get("dts", {}).get("modelType") and not node.get("meta", {}).get("dts", {}).get("technicalOnly", False)}
            assert manifest["metadata"]["dbt_version"] == "1.10.22"
            evidence["testSeverity"]["tests"] = quality_warn.require_warn(manifest)
            assert len(models) == expected_models and len(canonical) == expected_canonical and not manifest["sources"]
            assert set(models) == set(catalog["nodes"]) and not catalog["sources"]
            extension_models = {Path(p).stem for p in extension_files(base, scope) if p.endswith(".sql")}
            assert {node["name"] for node in models.values()} == {node["name"] for node in original["nodes"].values() if node["resource_type"] == "model" and ("eqp" in node["name"]) == (scope == "eqp")} | {table["name"] for table in json.loads((project / "ods-tables.json").read_text())["tables"]} | extension_models
            assert all(key.startswith("model." + project_name + ".") for key in models)
            assert all(not (BINDING_KEYS & set(node.get("meta", {}).get("dts", {}))) for node in models.values())
            assert all(not node["config"].get("schema") and not node["config"].get("database") for node in models.values())
            assert all(dep in models for node in models.values() for dep in node["depends_on"]["nodes"])
            assert not any(SOURCE_CALL.search(path.read_text()) for path in project.rglob("*.sql") if "target" not in path.parts)
            if source_project:
                dwd = [node for node in models.values() if node["name"].startswith("biz_dwd_")]
                assert len(dwd) == 10
                for node in dwd:
                    assert node["columns"]["etl_time"]["data_type"] == "timestamp", node["name"]
                    assert catalog["nodes"][node["unique_id"]]["columns"]["etl_time"]["type"] == "timestamp without time zone", node["name"]
                evidence["etlTimeTypeValidation"] = {"models": 10, "declaredType": "timestamp", "physicalType": "timestamp without time zone"}
            assert image_config(repo) == images, "Configured images changed during build"
            evidence.update(models=expected_models, canonicalModels=expected_canonical, technicalModels=expected_models - expected_canonical, externalSources=0, catalogModels=len(catalog["nodes"]), commands=commands)
            contract["package"].update(name=scope + "-dbt-model-integrated", sourceCommit=commit, purpose="DOMAIN_SEPARATED_INTEGRATED_IMPORT", inputPackages=evidence["inputs"])
            contract["inventory"].update(sources=0, sourceColumns=0, models=expected_models, modelColumns=sum(len(node["columns"]) for node in models.values()), dbtTests=sum(node["resource_type"] == "test" for node in manifest["nodes"].values()), odsModels=expected_ods)
            contract["reverseModeling"].update(modelSpecs=expected_canonical, domainCodePolicy="OMITTED_OPTIONAL_RUNTIME_BINDING", planningBindingPolicy="OPERATOR_MAPPING_SUBJECT_TO_INSTALLED_RUNTIME_CAPABILITY")
            contract["reverseModeling"].pop("requiresTargetPlanningMapping", None)
            contract = refresh_contract(contract, manifest)
            (project / "package-contract.yml").write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            (project / "package-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            title = "独立设备领域 EQP" if scope == "eqp" else "项目管理 PJM"
            if source_project is None:
                (project / "README.md").write_text(f"# {title} 一体化模型包\n\n包含 {expected_models} 个 SQL 节点、{expected_canonical} 个可导入模型和 {expected_ods} 张 SOURCE/ODS 结构表。dbt 项目为 `{project_name}`；没有外部 source() 或跨业务包 ref()，可独立导入和构建。\n\n设备属于独立业务领域，设备编号和任务层级不关联项目管理主数据；ods_eqp_* 表名及业务字段与平台接入一致，设备风险台账 ods_eqp_risk 的项目编号即设备编号（S10DC-191）。dbt 模型不写数据域、数据集市、过程、主题等目标归属；按目标环境可选配置，发布密级由操作者显式确认。\n\n业务 SQL 计算口径和稳定指标编码沿用已核验基线。ODS 字段与平台文件接入生成的结构一致；启用自动 ID，来源文件、批次及执行信息由接入任务写入。推荐先通过页面接入 Excel，再导入本包并构建。包内 file-ods-contract.json 记录真实程序 DDL 与校验来源。ODS 首次构建创建空表，后续构建只核验兼容结构并保留已接入的数据。测试数据用于隔离 PostgreSQL 验证，不会自动写入客户环境。\n\n数据质量检查：全部 dbt 测试为 WARN（与 06patch 一致），数据异常记录告警并继续构建；ODS 结构检查和 SQL 执行错误仍会阻止构建。降级不会修正数据，重复编号、缺失父级或非标准取值仍会影响下游统计。\n\n宏与依赖包：本包不声明 dbt 依赖包，也不携带 dbt_packages/。macros/ 中与平台同名的宏（dts_schema_only、ensure_date_helpers、get_custom_schema、nullif_placeholder、parse_numeric_safe）与平台运行时逐字节一致，只供包自身的隔离构建使用；dbt_project.yml 的 on-run-start 同样只在隔离构建中生效，平台运行时由自身的同名钩子创建 public.dts_try_to_date。业务宏一律带业务前缀，不与平台宏重名。\n\n详见 package-contract.yml、package-build-evidence.json 及 docs/metric-registry.json。历史合包只能用于来源追溯；线上已有 EQP 模型归属迁移需要另行预览，不能直接删除旧模型或复用两个项目去覆盖同名物理表。\n")
            output_dir = Path(output_dir) if output_dir else repo / "builds/offline/model-packages/file-ods-alignment-20261018"
            output_dir.mkdir(parents=True, exist_ok=True)
            output = output_dir / (scope + "-dbt-model-" + package_date + "-integrated.zip")
            if output.exists():
                raise FileExistsError(output)
            with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
                for path in sorted(project.rglob("*")):
                    if not path.is_file():
                        continue
                    rel = path.relative_to(project)
                    if rel.parts[0] in {"logs", "dbt_packages"} or (rel.parts[0] == "target" and str(rel) not in {"target/manifest.json", "target/catalog.json"}):
                        continue
                    archive.write(path, str(rel))
            output.with_name(output.name + ".sha256").write_text(sha(output.read_bytes()) + "  " + output.name + "\n")
            output.with_name(scope + "-integrated-build-evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")
            print(json.dumps({"output": str(output), "sha256": sha(output.read_bytes()), "evidence": evidence}, ensure_ascii=False), flush=True)
        except Exception:
            subprocess.run(["docker", "logs", "--tail", "50", pg_name])
            raise
        finally:
            run("docker", "rm", "--force", pg_name, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--domain", choices=["all", "pjm", "eqp"], default="all")
    parser.add_argument("--output-dir", type=Path)
    parser.add_argument("--package-date", required=True, help="YYYYMMDD used in the delivered file names")
    parser.add_argument("--asset-version", choices=["v2.2.3", "v2.2.4"], default="v2.2.3")
    args = parser.parse_args()
    for scope in (["pjm", "eqp"] if args.domain == "all" else [args.domain]):
        build(scope, args.output_dir, args.package_date, args.asset_version)
