import ast
from contextlib import redirect_stdout, redirect_stderr
from copy import deepcopy
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).with_name('reset-pjm-import.sh')
program = SCRIPT.read_text().split("<<'PY'\n", 1)[1].rsplit('\nPY', 1)[0]
tree = ast.parse(program)
# Import functions without executing an older script's top-level Docker commands.
nodes = [n for n in tree.body if isinstance(n, (ast.Import, ast.ImportFrom, ast.FunctionDef))]
nodes += [n for n in tree.body if isinstance(n, ast.Assign)
          and all(isinstance(t, ast.Name) and t.id in {'RELEASED', 'CLOSABLE', 'LABEL', 'UUID_RE', 'QUALITY_CANCEL_IMAGES'} for t in n.targets)]
namespace = {'__name__': 'pjm_reset_test'}
tree.body = nodes
exec(compile(tree, 'embedded-pjm-reset', 'exec'), namespace)

PLAN = '50a35736-2f31-4249-93ce-5328177e9783'
MODEL = '11111111-1111-4111-8111-111111111111'
OTHER = '22222222-2222-4222-8222-222222222222'
CANDIDATE = '33333333-3333-4333-8333-333333333333'
RESET = '44444444-4444-4444-8444-444444444444'
NEW_IMAGE = 'sha256:1ed0027864f2b421ec6a16902c495e2423573f81142846ca857ade733111ff30'


def candidate(status='DRAFT', only_scope=True, archived=False):
    return {'id': CANDIDATE, 'status': status, 'version': 1, 'models': ['ods_budget_v2'],
            'only_scope': only_scope, 'all_scope_archived': archived, 'outside_models': [] if only_scope else ['foreign_model']}


class ResetRulesTest(unittest.TestCase):
    def test_mixed_candidate_never_closes_or_retires(self):
        for status in ['DRAFT', 'QUALITY_RUNNING', 'QUALITY_PASSED', 'PUBLISHED']:
            self.assertEqual(namespace['classify'](candidate(status, False, True), NEW_IMAGE)[0], 'manual')

    def test_running_image_id_controls_quality_cancel(self):
        self.assertEqual(namespace['classify'](candidate('QUALITY_RUNNING'), NEW_IMAGE)[0], 'close')
        self.assertEqual(namespace['classify'](candidate('QUALITY_RUNNING'), 'sha256:old')[0], 'manual')

    def test_archive_not_required_for_drafts(self):
        self.assertEqual(namespace['classify'](candidate(), NEW_IMAGE)[0], 'close')

    def test_published_candidates_need_manual_rollback_until_archived(self):
        self.assertEqual(namespace['classify'](candidate('PUBLISHED'), NEW_IMAGE)[0], 'manual')
        self.assertEqual(namespace['classify'](candidate('PUBLISHED', archived=True), NEW_IMAGE)[0], 'auto')

    def test_real_build_is_never_cancelled(self):
        for status in ['BUILDING', 'PUBLISHING', 'APPROVED', 'PARTIAL']:
            self.assertEqual(namespace['classify'](candidate(status), NEW_IMAGE)[0], 'manual')

    def test_preview_must_match_exact_scope(self):
        preview = {'items': [{'modelSpecId': MODEL}], 'scopeChecksum': 'abc', 'blockers': []}
        namespace['validate_preview'](preview, {MODEL}, set())
        for changed in [
            dict(preview, items=[]), dict(preview, items=[{'modelSpecId': OTHER}]),
            dict(preview, items=[{'modelSpecId': MODEL}, {'modelSpecId': OTHER}]),
            dict(preview, items=[{'modelSpecId': MODEL}, {'modelSpecId': MODEL}]),
            dict(preview, scopeChecksum='')]:
            with self.assertRaises(SystemExit):
                namespace['validate_preview'](changed, {MODEL}, set())

    def test_preview_requires_blocker_list(self):
        with self.assertRaises(SystemExit):
            namespace['validate_preview']({'items': [{'modelSpecId': MODEL}], 'scopeChecksum': 'abc'}, {MODEL}, set())

    def test_only_expected_cancel_blockers_are_allowed_before_cancel(self):
        preview = {'items': [{'modelSpecId': MODEL}], 'scopeChecksum': 'abc',
                   'blockers': [{'code': 'MODEL_IMPORT_RESET_ACTIVE_CANDIDATE', 'candidateId': CANDIDATE, 'modelSpecId': MODEL}]}
        namespace['validate_preview'](preview, {MODEL}, {CANDIDATE})
        for blocker in [
            {'code': 'MODEL_IMPORT_RESET_EXECUTION_BINDING', 'modelSpecId': MODEL},
            {'code': 'MODEL_IMPORT_RESET_ACTIVE_CANDIDATE', 'candidateId': OTHER, 'modelSpecId': MODEL}]:
            with self.assertRaises(SystemExit):
                namespace['validate_preview'](dict(preview, blockers=[blocker]), {MODEL}, {CANDIDATE})

    def test_http_200_business_failure_is_not_success(self):
        with self.assertRaises(SystemExit):
            namespace['response_data']({'status': -1, 'message': 'rejected', 'data': None})
        self.assertEqual(namespace['response_data']({'status': 200, 'data': {'ok': True}}), {'ok': True})
        self.assertEqual(namespace['response_data']({'items': []}), {'items': []})


