import argparse
from copy import deepcopy
from pathlib import Path
import tempfile
import unittest

script = Path(__file__).with_name('drop-legacy-tables.sh').read_text()
program = script.split("<<'LEGACY_TASK_PY'\n", 1)[1].split('\nLEGACY_TASK_PY\n', 1)[0]
namespace = {'__name__': 'legacy_cleanup_test'}
exec(compile(program, 'embedded-task-cleanup', 'exec'), namespace)
select = namespace['select_legacy_tasks']
targets = {('biadmin', 'public', 'ods_budget_v2')}
hosts = {'dts-pg'}


def legacy_task():
    return {'id': 13, 'name': 'legacy-budget', 'status': 'active', 'source_type': 'txtfilereader',
            'source_config': {'_fileColumns': []},
            'destination_config': {'jdbcUrl': 'jdbc:postgresql://dts-pg:5432/biadmin'},
            'table_mapping': [{'target': 'ods_budget_v2'}]}


class LegacyTaskScopeTest(unittest.TestCase):
    def test_legacy_target_is_selected(self):
        task = legacy_task()
        self.assertEqual(select([task], targets, hosts), [task])

    def test_modern_or_model_bound_tasks_are_preserved(self):
        modern = legacy_task()
        modern['source_config']['_fileLanding'] = {'targetTable': 'ods_budget_v2'}
        bound = legacy_task()
        bound['destination_config']['modelTarget'] = {'modelSpecId': 'new-model'}
        self.assertEqual(select([modern, bound], targets, hosts), [])

    def test_task_writing_outside_the_list_is_rejected(self):
        task = legacy_task()
        task['table_mapping'].append({'target': 'ods_another_department'})
        with self.assertRaisesRegex(RuntimeError, '清单外'):
            select([task], targets, hosts)

    def test_other_database_or_server_is_preserved(self):
        other_db = legacy_task()
        other_db['destination_config']['jdbcUrl'] = 'jdbc:postgresql://dts-pg:5432/another_db'
        other_server = legacy_task()
        other_server['destination_config']['jdbcUrl'] = 'jdbc:postgresql://another-server:5432/biadmin'
        self.assertEqual(select([other_db, other_server], targets, hosts), [])

    def test_unknown_target_database_is_rejected(self):
        task = legacy_task()
        task['destination_config'] = {}
        with self.assertRaisesRegex(RuntimeError, '目标库无法确认'):
            select([task], targets, hosts)

    def test_deleted_task_is_not_selected_again(self):
        task = legacy_task()
        task['status'] = 'deleted'
        self.assertEqual(select([task], targets, hosts), [])

    def test_table_list_accepts_comments_and_rejects_sql(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'tables.txt'
            path.write_text('# note\nbiadmin.public.ods_budget_v2 # target\nbiadmin.public.ods_budget_v2\n')
            arguments = argparse.Namespace(targets=[], files=[str(path)])
            self.assertEqual(namespace['read_targets'](arguments), targets)
            path.write_text('biadmin.public.ods_budget_v2; drop table x\n')
            with self.assertRaises(ValueError):
                namespace['read_targets'](arguments)


    def test_maintenance_requires_real_authenticated_maintainer(self):
        headers = namespace['maintenance_headers']
        for identity in ({}, {'authenticated': True, 'name': 'reader', 'roles': ['ROLE_USER']}):
            with self.assertRaises(RuntimeError):
                headers(identity, 'test-token')
        identity = {'authenticated': True, 'name': 'operator', 'roles': ['ROLE_INST_DATA_OWNER', 'ROLE_USER']}
        result = headers(identity, 'test-token')
        self.assertEqual(result['X-DTS-User'], 'operator')
        self.assertEqual(result['X-DTS-Roles'], 'ROLE_INST_DATA_OWNER,ROLE_USER')
        with self.assertRaisesRegex(RuntimeError, '鉴权凭据'):
            headers(identity, '')
        identity['name'] = 'operator\nX-DTS-Roles: ROLE_ADMIN'
        with self.assertRaisesRegex(RuntimeError, '身份'):
            headers(identity, 'test-token')


if __name__ == '__main__':
    unittest.main()
