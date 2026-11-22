"""The mounted dbt runtime must use the same corrected helper definitions as the packages."""
from pathlib import Path
import unittest
from jinja2 import Environment, StrictUndefined
from test_parsers import ROOT, execute, scalar, macros

REPO = ROOT.parents[4]
FOLDERS = [REPO / "services/dts-dbt/macros/dts_platform", REPO / "services/dts-dbt/dbt_model/macros"]

def runtime_module(folder):
    text = "\n".join((folder / (name + ".sql")).read_text()
                     for name in ["nullif_placeholder", "parse_numeric_safe", "ensure_date_helpers"])
    return Environment(undefined=StrictUndefined).from_string(text).module

class RuntimeMacroTest(unittest.TestCase):
    def test_mounted_runtime_scientific_notation_and_year_month(self):
        for folder in FOLDERS:
            with self.subTest(folder=str(folder)):
                module = runtime_module(folder)
                self.assertEqual(scalar(module.parse_numeric_safe("v"), "1.23E5"), 123000)
                execute(str(module.ensure_date_helpers()))
                self.assertEqual(scalar("public.dts_try_to_date(v)", "2026.9"), "2026-09-30")

    def test_shared_macro_copies_are_the_same_release(self):
        for name in ["nullif_placeholder", "parse_numeric_safe", "ensure_date_helpers"]:
            for folder in FOLDERS:
                with self.subTest(name=name, folder=str(folder)):
                    self.assertEqual((folder / (name + ".sql")).read_text(),
                                     (ROOT / "pjm/dbt/macros" / (name + ".sql")).read_text())

    def test_current_helper_can_be_checked_by_a_non_owner_without_replacing_it(self):
        execute(str(macros("pjm").ensure_date_helpers()))
        if not execute("SELECT row_to_json(t) FROM (SELECT rolname FROM pg_roles WHERE rolname='dts_parser_reader_qa') t;"):
            execute("CREATE ROLE dts_parser_reader_qa;")
        ddl = str(runtime_module(FOLDERS[0]).ensure_date_helpers())
        execute("BEGIN; SET LOCAL ROLE dts_parser_reader_qa;\n" + ddl + "\nCOMMIT;")

    def test_unchanged_helper_does_not_wait_on_a_lock_held_by_another_transaction(self):
        execute(str(macros("pjm").ensure_date_helpers()))
        import subprocess
        from test_parsers import PG
        locker = subprocess.Popen(
            ["docker", "exec", "-i", PG, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
             "-U", "postgres", "-d", "biadmin"],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            locker.stdin.write("BEGIN; SELECT json_build_object('locked', pg_try_advisory_xact_lock(hashtext('DTS_DATE_HELPER'),hashtext('public.dts_try_to_date(text)')));\n")
            locker.stdin.flush()
            self.assertIn('"locked" : true', locker.stdout.readline())
            execute("SET statement_timeout='500ms';\n" + str(macros("pjm").ensure_date_helpers()))
        finally:
            locker.stdin.write("ROLLBACK;\n\\q\n")
            locker.stdin.flush()
            locker.communicate(timeout=5)


if __name__ == "__main__":
    unittest.main()
