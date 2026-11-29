"""Stop proofs must refer to actual containers, never merely an Airflow state."""
import importlib.util
import json
import logging
from pathlib import Path
import sys
import tempfile
from types import ModuleType, SimpleNamespace
import unittest
from unittest import mock

MODULE_PATH = Path(__file__).resolve().parents[1] / "dts_runtime" / "ingestion_operator.py"


class FakeDockerOperator:
    auto_remove = "never"

    def __init__(self, task_id="writer", image="dts-addax:6.3.0", **kwargs):
        self.task_id = task_id
        self.image = image
        self.force_pull = True
        self.container = None
        self.cli = mock.Mock()
        self.log = logging.getLogger("ingestion-test")
        self.base_calls = 0

    def _run_image(self):
        self.base_calls += 1
        self.container = {"Id": "a" * 64}
        return "finished"

    def on_kill(self):
        if self.container:
            self.cli.stop(self.container["Id"])


class FakeNotFound(Exception):
    pass


class RuntimeStopProtocolTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        docker_operator = ModuleType("airflow.providers.docker.operators.docker")
        docker_operator.DockerOperator = FakeDockerOperator
        errors = ModuleType("docker.errors")
        errors.NotFound = FakeNotFound
        errors.APIError = type("APIError", (Exception,), {})
        cls.dependencies = mock.patch.dict(sys.modules, {
            "airflow.providers.docker.operators.docker": docker_operator,
            "docker.errors": errors,
        })
        cls.dependencies.start()
        spec = importlib.util.spec_from_file_location("ingestion_operator", MODULE_PATH)
        cls.module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.module)

    @classmethod
    def tearDownClass(cls):
        cls.dependencies.stop()

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.manifest = {
            "schemaVersion": 1, "dagId": "dag1", "runId": "run1",
            "nonce": "c" * 32, "writerTaskIds": ["writer"], "requiresCommitRecovery": False,
            "runtimeImageContractVersion": 1, "runtimeImageRef": "dts-addax:6.3.0",
        }
        self.control_dir = self.module.control_directory(self.root / "ingest.py", "dag1", "run1")
        self.control_dir.mkdir(parents=True)
        (self.control_dir / "manifest.json").write_text(json.dumps(self.manifest))
        self.context = {
            "dag": SimpleNamespace(dag_id="dag1", fileloc=str(self.root / "ingest.py")),
            "run_id": "run1", "ti": SimpleNamespace(map_index=-1, try_number=1),
            "dag_run": SimpleNamespace(conf={"dts_stop_protocol": 1}),
        }
        self.operator = self.module.DtsIngestionDockerOperator(task_id="writer")
        self.image_id = "sha256:" + "b" * 64
        self.image_metadata = {"Id": self.image_id, "Config": {"Labels": {
            "org.opencontainers.image.revision": "d" * 40,
            self.module.IMAGE_CONTRACT_LABEL: "1",
        }}}
        self.operator.cli.inspect_image.return_value = self.image_metadata
        self.operator.cli.inspect_container.return_value = {"Image": self.image_id,
                                                           "State": {"Running": False, "Restarting": False}}

    def starts(self):
        return list(self.control_dir.glob("start-*.json"))

    def stops(self):
        return list(self.control_dir.glob("stop-*.json"))

    def test_success_records_start_before_launch_and_stop_after_container_exit(self):
        def launch():
            self.assertEqual(len(self.starts()), 1)
            self.assertEqual(self.stops(), [])
            self.operator.container = {"Id": "a" * 64}
            return "finished"
        with mock.patch.object(FakeDockerOperator, "_run_image", side_effect=launch):
            self.assertEqual(self.operator.execute(self.context), "finished")
        start = json.loads(self.starts()[0].read_text())
        stop = json.loads(self.stops()[0].read_text())
        self.assertEqual(start["attemptId"], stop["attemptId"])
        self.assertEqual(stop["containerId"], "a" * 64)
        self.assertEqual(stop["nonce"], self.manifest["nonce"])
        self.assertEqual(start["imageId"], self.image_id)
        self.assertEqual(stop["sourceRevision"], "d" * 40)
        self.assertEqual(self.operator.image, self.image_id)
        self.assertFalse(self.operator.force_pull)

    def test_cancel_marker_prevents_new_container_and_records_not_started(self):
        (self.control_dir / "cancel.json").write_text(json.dumps(self.manifest))
        with self.assertRaisesRegex(RuntimeError, "CANCEL_REQUESTED"):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)
        self.assertEqual(json.loads(self.stops()[0].read_text())["reason"], "not_started")
        self.operator.cli.inspect_container.assert_not_called()

    def test_missing_manifest_fails_before_container_creation(self):
        (self.control_dir / "manifest.json").unlink()
        with self.assertRaises(FileNotFoundError):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)
        self.assertEqual(self.starts(), [])

    def test_wrong_run_or_untracked_writer_rejected_before_launch(self):
        for key, value in [("runId", "other"), ("writerTaskIds", ["other"])]:
            manifest = dict(self.manifest, **{key: value})
            (self.control_dir / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_IDENTITY"):
                self.operator.execute(self.context)
            self.assertEqual(self.operator.base_calls, 0)

    def test_live_or_restarting_container_never_gets_stop_proof(self):
        for state in [{"Running": True, "Restarting": False}, {"Running": False, "Restarting": True}, {}]:
            with self.subTest(state=state):
                self.operator.cli.inspect_container.return_value = {"Image": self.image_id, "State": state}
                self.operator.execute(self.context)
                self.assertEqual(self.stops(), [])

    def test_kill_waits_for_docker_stop_then_confirms_exact_container(self):
        self.operator.cli.inspect_container.return_value = {"Image": self.image_id, "State": {"Running": True, "Restarting": False}}
        self.operator.execute(self.context)
        self.assertEqual(self.stops(), [])
        self.operator.cli.inspect_container.return_value = {"Image": self.image_id, "State": {"Running": False, "Restarting": False}}
        self.operator.on_kill()
        self.operator.cli.stop.assert_called_once_with("a" * 64)
        self.assertEqual(len(self.stops()), 1)

    def test_timeout_reaches_airflow_kill_before_container_removal(self):
        class TaskTimeout(BaseException):
            pass

        container_id = "a" * 64
        state = {"Running": True, "Restarting": False}
        self.operator.auto_remove = "success"
        self.operator.cli.inspect_container.return_value = {"Image": self.image_id, "State": state}

        def remove(container, force=False):
            self.assertEqual(container, container_id)
            if state["Running"]:
                raise self.module.APIError("409: container is running")
            self.assertEqual(len(self.stops()), 1)

        def launch():
            self.operator.container = {"Id": container_id}
            try:
                raise TaskTimeout("execution timed out")
            finally:
                if self.operator.auto_remove == "success":
                    self.operator.cli.remove_container(container_id)

        self.operator.cli.remove_container.side_effect = remove
        self.operator.cli.stop.side_effect = lambda _: state.update(Running=False)
        with mock.patch.object(FakeDockerOperator, "_run_image", side_effect=launch):
            with self.assertRaisesRegex(TaskTimeout, "execution timed out"):
                try:
                    self.operator.execute(self.context)
                except TaskTimeout:
                    self.operator.on_kill()
                    raise

        self.operator.cli.stop.assert_called_once_with(container_id)
        self.operator.cli.remove_container.assert_called_once()
        self.assertEqual(json.loads(self.stops()[0].read_text())["containerId"], container_id)

    def test_known_removed_container_is_stopped_but_unknown_creation_is_not(self):
        self.operator.cli.inspect_container.side_effect = FakeNotFound()
        self.operator.execute(self.context)
        self.assertEqual(len(self.stops()), 1)
        for path in self.starts() + self.stops():
            path.unlink()
        with mock.patch.object(FakeDockerOperator, "_run_image", side_effect=RuntimeError("create response lost")):
            self.operator.container = None
            with self.assertRaisesRegex(RuntimeError, "create response lost"):
                self.operator.execute(self.context)
        self.assertEqual(len(self.starts()), 1)
        self.assertEqual(self.stops(), [])

    def test_stop_receipt_failure_does_not_relabel_successful_write(self):
        with mock.patch.object(self.module.RunControl, "write_stop", side_effect=OSError("full")):
            self.assertEqual(self.operator.execute(self.context), "finished")
        self.assertEqual(self.stops(), [])

    def test_remove_failure_keeps_success_and_the_stop_receipt(self):
        self.operator.auto_remove = "success"
        self.operator.cli.remove_container.side_effect = self.module.APIError("unavailable")

        with self.assertLogs("ingestion-test", level="WARNING"):
            self.assertEqual(self.operator.execute(self.context), "finished")

        self.assertEqual(len(self.stops()), 1)

    def test_failed_docker_stop_does_not_create_stop_receipt(self):
        self.operator.cli.inspect_container.return_value = {"Image": self.image_id, "State": {"Running": True, "Restarting": False}}
        self.operator.execute(self.context)
        self.operator.cli.stop.side_effect = self.module.APIError("unavailable")
        with self.assertLogs("ingestion-test", level="WARNING"):
            self.operator.on_kill()
        self.assertEqual(self.stops(), [])

    def test_attempts_are_unique_and_stop_is_idempotent(self):
        self.operator.execute(self.context)
        self.operator.on_kill()
        self.assertEqual(len(self.starts()), 1)
        self.assertEqual(len(self.stops()), 1)
        self.operator.execute(self.context)
        self.assertEqual(len(self.starts()), 2)
        self.assertEqual(len(self.stops()), 2)

    def test_symlink_and_oversized_manifest_are_rejected(self):
        path = self.control_dir / "manifest.json"
        path.unlink()
        outside = self.root / "outside"
        outside.write_text(json.dumps(self.manifest))
        path.symlink_to(outside)
        with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_PATH"):
            self.operator.execute(self.context)
        path.unlink()
        path.write_text(" " * 65537)
        with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_SIZE"):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)

    def test_dag_directory_symlink_is_rejected(self):
        actual = self.root / "actual"
        actual.mkdir()
        alias = self.root / "alias"
        alias.symlink_to(actual, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_PATH"):
            self.module.control_directory(alias / "dag.py", "dag1", "run1")

    def test_unenrolled_scheduled_run_is_rejected_before_starting_a_writer(self):
        (self.control_dir / "manifest.json").unlink()
        self.context["dag_run"].conf = {}
        with self.assertRaisesRegex(ValueError, "INGESTION_RUNTIME_CONTROL_REQUIRED"):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)
        self.assertEqual(self.starts(), [])
        self.assertEqual(self.stops(), [])

    def test_cancel_arriving_after_registration_still_prevents_launch(self):
        original = self.module.RunControl.start
        def register_then_cancel(control, *args):
            attempt = original(control, *args)
            (self.control_dir / "cancel.json").write_text(json.dumps(self.manifest))
            return attempt
        with mock.patch.object(self.module.RunControl, "start", register_then_cancel):
            with self.assertRaisesRegex(RuntimeError, "CANCEL_REQUESTED"):
                self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)
        self.assertEqual(len(self.stops()), 1)

    def test_receipt_failure_preserves_the_original_data_failure(self):
        def fail():
            self.operator.container = {"Id": "a" * 64}
            raise RuntimeError("Addax exit 7")
        with mock.patch.object(FakeDockerOperator, "_run_image", side_effect=fail), mock.patch.object(
                self.module.RunControl, "write_stop", side_effect=OSError("full")):
            with self.assertRaisesRegex(RuntimeError, "Addax exit 7"):
                self.operator.execute(self.context)
        self.assertEqual(self.stops(), [])

    def test_malformed_protocol_header_never_starts_a_writer(self):
        for key, value in [("nonce", "z" * 32), ("writerTaskIds", "writer"),
                           ("requiresCommitRecovery", "false")]:
            with self.subTest(key=key):
                (self.control_dir / "manifest.json").write_text(json.dumps(dict(self.manifest, **{key: value})))
                with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_IDENTITY"):
                    self.operator.execute(self.context)
                self.assertEqual(self.operator.base_calls, 0)

    def test_cancel_identity_mismatch_never_launches(self):
        (self.control_dir / "cancel.json").write_text(json.dumps(dict(self.manifest, nonce="d" * 32)))
        with self.assertRaisesRegex(ValueError, "RUNTIME_CONTROL_IDENTITY"):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 0)
        self.assertEqual(self.stops(), [])

    def test_retagging_does_not_change_the_image_used_by_another_attempt(self):
        self.operator.execute(self.context)
        self.operator.cli.inspect_image.reset_mock()
        changed = {"Id": "sha256:" + "e" * 64, "Config": {"Labels": {
            self.module.IMAGE_CONTRACT_LABEL: "1", "org.opencontainers.image.revision": "f" * 40}}}
        self.operator.cli.inspect_image.side_effect = lambda ref: self.image_metadata if ref == self.image_id else changed
        self.operator.execute(self.context)
        self.operator.cli.inspect_image.assert_called_once_with(self.image_id)
        self.assertEqual(self.operator.image, self.image_id)
        self.assertEqual({json.loads(p.read_text())["imageId"] for p in self.starts()}, {self.image_id})

    def test_old_or_unattributed_images_are_rejected_before_launch(self):
        for labels in [{}, {self.module.IMAGE_CONTRACT_LABEL: "1"},
                       {self.module.IMAGE_CONTRACT_LABEL: "0", "org.opencontainers.image.revision": "d" * 40}]:
            with self.subTest(labels=labels):
                self.operator.cli.inspect_image.return_value = {"Id": self.image_id, "Config": {"Labels": labels}}
                with self.assertRaisesRegex(ValueError, "INGESTION_RUNTIME_IMAGE_UNVERIFIED"):
                    self.operator.execute(self.context)
                self.assertEqual(self.operator.base_calls, 0)
                self.assertEqual(self.starts(), [])

    def test_an_image_override_cannot_replace_the_declared_execution_image(self):
        self.operator._image_ref = "other:1"
        with self.assertRaisesRegex(ValueError, "INGESTION_RUNTIME_IMAGE_CONTRACT_REQUIRED"):
            self.operator.execute(self.context)
        self.operator.cli.inspect_image.assert_not_called()
        self.assertEqual(self.operator.base_calls, 0)

    def test_container_from_another_image_cannot_supply_stop_proof(self):
        self.operator.cli.inspect_container.return_value = {
            "Image": "sha256:" + "e" * 64, "State": {"Running": False, "Restarting": False}}
        self.assertEqual(self.operator.execute(self.context), "finished")
        self.assertEqual(self.stops(), [])

    def test_a_bound_image_identity_cannot_be_replaced_by_another_source_revision(self):
        self.operator.execute(self.context)
        image = json.loads((self.control_dir / "image.json").read_text())
        image["sourceRevision"] = "e" * 40
        (self.control_dir / "image.json").write_text(json.dumps(image))
        with self.assertRaisesRegex(ValueError, "INGESTION_RUNTIME_IMAGE_IDENTITY"):
            self.operator.execute(self.context)
        self.assertEqual(self.operator.base_calls, 1)


if __name__ == "__main__":
    unittest.main()
