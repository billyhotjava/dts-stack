"""Independent equipment delivery and planning boundary regressions."""

import sys as _asset_sys
from pathlib import Path as _AssetPath
_ASSET_TOOLS = next(p for p in _AssetPath(__file__).resolve().parents if (p / "asset_paths.py").is_file())
_asset_sys.path.insert(0, str(_ASSET_TOOLS))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "generators"))
_asset_sys.path.insert(0, str(_ASSET_TOOLS / "validators"))
from asset_paths import ASSETS, TOOLS, LEGACY, DELIVERY, REPO as _ASSET_REPO

import ast
import importlib.util
import json
import re
import tempfile
import unittest
import zipfile
from pathlib import Path

import yaml
import domain_layout

ROOT = ASSETS
BASE = LEGACY / "pjm/models"
spec = importlib.util.spec_from_file_location("integrated_builder", TOOLS / "generators/pjm/build_integrated_package.py")
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class EquipmentSeparationTest(unittest.TestCase):
    def prepare(self, scope):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        project = Path(temporary.name) / scope
        project.mkdir()
        builder.prepare_project(BASE, project, scope)
        return project

    def test_split_projects_have_closed_model_dependencies(self):
        for scope, count, namespace in [("pjm", 73, "pm_analytics_v3"), ("eqp", 23, "eqp_analytics_v1")]:
            with self.subTest(scope=scope):
                project = self.prepare(scope)
                names = {p.stem for p in (project / "models").rglob("*.sql")}
                self.assertEqual(len(names), count)
                self.assertEqual(yaml.safe_load((project / "dbt_project.yml").read_text())["name"], namespace)
                self.assertTrue(all(("eqp" in n) == (scope == "eqp") for n in names))
                for path in (project / "models").rglob("*.sql"):
                    text = path.read_text()
                    self.assertIsNone(builder.SOURCE_CALL.search(text))
                    self.assertTrue(set(re.findall(r"ref\(['\"]([^'\"]+)", text)) <= names)

    def test_device_source_names_and_business_calculations_are_preserved(self):
        project = self.prepare("eqp")
        self.assertEqual({p.stem for p in (project / "models/ods").glob("*.sql")},
            {"ods_eqp_project_info", "ods_eqp_node_plan_import", "ods_eqp_payment_plan", "ods_eqp_risk"})
        extension = ROOT / builder.EXTENSIONS["eqp"]
        added = {p.relative_to(extension).as_posix() for p in extension.rglob("*.sql")}
        with zipfile.ZipFile(BASE / "pjm-dbt-model-20261014.zip") as original:
            for path in (project / "models").rglob("*.sql"):
                relative = path.relative_to(project).as_posix()
                if relative in added:
                    self.assertEqual(path.read_bytes(), (extension / relative).read_bytes())
                elif relative.startswith(("models/dwd/", "models/dws/", "models/ads/")):
                    self.assertEqual(path.read_bytes(), original.read(relative).replace(b"\'project-management-v3\'", b"\'equipment-v1\'"))

    def test_no_domain_or_target_bindings_are_embedded_in_either_project(self):
        forbidden = {"domainCode", "domainId", "dataDomainCode", "dataDomainId", "dataMartId", "dataMartCode",
            "businessProcessId", "businessProcessCode", "subjectDomainId", "subjectDomainCode"}
        def check(value):
            if isinstance(value, dict):
                self.assertFalse(forbidden.intersection(value))
                for child in value.values(): check(child)
            elif isinstance(value, list):
                for child in value: check(child)
        for scope in ("pjm", "eqp"):
            project = self.prepare(scope)
            for path in project.rglob("*.yml"): check(yaml.safe_load(path.read_text()))
            for path in (project / "models").glob("*.yml"):
                for model in yaml.safe_load(path.read_text()).get("models", []):
                    if scope == "eqp": self.assertNotIn("model.pm_analytics_v3.", json.dumps(model))

    def test_ods_inline_config_omits_bindings_and_preserves_structure(self):
        def config(text):
            call = ast.parse(text.partition("\n")[0][3:-3].strip(), mode="eval").body
            return {item.arg: ast.literal_eval(item.value) for item in call.keywords}
        with zipfile.ZipFile(BASE / "ods/pjm-ods-model.zip") as original:
            for scope in ("pjm", "eqp"):
                project = self.prepare(scope)
                for path in (project / "models/ods").glob("*.sql"):
                    with self.subTest(scope=scope, model=path.stem):
                        before = original.read("models/" + path.name).decode()
                        after = path.read_text()
                        old, current = config(before), config(after)
                        cast_pattern = r"cast\(null as (.+?)\) as ([a-z0-9_]+)"
                        self.assertEqual(re.sub(cast_pattern, r"cast(null as TYPE) as \2", after.partition("\n")[2]),
                                         re.sub(cast_pattern, r"cast(null as TYPE) as \2", before.partition("\n")[2]))
                        self.assertEqual({k: v for k, v in current.items() if k not in {"meta", "tags", "dts_columns"}},
                                         {k: v for k, v in old.items() if k not in {"meta", "tags", "dts_columns"}})
                        contract = json.loads((project / "file-ods-contract.json").read_text())
                        technical = {c["name"]: c["data_type"] for c in contract["technicalColumns"]}
                        self.assertEqual(len(current["dts_columns"]), len(old["dts_columns"]))
                        for previous, column in zip(old["dts_columns"], current["dts_columns"]):
                            expected = {k: v for k, v in previous.items() if k != "data_type"}
                            if previous["name"] == "_dts_source_system":
                                expected.pop("default", None)
                            self.assertEqual({k: v for k, v in column.items() if k != "data_type"}, expected)
                            self.assertEqual(column["data_type"], "bigint" if column["name"] == "id"
                                             else technical.get(column["name"], "varchar(500)"))
                        self.assertEqual({name: dtype for dtype, name in re.findall(cast_pattern, after.partition("\n")[2])},
                                         {c["name"]: c["data_type"] for c in current["dts_columns"]})
                        self.assertEqual(current["meta"], builder.rewrite_refs(old["meta"], {}))
                        self.assertEqual(current["tags"], ["ODS", scope])

    def test_metric_codes_partition_without_loss_or_overlap(self):
        with zipfile.ZipFile(BASE / "pjm-dbt-model-20261014.zip") as original:
            before = json.loads(original.read("docs/metric-registry.json"))["metrics"]
        groups = {scope: json.loads((self.prepare(scope) / "docs/metric-registry.json").read_text())["metrics"] for scope in ("pjm", "eqp")}
        self.assertEqual(len(groups["eqp"]), 16)
        self.assertEqual(len(groups["pjm"]), 77)
        self.assertFalse(groups["eqp"].keys() & groups["pjm"].keys())
        self.assertEqual(groups["pjm"] | groups["eqp"], before)

    def test_equipment_planning_overrides_legacy_project_and_finance_hints(self):
        for name, hint in [("biz_dwd_eqp_device", "Domain_Prj"), ("biz_dwd_eqp_payment", "FINANCE"), ("dim_eqp_milestone", None)]:
            with self.subTest(name=name): self.assertEqual(domain_layout.domain_for("eqp", name, hint), "EQP")

    def test_planning_separates_all_downstream_models(self):
        pjm = domain_layout.models_for(ROOT, "pjm")
        eqp = domain_layout.models_for(ROOT, "eqp")
        self.assertEqual((len(pjm), len(eqp)), (63, 19))
        self.assertTrue(all("eqp" not in x["name"] for x in pjm))
        self.assertTrue(all(x["dataDomainCode"] == "EQP" for x in eqp))
        self.assertTrue(all(x["dataMartCode"] == "EQP_MART" for x in eqp if x["modelType"] == "APPLICATION"))

    def test_planning_catalog_treats_equipment_as_an_independent_domain(self):
        domains = json.loads((ROOT / "01-planning/business-categories-and-domains.json").read_text())
        self.assertIn("EQP", {x["code"] for x in domains["dataDomains"]})
        processes = json.loads((ROOT / "01-planning/business-processes.json").read_text())["items"]
        for row in processes:
            if row["code"].startswith("EQP_"):
                self.assertEqual((row["domainPackage"], row["dataDomainCode"]), ("eqp", "EQP"))

    def test_cross_domain_dependency_is_rejected_instead_of_silently_included(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        base = Path(temporary.name)
        (base / "ods").mkdir()
        (base / "ods/pjm-ods-model.zip").write_bytes((BASE / "ods/pjm-ods-model.zip").read_bytes())
        with zipfile.ZipFile(BASE / "pjm-dbt-model-20261014.zip") as original, zipfile.ZipFile(base / "pjm-dbt-model-20261014.zip", "w") as output:
            for entry in original.infolist():
                content = original.read(entry.filename)
                if entry.filename == "target/manifest.json":
                    manifest = json.loads(content)
                    manifest["nodes"]["model.pm_analytics_v3.biz_dwd_eqp_device"]["depends_on"]["nodes"].append("model.pm_analytics_v3.biz_dwd_budget_v2")
                    content = json.dumps(manifest).encode()
                output.writestr(entry, content)
        project = base / "project"; project.mkdir()
        with self.assertRaisesRegex(ValueError, "cross-domain dependency"):
            builder.prepare_project(base, project, "eqp")
