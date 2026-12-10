"""Build offline model ZIPs from this committed canonical source and verify two complete imports."""
from pathlib import Path
import argparse
import collections
import csv
import hashlib
import importlib.util
import inspect
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
import time
import zipfile
import yaml

REPO = Path(__file__).resolve().parents[5]
ASSETS = REPO / "worklog/v2.2.4/s10/datagovernance"
DOMAINS = {
    "pjm": "20261113-r8",
    "finance": "20261206-r7",
    "eqp": "20261202-r4",
    "patent": "20261113-r5",
    "research-contract": "20261113-r3",
    "quality": "20261130-r5",
}

def run(args, **kwargs):
    return subprocess.run([str(a) for a in args], check=True, text=True, **kwargs)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")

def export_date_helper(projects, domains, output, sql):
    for domain in domains:
        project = yaml.safe_load((projects / domain / "dbt_project.yml").read_text())
        if "{{ ensure_date_helpers() }}" in project.get("on-run-start", []):
            definition = sql("SELECT pg_get_functiondef('public.dts_try_to_date(text)'::regprocedure);")
            (output / "initialize-date-helper.sql").write_text(
                "-- Execute once as the existing function owner before rebuilding models.\n" + definition + "\n")
            return

def verify_quality_ods(name, definition, post_sql, created, sql, pg, evidence, output):
    if created:
        table = rf'"public"\."{name}"'
        comment_sql = re.compile(
            rf"""COMMENT ON (?:TABLE {table}|COLUMN {table}\."[a-z_][a-z0-9_]*") IS '(?:[^']|'')*'"""
        )
        comments = [statement for statement in post_sql if comment_sql.fullmatch(statement)]
        if len(comments) != len(definition["columns"]) + 1:
            raise AssertionError(f"Incomplete ODS comment contract for {name}")
        sql("BEGIN;\n" + ";\n".join(comments) + ";\nCOMMIT;")
    ods_structure = json.loads(sql(f"""
        SELECT json_build_object(
            'idType', max(format_type(a.atttypid, a.atttypmod)) FILTER (WHERE a.attname = 'id'),
            'idNotNull', bool_and(a.attnotnull) FILTER (WHERE a.attname = 'id'),
            'idIdentity', max(a.attidentity::text) FILTER (WHERE a.attname = 'id'),
            'idSequenceAttached', pg_get_serial_sequence('public.{name}', 'id') IS NOT NULL,
            'idPrimaryKey', EXISTS (
                SELECT 1 FROM pg_constraint p JOIN pg_attribute key_column ON key_column.attrelid = p.conrelid
                WHERE p.conrelid = c.oid AND p.contype = 'p' AND key_column.attname = 'id'
                  AND p.conkey = ARRAY[key_column.attnum]
            ),
            'businessTextColumns', count(*) FILTER (
                WHERE a.attname <> 'id' AND NOT starts_with(a.attname, '_dts_') AND a.atttypid = 'text'::regtype
            ),
            'totalColumns', count(*),
            'tableCommentChinese', coalesce(obj_description(c.oid, 'pg_class'), '') COLLATE "C" ~ '[一-鿿]',
            'columnCommentsChinese', count(*) FILTER (
                WHERE col_description(c.oid, a.attnum) COLLATE "C" ~ '[一-鿿]'
            )
        )
        FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid
        WHERE c.oid = 'public.{name}'::regclass
          AND a.attnum > 0 AND NOT a.attisdropped
        GROUP BY c.oid;
    """).strip())
    structure_file = "quality-ods-structure.json" if name == "ods_quality_nonconforming" else f"{name}-structure.json"
    save(evidence / structure_file, ods_structure)
    if ods_structure != {"idType": "bigint", "idNotNull": True, "idIdentity": "d",
                         "idSequenceAttached": True, "idPrimaryKey": True,
                         "businessTextColumns": len(definition["businessColumns"]), "totalColumns": len(definition["columns"]),
                         "tableCommentChinese": True, "columnCommentsChinese": len(definition["columns"])}:
        raise AssertionError("Quality ODS identity, structure or Chinese comments differ from the contract")
    ddl = output / ("initialize-" + name.replace("_", "-") + ".sql")
    ddl.write_text(subprocess.check_output([
        "docker", "exec", pg, "pg_dump", "--schema-only", "--no-owner", "--no-privileges",
        "--table=public." + name, "-U", "postgres", "-d", "biadmin",
    ], text=True), encoding="utf-8")
    return {"file": ddl.name, "sha256": sha(ddl)}

