#!/usr/bin/env python3
"""Build and offline-verify the integrated DTS dbt model ZIP for Yonyou ERP procurement analytics.

Follows the canonical s10 offline packaging workflow:
1. Expands non-ODS SQL helpers via render_staging.py (leaving only config/ref Jinja).
2. Validates all model SQL files with DTS ModelingSqlReadSetGuard (CheckModelSql).
3. Executes 2-round isolated PostgreSQL 17.6 + dts-dbt:1.10.0 dbt build idempotency verification.
4. Generates target/manifest.json and target/catalog.json via dbt docs generate.
5. Synchronizes package-contract.yml inventory and writes source-provenance.json.
6. Builds the integrated ZIP excluding logs/profiles/non-contract target artifacts.
7. Verifies the ZIP via DTS ModelPackageOfflineCheck (--format json), requiring 0 errors and 0 warnings.
"""
import argparse
import collections
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

MODEL_DIR = Path(__file__).resolve().parent
REPO_ROOT = MODEL_DIR.parents[5]
DBT_SRC_DIR = MODEL_DIR / "dbt"
FIXTURE_LOADER = MODEL_DIR / "fixtures" / "load_erp_sample_ods.py"
PJM_TOOLS_DIR = REPO_ROOT / "worklog/v2.2.4/s10/_tools/pjm"
CHECK_MODEL_SQL_JAVA = PJM_TOOLS_DIR / "metrics-20261113/CheckModelSql.java"
DEFAULT_PLATFORM_JAR = REPO_ROOT / "source/dts-platform/target/dts-platform-2.2.4-SNAPSHOT.jar"
DEFAULT_DBT_IMAGE = "dts-dbt:1.10.0"
DEFAULT_PG_IMAGE = "postgres:17.6"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 16), b""):
            h.update(chunk)
    return h.hexdigest()


def run(cmd, **kwargs):
    return subprocess.run(cmd, check=True, **kwargs)


