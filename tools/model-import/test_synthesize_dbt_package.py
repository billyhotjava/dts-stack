"""Regression checks for the deterministic scale fixtures; uses only the Python standard library."""
import contextlib
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location("synth", Path(__file__).with_name("synthesize_dbt_package.py"))
SYNTH = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SYNTH)


class SynthesizePackageTest(unittest.TestCase):
    def test_wide_sql_has_real_newlines_and_matching_manifest_catalog_checksums(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            template = root / "template.zip"
            node = {"resource_type": "model", "unique_id": "model.demo.a", "name": "a", "alias": "a",
                    "fqn": ["demo", "a"], "depends_on": {"nodes": []}, "original_file_path": "models/a.sql",
                    "path": "a.sql", "raw_code": "select 1 as id", "compiled_code": "select 1 as id",
                    "columns": {"id": {"name": "id", "data_type": "integer"}}}
            with zipfile.ZipFile(str(template), "w") as archive:
                archive.writestr("demo/target/manifest.json", json.dumps({"nodes": {"model.demo.a": node}, "sources": {}}))
                archive.writestr("demo/target/catalog.json", json.dumps({"nodes": {"model.demo.a": {
                    "metadata": {"name": "a"}, "columns": {"id": {"name": "id", "type": "integer"}}}}}))
                archive.writestr("demo/models/a.sql", "select 1 as id")
            paths = [root / "first.zip", root / "second.zip"]
            for output in paths:
                with contextlib.redirect_stdout(io.StringIO()):
                    SYNTH.main(str(template), 2, str(output), 1500)
            self.assertEqual(paths[0].read_bytes(), paths[1].read_bytes())
            with zipfile.ZipFile(str(paths[0])) as archive:
                manifest = json.loads(archive.read("demo/target/manifest.json"))
                catalog = json.loads(archive.read("demo/target/catalog.json"))
                self.assertEqual(len(manifest["nodes"]), 2)
                for uid, model in manifest["nodes"].items():
                    sql = archive.read("demo/" + model["original_file_path"]).decode("utf-8")
                    self.assertIn(chr(10) + "select 1 as id" + chr(10), sql)
                    self.assertNotIn(chr(92) + "n", sql)
                    self.assertEqual(model["raw_code"], sql)
                    self.assertEqual(len(model["columns"]), 1500)
                    self.assertEqual(set(model["columns"]), set(catalog["nodes"][uid]["columns"]))
                    self.assertEqual(model["checksum"]["checksum"], hashlib.sha256(sql.encode("utf-8")).hexdigest())

    def test_scale_arguments_remain_bounded(self):
        for copies, width in [(0, 0), (1001, 0), (1, -1), (1, 2001)]:
            with self.assertRaises(ValueError):
                SYNTH.main("unused.zip", copies, "unused.zip", width)


if __name__ == "__main__":
    unittest.main()
