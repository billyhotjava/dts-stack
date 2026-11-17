"""Verify database connection options passed by the real managed shell entrypoint."""

import os
import subprocess
import unittest

import test_dbt_runtime_startup as startup_tests


class DbtDatabaseBudgetTest(unittest.TestCase):
    def setUp(self):
        self.fixture = startup_tests.DbtRuntimeStartupTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.fixture.executable("dbt", """#!/bin/sh
printf '%s' "$PGOPTIONS" > "$RUNTIME_TEST_ROOT/pg-options"
exit 0
""")

    def test_managed_connections_receive_statement_and_lock_timeouts(self):
        f = self.fixture
        result = subprocess.run(
            ["sh", str(f.wrapper), "run-empty", f.lease, f.checksum, "dev", "model_a",
             str(f.profiles), f.group, "15", "2"],
            env=dict(os.environ, PATH=str(f.bin) + ":" + os.environ["PATH"],
                     RUNTIME_TEST_ROOT=str(f.root), PGOPTIONS="-c statement_timeout=0"),
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((f.root / "pg-options").read_text(),
                         "-c statement_timeout=15000 -c lock_timeout=15000")
        self.assertNotIn("password", result.stdout + result.stderr)

    def test_maximum_budget_stays_within_postgres_integer_milliseconds(self):
        f = self.fixture
        result = subprocess.run(
            ["sh", str(f.wrapper), "run-empty", f.lease, f.checksum, "dev", "model_a",
             str(f.profiles), f.group, "86400", "1"],
            env=dict(os.environ, PATH=str(f.bin) + ":" + os.environ["PATH"], RUNTIME_TEST_ROOT=str(f.root)),
            capture_output=True, text=True, timeout=10,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((f.root / "pg-options").read_text(),
                         "-c statement_timeout=86400000 -c lock_timeout=86400000")


if __name__ == "__main__":
    unittest.main()
