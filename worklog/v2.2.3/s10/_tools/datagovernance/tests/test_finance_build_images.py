"""Finance package builds use the exact images declared by the committed repository."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import call, patch

TOOLS = Path(__file__).resolve().parents[1]
DBT_TAG = "registry.example/dts-dbt:reviewed"
PG_TAG = "registry.example/postgres:17.6"
DBT_ID = "sha256:" + "a" * 64
PG_ID = "sha256:" + "b" * 64


class StopAtDbtParse(RuntimeError):
    """Stop the mocked build at its first dbt command, before any model build."""


class FinanceBuildImagesTest(unittest.TestCase):
    def setUp(self):
        spec = importlib.util.spec_from_file_location("finance_build_images_test", TOOLS / "generators/build_other_domain_packages.py")
        self.builder = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.builder)
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.repo = Path(temporary.name)
        (self.repo / "builds/offline").mkdir(parents=True)
        self.output = self.repo / "evidence"
        self.output.mkdir()
        self.version_file = self.repo / "imgversion.conf"
        self.version_file.write_text("IMAGE_DBT=" + DBT_TAG + "\nIMAGE_POSTGRES=" + PG_TAG + "\n")
        self.image_os, self.architecture = "linux", "arm64"
        patch_directory = self.repo / "finance-source-patches"
        for relative in self.builder.FINANCE_SOURCE_PATCHES:
            target = patch_directory / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text("test fixture\n")

        patches = [
            patch.object(self.builder, "FINANCE_PATCH_DIRECTORY", patch_directory),
            patch.object(self.builder, "require_contract", return_value={}),
            patch.object(self.builder, "extract", return_value=({}, {})),
            patch.object(self.builder.platform_macros, "check", return_value={}),
            patch.object(self.builder.quality_warn, "downgrade", return_value={}),
        ]
        for item in patches:
            item.start()
            self.addCleanup(item.stop)
        inspector = patch.object(self.builder.subprocess, "check_output", side_effect=self.inspect_image)
        self.inspect = inspector.start()
        self.addCleanup(inspector.stop)
        runner = patch.object(self.builder.subprocess, "run", side_effect=self.docker_command)
        self.run = runner.start()
        self.addCleanup(runner.stop)

    def inspect_image(self, args, **kwargs):
        self.assertIn(args, [
            ["docker", "image", "inspect", DBT_TAG],
            ["docker", "image", "inspect", PG_TAG],
        ])
        return json.dumps([{"Id": DBT_ID if args[-1] == DBT_TAG else PG_ID,
                            "Os": self.image_os, "Architecture": self.architecture}])

    def docker_command(self, args, **kwargs):
        if args[:2] == ["docker", "run"] and "--entrypoint" in args and args[args.index("--entrypoint") + 1] == "dbt":
            raise StopAtDbtParse()
        return subprocess.CompletedProcess(args, 0)

    def invoke(self):
        try:
            self.builder.validate_and_package("finance", self.repo, "qa-committed-source", self.output, "20261104")
        except StopAtDbtParse:
            return None
        except ValueError as failure:
            return failure
        self.fail("Probe did not reach its first dbt command")

    def test_finance_runs_declared_tags_inspected_ids_and_ignores_environment_overrides(self):
        with patch.dict(os.environ, {"IMAGE_DBT": "untrusted:latest", "IMGVERSION_FILE": "/untrusted/version.conf"}):
            self.assertIsNone(self.invoke())
        self.assertEqual(self.inspect.call_args_list, [
            call(["docker", "image", "inspect", DBT_TAG], text=True),
            call(["docker", "image", "inspect", PG_TAG], text=True),
        ])
        commands = [entry[0][0] for entry in self.run.call_args_list]
        postgres = next(args for args in commands if args[:2] == ["docker", "run"] and "--detach" in args)
        dbt = next(args for args in commands if "--entrypoint" in args and args[args.index("--entrypoint") + 1] == "dbt")
        self.assertEqual(postgres[-1], PG_ID)
        self.assertEqual(dbt[dbt.index("--entrypoint") + 2], DBT_ID)

    def test_finance_rejects_non_linux_arm64_before_starting_containers(self):
        for image_os, architecture in [("linux", "amd64"), ("windows", "arm64")]:
            with self.subTest(os=image_os, architecture=architecture):
                self.run.reset_mock()
                self.image_os, self.architecture = image_os, architecture
                failure = self.invoke()
                self.assertIsInstance(failure, ValueError)
                self.assertIn("linux/arm64", str(failure))
                self.assertFalse(any(entry[0][0][:2] == ["docker", "run"] for entry in self.run.call_args_list))

    def test_finance_requires_unique_nonempty_repository_image_declarations(self):
        for content in [
            "IMAGE_DBT=" + DBT_TAG + "\n",
            "IMAGE_DBT=\nIMAGE_POSTGRES=" + PG_TAG + "\n",
            "IMAGE_DBT=" + DBT_TAG + "\nIMAGE_DBT=untrusted:latest\nIMAGE_POSTGRES=" + PG_TAG + "\n",
        ]:
            with self.subTest(content=content):
                self.version_file.write_text(content)
                self.run.reset_mock()
                failure = self.invoke()
                self.assertIsInstance(failure, ValueError)
                self.assertIn("imgversion.conf", str(failure))
                self.assertFalse(any(entry[0][0][:2] == ["docker", "run"] for entry in self.run.call_args_list))


if __name__ == "__main__":
    unittest.main()
