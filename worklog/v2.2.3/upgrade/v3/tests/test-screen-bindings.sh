#!/usr/bin/env bash
set -euo pipefail
HERE=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
PYTHONDONTWRITEBYTECODE=1 python3 - "$HERE" <<'PY'
import importlib.util,json,sys,unittest
from pathlib import Path
from unittest.mock import patch
spec=importlib.util.spec_from_file_location('bindings',Path(sys.argv[1])/'screen-bindings.py')
m=importlib.util.module_from_spec(spec); spec.loader.exec_module(m)

class BindingRepairTest(unittest.TestCase):
    def test_only_exact_database_placeholders_change(self):
        query="SELECT '{{DATABASE_ID}}' FROM public.t"
        value={'databaseId':'{{DATABASE_ID}}','query':query,'other':'{{DATABASE_ID}}','nested':[{'database_id':'{{DATABASE_ID}}'},{'databaseId':2}]}
        paths=m.replace_bindings(value,7)
        self.assertEqual(value['databaseId'],7)
        self.assertEqual(value['query'],query)
        self.assertEqual(value['other'],'{{DATABASE_ID}}')
        self.assertEqual(value['nested'][1]['databaseId'],2)
        self.assertEqual(paths,['/databaseId','/nested/0/database_id'])
    def test_all_screen_documents_are_scanned_and_other_content_is_kept(self):
        row={field:json.dumps([{'databaseId':'{{DATABASE_ID}}','query':'SELECT 1'}]) for field in m.FIELDS}
        fields,paths=m.patched_fields(row,4)
        self.assertEqual(len(paths),5)
        self.assertEqual(set(fields),set(m.FIELDS))
        self.assertTrue(all(json.loads(value)[0]['query']=='SELECT 1' for value in fields.values()))
    def test_apply_and_rollback_are_atomic_drift_guarded_and_audited(self):
        before={'id':32,'archived':False,'updated_at':'before','classification':'SECRET','components_json':'[{"databaseId":"{{DATABASE_ID}}","query":"SELECT 1"}]'}
        fields,paths=m.patched_fields(before,1)
        after=dict(before,updated_at='after',**fields)
        plan={'database':{'id':1,'source_id':'source','engine':'postgres'},'items':[{'before':before,'after':after,'fields':fields,'paths':paths}]}
        sql=m.apply_sql(plan)
        self.assertIn('FOR UPDATE',sql)
        self.assertIn('IF NOT FOUND THEN RAISE EXCEPTION',sql)
        self.assertIn('analytics_screen_audit_log',sql)
        self.assertIn('classification_snapshot_id=NULL',sql)
        self.assertNotIn('SET classification=',sql)
        self.assertNotIn('UPDATE analytics_screen_version',sql)
        rollback=m.apply_sql(plan,True)
        self.assertIn('"updated_at": "after"',rollback)
        self.assertIn('{{DATABASE_ID}}',rollback)
    def test_preview_fails_closed_for_missing_or_archived_screens(self):
        with patch.object(m,'database',return_value={'id':1,'source_id':'x'}),patch.object(m,'query',return_value=[]):
            with self.assertRaises(ValueError): m.prepare('pg',Path('/target'),'p',[32],1)
        with patch.object(m,'database',return_value={'id':1,'source_id':'x'}),patch.object(m,'query',return_value=[{'id':32,'archived':True}]):
            with self.assertRaises(ValueError): m.prepare('pg',Path('/target'),'p',[32],1)
    def test_published_versions_are_reported_for_normal_republish(self):
        row={'id':40,'archived':False,'components_json':'[{"databaseId":"{{DATABASE_ID}}"}]'}
        with patch.object(m,'database',return_value={'id':1,'source_id':'x'}),patch.object(m,'query',side_effect=[[row],[dict(row,id=9)]]):
            plan=m.prepare('pg',Path('/target'),'p',[40],1)
        self.assertEqual(plan['items'][0]['published_versions_requiring_republish'],[9])
    def test_data_is_quoted_and_does_not_become_sql(self):
        self.assertEqual(m.literal("a'; DELETE FROM x; --"),"'a''; DELETE FROM x; --'")

unittest.main(argv=['bindings-tests'],verbosity=1)
PY
printf 'PASS screen database binding repair tests\n'
