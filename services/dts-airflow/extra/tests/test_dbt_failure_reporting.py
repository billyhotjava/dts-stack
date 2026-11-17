import io
import sys
from types import SimpleNamespace
import unittest
from unittest import mock

from test_dbt_task_factory import FakeProcess, load_factory


class DbtFailureReportingTest(unittest.TestCase):
    def setUp(self):
        class AirflowSkipException(Exception):
            pass
        exceptions = mock.patch.dict(sys.modules, {
            "airflow.exceptions": SimpleNamespace(AirflowSkipException=AirflowSkipException)
        })
        exceptions.start()
        self.addCleanup(exceptions.stop)
        self.factory = load_factory()
        control = mock.patch.object(self.factory, '_run_control', return_value={'cancelRequested': False})
        control.start()
        self.addCleanup(control.stop)
        self.runtime = {
            'pipelineRunGroupId': '10000000-0000-0000-0000-000000000001',
            'runPurpose': 'RELEASE_BUILD', 'projectBundleChecksum': 'a' * 64,
            'selector': 'model_a', 'targetName': 'dev',
            'profileLeaseId': '20000000-0000-0000-0000-000000000002',
            'expiresAt': '2099-07-30T12:00:00Z', 'credentialVersionRef': 'sha256:' + 'b' * 64,
            'dbtCommand': 'run-empty', 'executionBudget': {'timeoutSeconds': 3600, 'threads': 4},
        }
        self.receipt = {key: self.runtime[key] for key in ('pipelineRunGroupId', 'projectBundleChecksum')}
        self.receipt.update(exitCode=64, errorCode='DBT_RUNTIME_VERIFIER_UNAVAILABLE')

    def set_purpose(self, purpose):
        self.runtime['dbtCommand'] = 'run' if purpose == 'OPERATIONAL_RUN' else 'run-empty'
        if purpose == 'OPERATIONAL_RUN':
            self.runtime['executionPlan'] = {'id': '30000000-0000-0000-0000-000000000003', 'checksum': 'c' * 64,
                                             'mode': 'INITIALIZE', 'expiresAt': '2099-01-01T00:00:00Z'}
        else:
            self.runtime.pop('executionPlan', None)

    def task(self, receipt):
        ti = mock.Mock()
        ti.xcom_pull.side_effect = lambda task_ids, key=None: receipt if key else self.runtime
        return ti

    def test_startup_failure_reaches_the_task_exception_and_typed_receipt(self):
        ti = self.task(None)
        process = FakeProcess([64], output='{"status":"FAILED","code":"DBT_RUNTIME_VERIFIER_UNAVAILABLE","password":"private"}\n')
        with mock.patch.object(self.factory, '_require_dbt_runtime_container', return_value='a' * 64), \
             mock.patch.object(self.factory, '_platform_request', return_value={
                 'profileLeaseId': self.runtime['profileLeaseId'], 'expiresAt': '2099-07-30T12:00:00Z'}), \
             mock.patch.object(self.factory.subprocess, 'Popen', return_value=process), \
             mock.patch.object(self.factory, '_stop_dbt_execution'), \
             self.assertLogs('dts_runtime.dbt_task_factory', 'INFO') as logs:
            with self.assertRaises(self.factory.DbtBuildProcessError) as error:
                self.factory._dbt_build_task(ti=ti)
        self.assertEqual(error.exception.failure_code, self.receipt['errorCode'])
        ti.xcom_push.assert_called_once_with(key=self.factory._DBT_FAILURE_XCOM_KEY, value=self.receipt)
        self.assertNotIn('private', '\n'.join(logs.output))

    def test_log_redacts_json_prefixed_env_uri_and_authorization(self):
        output = '{"password":"json-private","DTS_SERVICE_TOKEN":"env-private"}\npostgresql://user:uri-private@db/test\nAuthorization: Bearer bearer-private\n'
        with self.assertLogs('dts_runtime.dbt_task_factory', 'INFO') as logs:
            self.factory._DbtOutputRelay(io.StringIO(output)).start().finish()
        text = '\n'.join(logs.output)
        for secret in ('json-private', 'env-private', 'uri-private', 'bearer-private'):
            self.assertNotIn(secret, text)
        self.assertIn('db/test', text)

    def test_escaped_json_credentials_are_fully_redacted(self):
        import json
        output = json.dumps({'password': 'escaped"private', 'token': 'part\\private'}) + '\n'
        with self.assertLogs('dts_runtime.dbt_task_factory', 'INFO') as logs:
            self.factory._DbtOutputRelay(io.StringIO(output)).start().finish()
        self.assertNotIn('private', '\n'.join(logs.output))

    def test_startup_failure_does_not_sync_stale_artifacts(self):
        from airflow.exceptions import AirflowSkipException
        ti = self.task(self.receipt)
        dag = SimpleNamespace(get_task_instance=lambda **kw: SimpleNamespace(state='failed'))
        with mock.patch.object(self.factory, '_platform_request') as request:
            with self.assertRaises(AirflowSkipException):
                self.factory._sync_manifest_and_probe_task(ti=ti, dag_run=dag)
        request.assert_not_called()

    def test_verifier_exit_one_is_still_a_startup_failure(self):
        from airflow.exceptions import AirflowSkipException
        receipt = dict(self.receipt, exitCode=1, errorCode='DBT_RUNTIME_DEPENDENCY_CHECK_FAILED')
        dag = SimpleNamespace(get_task_instance=lambda **kw: SimpleNamespace(state='failed'))
        with mock.patch.object(self.factory, '_platform_request') as request:
            with self.assertRaises(AirflowSkipException):
                self.factory._sync_manifest_and_probe_task(ti=self.task(receipt), dag_run=dag)
        request.assert_not_called()

    def test_model_execution_failure_still_collects_per_model_artifacts(self):
        receipt = dict(self.receipt, exitCode=1, errorCode=None)
        dag = SimpleNamespace(get_task_instance=lambda **kw: SimpleNamespace(state='failed'))
        with mock.patch.object(self.factory, '_platform_request') as request:
            self.factory._sync_manifest_and_probe_task(ti=self.task(receipt), dag_run=dag)
        self.assertTrue(request.call_args.args[0].endswith('/sync-probe'))

    def test_finalizer_reports_original_code_for_release_and_operational_runs(self):
        for purpose, owner in [('RELEASE_BUILD', 'materialization'), ('OPERATIONAL_RUN', 'execution-bindings')]:
            with self.subTest(purpose=purpose):
                self.runtime['runPurpose'] = purpose
                self.set_purpose(purpose)
                ti = self.task(self.receipt)
                dag = SimpleNamespace(get_task_instances=lambda: [
                    SimpleNamespace(task_id='prepare_runtime', state='success'),
                    SimpleNamespace(task_id='dbt_build', state='failed'),
                    SimpleNamespace(task_id='sync_manifest_and_probe', state='skipped')])
                with mock.patch.object(self.factory, '_platform_request', return_value={}) as request, \
                     mock.patch.object(self.factory, '_stop_dbt_execution'):
                    with self.assertRaisesRegex(RuntimeError, 'upstream task failed'):
                        self.factory._finalize_task(ti=ti, dag_run=dag)
                call = request.call_args_list[0]
                self.assertIn('/' + owner + '/run-groups/', call.args[0])
                expected = {'outcome': 'FAILED', 'dbtFailure': self.receipt}
                if purpose == 'OPERATIONAL_RUN': expected['stoppedLeaseId'] = self.runtime['profileLeaseId']
                self.assertEqual(call.kwargs['payload'], expected)

    def test_invalid_optional_receipt_still_finalizes_the_failed_run(self):
        for receipt in [dict(self.receipt, errorCode='password=private'),
                        dict(self.receipt, projectBundleChecksum='c' * 64), {'bad': 'private'}]:
            for purpose in ['RELEASE_BUILD', 'OPERATIONAL_RUN']:
                with self.subTest(receipt=receipt, purpose=purpose):
                    self.runtime['runPurpose'] = purpose
                    self.set_purpose(purpose)
                    dag = SimpleNamespace(get_task_instances=lambda: [
                        SimpleNamespace(task_id='dbt_build', state='failed')])
                    with mock.patch.object(self.factory, '_platform_request', return_value={}) as request, \
                         mock.patch.object(self.factory, '_stop_dbt_execution'), \
                         self.assertLogs('dts_runtime.dbt_task_factory', 'WARNING') as logs:
                        with self.assertRaisesRegex(RuntimeError, 'upstream task failed'):
                            self.factory._finalize_task(ti=self.task(receipt), dag_run=dag)
                    expected = {'outcome': 'FAILED'}
                    if purpose == 'OPERATIONAL_RUN': expected['stoppedLeaseId'] = self.runtime['profileLeaseId']
                    self.assertEqual(request.call_args_list[0].kwargs['payload'], expected)
                    self.assertNotIn('private', '\n'.join(logs.output))

    def test_failed_process_without_artifacts_skips_sync_and_keeps_its_code(self):
        from airflow.exceptions import AirflowSkipException
        receipt = dict(self.receipt, exitCode=2, errorCode='DBT_PROCESS_NO_ARTIFACTS')
        dag = SimpleNamespace(get_task_instance=lambda **kw: SimpleNamespace(state='failed'))
        with mock.patch.object(self.factory, '_platform_request') as request:
            with self.assertRaises(AirflowSkipException):
                self.factory._sync_manifest_and_probe_task(ti=self.task(receipt), dag_run=dag)
        request.assert_not_called()

    def test_failure_receipt_from_another_run_is_rejected(self):
        receipt = dict(self.receipt, projectBundleChecksum='c' * 64)
        with self.assertRaisesRegex(ValueError, 'does not match this run'):
            self.factory._read_dbt_failure(self.task(receipt), self.runtime)

    def test_failure_code_cannot_carry_free_text(self):
        receipt = dict(self.receipt, errorCode='password=private')
        with self.assertRaisesRegex(ValueError, 'code is invalid'):
            self.factory._read_dbt_failure(self.task(receipt), self.runtime)

    def test_receipt_store_failure_does_not_replace_original_process_error(self):
        ti = self.task(None)
        ti.xcom_push.side_effect = RuntimeError('database unavailable')
        process = FakeProcess([64], output='{"status":"FAILED","code":"DBT_RUNTIME_VERIFIER_UNAVAILABLE"}\n')
        with mock.patch.object(self.factory, '_require_dbt_runtime_container', return_value='a' * 64), \
             mock.patch.object(self.factory, '_platform_request', return_value={
                 'profileLeaseId': self.runtime['profileLeaseId'], 'expiresAt': '2099-07-30T12:00:00Z'}), \
             mock.patch.object(self.factory.subprocess, 'Popen', return_value=process), \
             mock.patch.object(self.factory, '_stop_dbt_execution'):
            with self.assertRaises(self.factory.DbtBuildProcessError) as error:
                self.factory._dbt_build_task(ti=ti)
        self.assertEqual(error.exception.returncode, 64)
