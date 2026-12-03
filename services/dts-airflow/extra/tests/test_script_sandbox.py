"""Script-studio sandbox: strict conf, container isolation flags, timeout and cleanup."""
import base64
import importlib.util
from pathlib import Path
import unittest
from unittest import mock

MODULE_PATH = Path(__file__).resolve().parents[1] / "dts_runtime" / "script_sandbox.py"
spec = importlib.util.spec_from_file_location("script_sandbox", MODULE_PATH)
sandbox = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sandbox)

RUN_ID = "0f8fad5b-d9cb-469f-a165-70867728950e"


def conf(**overrides):
    value = {
        "runId": RUN_ID,
        "scriptType": "PYTHON",
        "scriptB64": base64.b64encode(b"print(1)").decode(),
        "timeoutSeconds": 60,
        "maxOutputBytes": 1024,
        "maxMemoryMb": 512,
        "maxProcesses": 64,
    }
    value.update(overrides)
    return value


class FakeContainer:
    def __init__(self, statuses, exit_code=0, stdout=b"", stderr=b""):
        self.statuses = list(statuses)
        self.status = "created"
        self.attrs = {"State": {"ExitCode": exit_code}}
        self.output = {True: stdout, False: stderr}
        self.killed = False
        self.removed = False

    def start(self):
        pass

    def reload(self):
        self.status = self.statuses.pop(0) if self.statuses else self.status

    def kill(self):
        self.killed = True

    def logs(self, stdout, stderr):
        return self.output[stdout]

    def remove(self, force):
        self.removed = force


class ScriptSandboxTest(unittest.TestCase):
    def test_conf_rejects_unknown_type_bad_run_id_invalid_base64_and_out_of_range_limits(self):
        self.assertEqual(sandbox.parse_conf(conf())["scriptType"], "PYTHON")
        for bad in (
            conf(scriptType="SQL"),
            conf(runId="../x"),
            conf(scriptB64="not base64!"),
            conf(scriptB64="A" * (sandbox.MAX_SCRIPT_B64 + 4)),
            conf(timeoutSeconds=sandbox.MAX_TIMEOUT_SECONDS + 1),
            conf(maxMemoryMb=True),
            conf(maxProcesses=0),
        ):
            with self.assertRaises(ValueError):
                sandbox.parse_conf(bad)

    def test_container_runs_without_network_privileges_or_writable_root(self):
        options = sandbox.container_options("dts-dbt:1.10.0", sandbox.parse_conf(conf(scriptType="SHELL")))
        self.assertEqual(options["network_mode"], "none")
        self.assertTrue(options["read_only"])
        self.assertEqual(options["cap_drop"], ["ALL"])
        self.assertEqual(options["security_opt"], ["no-new-privileges"])
        self.assertEqual(options["user"], "65534:65534")
        self.assertEqual((options["mem_limit"], options["pids_limit"]), ("512m", 64))
        self.assertEqual(options["command"][0], "bash")
        self.assertEqual(options["labels"], {sandbox.CONTAINER_LABEL: RUN_ID})

    def test_timeout_kills_and_always_removes_the_container(self):
        container = FakeContainer(["running"] * 10, stdout=b"partial")
        client = mock.Mock()
        client.containers.create.return_value = container
        ticks = iter([0, 0, 61])
        result = sandbox.run_script(sandbox.parse_conf(conf()), client, "img", clock=lambda: next(ticks), sleep=lambda _: None)
        self.assertEqual(result, {"exitCode": -1, "timedOut": True, "stdout": "partial", "stderr": ""})
        self.assertTrue(container.killed and container.removed)

    def test_exit_code_and_bounded_output_are_returned(self):
        container = FakeContainer(["exited"], exit_code=3, stdout=b"x" * 2000, stderr=b"boom")
        client = mock.Mock()
        client.containers.create.return_value = container
        result = sandbox.run_script(sandbox.parse_conf(conf()), client, "img", clock=lambda: 0, sleep=lambda _: None)
        self.assertEqual((result["exitCode"], result["timedOut"], result["stderr"]), (3, False, "boom"))
        self.assertTrue(result["stdout"].startswith("x" * 1024) and "已截断" in result["stdout"])
        self.assertTrue(container.removed)

    def test_container_is_removed_when_start_fails(self):
        container = FakeContainer([])
        container.start = mock.Mock(side_effect=RuntimeError("docker unavailable"))
        client = mock.Mock()
        client.containers.create.return_value = container
        with self.assertRaises(RuntimeError):
            sandbox.run_script(sandbox.parse_conf(conf()), client, "img")
        self.assertTrue(container.removed)


if __name__ == "__main__":
    unittest.main()
