#!/usr/bin/env python3
"""Unit and real temporary-filesystem checks. Docker is simulated; no site is touched."""
import argparse
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import tarfile
import tempfile
import unittest
from unittest import mock

SPEC = importlib.util.spec_from_file_location("dts_upgrade_ops", str(
    Path(__file__).resolve().parent / "dts_upgrade_ops.py"))
ops = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ops)


class FakeDocker:
    def __init__(self):
        self.images = {}
        self.refs = {}
        self.records = []
        self.calls = []
        self.daemon_id = "fixture-daemon"
        self.rendered = ""

    def add(self, reference, seed):
        raw = json.dumps({"architecture": "arm64", "os": "linux",
                          "config": {"Labels": {"fixture": seed}}}, sort_keys=True).encode()
        image_id = "sha256:" + hashlib.sha256(raw).hexdigest()
        self.images[image_id] = {"Id": image_id, "Architecture": "arm64",
                                "Os": "linux", "RepoDigests": [], "_config": raw}
        self.refs[reference] = image_id
        return image_id

    def image(self, reference, optional=False):
        image_id = reference if reference in self.images else self.refs.get(reference)
        if not image_id:
            if optional:
                return None
            raise ops.OpsError("fixture image missing")
        return copy.deepcopy(self.images[image_id])

    def containers(self, project=None, running=False):
        result = self.records
        if project:
            result = [value for value in result if value["Config"]["Labels"].get(
                "com.docker.compose.project") == project]
        if running:
            result = [value for value in result if value["State"]["Running"]]
        return copy.deepcopy(result)

    def anchor(self, name):
        return copy.deepcopy(next(value for value in self.records if value["Name"] == "/" + name))

    def daemon(self):
        return self.daemon_id

    def compose(self, target, project, files):
        return self.rendered

    def tag(self, image_id, reference):
        self.calls.append(("tag", image_id, reference))
        self.refs[reference] = self.image(image_id)["Id"]

    def save(self, path, references):
        self.calls.append(("save", str(path)))
        grouped = {}
        for reference in references:
            grouped.setdefault(self.refs[reference], []).append(reference)
        manifest = []
        with tarfile.open(str(path), "w") as archive:
            for image_id, tags in grouped.items():
                name = image_id.split(":")[1] + ".json"
                data = self.images[image_id]["_config"]
                info = tarfile.TarInfo(name)
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
                manifest.append({"Config": name, "RepoTags": tags, "Layers": []})
            data = json.dumps(manifest).encode()
            info = tarfile.TarInfo("manifest.json")
            info.size = len(data)
            archive.addfile(info, io.BytesIO(data))

    def load(self, path):
        self.calls.append(("load", str(path)))
        with tarfile.open(str(path)) as archive:
            manifest = json.load(archive.extractfile("manifest.json"))
            for row in manifest:
                raw = archive.extractfile(row["Config"]).read()
                image_id = "sha256:" + hashlib.sha256(raw).hexdigest()
                value = json.loads(raw)
                self.images[image_id] = {"Id": image_id, "Architecture": value["architecture"],
                                        "Os": value["os"], "RepoDigests": [], "_config": raw}
                for reference in row["RepoTags"]:
                    self.refs[reference] = image_id


def container(name, service, reference, image_id, root, mounts=None, running=True, project="oldsite"):
    return {"Id": name, "Name": "/" + name, "Image": image_id,
            "Config": {"Image": reference,
                       "Env": ["PGDATA=/var/lib/postgresql/data/pgdata", "PASSWORD=private-password"],
                       "Labels": {"com.docker.compose.project": project,
                                  "com.docker.compose.service": service,
                                  "com.docker.compose.project.working_dir": str(root)}},
            "State": {"Running": running, "ExitCode": 0, "Health": {"Status": "healthy"}},
            "Mounts": mounts or []}


class UpgradeOpsTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.root = Path(self.temporary.name)
        self.site = self.root / "old"
        self.site.mkdir()
        (self.site / "docker-compose.legacy.yml").write_text("fixture")
        self.pgroot = self.site / "services/dts-pg/data"
        self.pgdata = self.pgroot / "pgdata"
        (self.pgdata / "global").mkdir(parents=True)
        (self.pgdata / "PG_VERSION").write_text("17\n")
        (self.pgdata / "global/pg_control").write_bytes(b"shutdown-control")
        (self.pgdata / "data").write_bytes(b"old-data")
        os.chmod(str(self.pgdata), 0o700)
        self.docker = FakeDocker()
        self.app_id = self.docker.add("dts-platform:v1.0.0", "old-app")
        self.pg_id = self.docker.add("postgres:17", "postgres")
        self.addax_id = self.docker.add("dts-addax:v1.0.0", "addax")
        (self.site / ".env").write_text("IMAGE_ADDAX=dts-addax:v1.0.0\nPASSWORD=private-password\n")
        self.docker.rendered = ("services:\n  dts-platform:\n    image: dts-platform:v1.0.0\n"
                                "  dts-pg:\n    image: postgres:17\n"
                                "    environment:\n      PASSWORD: private-password\nvolumes:\n  data: {}\n")
        mounts = [{"Type": "bind", "Source": str(self.pgroot),
                   "Destination": "/var/lib/postgresql/data", "RW": True}]
        self.docker.records = [
            container("app", "dts-platform", "dts-platform:v1.0.0", self.app_id, self.site),
            container("pg", "dts-pg", "postgres:17", self.pg_id, self.site, mounts)]
        self.snapshot = self.root / "snapshot"
        self.inventory_args = argparse.Namespace(target=str(self.site), output=str(self.snapshot),
                    project=None, anchor="app", compose_file=[], runtime_image=[],
                    platform="linux/arm64", pg_service="dts-pg")

    def tearDown(self):
        self.temporary.cleanup()

    def capture(self):
        ops.inventory(self.inventory_args, self.docker)
        return ops.read_json(self.snapshot / "baseline.json")

    def backup(self):
        if not self.snapshot.exists():
            self.capture()
        ops.backup_images(argparse.Namespace(snapshot=str(self.snapshot), yes=True), self.docker)
        return self.snapshot / "images"

    def stop(self):
        for value in self.docker.records:
            value["State"]["Running"] = False

    def restore_args(self, directory):
        return argparse.Namespace(backup=str(directory), stopped_project=["newsite"],
                                  allow_other_daemon=False, yes=True)

    def copy_args(self):
        return argparse.Namespace(snapshot=str(self.snapshot), destination=str(self.root / "new/data"),
                    target_image="postgres:17", receipt=str(self.root / "copy.json"),
                    verify_sha256=True, yes=True)

    def runtime_args(self):
        return argparse.Namespace(snapshot=str(self.snapshot), target=str(self.site), project="oldsite",
                    previous=None, one_shot=[], allow_shared_volume=[],
                    output=str(self.root / "runtime.json"))

    def test_inventory_uses_actual_container_id_when_v1_tag_already_changed(self):
        new_id = self.docker.add("dts-platform:v1.0.0", "new-app")
        snapshot = self.capture()
        app = next(row for row in snapshot["images"] if row["original_ref"] == "dts-platform:v1.0.0")
        self.assertEqual(app["image_id"], self.app_id)
        self.assertNotEqual(app["image_id"], new_id)
        self.assertTrue(snapshot["warnings"])
        self.assertNotIn("private-password", (self.snapshot / "baseline.json").read_text())
        self.assertEqual(len(snapshot["images"]), 3)  # Includes dynamic Addax dependency.

    def test_inventory_rejects_mixed_active_versions_for_one_reference(self):
        other = self.docker.add("unused:v1", "other")
        self.docker.records.append(container("app2", "dts-platform", "dts-platform:v1.0.0",
                                               other, self.site))
        with self.assertRaises(ops.OpsError):
            self.capture()
        self.assertFalse(self.snapshot.exists())

    def test_missing_dynamic_dependency_blocks_inventory(self):
        del self.docker.refs["dts-addax:v1.0.0"]
        with self.assertRaises(ops.OpsError):
            self.capture()

    def test_backup_only_saves_unique_backup_tags_and_roundtrip_restores_old_id(self):
        directory = self.backup()
        metadata, snapshot = ops.bundle(directory)
        self.assertEqual(len(metadata["entries"]), len(snapshot["images"]))
        self.assertTrue(all(item["backup_ref"].startswith("dts-rollback/")
                            for item in metadata["entries"]))
        self.docker.add("dts-platform:v1.0.0", "new-app")
        self.stop()
        ops.restore_images(self.restore_args(directory), self.docker)
        self.assertEqual(self.docker.refs["dts-platform:v1.0.0"], self.app_id)
        self.assertFalse(any(call[0] in ["start", "stop"] for call in self.docker.calls))

    def test_backup_requires_confirmation_and_never_overwrites_existing_backup(self):
        self.capture()
        with self.assertRaises(ops.OpsError):
            ops.backup_images(argparse.Namespace(snapshot=str(self.snapshot), yes=False), self.docker)
        self.assertFalse(self.docker.calls)
        directory = self.backup()
        with self.assertRaises(ops.OpsError):
            ops.backup_images(argparse.Namespace(snapshot=str(self.snapshot), yes=True), self.docker)
        self.assertTrue(directory.is_dir())

    def test_archive_checksum_failure_blocks_load(self):
        directory = self.backup()
        with (directory / "old-images.tar").open("ab") as handle:
            handle.write(b"corrupted")
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.verify_images(argparse.Namespace(backup=str(directory), load=True, yes=True), self.docker)
        self.assertFalse(self.docker.calls)

    def test_archive_with_original_v1_tag_is_rejected_even_with_updated_checksum(self):
        directory = self.backup()
        self.docker.save(directory / "old-images.tar", ["dts-platform:v1.0.0"])
        ops.checksums(directory)
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.verify_images(argparse.Namespace(backup=str(directory), load=True, yes=True), self.docker)
        self.assertFalse(self.docker.calls)

    def test_restore_refuses_running_new_project_before_loading(self):
        directory = self.backup()
        self.stop()
        new_id = self.docker.add("dts-platform:v1.0.0", "new-app")
        self.docker.records.append(container("newapp", "dts-platform", "dts-platform:v1.0.0",
                                               new_id, self.root / "new", project="newsite"))
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.restore_images(self.restore_args(directory), self.docker)
        self.assertFalse(self.docker.calls)
        self.assertEqual(self.docker.refs["dts-platform:v1.0.0"], new_id)

    def test_restore_refuses_other_daemon_without_explicit_override(self):
        directory = self.backup()
        self.stop()
        self.docker.daemon_id = "other-daemon"
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.restore_images(self.restore_args(directory), self.docker)
        self.assertFalse(self.docker.calls)

    def test_digest_reference_is_not_fabricated_as_a_tag(self):
        digest_ref = "registry/postgres@sha256:" + "a" * 64
        self.docker.refs[digest_ref] = self.pg_id
        self.inventory_args.runtime_image = [digest_ref]
        directory = self.backup()
        self.stop()
        del self.docker.refs[digest_ref]
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.restore_images(self.restore_args(directory), self.docker)
        self.assertFalse(any(call[0] == "tag" for call in self.docker.calls))

    def test_copy_refuses_online_data_even_without_postmaster_pid(self):
        self.capture()
        with self.assertRaises(ops.OpsError):
            ops.copy_pg(self.copy_args(), self.docker)
        self.assertFalse((self.root / "new/data").exists())

    def test_copy_refuses_stale_pid_instead_of_deleting_it(self):
        self.capture()
        self.stop()
        (self.pgdata / "postmaster.pid").write_text("1234")
        with self.assertRaises(ops.OpsError):
            ops.copy_pg(self.copy_args(), self.docker)
        self.assertTrue((self.pgdata / "postmaster.pid").exists())

    def test_copy_refuses_nonempty_destination_and_different_pg_image(self):
        self.capture()
        self.stop()
        args = self.copy_args()
        destination = Path(args.destination)
        destination.mkdir(parents=True)
        (destination / "keep").write_text("existing")
        with self.assertRaises(ops.OpsError):
            ops.copy_pg(args, self.docker)
        self.assertEqual((destination / "keep").read_text(), "existing")
        shutil.rmtree(str(destination))
        self.docker.add("postgres:new", "different-pg")
        args.target_image = "postgres:new"
        with self.assertRaises(ops.OpsError):
            ops.copy_pg(args, self.docker)

    def test_copy_refuses_external_wal_symlink(self):
        self.capture()
        self.stop()
        external = self.root / "external-wal"
        external.mkdir()
        (self.pgdata / "pg_wal").symlink_to(external, target_is_directory=True)
        with self.assertRaises(ops.OpsError):
            ops.copy_pg(self.copy_args(), self.docker)
        self.assertFalse((self.root / "new/data").exists())

    def test_copy_creates_independent_verified_files_with_real_cp(self):
        self.capture()
        self.stop()
        args = self.copy_args()
        ops.copy_pg(args, self.docker)
        target = Path(args.destination) / "pgdata"
        self.assertNotEqual((target / "data").stat().st_ino, (self.pgdata / "data").stat().st_ino)
        self.assertEqual(target.stat().st_mode & 0o7777, 0o700)
        self.assertEqual(ops.read_json(args.receipt)["verification"], "all_sha256")
        (target / "data").write_bytes(b"new-data")
        self.assertEqual((self.pgdata / "data").read_bytes(), b"old-data")

    def test_source_change_during_copy_never_publishes_destination(self):
        self.capture()
        self.stop()
        original = ops.external
        def change_after_cp(command, cwd=None):
            value = original(command, cwd)
            (self.pgdata / "global/pg_control").write_bytes(b"changed")
            return value
        with mock.patch.object(ops, "external", side_effect=change_after_cp):
            with self.assertRaises(ops.OpsError):
                ops.copy_pg(self.copy_args(), self.docker)
        self.assertFalse((self.root / "new/data").exists())
        self.assertFalse((self.root / "copy.json").exists())

    def test_runtime_checks_actual_id_instead_of_unchanged_v1_label(self):
        self.capture()
        new_id = self.docker.add("dts-platform:v1.0.0", "new-app")
        self.docker.records[0]["Image"] = new_id
        args = self.runtime_args()
        with self.assertRaises(ops.OpsError):
            ops.verify_runtime(args, self.docker)
        report = ops.read_json(args.output)
        self.assertFalse(report["runtime_pass"])
        self.assertEqual(report["browser_acceptance"], "NOT_RUN")

    def test_runtime_reports_real_api_and_browser_not_run_even_when_healthy(self):
        self.capture()
        args = self.runtime_args()
        ops.verify_runtime(args, self.docker)
        report = ops.read_json(args.output)
        self.assertTrue(report["runtime_pass"])
        self.assertEqual(report["real_api_acceptance"], "NOT_RUN")

    def test_runtime_rejects_new_container_mounting_old_directory(self):
        self.capture()
        new_site = self.root / "newsite"
        new_site.mkdir()
        new_snapshot = self.root / "newsnapshot"
        shutil.copytree(str(self.snapshot), str(new_snapshot))
        document = ops.read_json(new_snapshot / "baseline.json")
        document["source_root"] = str(new_site)
        document["project"] = "newsite"
        (new_snapshot / "baseline.json").write_text(json.dumps(document))
        for value in self.docker.records:
            value["Config"]["Labels"]["com.docker.compose.project"] = "newsite"
            value["Config"]["Labels"]["com.docker.compose.project.working_dir"] = str(new_site)
        args = self.runtime_args()
        args.snapshot = str(new_snapshot)
        args.target = str(new_site)
        args.project = "newsite"
        args.previous = str(self.snapshot)
        with self.assertRaises(ops.OpsError):
            ops.verify_runtime(args, self.docker)
        self.assertTrue(any("误挂载" in value for value in ops.read_json(args.output)["failures"]))

    def test_canonical_compose_parser_rejects_build_only_service(self):
        with self.assertRaises(ops.OpsError):
            ops.configuration_images("services:\n  test:\n    build: .\n")
        self.assertEqual(ops.configuration_images(
            'services:\n  test:\n    image: "registry:5000/image:v1.0.0"\n'),
            {"test": "registry:5000/image:v1.0.0"})

    def test_verify_load_preserves_new_original_tag(self):
        directory = self.backup()
        new_id = self.docker.add("dts-platform:v1.0.0", "new-app")
        self.docker.calls.clear()
        ops.verify_images(argparse.Namespace(backup=str(directory), load=True, yes=True), self.docker)
        self.assertEqual(self.docker.refs["dts-platform:v1.0.0"], new_id)
        self.assertFalse(any(call[0] == "tag" for call in self.docker.calls))

    def test_restore_blocks_unlabelled_runtime_by_changed_image_id(self):
        directory = self.backup()
        self.stop()
        new_id = self.docker.add("dts-platform:v1.0.0", "new-app")
        self.docker.records.append(container("job", "job", "docker.io/library/dts-platform:v1.0.0",
                                               new_id, self.root, project="unrelated"))
        self.docker.calls.clear()
        with self.assertRaises(ops.OpsError):
            ops.restore_images(self.restore_args(directory), self.docker)
        self.assertFalse(self.docker.calls)

    def test_runtime_requires_pg_copy_receipt_and_rejects_unexpected_data_root(self):
        self.capture()
        new_site = self.root / "newsite"
        new_site.mkdir()
        third = self.root / "third-pg"
        shutil.copytree(str(self.pgroot), str(third))
        new_snapshot = self.root / "newsnapshot"
        shutil.copytree(str(self.snapshot), str(new_snapshot))
        document = ops.read_json(new_snapshot / "baseline.json")
        document.update(source_root=str(new_site), project="newsite", pg=None)
        (new_snapshot / "baseline.json").write_text(json.dumps(document))
        for value in self.docker.records:
            value["Config"]["Labels"]["com.docker.compose.project"] = "newsite"
            value["Config"]["Labels"]["com.docker.compose.project.working_dir"] = str(new_site)
        self.docker.records[1]["Mounts"][0]["Source"] = str(third)
        receipt = self.root / "receipt.json"
        ops.write_json(receipt, {"schema": 1, "source": str(self.pgroot),
                        "destination": str(new_site / "expected-data"),
                        "pg_image_id": self.pg_id, "pg_version": "17"})
        args = self.runtime_args()
        args.snapshot, args.target, args.project = str(new_snapshot), str(new_site), "newsite"
        args.previous, args.pg_receipt = str(self.snapshot), str(receipt)
        with self.assertRaises(ops.OpsError):
            ops.verify_runtime(args, self.docker)
        self.assertTrue(any("PG 挂载" in row for row in ops.read_json(args.output)["failures"]))

    def test_runtime_shared_writable_volume_needs_explicit_allowance(self):
        volume = {"Type": "volume", "Name": "old-kafka", "Source": "/var/lib/docker/volumes/old-kafka/_data",
                  "Destination": "/var/lib/kafka/data", "RW": True}
        self.docker.records[0]["Mounts"].append(volume)
        self.capture()
        self.stop()
        copy_args = self.copy_args()
        ops.copy_pg(copy_args, self.docker)
        new_site = self.root / "new"
        new_snapshot = self.root / "newsnapshot"
        shutil.copytree(str(self.snapshot), str(new_snapshot))
        document = ops.read_json(new_snapshot / "baseline.json")
        document.update(source_root=str(new_site), project="newsite", pg=None)
        (new_snapshot / "baseline.json").write_text(json.dumps(document))
        for value in self.docker.records:
            value["State"]["Running"] = True
            value["Config"]["Labels"]["com.docker.compose.project"] = "newsite"
            value["Config"]["Labels"]["com.docker.compose.project.working_dir"] = str(new_site)
        self.docker.records[1]["Mounts"][0]["Source"] = copy_args.destination
        args = self.runtime_args()
        args.snapshot, args.target, args.project = str(new_snapshot), str(new_site), "newsite"
        args.previous, args.pg_receipt = str(self.snapshot), copy_args.receipt
        with self.assertRaises(ops.OpsError):
            ops.verify_runtime(args, self.docker)
        self.assertTrue(any("可写命名卷" in row for row in ops.read_json(args.output)["failures"]))
        args.allow_shared_volume = ["old-kafka"]
        args.output = str(self.root / "allowed-runtime.json")
        ops.verify_runtime(args, self.docker)
        self.assertTrue(ops.read_json(args.output)["runtime_pass"])


    def test_pg_mapping_rejects_separately_mounted_wal(self):
        self.docker.records[1]["Mounts"].append({
            "Type": "bind", "Name": None, "Source": str(self.root / "external-wal"),
            "Destination": "/var/lib/postgresql/data/pgdata/pg_wal", "RW": True})
        with self.assertRaises(ops.OpsError):
            self.capture()

    def test_runtime_rejects_other_pgdata_under_same_mount(self):
        self.capture()
        alternative = self.pgroot / "another-cluster"
        shutil.copytree(str(self.pgdata), str(alternative))
        self.docker.records[1]["Config"]["Env"][0] = "PGDATA=/var/lib/postgresql/data/another-cluster"
        args = self.runtime_args()
        with self.assertRaises(ops.OpsError):
            ops.verify_runtime(args, self.docker)
        self.assertTrue(any("PGDATA" in value for value in ops.read_json(args.output)["failures"]))

    def test_copy_receipt_records_exact_pgdata_relative_path(self):
        self.capture()
        self.stop()
        args = self.copy_args()
        ops.copy_pg(args, self.docker)
        self.assertEqual(ops.read_json(args.receipt)["relative_pgdata"], "pgdata")

    def screen_inventory_pair(self):
        document = {"schema": 1, "kind": "dts-screen-inventory", "database": "fixture",
            "screens": [{"id": 1, "name": "screen", "creator_id": 7, "archived": False,
                         "content_md5": "a" * 32}],
            "versions": [{"id": 2, "screen_id": 1, "version_no": 1, "status": "PUBLISHED",
                          "current_published": True, "content_md5": "b" * 32}],
            "access": [{"id": 3, "screen_id": 1, "grantee_type": "USER", "grantee_id": "7",
                        "permission": "OWNER", "level_override": False}]}
        before, after = self.root / "before.json", self.root / "after.json"
        ops.write_json(before, document)
        ops.write_json(after, document)
        args = argparse.Namespace(before=str(before), after=str(after), output=str(self.root / "diff.json"))
        return document, args

    def test_screen_compare_preserves_not_run_for_real_data_and_browser(self):
        _, args = self.screen_inventory_pair()
        ops.compare_screens(args, self.docker)
        report = ops.read_json(args.output)
        self.assertTrue(report["asset_compare_pass"])
        self.assertEqual(report["browser_acceptance"], "NOT_RUN")
        self.assertEqual(report["real_api_acceptance"], "NOT_RUN")
        self.assertFalse(self.docker.calls)

    def test_screen_compare_reports_content_publish_and_permission_differences(self):
        document, args = self.screen_inventory_pair()
        document["screens"][0]["content_md5"] = "c" * 32
        document["versions"][0]["current_published"] = False
        document["access"] = []
        Path(args.after).write_text(json.dumps(document))
        with self.assertRaises(ops.OpsError):
            ops.compare_screens(args, self.docker)
        differences = ops.read_json(args.output)["differences"]
        self.assertEqual(differences["screens"]["changed"], ["1"])
        self.assertEqual(differences["versions"]["changed"], ["2"])
        self.assertEqual(differences["access"]["missing"], ["3"])

    def test_screen_compare_rejects_partial_or_duplicate_inventory(self):
        document, args = self.screen_inventory_pair()
        document["versions"] = [{}]
        Path(args.after).write_text(json.dumps(document))
        with self.assertRaises(ops.OpsError):
            ops.compare_screens(args, self.docker)
        self.assertFalse(Path(args.output).exists())
        document["versions"] = []
        document["screens"].append(document["screens"][0])
        Path(args.after).write_text(json.dumps(document))
        with self.assertRaises(ops.OpsError):
            ops.compare_screens(args, self.docker)
        self.assertFalse(Path(args.output).exists())

    def test_screen_compare_flags_new_rows_and_forbids_same_input_file(self):
        document, args = self.screen_inventory_pair()
        document["screens"].append(dict(document["screens"][0], id=99))
        Path(args.after).write_text(json.dumps(document))
        with self.assertRaises(ops.OpsError):
            ops.compare_screens(args, self.docker)
        self.assertEqual(ops.read_json(args.output)["differences"]["screens"]["added"], ["99"])
        args.after = args.before
        with self.assertRaises(ops.OpsError):
            ops.compare_screens(args, self.docker)


if __name__ == "__main__":
    unittest.main(verbosity=2)
