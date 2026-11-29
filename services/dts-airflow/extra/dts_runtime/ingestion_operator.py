"""Per-attempt stop evidence for DTS-owned Addax containers.

The backend creates manifest.json before triggering a run. A durable cancel marker
prevents every subsequent attempt from launching. Start/stop receipts are immutable.
Airflow task/DAG states alone never produce a stop receipt.
"""
from __future__ import annotations

import hashlib
import json
import os
import re
from pathlib import Path
import stat
import uuid

from airflow.providers.docker.operators.docker import DockerOperator
from docker.errors import APIError, NotFound


MAX_RECORD_BYTES = 65536
IMAGE_CONTRACT_LABEL = "com.yuzhi.dts.ingestion.runtime-contract"


def _checked_path(path):
    path = Path(os.path.abspath(str(path)))
    for component in (path,) + tuple(path.parents):
        if component.is_symlink():
            raise ValueError("RUNTIME_CONTROL_PATH")
    return path


def control_directory(dag_file, dag_id, run_id):
    directory = _checked_path(Path(dag_file).parent)
    digest = lambda value: hashlib.sha256(value.encode("utf-8")).hexdigest()
    return _checked_path(directory / ".dts-runtime" / digest(dag_id) / digest(run_id))


def _read_record(path):
    descriptor = os.open(str(_checked_path(path)), os.O_RDONLY | os.O_NOFOLLOW)
    with os.fdopen(descriptor, "rb") as stream:
        metadata = os.fstat(stream.fileno())
        if not stat.S_ISREG(metadata.st_mode):
            raise ValueError("RUNTIME_CONTROL_PATH")
        data = stream.read(MAX_RECORD_BYTES + 1)
    if len(data) > MAX_RECORD_BYTES:
        raise ValueError("RUNTIME_CONTROL_SIZE")
    result = json.loads(data)
    if not isinstance(result, dict):
        raise ValueError("RUNTIME_CONTROL_IDENTITY")
    return result


