"""Run cleaning SQL in a dedicated PostgreSQL regression database."""
from pathlib import Path
import concurrent.futures
import json
import os
import subprocess
import unittest
from jinja2 import Environment, StrictUndefined

ROOT = Path(__file__).resolve().parents[2] / "datagovernance/03-modeling"
PG = os.environ.get("DTS_MODEL_TEST_PG", "dts-model-fixes-test-20261113")
DOMAINS = ("pjm", "finance", "eqp", "patent", "research-contract")

def execute(query):
    result = subprocess.run(
        ["docker", "exec", "-i", PG, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", "biadmin"],
        input="SET statement_timeout='20s';\n" + query, text=True,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        raise AssertionError(result.stderr)
    return [json.loads(line) for line in result.stdout.splitlines() if line.strip()]

def literal(value):
    return "NULL" if value is None else "'" + str(value).replace("'", "''") + "'"

def macros(domain):
    folder = ROOT / domain / "dbt/macros"
    names = ["nullif_placeholder", "parse_numeric_safe", "fin_parse_numeric_safe", "ensure_date_helpers", "eqp_parse_date"]
    content = "\n".join((folder / (name + ".sql")).read_text()
                        for name in names if (folder / (name + ".sql")).exists())
    return Environment(undefined=StrictUndefined, keep_trailing_newline=True).from_string(content).module

def scalar(expression, value):
    return execute("SELECT json_build_object('value', " + expression
                   + ") FROM (VALUES (" + literal(value) + "::text)) input(v);")[0]["value"]

class NumericParserTest(unittest.TestCase):
    def test_plain_scientific_counts_and_invalid_notes(self):
        samples = [(None, None), ("-", None), ("1,234.56", 1234.56), ("-12.5", -12.5),
                   ("1.23E5", 123000), ("1.23E+05", 123000), ("1.23E-3", .00123),
                   ("100万元(税率13%)", None), ("2026年第12周", None), ("1,23", None),
                   ("72.4%", 72.4), ("28天", 28), ("12个", 12), ("０１２３．４", 123.4)]
        for domain in ("pjm", "finance", "eqp"):
            parse = macros(domain).parse_numeric_safe
            for value, expected in samples:
                with self.subTest(domain=domain, value=value):
                    self.assertEqual(scalar(parse("v"), value), expected)

    def test_currency_unit_conversion_and_accounting_negatives(self):
        samples = [("5000元", "万元", .5), ("1.2亿", "万元", 12000),
                   ("2万元", "元", 20000), ("¥100", "元", 100),
                   ("(1,234.56)", "元", -1234.56), ("（￥1,000）", "元", -1000),
                   ("100万元(税率13%)", "万元", None)]
        for domain in ("pjm", "finance", "eqp", "research-contract"):
            module = macros(domain)
            parse = getattr(module, "fin_parse_numeric_safe", None) or module.parse_numeric_safe
            for value, unit, expected in samples:
                with self.subTest(domain=domain, value=value, unit=unit):
                    self.assertEqual(scalar(parse("v", unit), value), expected)

class DateParserTest(unittest.TestCase):
    def test_year_month_excel_and_invalid_dates(self):
        samples = [("2026", None), ("2026.9", "2026-09-30"), ("2026-09", "2026-09-30"),
                   ("2026年9月", "2026-09-30"), ("2026.13", None),
                   ("2024-02", "2024-02-29"), ("2026-02-31", None),
                   ("2026-11-13 08:01:02", "2026-11-13"), ("20261113", "2026-11-13"),
                   ("46000", "2025-12-09"), ("46000.5", "2025-12-09"), ("-", None)]
        for domain in ("pjm", "finance", "eqp", "patent"):
            execute(str(macros(domain).ensure_date_helpers()))
            for value, expected in samples:
                with self.subTest(domain=domain, value=value):
                    self.assertEqual(scalar("public.dts_try_to_date(v)", value), expected)
            if domain == "eqp":
                self.assertEqual(scalar(macros(domain).eqp_parse_date("v"), "2026.9"), "2026-09-30")

    def test_current_helper_bootstrap_is_idempotent_under_parallel_runs(self):
        ddl = str(macros("pjm").ensure_date_helpers())
        execute(ddl)
        query = "SELECT json_build_object('xmin', xmin::text) FROM pg_proc WHERE oid='public.dts_try_to_date(text)'::regprocedure;"
        before = execute(query)[0]
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(execute, [ddl] * 8))
        self.assertEqual(before, execute(query)[0],
                         "unchanged helper must not rewrite pg_proc on every model run")

class PlaceholderTest(unittest.TestCase):
    def test_wrapped_and_full_width_whitespace(self):
        for domain in DOMAINS:
            parse = macros(domain).nullif_placeholder
            for value, expected in [("\u3000高\r\n\t", "高"), ("\tN/A\u3000", None), ("1\n2", "1 2")]:
                with self.subTest(domain=domain, value=value):
                    self.assertEqual(scalar(parse("v"), value), expected)

if __name__ == "__main__":
    unittest.main()