def extract_platform_jar(jar_path: Path, checker_dir: Path) -> str:
    classes_dir = checker_dir / "classes"
    lib_dir = checker_dir / "lib"
    with zipfile.ZipFile(jar_path) as jar:
        for name in jar.namelist():
            if name.startswith("BOOT-INF/classes/") and not name.endswith("/"):
                dest = classes_dir / name[len("BOOT-INF/classes/"):]
            elif name.startswith("BOOT-INF/lib/") and name.endswith(".jar"):
                dest = lib_dir / Path(name).name
            else:
                continue
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(jar.read(name))
    return f"{classes_dir}:{lib_dir}/*"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--date", default="20261202", help="Package date stamp (YYYYMMDD)")
    parser.add_argument("--rev", default="r1", help="Package revision tag (e.g. r1)")
    parser.add_argument("--output-dir", type=Path, default=MODEL_DIR, help="Output directory for ZIP/sha256/report")
    parser.add_argument("--platform-jar", type=Path, default=DEFAULT_PLATFORM_JAR)
    parser.add_argument("--dbt-image", default=DEFAULT_DBT_IMAGE)
    parser.add_argument("--pg-image", default=DEFAULT_PG_IMAGE)
    parser.add_argument("--allow-warnings", action="store_true", help="Do not fail on offline check warnings")
    args = parser.parse_args()

    if not args.platform_jar.is_file():
        raise SystemExit(f"Platform JAR not found: {args.platform_jar}")
    if not DBT_SRC_DIR.is_dir():
        raise SystemExit(f"ERP dbt source directory not found: {DBT_SRC_DIR}")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    commit = subprocess.check_output(["git", "-C", str(REPO_ROOT), "rev-parse", "HEAD"], text=True).strip()
    uid_gid = f"{os.getuid()}:{os.getgid()}"

    zip_name = f"erp-procurement-dbt-model-{args.date}-{args.rev}-integrated.zip"
    report_name = f"erp-procurement-platform-offline-check-{args.date}-{args.rev}.json"
    zip_out = args.output_dir / zip_name
    sha_out = args.output_dir / (zip_name + ".sha256")
    report_out = args.output_dir / report_name

    with tempfile.TemporaryDirectory(prefix="erp-zip-build-") as td:
        tmp = Path(td)
        proj = tmp / "project"
        shutil.copytree(
            DBT_SRC_DIR,
            proj,
            ignore=shutil.ignore_patterns("target", "logs", "dbt_packages", "__pycache__", "profiles.yml", ".env"),
        )

        # 1. Record input hashes before macro expansion
        input_hashes = {
            p.relative_to(proj).as_posix(): sha256_file(p)
            for p in sorted(proj.rglob("*"))
            if p.is_file()
        }

        # 2. Expand non-ODS SQL helpers via render_staging.py inside dts-dbt image
        expand_code = """
import json, hashlib, pathlib, re, sys
sys.path.insert(0, '/work/s10/_tools/pjm')
import render_staging
proj = pathlib.Path('/workspace')
compiled = {}
for path in sorted((proj / 'models').rglob('*.sql')):
    original = path.read_text(encoding='utf-8')
    text = original if path.parent.name == 'ods' else render_staging.render(original, proj)
    if '{%' in text or any(not re.match(r'^(config|ref)\\s*\\(', e.strip()) for e in re.findall(r'{{(.*?)}}', text, re.S)):
        raise SystemExit('Unexpanded model helper: ' + str(path))
    path.write_text(text, encoding='utf-8')
    compiled[path.relative_to(proj).as_posix()] = hashlib.sha256(path.read_bytes()).hexdigest()
(proj / '.compiled_hashes.json').write_text(json.dumps(compiled, indent=2, sort_keys=True), encoding='utf-8')
"""
        run([
            "docker", "run", "--rm", "--network", "none", "--user", uid_gid, "-e", "HOME=/tmp",
            "-v", f"{proj}:/workspace",
            "-v", f"{PJM_TOOLS_DIR}:/work/s10/_tools/pjm:ro",
            "--entrypoint", "python3", args.dbt_image, "-c", expand_code,
        ])
        compiled_hashes = json.loads((proj / ".compiled_hashes.json").read_text(encoding="utf-8"))
        (proj / ".compiled_hashes.json").unlink()

        provenance = {
            "sourceCommit": commit,
            "domain": "erp-procurement",
            "canonicalSource": DBT_SRC_DIR.relative_to(REPO_ROOT).as_posix(),
            "inputs": input_hashes,
            "compiledModels": compiled_hashes,
        }
        (proj / "source-provenance.json").write_text(
            json.dumps(provenance, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )
        print(f"[1/6] Expanded {len(compiled_hashes)} SQL models & wrote source-provenance.json", flush=True)

        # 3. Extract platform JAR once and run ModelingSqlReadSetGuard (CheckModelSql)
        checker = tmp / "checker"
        cp = extract_platform_jar(args.platform_jar, checker)
        shutil.copyfile(CHECK_MODEL_SQL_JAVA, checker / "CheckModelSql.java")
        run(["javac", "-proc:none", "-cp", cp, str(checker / "CheckModelSql.java")])
        sql_files = [str(p) for p in sorted((proj / "models").rglob("*.sql"))]
        run(["java", "-cp", f"{checker}:{cp}", "CheckModelSql", *sql_files])
        print(f"[2/6] ModelingSqlReadSetGuard PASS ({len(sql_files)} SQL files)", flush=True)

        # 4. Run isolated PostgreSQL 17.6 + 2-round dbt build + dbt docs generate
        profiles = tmp / "profiles"
        profiles.mkdir()
        (profiles / "profiles.yml").write_text(
            "dts:\n  target: offline\n  outputs:\n    offline:\n      type: postgres\n"
            "      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated\n"
            "      dbname: biadmin\n      schema: public\n      threads: 4\n",
            encoding="utf-8",
        )
        pg = f"erp-zip-pg-{os.getpid()}"

        def psql(statement: str) -> str:
            return subprocess.check_output(
                ["docker", "exec", "-i", pg, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", "biadmin"],
                input=statement,
                text=True,
            )

        def run_dbt(*dbt_args: str) -> None:
            run([
                "docker", "run", "--rm", "--network", f"container:{pg}", "--user", uid_gid,
                "-e", "HOME=/tmp", "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false",
                "-v", f"{proj}:/workspace",
                "-v", f"{profiles}:/profiles:ro",
                "-w", "/workspace",
                "--entrypoint", "dbt", args.dbt_image,
                *dbt_args, "--profiles-dir", "/profiles", "--no-use-colors",
            ])

        try:
            run([
                "docker", "run", "-d", "--name", pg, "--network", "none",
                "-e", "POSTGRES_HOST_AUTH_METHOD=trust",
                "-e", "POSTGRES_DB=biadmin",
                "--tmpfs", "/var/lib/postgresql/data:rw",
                args.pg_image,
            ], stdout=subprocess.DEVNULL)
            deadline = time.monotonic() + 60
            while subprocess.run(
                ["docker", "exec", pg, "psql", "-h", "127.0.0.1", "-U", "postgres", "-d", "biadmin", "-c", "SELECT 1"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            ).returncode != 0:
                if time.monotonic() >= deadline:
                    raise TimeoutError("Isolated PostgreSQL did not become ready")
                time.sleep(0.5)

            run_dbt("run", "--select", "path:models/ods")
            ods_names = {p.stem for p in (proj / "models/ods").glob("*.sql")}
            rounds = []
            last_results = None
            for round_no in (1, 2):
                run(["python3", str(FIXTURE_LOADER), "--docker-pg", pg, "--db", "biadmin"], stdout=subprocess.DEVNULL)
                run_dbt("build")
                last_results = json.loads((proj / "target/run_results.json").read_text(encoding="utf-8"))
                manifest = json.loads((proj / "target/manifest.json").read_text(encoding="utf-8"))
                models = [n for n in manifest["nodes"].values() if n["resource_type"] == "model"]
                hashes = {}
                for node in models:
                    if node["name"] in ods_names:
                        continue
                    relation = f'"{node["schema"]}"."{node["alias"]}"'
                    stmt = (
                        "SELECT json_build_object('rows', count(*), 'hash', "
                        "md5(coalesce(string_agg(clean::text, E'\\n' ORDER BY clean::text), ''))) "
                        "FROM (SELECT to_jsonb(t) - ARRAY(SELECT k FROM jsonb_object_keys(to_jsonb(t)) k "
                        "WHERE k LIKE '\\_dts\\_%' OR k IN ('id','imported_at','etl_time')) AS clean "
                        f"FROM {relation} t) canonical;"
                    )
                    hashes[node["name"]] = json.loads(psql(stmt).strip())
                rounds.append(hashes)
                counts = collections.Counter(r["status"] for r in last_results["results"])
                print(f"[3/6] Round {round_no} dbt build PASS: {dict(counts)}", flush=True)

            if rounds[0] != rounds[1]:
                raise AssertionError("Reload idempotency failed: Round 1 and Round 2 business data differ")
            print("[3/6] 2-round reload idempotency PASS (all 19 non-ODS models identical)", flush=True)

            run_dbt("docs", "generate")
            manifest = json.loads((proj / "target/manifest.json").read_text(encoding="utf-8"))
            catalog = json.loads((proj / "target/catalog.json").read_text(encoding="utf-8"))
            models = [n for n in manifest["nodes"].values() if n["resource_type"] == "model"]
            for n in models:
                if n["unique_id"] not in catalog["nodes"]:
                    raise AssertionError("Catalog relation missing: " + n["name"])
            print(f"[4/6] dbt docs generate PASS ({len(models)} models in manifest & catalog)", flush=True)
        finally:
            subprocess.run(["docker", "rm", "-f", pg], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

        # 5. Update package-contract.yml using PyYAML inside dts-dbt image
        update_contract_code = f"""
import json, pathlib, yaml
proj = pathlib.Path('/workspace')
manifest = json.loads((proj / 'target/manifest.json').read_text(encoding='utf-8'))
models = [n for n in manifest['nodes'].values() if n['resource_type'] == 'model']
technical = sum(bool(n.get('meta', {{}}).get('dts', {{}}).get('technicalOnly')) for n in models)
cp = proj / 'package-contract.yml'
c = yaml.safe_load(cp.read_text(encoding='utf-8'))
c['package']['name'] = 'erp-procurement-dbt-model-integrated'
c['package']['deliveryMode'] = 'SOURCE_AND_OFFLINE_ARTIFACTS'
c['package']['sourceCommit'] = {commit!r}
inv = c.setdefault('inventory', {{}})
inv.update(
    models=len(models),
    modelSpecs=len(models) - technical,
    technicalModels=technical,
    sources=len(manifest.get('sources', {{}})),
    modelColumns=sum(len(n.get('columns', {{}})) for n in models),
    dbtTests=sum(n['resource_type'] == 'test' for n in manifest['nodes'].values()),
)
c.setdefault('reverseModeling', {{}})['modelSpecs'] = len(models) - technical
reqs = c.setdefault('requiredEntries', [])
for entry in ['target/manifest.json', 'target/catalog.json', 'source-provenance.json']:
    if entry not in reqs:
        reqs.append(entry)
for entry in reqs:
    if not (proj / entry).exists():
        raise AssertionError('Required package entry missing: ' + entry)
cp.write_text(yaml.safe_dump(c, allow_unicode=True, sort_keys=False), encoding='utf-8')
"""
        run([
            "docker", "run", "--rm", "--network", "none", "--user", uid_gid, "-e", "HOME=/tmp",
            "-v", f"{proj}:/workspace",
            "--entrypoint", "python3", args.dbt_image, "-c", update_contract_code,
        ])

        # 6. Build deterministic ZIP package
        staging_zip = tmp / zip_name
        archived_entries = []
        with zipfile.ZipFile(staging_zip, "w", zipfile.ZIP_DEFLATED) as zf:
            for p in sorted(proj.rglob("*")):
                if not p.is_file():
                    continue
                rel = p.relative_to(proj)
                rel_posix = rel.as_posix()
                if rel.parts[0] in {"logs", "dbt_packages", "__pycache__"}:
                    continue
                if rel_posix in {"profiles.yml", ".env"}:
                    continue
                if rel.parts[0] == "target" and rel_posix not in {"target/manifest.json", "target/catalog.json"}:
                    continue
                zf.write(p, rel_posix)
                archived_entries.append(rel_posix)

        # Guard against forbidden entries
        forbidden = {"profiles.yml", ".env", "target/index.html", "target/run_results.json", "target/partial_parse.msgpack"}
        bad = [e for e in archived_entries if e in forbidden or e.startswith(("logs/", "dbt_packages/"))]
        if bad:
            raise AssertionError(f"Forbidden entries found in ZIP: {bad}")

        # 7. Publish to target path and run DTS ModelPackageOfflineCheck using clean relative filename
        shutil.copyfile(staging_zip, zip_out)
        proc = subprocess.run([
            "java", "-cp", cp,
            "com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck",
            "--format", "json", zip_name,
        ], cwd=str(args.output_dir), capture_output=True, text=True, timeout=240)
        report_text = proc.stdout
        if not report_text.strip():
            zip_out.unlink(missing_ok=True)
            raise SystemExit(f"ModelPackageOfflineCheck produced empty output (rc={proc.returncode}):\n{proc.stderr}")
        report = json.loads(report_text)
        report_out.write_text(report_text, encoding="utf-8")

        errors = int(report.get("errors", -1))
        warnings = int(report.get("warnings", -1))
        print(
            f"[5/6] ModelPackageOfflineCheck rc={proc.returncode} models={report.get('models')} "
            f"technicalNodes={report.get('technicalNodes')} errors={errors} warnings={warnings}",
            flush=True,
        )
        if proc.returncode != 0 or errors != 0 or (warnings != 0 and not args.allow_warnings):
            zip_out.unlink(missing_ok=True)
            for f in report.get("findings", [])[:20]:
                if f.get("severity") in {"ERROR", "WARNING"}:
                    print(f"  [{f['severity']}] {f['code']}: {f['message']}", file=sys.stderr)
            raise SystemExit(
                f"ModelPackageOfflineCheck failed (rc={proc.returncode}, errors={errors}, warnings={warnings}). "
                f"See {report_out}"
            )

        # 8. Write SHA256 checksum
        digest = sha256_file(zip_out)
        sha_out.write_text(f"{digest}  {zip_name}\n", encoding="utf-8")
        print(
            f"[6/6] Built & verified {zip_out} ({zip_out.stat().st_size} bytes, {len(archived_entries)} entries, sha256={digest})",
            flush=True,
        )


if __name__ == "__main__":
    main()