class ResetWorkflowTest(unittest.TestCase):
    def setUp(self):
        self.scope = [{'id': MODEL, 'name': 'ods_budget_v2', 'status': 'DRAFT',
                       'unique_id': 'model.pm_analytics_v3.ods_budget_v2'}]
        self.cands = [candidate()]
        self.bindings = []
        self.refs = []
        self.extra_preview = False
        self.race = False
        self.logout_error = False
        self.backup_error = False
        self.events = []
        self.reset = False
        self.cancel_success = True
        self.result_count = None
        self.left_override = None
        self.sql_statements = []
        self.stderr_output = io.StringIO()

    def fake_run(self, command, **kw):
        self.events.append(command)
        stdout = ''
        stderr = ''
        if command[:2] == ['docker', 'ps']:
            service = next(x for x in command if x.startswith('label=')).split('=')[-1]
            stdout = service + '\n'
        elif command[:2] == ['docker', 'inspect']:
            stdout = json.dumps([{'Image': NEW_IMAGE, 'Config': {'Image': 'dts-platform:1.0.0',
                'Env': ['SPRING_DATASOURCE_URL=jdbc:postgresql://dts-pg:5432/dts_platform']}}])
        elif 'psql' in ' '.join(command):
            sql = kw['input']
            self.sql_statements.append(sql)
            if 'group by' in sql and 'project_key' in sql and 'split_part' in sql:
                stdout = json.dumps([{'tenant_id': 'default', 'plan_id': PLAN, 'plan_name': 'test', 'project_key': 'pm_analytics_v3', 'models': 1, 'archived': 0}])
            elif "jsonb_build_object('id', s.id" in sql:
                stdout = json.dumps(self.scope)
            elif 'modeling_model_release_candidate c' in sql:
                stdout = json.dumps([c for c in self.cands if c['status'] != 'CANCELLED'
                            and not (c['all_scope_archived'] and c['status'] in ('PUBLISHED', 'QUALITY_PASSED'))])
            elif 'modeling_plan_execution_binding_entry e' in sql:
                stdout = json.dumps(self.bindings)
            elif 'cross join lateral' in sql:
                stdout = json.dumps(self.refs)
            elif 'count(*)' in sql:
                stdout = str(self.left_override if self.left_override is not None else (0 if self.reset else len(self.scope)))
            else:
                raise AssertionError(sql)
        elif 'pg_dump' in ' '.join(command):
            if self.backup_error:
                raise subprocess.CalledProcessError(1, command)
            kw['stdout'].write(b'fake-custom-dump')
        elif 'pg_restore' in command:
            self.assertEqual(kw['stdin'].read(), b'fake-custom-dump')
        elif 'curl' in command:
            config = dict(line.split(' = ', 1) for line in kw['input'].splitlines() if ' = ' in line and not line.startswith('header'))
            method = json.loads(config['request'])
            path = json.loads(config['url']).split('/api/', 1)[1]
            self.events.append(('api', method, path))
            data = {}
            if path == 'keycloak/auth/login':
                stderr = 'Set-Cookie: portal_session=test-session; HttpOnly\r\n'
            elif path == 'keycloak/auth/logout':
                if self.logout_error:
                    return subprocess.CompletedProcess(command, 0, '{"message":"logout failed"}\nHTTP_STATUS:503', '')
            elif path.endswith('/cancel'):
                if self.cancel_success:
                    self.cands[0]['status'] = 'CANCELLED'
                data = {'candidate': {'status': self.cands[0]['status']}}
            elif path.endswith('/preview'):
                items = [{'modelSpecId': x['id']} for x in self.scope]
                if self.extra_preview:
                    items.append({'modelSpecId': OTHER})
                blockers = [{'code': 'MODEL_IMPORT_RESET_ACTIVE_CANDIDATE', 'candidateId': c['id'], 'modelSpecId': MODEL}
                            for c in self.cands if c['status'] != 'CANCELLED'
                            and not (c['all_scope_archived'] and c['status'] in ('PUBLISHED', 'QUALITY_PASSED'))]
                data = {'items': items, 'scopeChecksum': 'abc', 'blockers': blockers, 'retiredCandidates': []}
            elif path.endswith('/resets'):
                self.reset = True
                data = {'resetId': RESET, 'modelCount': self.result_count if self.result_count is not None else len(self.scope)}
            elif path.endswith('/' + CANDIDATE):
                data = {'id': CANDIDATE, 'planId': PLAN, 'tenantId': 'default', 'version': 2 if self.race else 1,
                        'status': 'DRAFT', 'entries': [{'modelSpecId': MODEL}]}
            else:
                raise AssertionError((method, path))
            stdout = json.dumps({'status': 200, 'data': data}) + '\nHTTP_STATUS:200'
        else:
            raise AssertionError(command)
        return subprocess.CompletedProcess(command, 0, stdout, stderr)

    def execute(self, command='apply'):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            (path / 'tables-pm-v2.txt').write_text('biadmin.public.ods_budget_v2\n')
            real_open = open
            def tty_open(name, *args, **kwargs):
                return io.StringIO('yes\n') if name == '/dev/tty' else real_open(name, *args, **kwargs)
            output = io.StringIO()
            with patch.dict(namespace, {'run': self.fake_run}), patch.dict('os.environ', {'BACKUP_DIR': directory}), \
                 patch('builtins.open', side_effect=tty_open), patch('getpass.getpass', return_value='test-password'), redirect_stdout(output), redirect_stderr(self.stderr_output):
                namespace['main'](directory, [command, '--username', 'test-user'])
            return output.getvalue()

    def api_events(self):
        return [e for e in self.events if isinstance(e, tuple) and e[0] == 'api']

    def test_check_is_read_only(self):
        self.execute('check')
        self.assertFalse(self.api_events())
        self.assertFalse(any('pg_dump' in str(e) for e in self.events))

    def test_all_models_present_reset_succeeds_in_mock(self):
        output = self.execute()
        self.assertTrue(self.reset)
        self.assertIn('核对通过', output)
        paths = [e[2] for e in self.api_events()]
        self.assertLess(paths.index('modeling/model-spec-imports/resets/preview'),
                        next(i for i, p in enumerate(paths) if p.endswith('/cancel')))
        self.assertLess(next(i for i, e in enumerate(self.events) if 'pg_dump' in str(e)),
                        next(i for i, e in enumerate(self.events) if isinstance(e, tuple) and e[0] == 'api'))
        sql = [e for e in self.events if isinstance(e, list) and 'psql' in ' '.join(e)]
        self.assertTrue(sql)
        self.assertTrue(all(query.strip().lower().startswith('select') for query in self.sql_statements))
        self.assertFalse(any(e[1] in ('DELETE', 'UPDATE') for e in self.api_events()))

    def test_binding_stops_before_login_or_any_write(self):
        self.bindings = ['ods_budget_v2']
        with self.assertRaisesRegex(SystemExit, '调度|手工|阻断'):
            self.execute()
        self.assertFalse(self.api_events())

    def test_mixed_candidate_stops_before_login(self):
        self.cands = [candidate(only_scope=False)]
        with self.assertRaises(SystemExit):
            self.execute()
        self.assertFalse(self.api_events())

    def test_unlisted_model_stops_before_login(self):
        self.scope.append({'id': OTHER, 'name': 'foreign_model', 'status': 'DRAFT', 'unique_id': 'model.pm.foreign_model'})
        with self.assertRaises(SystemExit):
            self.execute()
        self.assertFalse(self.api_events())

    def test_changed_preview_never_cancels(self):
        self.extra_preview = True
        with self.assertRaises(SystemExit):
            self.execute()
        self.assertFalse(any(e[2].endswith('/cancel') for e in self.api_events()))

    def test_candidate_changed_before_cancel_stops(self):
        self.race = True
        with self.assertRaises(SystemExit):
            self.execute()
        self.assertFalse(any(e[2].endswith('/cancel') for e in self.api_events()))

    def test_backup_failure_does_not_login(self):
        self.backup_error = True
        with self.assertRaises(subprocess.CalledProcessError):
            self.execute()
        self.assertFalse(self.api_events())


    def test_already_archived_scope_can_reset_without_cancel(self):
        self.scope[0]['status'] = 'ARCHIVED'
        self.cands = [candidate('PUBLISHED', archived=True)]
        self.assertIn('核对通过', self.execute())
        self.assertFalse(any(e[2].endswith('/cancel') for e in self.api_events()))

    def test_no_candidates_needs_no_cancel(self):
        self.cands = []
        self.assertIn('核对通过', self.execute())

    def test_cancel_response_must_confirm_cancelled(self):
        self.cancel_success = False
        with self.assertRaisesRegex(SystemExit, '取消接口'):
            self.execute()
        self.assertFalse(self.reset)

    def test_bad_result_count_is_not_reported_as_success(self):
        self.result_count = 999
        with self.assertRaisesRegex(SystemExit, '重置响应不完整'):
            self.execute()

    def test_remaining_unreset_models_are_not_success(self):
        self.left_override = 1
        with self.assertRaisesRegex(SystemExit, '未重置'):
            self.execute()

    def test_logout_failure_does_not_hide_success(self):
        self.logout_error = True
        self.assertIn('核对通过', self.execute())
        self.assertIn('退出临时登录会话失败', self.stderr_output.getvalue())
        self.assertTrue(self.reset)


if __name__ == '__main__':
    unittest.main()
