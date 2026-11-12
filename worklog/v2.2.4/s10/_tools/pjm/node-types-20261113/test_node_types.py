"""Development-only isolated PostgreSQL tests; customer runtime uses Bash/psql."""
from pathlib import Path
import hashlib
import io
import importlib.util
import json
import os
import subprocess
import time
import unittest
import zipfile
import yaml

ROOT=Path('/opt/prod/s10/v2.2.4')
HERE=Path(__file__).parent
PROJECT=ROOT/'worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt'
WORK=Path(os.environ.get('PJM_TEST_WORK_DIR','/var/tmp/pjm-node-types-20261113'))
PG=os.environ.get('PJM_TEST_PG_CONTAINER','pjm-node-types-test-20261113')
NAMES=['dim_node_type_v2','dim_node_type_alias','biz_dwd_project_node_v2','biz_dws_progress_monthly_v2','biz_ads_progress_kpi_v2','biz_ads_progress_derived_v2','biz_ads_composite_derived_v2']

def run(args,**kwargs):
    r=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True,**kwargs)
    if r.returncode:raise AssertionError(r.stdout+'\n'+r.stderr)
    return r.stdout

def sql(s):
    return run(['docker','exec','-i',PG,'psql','-XqAt','-v','ON_ERROR_STOP=1','-U','postgres','-d','biadmin'],input=s).strip()

class NodeTypesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        WORK.mkdir(mode=0o700,parents=True,exist_ok=True)
        r=subprocess.run(['docker','inspect',PG],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        if r.returncode==0:raise AssertionError('test container already exists; inspect before removing')
        config=dict(line.split('=',1) for line in (ROOT/'imgversion.conf').read_text().splitlines() if line and not line.startswith('#') and '=' in line)
        cls.dbt=config['IMAGE_DBT'].strip()
        run(['docker','run','-d','--name',PG,'--network','none','--security-opt','seccomp=unconfined','--tmpfs','/var/lib/postgresql/data',
             '--label','com.docker.compose.project=pjm-node-types-test','--label','com.docker.compose.service=dts-pg',
             '-e','POSTGRES_DB=biadmin','-e','POSTGRES_PASSWORD=isolated_package_qa',config['IMAGE_POSTGRES'].strip()])
        for _ in range(60):
            r=subprocess.run(['docker','exec',PG,'sh','-c','test "$(head -n1 /var/lib/postgresql/data/postmaster.pid)" = 1 && pg_isready -U postgres -d biadmin'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            if r.returncode==0:break
            time.sleep(.25)
        else:raise AssertionError('temporary PostgreSQL not ready')
        baseline=subprocess.check_output(['git','-C',str(ROOT),'show',
            '38758008d94260b9041db79797d58665d6f5b7ba:worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261112-r3-integrated.zip'])
        assert hashlib.sha256(baseline).hexdigest()=='9086d0a67b8f6e74098758bed5d994809786c44bcfdca92063d0a8cd8a9d3f35'
        with zipfile.ZipFile(io.BytesIO(baseline)) as z:z.extractall(WORK/'project')
        profiles=WORK/'profiles';profiles.mkdir(exist_ok=True)
        (profiles/'profiles.yml').write_text('dts:\n  target: qa\n  outputs:\n    qa:\n      type: postgres\n      host: 127.0.0.1\n      port: 5432\n      user: postgres\n      password: isolated_package_qa\n      dbname: biadmin\n      schema: public\n      threads: 4\n')
        def dbt(*args):
            text=run(['docker','run','--rm','--network','container:'+PG,'--security-opt','seccomp=unconfined',
                '-e','DBT_SEND_ANONYMOUS_USAGE_STATS=false','-v',str(WORK/'project')+':/workspace',
                '-v',str(profiles)+':/profiles:ro','-w','/workspace','--entrypoint','dbt',cls.dbt,
                *args,'--profiles-dir','/profiles','--no-use-colors'])
            (WORK/('dbt-'+args[0]+'.log')).write_text(text)
        dbt('run','--select','path:models/ods')
        builder=ROOT/'worklog/v2.2.3/s10/_tools/datagovernance/generators/pjm/build_integrated_package.py'
        spec=importlib.util.spec_from_file_location('pjm_fixture_builder',builder);module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
        module.fixture_qa(PG,WORK/'project',WORK,'pjm',cls.dbt,ROOT/'worklog/v2.2.4/s10/datagovernance',model_owned_targets=True)
        sql("UPDATE ods_project_subject_domain_v2 SET node_type=CASE WHEN id=(SELECT min(id) FROM ods_project_subject_domain_v2) THEN '临时增加节点' ELSE '突击队节点' END WHERE id IN(SELECT id FROM ods_project_subject_domain_v2 ORDER BY id LIMIT 2);")
        dbt('build')
        for name in NAMES:sql('CREATE TABLE fixture_'+name+' AS SELECT * FROM '+name+';')
        cls.original_oids=sql("SELECT relname,oid FROM pg_class WHERE relname IN("+','.join("'"+n+"'" for n in NAMES)+") ORDER BY relname;")
        cls.ods_fingerprint=sql("SELECT md5(jsonb_agg(to_jsonb(t) ORDER BY id)::text) FROM ods_project_subject_domain_v2 t;")

    def setUp(self):
        for name in NAMES:sql('DELETE FROM '+name+'; INSERT INTO '+name+' SELECT * FROM fixture_'+name+';')

    def cli(self,mode='check',success=True):
        r=subprocess.run(['bash',str(HERE/'patch-pjm-node-types.sh'),mode],
            env=dict(os.environ,PG_CONTAINER=PG),stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True)
        if success:self.assertEqual(r.returncode,0,r.stdout+'\n'+r.stderr)
        else:self.assertNotEqual(r.returncode,0,r.stdout)
        return r

    def fingerprint(self):
        return {n:sql('SELECT md5(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text)::text) FROM '+n+' t;') for n in NAMES}

    def test_check_does_not_change_business_data(self):
        before=self.fingerprint()
        self.assertIn('CHECK PASS',self.cli().stdout)
        self.assertEqual(before,self.fingerprint())

    def test_apply_updates_mapping_and_all_downstream(self):
        self.assertIn('APPLY PASS',self.cli('apply').stdout)
        self.assertEqual(sql('SELECT count(*) FROM dim_node_type_v2;'),'6')
        self.assertEqual(sql('SELECT count(*) FROM dim_node_type_alias;'),'12')
        self.assertEqual(
            sql("SELECT count(*) FROM biz_dwd_project_node_v2 WHERE node_type_id IN('node_type_temporary','node_type_task_force');"),
            sql("SELECT count(*) FROM ods_project_subject_domain_v2 WHERE node_type IN('临时增加','临时增加节点','突击队','突击队节点');"),
        )
        self.assertEqual(sql("SELECT count(*) FROM biz_dwd_project_node_v2 WHERE node_type_raw IN('临时增加节点','突击队节点') AND (node_type_id IS NULL OR is_general_node OR is_important_node OR is_major_node OR is_milestone_node);"),'0')
        self.assertEqual(sql('SELECT sum(total_cnt)::int FROM biz_dws_progress_monthly_v2;'),sql('SELECT count(*) FROM biz_dwd_project_node_v2;'))
        for n in NAMES[2:]:self.assertGreater(int(sql('SELECT count(*) FROM '+n+';')),0)
        self.assertEqual(self.ods_fingerprint,sql("SELECT md5(jsonb_agg(to_jsonb(t) ORDER BY id)::text) FROM ods_project_subject_domain_v2 t;"))
        self.assertEqual(self.original_oids,sql("SELECT relname,oid FROM pg_class WHERE relname IN("+','.join("'"+n+"'" for n in NAMES)+") ORDER BY relname;"))

    def test_repeat_apply_does_not_duplicate_types_or_aliases(self):
        self.cli('apply');self.cli('apply')
        self.assertEqual(sql('SELECT count(*) FROM dim_node_type_v2;'),'6')
        self.assertEqual(sql('SELECT count(*) FROM dim_node_type_alias;'),'12')

    def test_conflicting_type_stops_before_writes(self):
        sql("INSERT INTO dim_node_type_v2 VALUES('different_id','临时增加节点','冲突',false,false,false,false,0);")
        before=self.fingerprint()
        self.assertIn('NODE_TYPE_CONFLICT',self.cli('apply',False).stderr)
        self.assertEqual(before,self.fingerprint())

    def test_alias_conflict_stops_before_writes(self):
        sql("INSERT INTO dim_node_type_alias VALUES('突击队节点','重要节点');")
        before=self.fingerprint()
        self.assertIn('ALIAS_CONFLICT',self.cli('apply',False).stderr)
        self.assertEqual(before,self.fingerprint())

    def test_duplicate_dictionary_key_is_rejected(self):
        sql("INSERT INTO dim_node_type_v2 SELECT * FROM dim_node_type_v2 LIMIT 1;")
        self.assertIn('DUPLICATE_DICTIONARY_KEY',self.cli('apply',False).stderr)

    def test_missing_table_is_rejected(self):
        sql('ALTER TABLE biz_ads_composite_derived_v2 RENAME TO fixture_hidden_result;')
        try:self.assertIn('TARGET_TABLE_REQUIRED',self.cli('apply',False).stderr)
        finally:sql('ALTER TABLE fixture_hidden_result RENAME TO biz_ads_composite_derived_v2;')

    def test_wrong_schema_is_rejected(self):
        sql('ALTER TABLE biz_ads_composite_derived_v2 ADD COLUMN fixture_extra text;')
        try:self.assertIn('TARGET_SCHEMA_MISMATCH',self.cli('apply',False).stderr)
        finally:sql('ALTER TABLE biz_ads_composite_derived_v2 DROP COLUMN fixture_extra;')

    def test_late_sql_failure_rolls_back_all_seven_tables(self):
        before=self.fingerprint()
        sql("CREATE FUNCTION fixture_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'FIXTURE_LATE_FAILURE'; END $$; CREATE TRIGGER fixture_fail BEFORE INSERT ON biz_ads_composite_derived_v2 FOR EACH ROW EXECUTE FUNCTION fixture_fail();")
        try:
            self.assertIn('FIXTURE_LATE_FAILURE',self.cli('apply',False).stderr)
            self.assertEqual(before,self.fingerprint())
        finally:sql('DROP TRIGGER fixture_fail ON biz_ads_composite_derived_v2; DROP FUNCTION fixture_fail();')

    def test_empty_ods_does_not_clear_old_results(self):
        before=self.fingerprint()
        sql('ALTER TABLE ods_project_subject_domain_v2 RENAME TO fixture_hidden_ods; CREATE TABLE ods_project_subject_domain_v2 (LIKE fixture_hidden_ods INCLUDING ALL);')
        # The staging view tracks the renamed original by OID, so empty that source inside a transaction.
        sql('CREATE TABLE fixture_ods_rows AS SELECT * FROM fixture_hidden_ods; DELETE FROM fixture_hidden_ods;')
        try:
            self.assertIn('ODS_DATA_REQUIRED',self.cli('apply',False).stderr)
            self.assertEqual(before,self.fingerprint())
        finally:
            sql('INSERT INTO fixture_hidden_ods SELECT * FROM fixture_ods_rows; DROP TABLE fixture_ods_rows; DROP TABLE ods_project_subject_domain_v2; ALTER TABLE fixture_hidden_ods RENAME TO ods_project_subject_domain_v2;')

    def test_source_models_and_runtime_copies_agree(self):
        for name in ['dim_node_type_v2','dim_node_type_alias']:
            a=(PROJECT/'models/dwd'/(name+'.sql')).read_text()
            b=(ROOT/'services/dts-dbt/dbt_model/models/dwd'/(name+'.sql')).read_text()
            self.assertEqual(a,b)
        data=yaml.safe_load((PROJECT/'models/pm_schema_v2.yml').read_text())
        model=next(x for x in data['models'] if x['name']=='biz_dwd_project_node_v2')
        col=next(x for x in model['columns'] if x['name']=='node_type')
        values=col['tests'][0]['accepted_values']['arguments']['values']
        self.assertEqual(set(values),{'一般节点','重要节点','重大节点','里程碑节点','临时增加节点','突击队节点'})

    def test_customer_entry_has_no_python_jq_or_dbt_runtime(self):
        text=(HERE/'patch-pjm-node-types.sh').read_text()
        self.assertNotRegex(text,r'(?m)^\s*(python[0-9.]*|jq|dbt)\s')
        self.assertNotIn('docker cp',text)
        digest=hashlib.sha256((HERE/'patch-pjm-node-types.sql').read_bytes()).hexdigest()
        self.assertIn('SQL_SHA='+digest,text)


class Pjm1107MetadataCompatibilityTest(unittest.TestCase):
    def test_r5_changes_only_the_two_published_model_descriptions(self):
        package=subprocess.check_output(['git','-C',str(ROOT),'show',
            'dadd525decd5b199dfb6590a0b1fe47b2e8233b1:worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-r4-integrated.zip'])
        self.assertEqual(hashlib.sha256(package).hexdigest(),'c435ea19657f30528f38497499a98cce12723939ce2f31ac41859f3f91b73c28')
        r5=subprocess.check_output(['git','-C',str(ROOT),'show',
            '19c613c76f474ce2cd85a969fb0c37bb932458da:worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-r5-integrated.zip'])
        with zipfile.ZipFile(io.BytesIO(package)) as z, zipfile.ZipFile(io.BytesIO(r5)) as z5:
            old=yaml.safe_load(z.read('models/pm_schema_v2.yml'))
            new=yaml.safe_load(z5.read('models/pm_schema_v2.yml'))
            before={m['name']:m for m in old['models']}
            after={m['name']:m for m in new['models']}
            changed={n for n in before if before[n]!=after[n]}
            self.assertEqual(changed,{'dim_node_type_v2','biz_dwd_project_node_v2'})
            for name in changed:
                self.assertIn('临时增加',after[name]['description'])
                self.assertIn('突击队',after[name]['description'])
                a=dict(before[name]);b=dict(after[name]);a.pop('description');b.pop('description')
                self.assertEqual(a,b)
            for name in z.namelist():
                if name.startswith('models/') and name.endswith('.sql'):
                    self.assertEqual(z.read(name),z5.read(name),name)

if __name__=='__main__':unittest.main()