def _write_once(path, record):
    path = _checked_path(path)
    temporary = path.parent / (".pending-" + uuid.uuid4().hex)
    descriptor = os.open(str(temporary), os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o640)
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as stream:
            json.dump(record, stream, sort_keys=True, separators=(",", ":"))
            stream.flush()
            os.fsync(stream.fileno())
        try:
            os.link(str(temporary), str(path))
        except FileExistsError:
            if _read_record(path) != record:
                raise ValueError("RUNTIME_CONTROL_IDENTITY")
        directory_fd = os.open(str(path.parent), os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    finally:
        temporary.unlink()


class RunControl:
    def __init__(self, directory, dag_id, run_id, task_id):
        self.directory = _checked_path(directory)
        self.manifest = _read_record(self.directory / "manifest.json")
        if (self.manifest.get("schemaVersion") != 1
                or self.manifest.get("dagId") != dag_id
                or self.manifest.get("runId") != run_id
                or not isinstance(self.manifest.get("writerTaskIds"), list)
                or not 0 < len(self.manifest["writerTaskIds"]) <= 1024
                or any(not isinstance(writer, str) or not writer for writer in self.manifest["writerTaskIds"])
                or task_id not in self.manifest["writerTaskIds"]
                or not isinstance(self.manifest.get("requiresCommitRecovery"), bool)
                or not isinstance(self.manifest.get("nonce"), str)
                or re.fullmatch("[0-9a-f]{32}", self.manifest["nonce"]) is None):
            raise ValueError("RUNTIME_CONTROL_IDENTITY")

    def bind_image(self, client, reference):
        if (self.manifest.get("runtimeImageContractVersion") != 1
                or reference != self.manifest.get("runtimeImageRef")):
            raise ValueError("INGESTION_RUNTIME_IMAGE_CONTRACT_REQUIRED")
        path = self.directory / "image.json"
        try:
            identity = _read_record(path)
        except FileNotFoundError:
            identity = self._image_identity(client.inspect_image(reference), reference)
            _write_once(path, identity)
        if (identity.get("nonce") != self.manifest["nonce"]
                or identity.get("imageRef") != reference
                or not isinstance(identity.get("imageId"), str)
                or re.fullmatch(r"sha256:[0-9a-f]{64}", identity["imageId"]) is None):
            raise ValueError("INGESTION_RUNTIME_IMAGE_IDENTITY")
        if self._image_identity(client.inspect_image(identity["imageId"]), reference) != identity:
            raise ValueError("INGESTION_RUNTIME_IMAGE_IDENTITY")
        return identity

    def _image_identity(self, inspected, reference):
        labels = (inspected.get("Config") or {}).get("Labels") or {}
        revision = labels.get("org.opencontainers.image.revision", "")
        image_id = inspected.get("Id", "")
        if (labels.get(IMAGE_CONTRACT_LABEL) != "1"
                or not isinstance(revision, str) or not isinstance(image_id, str)
                or re.fullmatch(r"[0-9a-f]{40,64}", revision) is None
                or re.fullmatch(r"sha256:[0-9a-f]{64}", image_id) is None):
            raise ValueError("INGESTION_RUNTIME_IMAGE_UNVERIFIED")
        return {"schemaVersion": 1, "nonce": self.manifest["nonce"], "imageRef": reference,
                "imageId": image_id, "sourceRevision": revision}

    def start(self, task_id, map_index, try_number, image):
        attempt = {
            "schemaVersion": 1,
            "nonce": self.manifest["nonce"],
            "attemptId": uuid.uuid4().hex,
            "taskId": task_id,
            "mapIndex": map_index,
            "tryNumber": try_number,
            "imageId": image["imageId"],
            "sourceRevision": image["sourceRevision"],
        }
        _write_once(self.directory / ("start-" + attempt["attemptId"] + ".json"), attempt)
        return attempt

    def cancelled(self):
        path = self.directory / "cancel.json"
        try:
            marker = _read_record(path)
        except FileNotFoundError:
            return False
        if marker != self.manifest:
            raise ValueError("RUNTIME_CONTROL_IDENTITY")
        return True

    def write_stop(self, attempt, reason, container_id=None):
        record = dict(attempt, reason=reason)
        if container_id is not None:
            record["containerId"] = container_id
        _write_once(self.directory / ("stop-" + attempt["attemptId"] + ".json"), record)


class DtsIngestionDockerOperator(DockerOperator):
    """Require registration before Docker launch and confirm Docker exit before proof."""

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self._run_control = None
        self._attempt = None
        self._image_ref = self.image

    def execute(self, context):
        dag = context["dag"]
        run_id = context["run_id"]
        directory = control_directory(dag.fileloc, dag.dag_id, run_id)
        dag_run = context.get("dag_run")
        if not dag_run or (dag_run.conf or {}).get("dts_stop_protocol") != 1:
            raise ValueError("INGESTION_RUNTIME_CONTROL_REQUIRED")
        control = RunControl(directory, dag.dag_id, run_id, self.task_id)
        self._run_control = control
        image = control.bind_image(self.cli, self._image_ref)
        self.image = image["imageId"]
        self.force_pull = False
        self.log.info("INGESTION_RUNTIME_IMAGE_BOUND image_ref=%s image_id=%s source_revision=%s",
                      image["imageRef"], image["imageId"], image["sourceRevision"])
        task_instance = context["ti"]
        self._attempt = control.start(self.task_id, task_instance.map_index, task_instance.try_number, image)
        self.container = None
        if control.cancelled():
            control.write_stop(self._attempt, "not_started")
            raise RuntimeError("INGESTION_CANCEL_REQUESTED")
        # Once the base operator is entered, a missing container ID is ambiguous:
        # the Docker create response could have been lost. Leave that attempt open.
        # Provider cleanup can mask a task timeout with a Docker conflict before Airflow calls on_kill.
        auto_remove = self.auto_remove
        self.auto_remove = "never"
        try:
            # Provider 3.12.2 searches by tag and would try to pull the verified image ID.
            return self._run_image()
        finally:
            self.auto_remove = auto_remove
            self._record_stop_if_confirmed()

    def on_kill(self):
        try:
            super().on_kill()
        except NotFound:
            pass
        except (OSError, APIError) as error:
            self.log.warning("INGESTION_DOCKER_STOP_UNCONFIRMED error_type=%s", type(error).__name__)
        finally:
            self._record_stop_if_confirmed()

    def _record_stop_if_confirmed(self):
        if self._run_control is None or self._attempt is None or self.container is None:
            return
        container_id = self.container["Id"]
        remove = self.auto_remove != "never"
        try:
            try:
                inspected = self.cli.inspect_container(container_id)
            except NotFound:
                remove = False  # This exact known container has been removed.
            else:
                if inspected.get("Image") != self._attempt["imageId"]:
                    raise ValueError("INGESTION_RUNTIME_IMAGE_IDENTITY")
                state = inspected.get("State", {})
                if state.get("Running") is not False or state.get("Restarting") is not False:
                    return
            self._run_control.write_stop(self._attempt, "container_stopped", container_id)
        except (OSError, ValueError, APIError) as error:
            # Receipt IO is observation after the data operation. Preserve its outcome;
            # the backend retains cancellation pending when this proof is unavailable.
            self.log.warning(
                "INGESTION_STOP_PROOF_UNCONFIRMED attempt=%s error_type=%s",
                self._attempt["attemptId"], type(error).__name__,
            )
            return
        if remove:
            try:
                self.cli.remove_container(container_id, force=self.auto_remove == "force")
            except NotFound:
                pass
            except (OSError, APIError) as error:
                self.log.warning("INGESTION_DOCKER_REMOVE_FAILED error_type=%s", type(error).__name__)
