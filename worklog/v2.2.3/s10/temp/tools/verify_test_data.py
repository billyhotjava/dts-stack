"""Exercise the staged dbt ZIP, Excel/CSV data and report in an isolated PostgreSQL container."""
from __future__ import annotations

import csv
import hashlib
import importlib.util
import json
import re
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = next(p for p in Path(__file__).resolve().parents if (p / "imgversion.conf").is_file())
KIT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "worklog/v2.2.3/s10/_tools/datagovernance"
sys.path.insert(0, str(TOOLS))
from asset_paths import ASSETS
spec = importlib.util.spec_from_file_location("delivery_content_reader", TOOLS / "validators/check_content.py")
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)
import build_test_data


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    archive = KIT / "research-contract-dbt-model-20261109-standalone.zip"
    expected_hash = archive.with_name(archive.name + ".sha256").read_text().split()[0]
    assert sha(archive) == expected_hash
    reference = ASSETS / "06-delivery/packages/research-contract" / archive.name
    assert sha(archive) == sha(reference), "The staged model ZIP must retain its formal build identity"
    inputs = sorted((KIT / "test-data/input").glob("*.csv"))
    for path in inputs:
        with path.open(encoding="utf-8-sig", newline="") as stream:
            rows = list(csv.reader(stream))
        excel = reader.xlsx_rows(path.with_suffix(".xlsx"))
        assert rows[0] == build_test_data.FIELDS and excel[0] == build_test_data.HEADERS
        assert rows[1:] == excel[1:], "Excel/CSV mismatch: " + path.name
        assert all(len(row) == 10 for row in rows)
    images = {}
    declared = (ROOT / "imgversion.conf").read_text()
    for key in ["IMAGE_DBT", "IMAGE_POSTGRES"]:
        tag = re.search(r"^" + key + r"=(.+)$", declared, re.M).group(1).strip()
        info = json.loads(subprocess.check_output(["docker", "image", "inspect", tag], text=True))[0]
        assert info["Architecture"] == "arm64" and info["Os"] == "linux"
        images[key] = {"tag": tag, "id": info["Id"]}
    evidence = {"status": "PASS", "packageSha256": expected_hash, "modelPackageUnchanged": True,
                "images": images, "excelCsvPairs": len(inputs), "phases": {}, "sqlExecutions": {},
                "dataHashes": {p.relative_to(KIT).as_posix(): sha(p) for p in sorted((KIT / "test-data").rglob("*")) if p.is_file()},
                "deployment": "NOT_EXECUTED", "liveDatabase": "NOT_ACCESSED"}
    output = KIT / "verification"
    output.mkdir(exist_ok=True)
    pg = "s10-contract-demo-" + str(time.time_ns())
    with tempfile.TemporaryDirectory(prefix="research-contract-demo-", dir=ROOT / "builds/offline") as tmp:
        work = Path(tmp)
        project, profiles = work / "project", work / "profiles"
        project.mkdir()
        profiles.mkdir()
        with zipfile.ZipFile(archive) as z:
            assert z.testzip() is None
            z.extractall(project)
        (profiles / "profiles.yml").write_text("dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_demo_qa\n      dbname: biadmin\n      schema: public\n      threads: 2\n")

        def dbt(phase):
            with (output / (phase + "-dbt.log")).open("w") as stream:
                subprocess.run(["docker", "run", "--rm", "--network", "container:" + pg, "--security-opt", "seccomp=unconfined",
                                "-e", "DBT_SEND_ANONYMOUS_USAGE_STATS=false", "-v", str(project) + ":/workspace", "-v", str(profiles) + ":/profiles:ro",
                                "-w", "/workspace", "--entrypoint", "dbt", images["IMAGE_DBT"]["id"], "build", "--no-partial-parse", "--profiles-dir", "/profiles", "--no-use-colors"],
                               stdout=stream, stderr=subprocess.STDOUT, check=True)
            results = json.loads((project / "target/run_results.json").read_text())["results"]
            assert all(r["status"] in {"success", "pass"} for r in results), results

        def qa(program):
            preamble = "import sys,json,csv,datetime\nfrom pathlib import Path\nimport psycopg2\nfrom psycopg2 import sql\n"
            preamble += "sys.path[:0]=" + repr([str(KIT / "tools"), str(TOOLS / "validators/finance")]) + "\n"
            preamble += "from assert_report import verify\nkit=Path(" + repr(str(KIT)) + ")\nwork=Path(" + repr(str(work)) + ")\n"
            preamble += "conn=psycopg2.connect(host='127.0.0.1',user='postgres',password='isolated_demo_qa',dbname='biadmin')\nconn.autocommit=True\n"
            subprocess.run(["docker", "run", "--rm", "-i", "--network", "container:" + pg, "--security-opt", "seccomp=unconfined",
                            "-v", str(ROOT) + ":" + str(ROOT) + ":ro", "-v", str(work) + ":" + str(work), "--entrypoint", "python",
                            images["IMAGE_DBT"]["id"], "-B", "-"], input=preamble + program + "\nconn.close()\n", text=True, check=True)

        try:
            subprocess.run(["docker", "run", "--detach", "--name", pg, "--network", "none", "--security-opt", "seccomp=unconfined",
                            "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_DB=biadmin", "-e", "POSTGRES_PASSWORD=isolated_demo_qa",
                            images["IMAGE_POSTGRES"]["id"]], check=True, stdout=subprocess.DEVNULL)
            for _ in range(30):
                if subprocess.run(["docker", "exec", pg, "pg_isready", "-U", "postgres"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
                    break
                time.sleep(1)
            else:
                raise RuntimeError("Isolated demo PostgreSQL did not start")
            phases = [("empty", None), ("baseline", "01_基础数据.csv"), ("correction", "02_重复导入更正.csv"), ("incremental", "03_新增合同.csv")]
            for index, (phase, filename) in enumerate(phases):
                if filename:
                    qa("""
path=kit/'test-data/input'/FILENAME
with path.open(encoding='utf-8-sig',newline='') as f:
 reader=csv.DictReader(f);fields=reader.fieldnames;rows=list(reader)
names=fields+['_dts_import_time','_dts_source_file','_dts_batch_id']
with conn.cursor() as cur:
 cur.executemany(sql.SQL('insert into public.ods_finance_research_contract ({}) values ({})').format(sql.SQL(',').join(map(sql.Identifier,names)),sql.SQL(',').join(sql.Placeholder() for _ in names)),[[r[k] or None for k in fields]+[datetime.datetime(2026,11,9,10,MINUTE),path.with_suffix('.xlsx').name,PHASE] for r in rows])
 cur.execute("select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_finance_research_contract t")
 (work/'ods-fingerprint').write_text(cur.fetchone()[0])
""".replace("FILENAME", repr(filename)).replace("MINUTE", str(index)).replace("PHASE", repr(phase)))
                dbt(phase)
                qa("result=verify(conn,kit," + repr(phase) + ")\n(work/'phase-check.json').write_text(json.dumps(result,ensure_ascii=False,indent=2))")
                if filename:
                    qa("with conn.cursor() as cur:\n cur.execute(\"select md5(string_agg(row_to_json(t)::text,',' order by id)) from public.ods_finance_research_contract t\")\n assert cur.fetchone()[0]==(work/'ods-fingerprint').read_text(),'dbt changed raw ODS rows'")
                evidence["phases"][phase] = json.loads((work / "phase-check.json").read_text())
                with (output / (phase + "-screen-sql.log")).open("w") as stream:
                    subprocess.run([sys.executable, "-B", str(TOOLS / "validators/finance/run_screen_sql.py"), pg, "biadmin",
                                    str(output / (phase + "-screen-sql.json")), str(KIT / "s10-fin-research-contract.json")],
                                   stdout=stream, check=True)
                last = (output / (phase + "-screen-sql.log")).read_text().splitlines()[-1]
                evidence["sqlExecutions"][phase] = last
                print(json.dumps({"phase": phase, "checks": evidence["phases"][phase], "sql": last}, ensure_ascii=False), flush=True)
        finally:
            subprocess.run(["docker", "rm", "--force", pg], check=True, stdout=subprocess.DEVNULL)
    assert sha(archive) == expected_hash
    evidence["assertions"] = sum(v["assertions"] for v in evidence["phases"].values())
    (output / "test-data-check.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + "\n")


if __name__ == "__main__":
    main()
