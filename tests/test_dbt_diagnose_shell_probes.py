"""Developer-side regression tests for Python probes embedded in the Shell collector.

The delivered Shell command does not execute Python on the host. These tests run
only in the source/test environment and never contact Docker or an Airflow DB.
"""
import ast
import contextlib
import io
import json
import os
from pathlib import Path
import re
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock


SCRIPT = Path(__file__).resolve().parents[1] / 'bin/dts-dbt-diagnose.sh'
SECRET = 'private-diagnostic-fixture-secret'
CHECKSUM = 'a' * 64
RUN_GROUP = '10000000-0000-4000-8000-000000000001'


def embedded_code():
    script = SCRIPT.read_text()
    return script.split("<<'DTS_CONTAINER_PY'\n", 1)[1].split('\nDTS_CONTAINER_PY\n', 1)[0]


def load_helpers():
    tree = ast.parse(embedded_code(), filename=str(SCRIPT))
    # The final try block invokes collect at the container's diagnostic boundary.
    # Loading definitions alone lets each test supply a controlled probe fixture.
    if not isinstance(tree.body[-1], ast.Try):
        raise AssertionError('Expected the embedded diagnostic boundary at the end')
    tree.body.pop()
    namespace = {}
    exec(compile(tree, str(SCRIPT), 'exec'), namespace)
    return namespace


class ShellProbeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.helpers = load_helpers()

    def execute_probe(self, code, environment):
        output = io.StringIO()
        yaml = SimpleNamespace(safe_load=json.loads, YAMLError=ValueError)
        scope = {'log_markers': self.helpers['log_markers'], 're': re}
        with mock.patch.dict(os.environ, environment, clear=True), \
                mock.patch.dict('sys.modules', {'yaml': yaml}), \
                contextlib.redirect_stdout(output):
            try:
                exec(compile(code, '<container-probe-fixture>', 'exec'), scope)
            except SystemExit as error:
                if error.code not in (0, None):
                    raise
        lines = [line[len('DTS_DIAG_JSON='):] for line in output.getvalue().splitlines()
                 if line.startswith('DTS_DIAG_JSON=')]
        return json.loads(lines[-1])

    def artifact_probe(self, run_group=''):
        code = self.helpers['PROBES']['artifacts']
        for original, replacement in (
                ('/opt/dbt/.dts-scoped-runs', str(self.root / 'scoped')),
                ('/opt/dbt/.dts-run-artifacts', str(self.root / 'outputs')),
                ('/opt/dbt/run-model-build.sh', str(self.root / 'wrapper.sh'))):
            code = code.replace(original, replacement)
        return self.execute_probe(code, {'DIAG_CHECKSUM': CHECKSUM, 'DIAG_RUN_GROUP': run_group})

    def create_project(self):
        project = self.root / 'scoped' / ('candidate-' + CHECKSUM)
        project.mkdir(parents=True)
        (project / 'dbt_project.yml').write_text('{}')
        return project

    def test_embedded_program_and_all_probes_compile(self):
        compile(embedded_code(), str(SCRIPT), 'exec')
        for name, code in self.helpers['PROBES'].items():
            with self.subTest(probe=name):
                compile(code, '<container-' + name + '>', 'exec')
                for forbidden in ('dbt build', 'dbt run', 'docker restart',
                                  '.write_text(', '.write_bytes(', 'pip install', 'xcom_pull'):
                    self.assertNotIn(forbidden, code)

    def test_markers_keep_failure_evidence_without_sql_or_password(self):
        raw = ('2026-11-07T12:00:00Z password=' + SECRET + ' SELECT token FROM private_table\n'
               '{"status":"FAILED","code":"DBT_RUNTIME_VERIFIER_UNAVAILABLE","token":"' + SECRET + '"}\n'
               'dbt build process exited with code 64 postgresql://user:' + SECRET + '@host/db\n')
        markers = self.helpers['log_markers'](raw)
        self.assertEqual(markers[0]['codes'], ['DBT_RUNTIME_VERIFIER_UNAVAILABLE'])
        self.assertEqual(markers[1]['dbt_exit_code'], 64)
        result = json.dumps(markers)
        for value in (SECRET, 'SELECT', 'private_table', 'postgresql://'):
            self.assertNotIn(value, result)

    def test_missing_exact_job_is_read_only_and_never_chooses_latest(self):
        session = mock.MagicMock()
        query = mock.MagicMock()
        query.filter.return_value = query
        query.all.return_value = []
        session.query.return_value = query
        create_session = mock.MagicMock()
        create_session.return_value.__enter__.return_value = session
        modules = {
            'sqlalchemy': SimpleNamespace(text=lambda statement: statement),
            'airflow.configuration': SimpleNamespace(conf=mock.Mock()),
            'airflow.models.dagrun': SimpleNamespace(DagRun=mock.Mock()),
            'airflow.models.taskinstance': SimpleNamespace(TaskInstance=mock.Mock()),
            'airflow.utils.log.file_task_handler': SimpleNamespace(FileTaskHandler=mock.Mock()),
            'airflow.utils.session': SimpleNamespace(create_session=create_session),
        }
        with mock.patch.dict('sys.modules', modules):
            result = self.execute_probe(self.helpers['PROBES']['airflow'], {'DIAG_JOB': '835'})
        self.assertEqual(result, {'matching_tasks': 0, 'identity_unresolved': True})
        session.execute.assert_called_once_with('SET TRANSACTION READ ONLY')
        session.query.assert_called_once()
        query.order_by.assert_not_called()
        query.first.assert_not_called()
        query.one.assert_not_called()

    def test_probe_local_names_cannot_replace_identity_output_helper(self):
        result = {'run': {'bundleChecksum': CHECKSUM, 'pipelineRunGroupId': RUN_GROUP}, 'tasks': []}
        self.helpers['PROBES']['airflow'] = (
            "value = 'collision'\n"
            "print('DTS_DIAG_JSON=' + " + repr(json.dumps(result)) + ')\n')
        output = io.StringIO()
        with mock.patch.dict(os.environ, {'DIAG_PROBE': 'airflow'}, clear=True), \
                contextlib.redirect_stdout(output):
            self.helpers['collect']()
        lines = output.getvalue().splitlines()
        self.assertIn('DTS_DIAG_VALUE\tCHECKSUM\t' + CHECKSUM, lines)
        self.assertIn('DTS_DIAG_VALUE\tRUN_GROUP\t' + RUN_GROUP, lines)
        self.assertTrue(any(line.startswith('DTS_DIAG_EVENT\tINFO\tassociated_task_failures\t') for line in lines))
        self.assertTrue(callable(self.helpers['value']))

    def test_run_group_layout_requires_identity_before_reading_legacy_target(self):
        project = self.create_project()
        (project / 'target').mkdir()
        (project / 'target/run_results.json').write_text(json.dumps({
            'results': [{'status': 'success', 'message': SECRET}]}))
        (self.root / 'wrapper.sh').write_text('output=.dts-run-artifacts\n')
        result = self.artifact_probe()
        self.assertTrue(result['run_identity_required'])
        self.assertEqual(result['artifacts'], {})
        self.assertNotIn(SECRET, json.dumps(result))

    def test_run_group_layout_does_not_use_successful_legacy_result(self):
        project = self.create_project()
        (project / 'target').mkdir()
        (project / 'target/run_results.json').write_text(json.dumps({
            'results': [{'status': 'success', 'message': SECRET}]}))
        (self.root / 'wrapper.sh').write_text('output=.dts-run-artifacts\n')
        result = self.artifact_probe(RUN_GROUP)
        self.assertEqual(result['artifact_layout'], 'run-group')
        self.assertEqual(result['run_output_group'], RUN_GROUP)
        self.assertEqual(result['artifacts']['run_results.json']['error_type'], 'FileNotFoundError')
        self.assertNotIn(SECRET, json.dumps(result))

    def test_symlinked_candidate_is_reported_without_reading_private_files(self):
        private = self.root / 'private'
        private.mkdir()
        (private / 'dbt_project.yml').write_text(SECRET)
        scoped = self.root / 'scoped'
        scoped.mkdir()
        (scoped / ('candidate-' + CHECKSUM)).symlink_to(private)
        result = self.artifact_probe()
        self.assertTrue(result['symlink'])
        self.assertNotIn('actual_checksum', result)
        self.assertNotIn(SECRET, json.dumps(result))

    def test_artifact_content_and_error_text_are_not_reported(self):
        project = self.create_project()
        (project / 'target').mkdir()
        (project / 'target/manifest.json').write_text(json.dumps({
            'nodes': {'private-model': {'raw_code': SECRET}}, 'metadata': {}}))
        (project / 'target/run_results.json').write_text(json.dumps({
            'results': [{'status': 'error', 'message': SECRET}]}))
        result = self.artifact_probe()
        self.assertEqual(result['artifacts']['run_results.json']['statuses'], {'error': 1})
        self.assertTrue(result['artifacts']['manifest.json']['nodes_type_valid'])
        self.assertNotIn(SECRET, json.dumps(result))


if __name__ == '__main__':
    unittest.main()