def main():
    sys.dont_write_bytecode = True
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--platform-jar", type=Path, required=True)
    parser.add_argument("--domain", choices=DOMAINS, help="Build only the selected domain")
    args = parser.parse_args()
    domains = {args.domain: DOMAINS[args.domain]} if args.domain else DOMAINS
    branch = subprocess.check_output(["git", "-C", str(REPO), "branch", "--show-current"], text=True).strip()
    if branch != "v2.2.4":
        raise SystemExit("Formal packages require the v2.2.4 branch")
    commit = subprocess.check_output(["git", "-C", str(REPO), "rev-parse", "HEAD"], text=True).strip()
    if subprocess.check_output(["git", "-C", str(REPO), "status", "--porcelain"], text=True).strip():
        raise SystemExit("Formal packages require a clean committed worktree")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    projects = output / "projects"; projects.mkdir()
    evidence = output / "evidence"; evidence.mkdir()
    spec = importlib.util.spec_from_file_location("renderer", Path(__file__).parents[1] / "pjm/render_staging.py")
    renderer = importlib.util.module_from_spec(spec); spec.loader.exec_module(renderer)
    config = {}
    image_versions = subprocess.check_output(["git", "-C", str(REPO), "show", commit + ":imgversion.conf"], text=True)
    for line in image_versions.splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1); config[key] = value.strip().strip('"')
    image = config["IMAGE_DBT"]
    image_info = json.loads(subprocess.check_output(["docker", "image", "inspect", image], text=True))[0]
    if image_info["Architecture"] != "arm64":
        raise SystemExit("The configured dbt image must be arm64")
    source_hashes = {}
    policy_files = []
    for domain in domains:
        source = (ASSETS / "03-modeling" / domain / "dbt").relative_to(REPO)
        project = projects / domain
        project.mkdir()
        snapshot = subprocess.check_output(["git", "-C", str(REPO), "archive", commit + ":" + source.as_posix()])
        with tarfile.open(fileobj=io.BytesIO(snapshot)) as source_archive:
            if "filter" in inspect.signature(source_archive.extractall).parameters:
                source_archive.extractall(project, filter="data")
            else:
                for member in source_archive.getmembers():
                    if member.name.startswith("/") or ".." in Path(member.name).parts or member.issym() or member.islnk():
                        raise ValueError("Unsafe tar member: " + member.name)
                source_archive.extractall(project)
        evidence_file = project / "package-build-evidence.json"
        if evidence_file.exists():
            evidence_file.unlink()
        source_hashes[domain] = {str(p.relative_to(project)): sha(p) for p in sorted(project.rglob("*")) if p.is_file()}
        compiled = {}
        for path in sorted((project / "models").rglob("*.sql")):
            original = path.read_text()
            text = original if path.parent.name == "ods" else renderer.render(original, project)
            if "{%" in text or any(not re.match(r"^(config|ref)\s*\(", expression.strip())
                                   for expression in re.findall(r"{{(.*?)}}", text, re.S)):
                raise SystemExit("Unexpanded model helper: " + str(path))
            path.write_text(text)
            compiled[str(path.relative_to(project))] = sha(path)
            policy_files.append(path)
        save(project / "source-provenance.json", {"sourceCommit": commit, "domain": domain,
             "canonicalSource": source.as_posix(), "inputs": source_hashes[domain], "compiledModels": compiled})
    checker = output / "checker"; checker.mkdir()
    with zipfile.ZipFile(args.platform_jar) as jar:
        for name in jar.namelist():
            if name.startswith("BOOT-INF/classes/") and not name.endswith("/"):
                dest = checker / "classes" / name[len("BOOT-INF/classes/"):]
            elif name.startswith("BOOT-INF/lib/") and name.endswith(".jar"):
                dest = checker / "lib" / Path(name).name
            else:
                continue
            dest.parent.mkdir(parents=True, exist_ok=True); dest.write_bytes(jar.read(name))
    shutil.copyfile(Path(__file__).parents[1] / "pjm/metrics-20261113/CheckModelSql.java", checker / "CheckModelSql.java")
    java_image = "maven:3.9.9-eclipse-temurin-21"
    java_base = ["docker", "run", "--rm", "--network", "none", "--security-opt", "seccomp=unconfined",
                 "-v", str(output) + ":/delivery", "-w", "/delivery/checker", "--entrypoint"]
    with (evidence / "1107-sql-policy.log").open("w") as log:
        run([*java_base, "javac", java_image, "-cp", "classes:lib/*", "CheckModelSql.java"],
            stdout=log, stderr=subprocess.STDOUT)
        run([*java_base, "java", java_image, "-cp", ".:classes:lib/*", "CheckModelSql",
             *["/delivery/" + str(p.relative_to(output)) for p in policy_files]],
            stdout=log, stderr=subprocess.STDOUT, timeout=240)
    print("1107 policy PASS", len(policy_files), flush=True)
    profiles = output / "profiles"; profiles.mkdir()
    (profiles / "profiles.yml").write_text("dts:\n  target: offline\n  outputs:\n    offline:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated\n      dbname: biadmin\n      schema: public\n      threads: 4\n")
    pg = "dts-model-package-" + commit[:10]
    run(["docker", "run", "-d", "--name", pg, "--network", "none", "--security-opt", "seccomp=unconfined",
         "-e", "POSTGRES_HOST_AUTH_METHOD=trust", "-e", "POSTGRES_DB=biadmin", "--tmpfs",
         "/var/lib/postgresql/data:rw", "postgres:17.6"], stdout=subprocess.DEVNULL)
    def sql(statement):
        return subprocess.check_output(["docker", "exec", "-i", pg, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
                                       "-U", "postgres", "-d", "biadmin"], input=statement, text=True)
    def dbt(project, domain, label, *command):
        with (evidence / (domain + "-" + label + ".log")).open("w") as log:
            run(["docker", "run", "--rm", "--network", "container:" + pg, "--security-opt", "seccomp=unconfined",
                 "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false", "-v", str(project) + ":/workspace",
                 "-v", str(profiles) + ":/profiles:ro", "-w", "/workspace", "--entrypoint", "dbt", image,
                 *command, "--profiles-dir", "/profiles", "--no-use-colors"], stdout=log, stderr=subprocess.STDOUT)
        print(domain, label, "PASS", flush=True)
    loaded = set()
    packages = {}
    quality_ddl = {}
    try:
        deadline = time.monotonic() + 60
        while subprocess.run(["docker", "exec", pg, "pg_isready", "-U", "postgres", "-d", "biadmin"],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
            if time.monotonic() >= deadline:
                raise TimeoutError("Isolated PostgreSQL did not become ready")
            time.sleep(1)
        for domain, revision in domains.items():
            project = projects / domain
            quality_tables = {}
            new_quality_table = {}
            if domain == "quality":
                contract = json.loads((project / "file-ods-contract.json").read_text())
                for definition in json.loads((project / "ods-tables.json").read_text())["tables"]:
                    name = definition["name"]
                    if not re.fullmatch(r"ods_quality_[a-z0-9_]+", name):
                        raise ValueError(f"Invalid quality ODS name: {name}")
                    quality_tables[name] = definition
                    new_quality_table[name] = sql(f"SELECT to_regclass('public.{name}') IS NULL;").strip() == "t"
            dbt(project, domain, "ods", "run", "--select", "path:models/ods")
            for name, definition in quality_tables.items():
                quality_ddl[name] = verify_quality_ods(
                    name, definition, contract["landingSql"][name]["postSql"],
                    new_quality_table[name], sql, pg, evidence, output,
                )
            ods = [p.stem for p in sorted((project / "models/ods").glob("*.sql"))]
            current_ods = [name for name in ods if name not in loaded]
            rounds = []
            for round_no in [1, 2]:
                for name in current_ods:
                    fixture_name = "ods_finance_research_fund-multi-dept" if name == "ods_finance_research_fund" else name
                    path = ASSETS / "02-ingestion" / ("finance" if domain == "research-contract" else domain) / (fixture_name + ".csv")
                    fixture = subprocess.check_output(["git", "-C", str(REPO), "show", commit + ":" + path.relative_to(REPO).as_posix()])
                    with io.StringIO(fixture.decode("utf-8-sig"), newline="") as source:
                        reader = csv.DictReader(source); columns = list(reader.fieldnames)
                        if domain == "quality" and columns != quality_tables[name]["businessColumns"]:
                            raise AssertionError(f"CSV header differs from the business columns in {name}")
                        tech = ["_dts_source_system", "_dts_source_file", "_dts_source_sheet", "_dts_task_id",
                                "_dts_execution_id", "_dts_batch_id", "_dts_import_time", "_dts_row_number"]
                        payload = io.StringIO(); writer = csv.writer(payload, lineterminator="\n")
                        for row_no, row in enumerate(reader, 2 if domain == "quality" else 1):
                            writer.writerow([row.get(c, "") for c in columns] +
                                [name, name + ".csv", "fixture", name + "-task", "complete-" + str(round_no),
                                 "batch-" + str(round_no), "2026-11-13 " + str(12 + round_no) + ":00:00", row_no])
                    sql("COPY " + name + "(" + ",".join('"' + c + '"' for c in columns + tech) +
                        ") FROM STDIN WITH (FORMAT csv);\n" + payload.getvalue() + "\\.\n")
                for name in quality_tables:
                    if sql(f"""
                        SELECT count(*) > 0 AND count(*) = count(DISTINCT id)
                        FROM public.{name} WHERE _dts_execution_id = 'complete-{round_no}';
                    """).strip() != "t":
                        raise AssertionError(f"{name} round {round_no} did not generate a unique ID for each input row")
                dbt(project, domain, "build-" + str(round_no), "build")
                results = json.loads((project / "target/run_results.json").read_text())
                save(evidence / (domain + "-build-" + str(round_no) + ".json"), results)
                manifest = json.loads((project / "target/manifest.json").read_text())
                models = [n for n in manifest["nodes"].values() if n["resource_type"] == "model"]
                hashes = {}
                for node in models:
                    if node["name"] in ods:
                        continue
                    relation = '"' + node["schema"] + '"."' + node["alias"] + '"'
                    statement = """SELECT json_build_object('rows',count(*),'hash',md5(coalesce(string_agg(clean::text,E'\\n' ORDER BY clean::text),'')))
 FROM (SELECT to_jsonb(t) - ARRAY(SELECT k FROM jsonb_object_keys(to_jsonb(t)) k
 WHERE k LIKE '\\_dts\\_%' OR k LIKE '%\\_id' OR k IN ('id','import_time','imported_at','source_imported_at','etl_time','patent_key')) AS clean
 FROM """ + relation + " t) canonical;"
                    hashes[node["name"]] = json.loads(sql(statement).strip())
                rounds.append(hashes)
            loaded.update(current_ods)
            save(evidence / (domain + "-reload-comparison.json"), {"first": rounds[0], "second": rounds[1]})
            if rounds[0] != rounds[1]:
                raise AssertionError("Complete reload changed business data: " + domain)
            dbt(project, domain, "docs", "docs", "generate")
            if domain == "pjm":
                screen_results = []
                for begin, end in [("2026-01-01", "2026-12-31"), ("2026-06-15", "2026-10-15"), ("2026-11-01", "2026-11-30")]:
                    completion = []
                    for path in sorted((ASSETS / "05-applications/pjm/current").glob("*.json")):
                        for component in json.loads(path.read_text())["components"]:
                            config = component.get("dataSource", {}).get("sqlConfig", {})
                            query = config.get("query")
                            if not query:
                                continue
                            query = re.sub(r"\[\[.*?\]\]", "", query, flags=re.S)
                            for key, value in {"dateFrom": begin, "dateTo": end}.items():
                                query = query.replace("{{" + key + "}}", "'" + value + "'")
                            query = query.strip().rstrip(";")
                            if "{{" in query or not re.match(r"^(SELECT|WITH)\b", query, re.I):
                                raise AssertionError("Unbound screen query: " + path.name + "/" + component["id"])
                            statement = "SET statement_timeout='20s'; SELECT coalesce(jsonb_agg(to_jsonb(result)), '[]'::jsonb) FROM (" + query + ") result;"
                            rows = json.loads(sql(statement).strip())
                            cfg = component.get("config", {})
                            if component.get("type") == "number-card" and rows:
                                field = cfg.get("valueField")
                                if field and field not in rows[0]:
                                    raise AssertionError("Missing card valueField: " + component["id"])
                                if cfg.get("metricCode") == "pjm_prog_completion_rate":
                                    completion.append(rows[0][field] if field else next(iter(rows[0].values())))
                            screen_results.append({"screen": path.name, "component": component["id"], "begin": begin, "end": end, "rows": len(rows)})
                    if len(completion) != 3 or len(set(completion)) != 1:
                        raise AssertionError("Three completion-rate screens disagree: " + str(completion))
                save(evidence / "pjm-screen-queries.json", screen_results)
                print("PJM screen queries PASS", len(screen_results), flush=True)
            manifest = json.loads((project / "target/manifest.json").read_text())
            catalog = json.loads((project / "target/catalog.json").read_text())
            models = [n for n in manifest["nodes"].values() if n["resource_type"] == "model"]
            for n in models:
                if n["unique_id"] not in catalog["nodes"]:
                    raise AssertionError("Catalog relation missing: " + n["name"])
            contract_path = project / "package-contract.yml"
            contract = yaml.safe_load(contract_path.read_text())
            contract["package"]["sourceCommit"] = commit
            inventory = contract.setdefault("inventory", {})
            technical = sum(bool(n.get("meta", {}).get("dts", {}).get("technicalOnly")) for n in models)
            inventory.update(modelColumns=sum(len(n.get('columns', {})) for n in models),
                             models=len(models), modelSpecs=len(models)-technical, technicalModels=technical,
                             sources=len(manifest.get("sources", {})),
                             dbtTests=sum(n["resource_type"] == "test" for n in manifest["nodes"].values()))
            contract_path.write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            for entry in contract.get("requiredEntries", []):
                if not (project / entry).exists():
                    raise AssertionError("Required package entry missing: " + domain + "/" + entry)
            filename = domain + "-dbt-model-" + revision + "-integrated.zip"
            archive = output / filename
            with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as z:
                for p in sorted(project.rglob("*")):
                    if not p.is_file():
                        continue
                    rel = p.relative_to(project)
                    if rel.parts[0] in {"logs", "dbt_packages", "__pycache__"}:
                        continue
                    if rel.parts[0] == "target" and str(rel) not in {"target/manifest.json", "target/catalog.json"}:
                        continue
                    z.write(p, str(rel))
            with (evidence / (domain + "-platform-offline-check.json")).open("w") as report:
                run([*java_base, "java", java_image, "-cp", "classes:lib/*",
                     "com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck",
                     "--format", "json", "/delivery/" + filename], stdout=report, timeout=240)
            counts = collections.Counter(r["status"] for r in results["results"])
            packages[domain] = {"file": filename, "sha256": sha(archive), "sourceCommit": commit,
                "models": len(models), "canonicalModels": len(models)-technical, "odsModels": len(ods),
                "technicalModels": technical, "tests": inventory["dbtTests"], "buildResults": dict(counts),
                "fullReloadBusinessDataUnchanged": True,
                "comparisonExcludes": ["ODS append history", "*_id", "_dts_*", "id", "import_time", "imported_at", "source_imported_at", "etl_time", "patent_key"]}
            if domain == "quality":
                packages[domain]["odsInitialization"] = quality_ddl["ods_quality_nonconforming"]
                packages[domain]["odsInitializations"] = quality_ddl
            save(output / "delivery-manifest.json", {"sourceCommit": commit, "architecture": "linux/arm64",
                 "dbtImage": image, "dbtImageId": image_info["Id"], "platformGuardJarSha256": sha(args.platform_jar),
                 "sqlPolicyModels": len(policy_files), "modelPackages": packages})
        export_date_helper(projects, domains, output, sql)
        artifacts = sorted(output.glob("*.zip"))
        artifacts.extend(output / record["file"] for record in quality_ddl.values())
        (output / "SHA256SUMS").write_text("".join(sha(p) + "  " + p.name + "\n" for p in artifacts))
    finally:
        run(["docker", "rm", "-f", pg], stdout=subprocess.DEVNULL)
    print("ALL OFFLINE PACKAGES VERIFIED", commit, flush=True)

if __name__ == "__main__":
    main()
