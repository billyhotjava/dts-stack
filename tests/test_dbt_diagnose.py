"""Safety and failure-path tests for the standalone, offline diagnostic collector."""
import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock

SCRIPT = Path(__file__).resolve().parents[1] / 'bin/dts-dbt-diagnose.py'
spec = importlib.util.spec_from_file_location('dbt_diagnose', str(SCRIPT))
diag = importlib.util.module_from_spec(spec)
spec.loader.exec_module(diag)
SECRET = 'do-not-collect-this-private-value'


class DiagnosticTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.report = diag.DiagnosticReport(self.root / 'report.log', 1)
        self.addCleanup(self.temp.cleanup)
        self.addCleanup(self.report.stream.close)

    def records(self):
        self.report.stream.flush()
        return [json.loads(line) for line in self.report.path.read_text().splitlines()]

    def test_markers_retain_cause_without_logging_secrets_or_sql(self):
        text = ('2026-11-06T06:20:00Z password="' + SECRET + '" SELECT token FROM private_table\n'
                '{"status":"FAILED","code":"DBT_RUNTIME_VERIFIER_UNAVAILABLE","token":"' + SECRET + '"}\n'
                'dbt build process exited with code 64; postgresql://user:' + SECRET + '@host/db\n')
        result = diag.log_markers(text)
        self.assertEqual(result[0]['codes'], ['DBT_RUNTIME_VERIFIER_UNAVAILABLE'])
        self.assertEqual(result[1]['dbt_exit_code'], 64)
        output = json.dumps(result)
        for value in (SECRET, 'SELECT', 'private_table', 'postgresql://'):
            self.assertNotIn(value, output)

    def test_marker_tail_retains_last_errors(self):
        markers = diag.log_markers(('Compilation Error\n' * 100) + 'dbt build process exited with code 64')
        self.assertEqual(len(markers), 80)
        self.assertEqual(markers[-1]['dbt_exit_code'], 64)

    def test_report_is_private_and_cannot_overwrite_existing_file(self):
        self.assertEqual(stat.S_IMODE(self.report.path.stat().st_mode), 0o600)
        with self.assertRaises(FileExistsError):
            diag.DiagnosticReport(self.report.path, 1)
        link = self.root / 'link.log'
        link.symlink_to(self.report.path)
        with self.assertRaises(FileExistsError):
            diag.DiagnosticReport(link, 1)

    def test_failed_command_preserves_failure_code_without_raw_output(self):
        result = subprocess.CompletedProcess(['docker'], 1, SECRET,
            '{"status":"FAILED","code":"DBT_RUNTIME_METADATA_INVALID","password":"' + SECRET + '"}')
        with mock.patch.object(diag.subprocess, 'run', return_value=result):
            self.assertIsNone(self.report.command('failed', ['docker']))
        record = self.records()[0]
        self.assertEqual(record['status'], 'INCOMPLETE')
        self.assertEqual(record['data']['returncode'], 1)
        self.assertIn('DBT_RUNTIME_METADATA_INVALID', json.dumps(record))
        self.assertNotIn(SECRET, json.dumps(record))

    def test_timeout_is_incomplete_not_pass_and_never_relays_partial_output(self):
        error = subprocess.TimeoutExpired(['docker'], 1, output=SECRET, stderr=SECRET)
        with mock.patch.object(diag.subprocess, 'run', side_effect=error):
            self.assertIsNone(self.report.command('timeout', ['docker']))
        record = self.records()[0]
        self.assertEqual(record['status'], 'INCOMPLETE')
        self.assertNotIn(SECRET, json.dumps(record))

    def test_probe_error_never_falls_back_to_raw_stdout(self):
        result = subprocess.CompletedProcess([], 0, 'Traceback: password=' + SECRET, '')
        with mock.patch.object(diag.subprocess, 'run', return_value=result):
            self.assertIsNone(self.report.probe('bad_probe', 'dts-dbt', 'pass'))
        self.assertEqual(self.records()[0]['status'], 'INCOMPLETE')
        self.assertNotIn(SECRET, json.dumps(self.records()))

    def test_inputs_are_validated_before_docker_or_log_creation(self):
        for args in (['--job-id', '0'], ['--bundle-checksum', '../outside'],
                     ['--dbt-container', '--privileged'], ['--expected-dbt-image-id', 'old-tag'],
                     ['--timeout', '0'], ['--job-id', '835', '--run-id', 'manual__1']):
            with self.subTest(args=args), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as error:
                    diag.parse_args(args)
                self.assertEqual(error.exception.code, 2)

    def test_env_parser_only_reads_image_declarations_without_evaluating_shell(self):
        (self.root / '.env').write_text('PASSWORD=' + SECRET + '\nIMAGE_DBT=dts-dbt:1.10.0\n'
            'IMAGE_AIRFLOW="dts-airflow-om:2.9.3-om"\nIMAGE_DBT=$(touch BAD)\n')
        values = diag.read_versions(self.root)
        self.assertEqual(values, {'.env:IMAGE_DBT': 'dts-dbt:1.10.0', '.env:IMAGE_AIRFLOW': 'dts-airflow-om:2.9.3-om'})
        self.assertNotIn(SECRET, json.dumps(values))
        self.assertFalse((self.root / 'BAD').exists())

    def test_container_inspection_never_dumps_env_health_output_or_private_labels(self):
        value = {'Id': 'id', 'Image': 'sha256:' + 'a' * 64, 'Created': 'today', 'RestartCount': 0,
            'State': {'Running': True, 'Status': 'running', 'ExitCode': 0, 'StartedAt': 'today',
                      'Health': {'Status': 'healthy', 'Log': [{'Output': SECRET}]}},
            'Config': {'Image': 'dts-dbt:1.10.0', 'Env': ['PASSWORD=' + SECRET], 'Labels': {'private': SECRET}},
            'HostConfig': {}, 'Mounts': []}
        result = subprocess.CompletedProcess([], 0, json.dumps([value]), '')
        with mock.patch.object(diag.subprocess, 'run', return_value=result):
            diag.inspect_container(self.report, 'dts-dbt')
        output = json.dumps(self.records())
        self.assertNotIn(SECRET, output)
        self.assertIn('healthy', output)

    def test_reference_mismatch_is_explicit(self):
        other = self.root / 'reference'
        other.mkdir()
        relative = diag.RUNTIME_FILES[0]
        for root, text in ((self.root, 'old'), (other, 'new')):
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        diag.runtime_hashes(self.report, self.root, other)
        record = self.records()[-1]
        self.assertEqual(record['status'], 'FAIL')
        self.assertIn(relative, record['data']['mismatches'])
        self.assertFalse((self.root / 'services/dts-dbt/profiles').exists())

    def test_partial_reference_does_not_misclassify_generated_macros_as_drift(self):
        reference = self.root / 'reference'
        reference.mkdir()
        for relative in diag.RUNTIME_FILES:
            path = self.root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('installed')
        relative = diag.RUNTIME_FILES[0]
        path = reference / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('installed')
        diag.runtime_hashes(self.report, self.root, reference)
        result = self.records()[-1]
        self.assertEqual(result['status'], 'WARN')
        self.assertEqual(result['data']['mismatches'], [])
        self.assertIn('services/dts-dbt/macros/dts_platform/parse_date_safe.sql', result['data']['reference_unavailable'])

    def test_empty_reference_is_incomplete_instead_of_pass(self):
        reference = self.root / 'reference'
        reference.mkdir()
        diag.runtime_hashes(self.report, self.root, reference)
        self.assertEqual(self.records()[-1]['status'], 'INCOMPLETE')

    def artifact_probe(self, checksum):
        output = io.StringIO()
        probe = diag.ARTIFACT_PROBE.replace('/opt/dbt/.dts-scoped-runs', str(self.root / 'scoped'))
        yaml = SimpleNamespace(safe_load=json.loads, YAMLError=ValueError)
        with mock.patch.dict(os.environ, {'DIAG_CHECKSUM': checksum}), mock.patch.dict('sys.modules', {'yaml': yaml}), contextlib.redirect_stdout(output):
            exec(compile(probe, '<artifact-probe-test>', 'exec'), {'log_markers': diag.log_markers})
        return json.loads(output.getvalue().split('DTS_DIAG_JSON=')[1])

    def test_artifacts_are_read_without_sql_or_error_messages(self):
        checksum = 'a' * 64
        project = self.root / 'scoped' / ('candidate-' + checksum)
        (project / 'target').mkdir(parents=True)
        (project / 'dbt_project.yml').write_text(json.dumps({'vars': {'dts_structure_build':
            {'purpose': 'STRUCTURE_BUILD', 'schemaVersion': 1, 'mode': 'CREATE_ONLY'}}}))
        (project / 'target/manifest.json').write_text(json.dumps({'nodes': {'private': {'raw_code': SECRET}}, 'metadata': {}}))
        (project / 'target/run_results.json').write_text(json.dumps({'results': [{'status': 'error', 'message': SECRET}]}))
        value = self.artifact_probe(checksum)
        self.assertFalse(value['checksum_matches'])
        self.assertTrue(value['structure_build_marker_valid'])
        self.assertEqual(value['artifacts']['run_results.json']['statuses'], {'error': 1})
        self.assertNotIn(SECRET, json.dumps(value))

    def test_symlinked_candidate_is_reported_without_following_it(self):
        checksum = 'b' * 64
        (self.root / 'scoped').mkdir()
        private = self.root / 'private'
        private.mkdir()
        (private / 'dbt_project.yml').write_text(SECRET)
        (self.root / 'scoped' / ('candidate-' + checksum)).symlink_to(private)
        value = self.artifact_probe(checksum)
        self.assertTrue(value['symlink'])
        self.assertNotIn('actual_checksum', value)
        self.assertNotIn(SECRET, json.dumps(value))

    def test_missing_job_never_selects_latest_run(self):
        self.assertNotIn('.order_by(DagRun', diag.AIRFLOW_PROBE)
        self.assertNotIn('.first()', diag.AIRFLOW_PROBE)
        self.assertIn("session.execute(text('SET TRANSACTION READ ONLY'))", diag.AIRFLOW_PROBE)
        self.assertIn("if len(matches) != 1:", diag.AIRFLOW_PROBE)
        self.assertNotIn('xcom_pull', diag.AIRFLOW_PROBE)

    def test_embedded_probes_compile_without_running_business_operations(self):
        for code in (diag.DBT_PROBE, diag.ARTIFACT_PROBE, diag.AIRFLOW_PROBE):
            compile(code, '<probe>', 'exec')
            for forbidden in ('dbt build', 'dbt run', 'docker restart', '.write_text(', '.write_bytes(', 'pip install'):
                self.assertNotIn(forbidden, code)


    def test_latest_project_requires_explicit_opt_in_without_a_run_identity(self):
        self.assertFalse(diag.parse_args([]).latest_project)
        self.assertTrue(diag.parse_args(['--latest-project']).latest_project)
        for flags in (['--job-id', '835'], ['--run-id', 'manual__1'], ['--bundle-checksum', 'a' * 64]):
            with self.subTest(flags=flags), contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit):
                    diag.parse_args(['--latest-project'] + flags)

    def test_latest_project_ignores_symlinks_and_invalid_names(self):
        scoped = self.root / 'scoped'
        scoped.mkdir()
        older = scoped / ('candidate-' + 'a' * 64)
        newer = scoped / ('candidate-' + 'b' * 64)
        older.mkdir()
        newer.mkdir()
        os.utime(older, (1, 1))
        os.utime(newer, (2, 2))
        (scoped / ('candidate-' + 'c' * 64)).symlink_to(newer)
        (scoped / 'candidate-private-name').mkdir()
        probe = diag.LATEST_PROJECT_PROBE.replace('/opt/dbt/.dts-scoped-runs', str(scoped))
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            exec(compile(probe, '<latest-project-test>', 'exec'), {})
        value = json.loads(output.getvalue().split('DTS_DIAG_JSON=')[1])
        self.assertEqual(value['checksum'], 'b' * 64)
        self.assertEqual(value['candidate_count'], 2)
        self.assertNotIn('private-name', json.dumps(value))

    def test_precheck_structure_marker_only_blocks_run_empty(self):
        checksum = 'd' * 64
        project = self.root / 'scoped' / ('candidate-' + checksum)
        project.mkdir(parents=True)
        (project / 'dbt_project.yml').write_text('{}')
        value = self.artifact_probe(checksum)
        diag.claude_project_prechecks(self.report, value, 'build')
        marker = self.records()[-1]
        self.assertEqual(marker['status'], 'INFO')
        self.assertFalse(marker['data']['valid'])
        diag.claude_project_prechecks(self.report, value, 'run-empty')
        self.assertEqual(self.records()[-1]['status'], 'FAIL')
        self.assertEqual(self.records()[-1]['data']['possible_error_code'], 'MODEL_STRUCTURE_PROJECT_OBSOLETE')

    def test_precheck_reports_missing_project_without_claiming_checksum_pass(self):
        value = self.artifact_probe('e' * 64)
        diag.claude_project_prechecks(self.report, value, 'build')
        record = self.records()[-1]
        self.assertEqual(record['status'], 'FAIL')
        self.assertEqual(record['data']['possible_error_code'], 'DBT_MANAGED_PROJECT_UNAVAILABLE')
        self.assertNotIn('precheck_project_checksum', json.dumps(self.records()))

    def test_precheck_runtime_mount_failure_and_empty_lease_directory(self):
        probe = {'files': {'/opt/dbt/run-model-build.sh': {'supports_run_empty': True}},
            'flock_available': True, 'mounts': [{'path': '/opt/dbt', 'flags': ['rw']}],
            'profile_root_exists': True, 'runtime_root_entry_count': 0, 'runtime_lease_directories': []}
        diag.claude_runtime_prechecks(self.report, probe, 'build')
        records = {r['section']: r for r in self.records()}
        self.assertEqual(records['precheck_container_mount:/run/dts-dbt-runtime']['status'], 'FAIL')
        self.assertEqual(records['precheck_container_mount:/run/dts-dbt-runtime']['data']['possible_error_code'], 'DBT_MANAGED_MOUNT_INVALID')
        self.assertEqual(records['precheck_runtime_directory']['status'], 'INFO')
        self.assertEqual(records['precheck_runtime_directory']['data']['entry_count'], 0)



    def test_kysec_only_collects_status_without_attributing_failure_or_leaking_output(self):
        result = subprocess.CompletedProcess([], 0, 'KySec status: Enabled\npassword=' + SECRET, '')
        with mock.patch.object(diag.shutil, 'which', return_value='/usr/bin/getstatus'), mock.patch.object(diag.subprocess, 'run', return_value=result):
            diag.collect_kysec_status(self.report)
        record = self.records()[-1]
        self.assertEqual(record['status'], 'INFO')
        self.assertEqual(record['data']['status'], 'enabled')
        self.assertNotIn(SECRET, json.dumps(self.records()))

    def test_kysec_unrecognized_output_is_incomplete(self):
        result = subprocess.CompletedProcess([], 0, SECRET, '')
        with mock.patch.object(diag.shutil, 'which', return_value='/usr/bin/getstatus'), mock.patch.object(diag.subprocess, 'run', return_value=result):
            diag.collect_kysec_status(self.report)
        self.assertEqual(self.records()[-1]['status'], 'INCOMPLETE')
        self.assertNotIn(SECRET, json.dumps(self.records()))

    def test_deployment_mode_reader_does_not_evaluate_or_dump_env(self):
        (self.root / '.env').write_text('LEGACY_STACK=true\nDEPLOY_MODE=legacy\nPASSWORD=' + SECRET + '\nIMAGE_DBT=private-value\n')
        self.assertEqual(diag.read_deployment_mode(self.root), {'LEGACY_STACK': 'true', 'DEPLOY_MODE': 'legacy'})



    def test_run_group_layout_never_falls_back_to_legacy_bundle_results(self):
        checksum = 'f' * 64
        group = '10000000-0000-4000-8000-000000000001'
        project = self.root / 'scoped' / ('candidate-' + checksum)
        (project / 'target').mkdir(parents=True)
        (project / 'dbt_project.yml').write_text('{}')
        (project / 'target/run_results.json').write_text(json.dumps({'results': [{'status': 'success', 'message': SECRET}]}))
        wrapper = self.root / 'wrapper.sh'
        wrapper.write_text('output=.dts-run-artifacts')
        probe = diag.ARTIFACT_PROBE.replace('/opt/dbt/.dts-scoped-runs', str(self.root / 'scoped'))
        probe = probe.replace('/opt/dbt/run-model-build.sh', str(wrapper)).replace('/opt/dbt/.dts-run-artifacts', str(self.root / 'outputs'))
        output = io.StringIO()
        yaml = SimpleNamespace(safe_load=json.loads, YAMLError=ValueError)
        with mock.patch.dict(os.environ, {'DIAG_CHECKSUM': checksum, 'DIAG_RUN_GROUP': group}), mock.patch.dict('sys.modules', {'yaml': yaml}), contextlib.redirect_stdout(output):
            exec(compile(probe, '<run-artifact-probe-test>', 'exec'), {'log_markers': diag.log_markers})
        value = json.loads(output.getvalue().split('DTS_DIAG_JSON=')[1])
        self.assertEqual(value['artifact_layout'], 'run-group')
        self.assertEqual(value['run_output_group'], group)
        self.assertEqual(value['artifacts']['run_results.json']['error_type'], 'FileNotFoundError')
        self.assertNotIn(SECRET, json.dumps(value))



if __name__ == '__main__':
    unittest.main()
