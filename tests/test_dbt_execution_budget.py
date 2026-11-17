import fcntl
import os
from pathlib import Path
import subprocess
import unittest

import test_dbt_runtime_startup as startup_tests


class DbtManagedExecutionBudgetTest(unittest.TestCase):
    def setUp(self):
        self.fixture = startup_tests.DbtRuntimeStartupTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)

    def run_budget(self, seconds="1", threads="2"):
        f = self.fixture
        return subprocess.run(
            ["sh", str(f.wrapper), "run-empty", f.lease, f.checksum, "dev", "model_a",
             str(f.profiles), f.group, seconds, threads],
            env=dict(os.environ, PATH=str(f.bin) + ":" + os.environ["PATH"], RUNTIME_TEST_ROOT=str(f.root)),
            capture_output=True, text=True, timeout=15,
        )

    def test_retired_build_and_unplanned_run_never_start_dbt(self):
        f = self.fixture
        base = [f.lease, f.checksum, "dev", "model_a", str(f.profiles), f.group]
        for action, args in [("build", base), ("run", base + ["10", "1"]),
                             ("run", base + ["10", "1", "", "", ""])]:
            with self.subTest(action=action, args=args):
                result = subprocess.run(["sh", str(f.wrapper), action, *args], capture_output=True, text=True)
                self.assertEqual(result.returncode, 64, result.stderr)
                self.assertFalse((f.root / "dbt-started").exists())

    def test_timeout_includes_waiting_for_the_execution_lock(self):
        state = self.fixture.root / "state"
        state.mkdir()
        with (state / "executor.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            result = self.run_budget()
        self.assertEqual(result.returncode, 124, result.stderr)
        self.assertIn("DBT_EXECUTION_TIMEOUT", result.stderr)
        self.assertNotIn("DBT_PROCESS_NO_ARTIFACTS", result.stderr)
        self.assertFalse((self.fixture.root / "dbt-started").exists())
        self.assertFalse((state / self.fixture.lease).exists())

    def test_timeout_stops_the_running_process_group(self):
        self.fixture.executable("dbt", """#!/bin/sh
printf '%s' "$$" > "$RUNTIME_TEST_ROOT/dbt-pid"
sleep 30
printf late > "$RUNTIME_TEST_ROOT/finished"
""")
        result = self.run_budget()
        self.assertEqual(result.returncode, 124, result.stderr)
        self.assertIn("DBT_EXECUTION_TIMEOUT", result.stderr)
        pid = int((self.fixture.root / "dbt-pid").read_text())
        self.assertFalse(Path(f"/proc/{pid}").exists())
        self.assertFalse((self.fixture.root / "finished").exists())

    def test_threads_are_explicit_and_override_the_profile_default(self):
        self.fixture.executable("dbt", """#!/bin/sh
printf '%s\\n' "$@" > "$RUNTIME_TEST_ROOT/dbt-args"
exit 0
""")
        result = self.run_budget("10", "2")
        self.assertEqual(result.returncode, 0, result.stderr)
        args = (self.fixture.root / "dbt-args").read_text().splitlines()
        self.assertEqual(args[args.index("--threads") + 1], "2")

    def test_invalid_budget_cannot_start_dbt(self):
        for seconds, threads in (("0", "2"), ("86401", "2"), ("1;id", "2"), ("", "2"),
                                 ("1", "0"), ("1", "33"), ("1", "2.5"), ("1", "")):
            with self.subTest(seconds=seconds, threads=threads):
                result = self.run_budget(seconds, threads)
                self.assertEqual(result.returncode, 64, result.stderr)
                self.assertIn("DBT_EXECUTION_BUDGET_INVALID", result.stderr)
                self.assertFalse((self.fixture.root / "dbt-started").exists())

    def test_early_sigkill_exit_is_not_misreported_as_a_timeout(self):
        self.fixture.executable("dbt", "#!/bin/sh\nexit 137\n")
        result = self.run_budget("10", "2")
        self.assertEqual(result.returncode, 137)
        self.assertNotIn("DBT_EXECUTION_TIMEOUT", result.stderr)


if __name__ == "__main__":
    unittest.main()
