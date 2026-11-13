"""Build offline model ZIPs from this committed canonical source and verify two complete imports."""
from pathlib import Path
import argparse
import collections
import csv
import hashlib
import importlib.util
import io
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
import yaml

REPO = Path(__file__).resolve().parents[5]
ASSETS = REPO / "worklog/v2.2.4/s10/datagovernance"
DOMAINS = {"pjm": "r7", "finance": "r3", "eqp": "r2", "patent": "r4", "research-contract": "r2"}

def run(args, **kwargs):
    return subprocess.run([str(a) for a in args], check=True, text=True, **kwargs)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")

def main():
    sys.dont_write_bytecode = True
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--platform-jar", type=Path, required=True)
    args = parser.parse_args()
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
    for line in (REPO / "imgversion.conf").read_text().splitlines():
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1); config[key] = value.strip().strip('"')
    image = config["IMAGE_DBT"]
    image_info = json.loads(subprocess.check_output(["docker", "image", "inspect", image], text=True))[0]
    if image_info["Architecture"] != "arm64":
        raise SystemExit("The configured dbt image must be arm64")
    source_hashes = {}
    policy_files = []
    for domain in DOMAINS:
        source = ASSETS / "03-modeling" / domain / "dbt"
        project = projects / domain
        shutil.copytree(source, project, ignore=shutil.ignore_patterns("target", "logs", "__pycache__", "dbt_packages"))
        source_hashes[domain] = {str(p.relative_to(source)): sha(p) for p in sorted(source.rglob("*"))
                                 if p.is_file() and not {"target", "logs", "__pycache__", "dbt_packages"} & set(p.relative_to(source).parts)}
        compiled = {}
        for path in sorted((project / "models").rglob("*.sql")):
            original = path.read_text()
            text = original if path.parent.name == "ods" else renderer.render(original, source)
            if "{%" in text or any(not re.match(r"^(config|ref)\s*\(", expression.strip())
                                   for expression in re.findall(r"{{(.*?)}}", text, re.S)):
                raise SystemExit("Unexpanded model helper: " + str(path))
            path.write_text(text)
            compiled[str(path.relative_to(project))] = sha(path)
            policy_files.append(path)
        save(project / "source-provenance.json", {"sourceCommit": commit, "domain": domain,
             "canonicalSource": str(source.relative_to(REPO)), "inputs": source_hashes[domain], "compiledModels": compiled})
    checker = output / "checker"; checker.mkdir()
    with zipfile.ZipFile(args.platform_jar) as jar:
        for name in jar.namelist():
            if name.startswith("BOOT-INF/classes/") and not name.endswith("/"):
                dest = checker / "classes" / name.removeprefix("BOOT-INF/classes/")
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
    try:
        deadline = time.monotonic() + 60
        while subprocess.run(["docker", "exec", pg, "pg_isready", "-U", "postgres", "-d", "biadmin"],
                             stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode:
            if time.monotonic() >= deadline:
                raise TimeoutError("Isolated PostgreSQL did not become ready")
            time.sleep(1)
        for domain, revision in DOMAINS.items():
            project = projects / domain
            dbt(project, domain, "ods", "run", "--select", "path:models/ods")
            ods = [p.stem for p in sorted((project / "models/ods").glob("*.sql"))]
            current_ods = [name for name in ods if name not in loaded]
            rounds = []
            for round_no in [1, 2]:
                for name in current_ods:
                    path = ASSETS / "02-ingestion" / ("finance" if domain == "research-contract" else domain) / (name + ".csv")
                    with path.open(encoding="utf-8-sig") as source:
                        reader = csv.DictReader(source); columns = list(reader.fieldnames)
                        tech = ["_dts_source_system", "_dts_source_file", "_dts_source_sheet", "_dts_task_id",
                                "_dts_execution_id", "_dts_batch_id", "_dts_import_time", "_dts_row_number"]
                        payload = io.StringIO(); writer = csv.writer(payload, lineterminator="\n")
                        for row_no, row in enumerate(reader, 1):
                            writer.writerow([row.get(c, "") for c in columns] +
                                [name, name + ".csv", "fixture", name + "-task", "complete-" + str(round_no),
                                 "batch-" + str(round_no), "2026-11-13 " + str(12 + round_no) + ":00:00", row_no])
                    sql("COPY " + name + "(" + ",".join('"' + c + '"' for c in columns + tech) +
                        ") FROM STDIN WITH (FORMAT csv);\n" + payload.getvalue() + "\\.\n")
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
 WHERE k LIKE '\\_dts\\_%' OR k LIKE '%\\_id' OR k IN ('id','imported_at','source_imported_at','etl_time')) AS clean
 FROM """ + relation + " t) canonical;"
                    hashes[node["name"]] = json.loads(sql(statement).strip())
                rounds.append(hashes)
            loaded.update(current_ods)
            save(evidence / (domain + "-reload-comparison.json"), {"first": rounds[0], "second": rounds[1]})
            if rounds[0] != rounds[1]:
                raise AssertionError("Complete reload changed business data: " + domain)
            dbt(project, domain, "docs", "docs", "generate")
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
            inventory.update(models=len(models), modelSpecs=len(models)-technical, technicalModels=technical,
                             sources=len(manifest.get("sources", {})),
                             dbtTests=sum(n["resource_type"] == "test" for n in manifest["nodes"].values()))
            contract_path.write_text(yaml.safe_dump(contract, allow_unicode=True, sort_keys=False))
            for entry in contract.get("requiredEntries", []):
                if not (project / entry).exists():
                    raise AssertionError("Required package entry missing: " + domain + "/" + entry)
            filename = domain + "-dbt-model-20261113-" + revision + "-integrated.zip"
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
            counts = collections.Counter(r["status"] for r in results["results"])
            packages[domain] = {"file": filename, "sha256": sha(archive), "sourceCommit": commit,
                "models": len(models), "canonicalModels": len(models)-technical, "odsModels": len(ods),
                "technicalModels": technical, "tests": inventory["dbtTests"], "buildResults": dict(counts),
                "fullReloadBusinessDataUnchanged": True}
            save(output / "delivery-manifest.json", {"sourceCommit": commit, "architecture": "linux/arm64",
                 "dbtImage": image, "dbtImageId": image_info["Id"], "platformGuardJarSha256": sha(args.platform_jar),
                 "sqlPolicyModels": len(policy_files), "modelPackages": packages})
        sql_definition = sql("SELECT pg_get_functiondef('public.dts_try_to_date(text)'::regprocedure);")
        (output / "initialize-date-helper.sql").write_text("-- Execute once as the existing function owner before rebuilding models.\n" + sql_definition + "\n")
        (output / "SHA256SUMS").write_text("".join(sha(p) + "  " + p.name + "\n" for p in sorted(output.glob("*.zip"))))
    finally:
        run(["docker", "rm", "-f", pg], stdout=subprocess.DEVNULL)
    print("ALL OFFLINE PACKAGES VERIFIED", commit, flush=True)

if __name__ == "__main__":
    main()
