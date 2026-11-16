"""Code-level tests for executor ceilings; no warehouse or Docker daemon required."""

import unittest
from unittest import mock

import test_dbt_task_factory as factory_tests


class DbtExecutionBudgetTest(unittest.TestCase):
    def setUp(self):
        self.factory = factory_tests.load_factory()
        self.runtime = factory_tests.DbtTaskFactoryTest.runtime_spec(self)
        self.clock = factory_tests.FakeClock()
        for patch in (mock.patch.object(self.factory.time, "monotonic", self.clock.monotonic),
                      mock.patch.object(factory_tests.FakeProcess, "clock", self.clock)):
            patch.start()
            self.addCleanup(patch.stop)

    def test_explicit_budget_is_validated_and_reaches_the_managed_wrapper(self):
        self.runtime["executionBudget"] = {"timeoutSeconds": 25, "threads": 2}
        command = self.factory._build_docker_command(self.runtime, "dts-dbt", "/opt/dbt", "/run/dts-dbt-runtime")
        self.assertEqual(command[-2:], ["25", "2"])

    def test_old_runtime_receives_bounded_defaults(self):
        runtime = self.factory._validate_runtime_spec(self.runtime)
        self.assertEqual(runtime["executionBudget"], {"timeoutSeconds": 3600, "threads": 4})

    def test_bad_limits_are_rejected_instead_of_becoming_defaults(self):
        for budget in (None, {}, {"timeoutSeconds": 0, "threads": 2},
                       {"timeoutSeconds": 86401, "threads": 2},
                       {"timeoutSeconds": True, "threads": 2},
                       {"timeoutSeconds": 20.5, "threads": 2},
                       {"timeoutSeconds": "20", "threads": 2},
                       {"timeoutSeconds": 20, "threads": 0},
                       {"timeoutSeconds": 20, "threads": 33},
                       {"timeoutSeconds": 20, "threads": True},
                       {"timeoutSeconds": 20, "threads": 2, "extra": 1}):
            with self.subTest(budget=budget), self.assertRaises(ValueError):
                self.factory._validate_runtime_spec({**self.runtime, "executionBudget": budget})

    def test_expired_budget_stops_managed_execution_and_records_timeout(self):
        self.runtime["executionBudget"] = {"timeoutSeconds": 2, "threads": 1}
        ti = mock.Mock()
        ti.xcom_pull.return_value = self.runtime
        timeout = self.factory.subprocess.TimeoutExpired("dbt", 2)
        process = factory_tests.FakeProcess([timeout, -15])
        with (
            mock.patch.object(self.factory, "_require_dbt_runtime_container", return_value="a" * 64),
            mock.patch.object(self.factory, "_platform_request", return_value={
                "profileLeaseId": self.runtime["profileLeaseId"], "expiresAt": "2099-01-01T00:00:00Z"}),
            mock.patch.object(self.factory, "_stop_dbt_execution") as stop,
            mock.patch.object(self.factory.subprocess, "Popen", return_value=process),
            self.assertRaises(self.factory.DbtBuildProcessError) as raised,
        ):
            self.factory._dbt_build_task(ti=ti)
        self.assertEqual(raised.exception.failure_code, "DBT_EXECUTION_TIMEOUT")
        self.assertEqual(raised.exception.returncode, 124)
        self.assertEqual(process.wait_timeouts[0], 2)
        stop.assert_called_once()
        self.assertEqual(process.terminate_calls, 1)
        receipt = ti.xcom_push.call_args.kwargs["value"]
        self.assertEqual(receipt["errorCode"], "DBT_EXECUTION_TIMEOUT")
        self.assertEqual(receipt["pipelineRunGroupId"], self.runtime["pipelineRunGroupId"])

    def test_renewal_time_uses_the_original_deadline(self):
        self.runtime["executionBudget"] = {"timeoutSeconds": 75, "threads": 1}
        ti = mock.Mock()
        ti.xcom_pull.return_value = self.runtime
        process = factory_tests.FakeProcess([self.factory.subprocess.TimeoutExpired("dbt", 60), 0])
        def response(path, **kwargs):
            if path.endswith("/renew"):
                self.clock.advance(10)
            return {"profileLeaseId": self.runtime["profileLeaseId"], "expiresAt": "2099-01-01T00:00:00Z"}
        with (
            mock.patch.object(self.factory, "_require_dbt_runtime_container", return_value="a" * 64),
            mock.patch.object(self.factory, "_platform_request", side_effect=response) as request,
            mock.patch.object(self.factory.subprocess, "Popen", return_value=process),
        ):
            self.factory._dbt_build_task(ti=ti)
        self.assertEqual(process.wait_timeouts, [60, 5])
        self.assertEqual(request.call_count, 2)
        ti.xcom_push.assert_not_called()

    def test_late_container_kill_is_reported_as_budget_exhaustion(self):
        self.runtime["executionBudget"] = {"timeoutSeconds": 2, "threads": 1}
        ti = mock.Mock()
        ti.xcom_pull.return_value = self.runtime
        process = factory_tests.FakeProcess([137], elapsed_results=[12])
        with (
            mock.patch.object(self.factory, "_require_dbt_runtime_container", return_value="a" * 64),
            mock.patch.object(self.factory, "_platform_request", return_value={
                "profileLeaseId": self.runtime["profileLeaseId"], "expiresAt": "2099-01-01T00:00:00Z"}),
            mock.patch.object(self.factory, "_stop_dbt_execution"),
            mock.patch.object(self.factory.subprocess, "Popen", return_value=process),
            self.assertRaises(self.factory.DbtBuildProcessError) as raised,
        ):
            self.factory._dbt_build_task(ti=ti)
        self.assertEqual(raised.exception.failure_code, "DBT_EXECUTION_TIMEOUT")
        self.assertEqual(raised.exception.returncode, 137)


if __name__ == "__main__":
    unittest.main()
