"""Run against unpacked, DTS-patched Addax distributions and a disposable PostgreSQL 17.6."""
import argparse
import json
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path


def run(*args):
    return subprocess.check_output(args, text=True).strip()


def launch(engine, directory, scenario, content):
    job = directory / "job.json"
    settings = {"speed": {"channel": 1}, "errorLimit": {"record": 0, "percentage": 0}}
    job.write_text(json.dumps({"job": {"setting": settings, "content": [content]}}))
    log = directory / f"{engine.name}-{scenario}.log"
    launcher = str(engine / "bin/addax.sh")
    runner = os.environ.get("ADDAX_RUNNER_JAR")
    command = ["java", "-jar", runner] if runner else ["bash", launcher]
    with log.open("w") as output:
        result = subprocess.run([*command, str(job)], timeout=90,
                                env={**os.environ, "ADDAX_BIN": launcher, "TZ": "Asia/Shanghai"},
                                stdout=output, stderr=subprocess.STDOUT)
    return result.returncode, log


def exercise(engine, directory, sql, port, check_bits):
    fixture = directory / "input.csv"
    columns = ["label", "business_date", "amount", "_dts_row_number"]
    reader = {
        "path": [str(fixture)], "column": [{"type": "string", "index": index} for index in range(3)],
        "skipHeader": True, "nullFormat": "", "sourceColumnCount": 3, "includeSourceRowNumber": True,
        "sourceRowNumberKind": "CSV_RECORD", "sourceRowNumberContractVersion": 1,
        "sourceLimits": {"maxRecords": 100, "maxColumns": 8, "maxCells": 800, "maxCellChars": 128,
                         "maxTextChars": 4096, "maxBytes": 16384},
    }
    connection = {"jdbcUrl": f"jdbc:postgresql://127.0.0.1:{port}/postgres", "table": ["dts_stage"]}
    writer = {"username": "postgres", "password": "fixture", "column": columns, "strictFileTypes": True,
              "connection": [connection]}
    content = {"reader": {"name": "dtscsvreader", "parameter": reader},
               "writer": {"name": "postgresqlwriter", "parameter": writer}}
    good = 'label,business_date,amount\n"A,一",2025-12-31,2.50\nB,,0.00\n'
    for scenario, data in [("initial", good), ("historical-replay", good),
                           ("reject", "label,business_date,amount\nBAD,2025-02-30,1.00\n")]:
        sql("truncate dts_stage")
        fixture.write_text(data, encoding="utf-8")
        exit_code, log = launch(engine, directory, scenario, content)
        rows = sql("select label,business_date,amount,_dts_row_number from dts_stage order by _dts_row_number")
        expected_rows = "" if scenario == "reject" else "A,一|2025-12-31|2.50|2\nB||0.00|3"
        if (exit_code == 0) != (scenario != "reject") or rows != expected_rows:
            raise AssertionError(f"{scenario}: rc={exit_code}, rows={rows!r}; see {log}")
        if scenario != "reject":
            report = log.read_text()
            if not re.search(r"Number of rec\s*:\s*2\b", report) or not re.search(r"Failed record\s*:\s*0\b", report):
                raise AssertionError(f"Engine counters differ from the two committed rows; see {log}")
        print(f"PASS {engine.name}: {scenario}", flush=True)
    if check_bits:
        sql("truncate bits_target")
        binding = {"username": "postgres", "password": "fixture", "column": ["flag", "bits", "payload"]}
        job = {role: {"name": f"postgresql{role}", "parameter": {
            **binding, "connection": [{**connection, "table": [table]}]}}
            for role, table in (("reader", "bits_source"), ("writer", "bits_target"))}
        exit_code, log = launch(engine, directory, "jdbc-types", job)
        if exit_code or sql("select flag,bits,payload->>'key' from bits_target") != "t|001|ok":
            raise AssertionError(f"PostgreSQL boolean, bit(3) or JSONB mismatch; see {log}")
        print(f"PASS {engine.name}: PostgreSQL boolean, bit(3), JSONB", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engines", nargs="+", type=Path)
    parser.add_argument("--check-bits", action="store_true", help="also verify 6.3.0 JDBC bindings")
    args = parser.parse_args()
    directory = Path(tempfile.mkdtemp(prefix="dts-addax-pg-"))
    print(f"Logs: {directory}", flush=True)
    container = run("docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
                    "-p", "127.0.0.1::5432", "-e", "POSTGRES_PASSWORD=fixture", "postgres:17.6")
    try:
        port = run("docker", "port", container, "5432/tcp").split(":")[-1]
        for attempt in range(60):
            if subprocess.run(["docker", "exec", container, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                              stdout=subprocess.DEVNULL).returncode == 0:
                break
            time.sleep(0.5)

        def sql(statement):
            return run("docker", "exec", container, "psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres",
                       "-c", statement)

        sql("create table dts_stage (label text, business_date date, amount numeric(8,2), _dts_row_number bigint)")
        if args.check_bits:
            sql("create table bits_source(flag boolean, bits bit(3), payload jsonb); "
                "create table bits_target(like bits_source); "
                """insert into bits_source values (true,B'001','{"key":"ok"}')""")
        for engine in args.engines:
            exercise(engine.resolve(), directory, sql, port, args.check_bits)
    finally:
        run("docker", "stop", container)


if __name__ == "__main__":
    main()
