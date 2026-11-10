"""Regressions for packaging the edited PJM source instead of the legacy ZIP."""
import base64
import importlib.util
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(TOOLS), str(TOOLS / 'generators'), str(TOOLS / 'validators')]
spec = importlib.util.spec_from_file_location('pjm_builder', TOOLS / 'generators/pjm/build_integrated_package.py')
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)
import deliver_model_packages as delivery


class PjmCurrentSourceTest(unittest.TestCase):
    def test_current_project_keeps_fixed_sql_and_excludes_old_artifacts(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / 'source'
            for directory in ['models/dwd', 'target', 'logs', 'macros']:
                (source / directory).mkdir(parents=True)
            sql = "select cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time\n"
            (source / 'models/dwd/biz_dwd_budget_v2.sql').write_text(sql)
            (source / 'dbt_project.yml').write_text('name: pm_analytics_v3\n')
            (source / 'package-contract.yml').write_text('version: 1\n')
            (source / 'ods-tables.json').write_text(json.dumps({'tables': [], 'fileLandingContract': {}}))
            (source / 'target/manifest.json').write_text('stale manifest')
            (source / 'logs/dbt.log').write_text('stale log')
            original_readme = b'Original current PJM documentation\n'
            metadata = json.dumps({'base64': base64.b64encode(original_readme).decode()})
            (source / 'index.html').write_text('<script id="document-source">' + metadata + '</script>')
            (source / 'package-build-evidence.json').write_text('stale evidence')
            project = root / 'prepared'
            landing = {'sourceCommit': 'build-sha', 'sourceHashes': {}, 'landingSql': {}}
            with patch.object(builder, 'require_contract', return_value=landing) as require:
                original, contract, _, _ = builder.prepare_project(root / 'missing-legacy', project, 'pjm', source)
            self.assertEqual((project / 'models/dwd/biz_dwd_budget_v2.sql').read_text(), sql)
            self.assertEqual(contract, {'version': 1})
            self.assertEqual({n['name'] for n in original['nodes'].values()}, {'biz_dwd_budget_v2'})
            for name in ['target', 'logs', 'index.html', 'package-build-evidence.json']:
                self.assertFalse((project / name).exists(), name)
            self.assertEqual((project / 'README.md').read_bytes(), original_readme)
            require.assert_called_once_with()
            self.assertEqual(json.loads((project / 'file-ods-contract.json').read_text())['sourceCommit'], 'build-sha')

    def test_current_project_rejects_other_domain_identity(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / 'source'
            source.mkdir()
            (source / 'dbt_project.yml').write_text('name: eqp_analytics_v1\n')
            with self.assertRaisesRegex(ValueError, 'identity'):
                builder.prepare_project(root, root / 'prepared', 'pjm', source)

    def test_delivery_version_selects_correct_asset_tree(self):
        for version in ['v2.2.3', 'v2.2.4']:
            with self.subTest(version=version), tempfile.TemporaryDirectory() as temporary:
                repo = Path(temporary)
                assets = repo / 'worklog' / version / 's10/datagovernance'
                (assets / '06-delivery').mkdir(parents=True)
                path = assets / '06-delivery/delivery-manifest.json'
                path.write_text(json.dumps({'files': [], 'modelPackages': {}}))
                argv = ['deliver', '--package-date', '20261110', '--source-dir', str(repo), '--domain', 'pjm']
                if version == 'v2.2.4':
                    argv += ['--asset-version', version]
                with patch.object(delivery, '_ASSET_REPO', repo), patch.object(delivery, 'IT', assets), \
                     patch.object(sys, 'argv', argv), \
                     patch.object(delivery, 'deliver', return_value={'sourceCommit': 'a' * 40}) as deliver, \
                     redirect_stdout(io.StringIO()):
                    delivery.main()
                    self.assertEqual(delivery.IT, assets)
                    deliver.assert_called_once()
                self.assertEqual(json.loads(path.read_text())['recordDate'], '2026-11-10')


if __name__ == '__main__':
    unittest.main()
