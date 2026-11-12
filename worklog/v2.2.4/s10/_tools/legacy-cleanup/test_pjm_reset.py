"""Development-only PostgreSQL tests. Customer runtime is pure Bash/psql."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import unittest
import uuid

ROOT=Path(__file__).parent
SCRIPT=ROOT/'reset-pjm-import.sh'
PACKAGE='/root/Downloads/20261112/v2/pjm-dbt-model-20261112-r3-integrated.zip'
SOURCE=os.environ.get('TEST_SOURCE_PG','dts-stack_dts-pg_1')
CONTAINER='pjm-recovery-test-20261112'
WORK=Path('/var/tmp/dts-pjm-recovery-generation')
TABLES=['modeling_warehouse_plan','modeling_model_spec','modeling_model_spec_revision','modeling_model_implementation',
'modeling_model_release_candidate','modeling_model_release_candidate_entry','modeling_model_import_reset',
'modeling_plan_execution_binding','modeling_plan_execution_binding_entry','ingestion_task',
'modeling_model_spec_import_apply_attempt','modeling_model_spec_import_apply_result',
'modeling_materialization_dispatch','modeling_pipeline_run','modeling_ods_rebuild']

def run(args,**kw):
    result=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True,**kw)
    if result.returncode: raise AssertionError(result.stderr)
    return result.stdout

def sql(text,db='dts_platform',container=CONTAINER):
    return run(['docker','exec','-i',container,'psql','-XqAt','-v','ON_ERROR_STOP=1','-U','postgres','-d',db],input=text).strip()

def insert(table,rows):
    if not rows:return
    literal=json.dumps(rows).replace("'","''")
    sql('INSERT INTO '+table+" SELECT * FROM jsonb_populate_recordset(NULL::"+table+",'"+literal+"'::jsonb);")

class RecoveryPostgresTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        # All writes are isolated, with no host ports or persistent volume.
        subprocess.run(['docker','rm','-f',CONTAINER],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        run(['docker','run','-d','--name',CONTAINER,'--network','none','--security-opt','seccomp=unconfined','--tmpfs','/var/lib/postgresql/data',
             '--label','com.docker.compose.project=pjm-recovery-test',
             '--label','com.docker.compose.service=dts-pg','-e','POSTGRES_HOST_AUTH_METHOD=trust','postgres:17.6'])
        for _ in range(50):
            ready=subprocess.run(['docker','exec',CONTAINER,'pg_isready','-U','postgres'],stdout=subprocess.DEVNULL)
            if ready.returncode==0:
                final=subprocess.run(['docker','exec',CONTAINER,'sh','-c','test "$(head -n1 /var/lib/postgresql/data/postmaster.pid)" = 1'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                if final.returncode==0:break
            time.sleep(.2)
        else:raise AssertionError('temporary postgres not ready')
        run(['docker','exec',CONTAINER,'createdb','-U','postgres','dts_platform'])
        run(['docker','exec',CONTAINER,'createdb','-U','postgres','airflow'])
        run(['docker','exec',CONTAINER,'createdb','-U','postgres','biadmin'])
        args=['docker','exec',SOURCE,'sh','-c',
              'exec pg_dump --schema-only --no-owner --no-privileges -U "$POSTGRES_USER" -d dts_platform "$@"','sh']
        for name in TABLES:args+=['-t','public.'+name]
        ddl=run(args)
        pattern=r'ALTER TABLE ONLY public\.\w+\s+ADD CONSTRAINT [^;]+ FOREIGN KEY[^;]+;'
        def fk(match):
            target=re.search(r'REFERENCES public\.(\w+)',match.group())
            return match.group() if target and target.group(1) in TABLES else ''
        # Retain real column definitions, CHECKs, unique indexes and internal FKs.
        # Unrelated external-domain FKs are excluded in this isolated fixture.
        ddl=re.sub(pattern,fk,ddl)
        names=','.join("'"+name+"'" for name in TABLES)
        query="SELECT distinct pg_get_functiondef(p.oid)||';' FROM pg_constraint c JOIN pg_depend d ON d.classid='pg_constraint'::regclass AND d.objid=c.oid AND d.refclassid='pg_proc'::regclass JOIN pg_proc p ON p.oid=d.refobjid WHERE c.conrelid::regclass::text IN ("+names+") AND p.pronamespace='public'::regnamespace;"
        helpers=run(['docker','exec','-i',SOURCE,'sh','-c','exec psql -XqAt -U "$POSTGRES_USER" -d dts_platform'],input=query)
        trigger_query="SELECT distinct pg_get_functiondef(tgfoid)||';' FROM pg_trigger WHERE NOT tgisinternal AND tgrelid::regclass::text IN ("+names+");"
        helpers+=run(['docker','exec','-i',SOURCE,'sh','-c','exec psql -XqAt -U \"$POSTGRES_USER\" -d dts_platform'],input=trigger_query)
        all_helpers="SELECT pg_get_functiondef(oid)||';' FROM pg_proc WHERE pronamespace='public'::regnamespace AND proname LIKE 'modeling_%';"
        helpers+=run(['docker','exec','-i',SOURCE,'sh','-c','exec psql -XqAt -U \"$POSTGRES_USER\" -d dts_platform'],input=all_helpers)
        if helpers.strip(): sql('SET check_function_bodies=false;'+helpers)
        sql(ddl)
        cls.base=json.loads((WORK/'live-plan-2.json').read_text())['snapshot']
        cls.plan=cls.base['models'][0]['plan_id']
        text="SELECT to_jsonb(p) FROM modeling_warehouse_plan p WHERE id='"+cls.plan+"';"
        raw=run(['docker','exec','-i',SOURCE,'sh','-c','exec psql -XqAt -U "$POSTGRES_USER" -d dts_platform'],input=text)
        cls.plan_row=json.loads(raw)
        sql('CREATE TABLE dag(dag_id text PRIMARY KEY,is_paused boolean NOT NULL); CREATE TABLE dag_run(id bigserial PRIMARY KEY,dag_id text,state text);','airflow')
        sql("CREATE TABLE ods_budget_v2(id int PRIMARY KEY,content text); INSERT INTO ods_budget_v2 VALUES(1,'warehouse sentinel');",'biadmin')
        cls.serial=0

    def setUp(self):
        sql('TRUNCATE '+','.join(TABLES)+' RESTART IDENTITY CASCADE;')
        sql('TRUNCATE dag,dag_run;','airflow')
        insert('modeling_warehouse_plan',[self.plan_row])
        models=json.loads(json.dumps([m for m in self.base['models'] if m['import_reset_id'] is None]))
        models.sort(key=lambda x:x['name'])
        self.ids=[x['id'] for x in models]
        for index,row in enumerate(models):
            row['status']='ARCHIVED' if index<36 else 'PUBLISHED'
            row['import_reset_id']=None
        revisions=json.loads(json.dumps([r for r in self.base['revisions'] if r['model_spec_id'] in self.ids]))
        for r in revisions:
            head=next(x for x in models if x['id']==r['model_spec_id'])
            r['status']=head['status'];r['snapshot_json']['status']=head['status']
        implementations=json.loads(json.dumps([i for i in self.base['implementations'] if i['model_spec_id'] in self.ids]))
        for i in implementations:i['import_reset_id']=None
        insert('modeling_model_spec',models)
        insert('modeling_model_spec_revision',revisions)
        insert('modeling_model_implementation',implementations)
        self.models=models;self.impl=implementations
        cid=str(uuid.uuid4())
        candidate=next(x.copy() for x in self.base['candidates'] if x['status']=='PUBLISHED')
        candidate['id']=cid;candidate['idempotency_key']='fixture-published';candidate['status']='PUBLISHED'
        insert('modeling_model_release_candidate',[candidate])
        entries=[]
        for index,model in enumerate(models):
            i=next(i for i in implementations if i['model_spec_id']==model['id'])
            entries.append({'id':str(uuid.uuid4()),'tenant_id':'default','candidate_id':cid,'plan_id':self.plan,
             'model_spec_id':model['id'],'revision':model['revision'],'checksum':model['current_checksum'],
             'implementation_id':i['id'],'implementation_mode':'DBT_MANAGED','status':'PUBLISHED','sort_order':index,
             'selected_reason':'isolated fixture','implementation_revision':i['implementation_revision'],
             'implementation_checksum':i['current_implementation_checksum'],'dbt_unique_id':i['dbt_unique_id'],
             'target_identifier':model['name'],'artifact_bundle_checksum':'a'*64,'dependency_snapshot_checksum':'b'*64,
             'active_claim_key':hashlib.sha256(model['id'].encode()).hexdigest()})
        insert('modeling_model_release_candidate_entry',entries)
        binding=self.base['bindings'][0].copy();binding['id']=str(uuid.uuid4());binding['dag_id']='fixture-pjm-dag';binding['deployment_status']='ACTIVE'
        insert('modeling_plan_execution_binding',[binding])
        be=[]
        for model in models:
            be.append({'id':str(uuid.uuid4()),'tenant_id':'default','binding_id':binding['id'],'model_spec_id':model['id'],
             'published_release_id':str(uuid.uuid4()),'model_revision':model['revision'],
             'dbt_unique_id':'model.pm_analytics_v3.'+model['name'],'target_identifier':model['name'],
             'artifact_checksum':'a'*64,'dependency_snapshot_checksum':'b'*64,'created_date':'2026-11-12T00:00:00'})
        insert('modeling_plan_execution_binding_entry',be)
        target=next(m for m in models if m['name']=='ods_budget_v2')
        sql("INSERT INTO ingestion_task(name,source_type,source_config,destination_type,destination_config,sync_mode,status,airflow_enabled,airflow_dag_id,created_by) VALUES('fixture','txtfilereader','{}','postgresqlwriter',"+
            "'"+json.dumps({'modelTarget':{'modelSpecId':target['id'],'tableName':'ods_budget_v2'}})+"'::jsonb,'full','active',true,'fixture-ingest-dag','isolated-test');")
        sql("INSERT INTO dag VALUES('fixture-pjm-dag',false),('fixture-ingest-dag',false);",'airflow')
        type(self).serial+=1
        self.path=WORK/('test-plan-'+str(self.serial)+'.json')
        self.receipt=self.path.with_suffix('.receipt.json')
        for p in [self.path,self.path.with_name(self.path.name+'.pending'),self.receipt,self.receipt.with_name(self.receipt.name+'.pending')]:
            if p.exists():p.unlink()

    def cli(self,*args,success=True):
        env=dict(os.environ,PG_CONTAINER=CONTAINER)
        result=subprocess.run(['bash',str(SCRIPT)]+list(args)+['--package',PACKAGE],env=env,
                              stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True)
        if success and result.returncode:
            self.fail(result.stdout+'\n'+result.stderr)
        if not success:
            self.assertNotEqual(result.returncode,0,result.stdout)
        return result

    def plan_doc(self):
        self.cli('plan','--out',str(self.path))
        return json.loads(self.path.read_text())

    def apply(self,success=True):
        return self.cli('apply','--plan-file',str(self.path),'--confirm','pm_analytics_v3',success=success)

    def test_36_archived_and_17_remaining_are_all_detected(self):
        p=self.plan_doc()
        self.assertEqual(len(p['analysis']['objects']),53)
        self.assertEqual(sum(x['state']=='ARCHIVED' for x in p['analysis']['objects']),36)
        self.assertEqual(sum(x['state']=='EXISTS' for x in p['analysis']['objects']),17)
        self.assertFalse(p['analysis']['blockers'])
        self.assertEqual(len(p['analysis']['retire_ids']),53)

    def test_cleanup_verify_and_rollback(self):
        p=self.plan_doc();self.apply()
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_spec WHERE status='ARCHIVED' AND import_reset_id IS NOT NULL;"),'53')
        self.assertEqual(sql("SELECT count(*) FROM modeling_plan_execution_binding_entry;"),'0')
        self.assertEqual(sql("SELECT status FROM modeling_model_release_candidate;"),'STALE')
        self.assertEqual(sql("SELECT status||':'||airflow_enabled FROM ingestion_task;"),'deleted:false')
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_implementation WHERE import_reset_id IS NOT NULL;"),'53')
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'1')
        self.assertEqual(sql("SELECT count(*) FROM dag WHERE is_paused;",'airflow'),'2')
        self.assertEqual(sql("SELECT content FROM ods_budget_v2;",'biadmin'),'warehouse sentinel')
        self.cli('verify','--receipt',str(self.receipt))
        self.cli('rollback','--receipt',str(self.receipt),'--confirm','pm_analytics_v3')
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_spec WHERE import_reset_id IS NULL AND status='ARCHIVED';"),'36')
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_spec WHERE status='PUBLISHED';"),'17')
        self.assertEqual(sql("SELECT count(*) FROM modeling_plan_execution_binding_entry;"),'53')
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')

    def test_truly_absent_objects_are_not_lost(self):
        mid=self.ids[0]
        sql("DELETE FROM modeling_plan_execution_binding_entry WHERE model_spec_id='"+mid+"';"+
            "DELETE FROM modeling_model_release_candidate_entry WHERE model_spec_id='"+mid+"';"+
            "DELETE FROM modeling_model_implementation WHERE model_spec_id='"+mid+"';"+
            "DELETE FROM modeling_model_spec_revision WHERE model_spec_id='"+mid+"';"+
            "DELETE FROM modeling_model_spec WHERE id='"+mid+"';")
        p=self.plan_doc()
        self.assertEqual(len(p['analysis']['objects']),53)
        self.assertEqual(sum(x['state']=='ABSENT' for x in p['analysis']['objects']),1)
        self.assertEqual(len(p['analysis']['retire_ids']),52)

    def test_missing_implementation_blocks(self):
        mid=self.ids[0]
        sql("UPDATE modeling_model_release_candidate_entry SET implementation_id=NULL,implementation_revision=NULL,implementation_checksum=NULL,dbt_unique_id=NULL,target_identifier=NULL,artifact_bundle_checksum=NULL,dependency_snapshot_checksum=NULL,active_claim_key=NULL WHERE model_spec_id='"+mid+"';")
        sql("DELETE FROM modeling_model_implementation WHERE model_spec_id='"+mid+"';")
        p=self.plan_doc()
        self.assertIn('MISSING_IMPLEMENTATION',str(p['analysis']['blockers']))
        result=self.apply(success=False)
        self.assertIn('STALE_SCRIPT_OR_BLOCKED_PLAN',result.stderr)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')

    def test_running_candidate_blocks(self):
        sql("UPDATE modeling_model_release_candidate SET status='BUILDING'; UPDATE modeling_model_release_candidate_entry SET status='BUILDING';")
        p=self.plan_doc();self.assertIn('RUNNING_CANDIDATE',str(p['analysis']['blockers']))
        self.apply(success=False)

    def test_quality_running_can_be_retired_offline(self):
        sql("UPDATE modeling_model_release_candidate SET status='QUALITY_RUNNING'; UPDATE modeling_model_release_candidate_entry SET status='QUALITY_RUNNING';")
        self.plan_doc();self.apply()
        self.assertEqual(sql("SELECT status FROM modeling_model_release_candidate;"),'STALE')

    def test_plan_drift_stops_before_mutation(self):
        self.plan_doc()
        sql("UPDATE modeling_model_spec SET version=version+1 WHERE id='"+self.ids[0]+"';")
        result=self.apply(success=False)
        self.assertIn('STATE_CHANGED',result.stderr)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')

    def test_active_airflow_job_blocks(self):
        self.plan_doc()
        sql("INSERT INTO dag_run(dag_id,state) VALUES('fixture-pjm-dag','running');",'airflow')
        result=self.apply(success=False)
        self.assertIn('AIRFLOW_RUNS_ACTIVE',result.stderr)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')

    def test_plan_tamper_is_rejected(self):
        self.plan_doc()
        p=json.loads(self.path.read_text());p['analysis']['retire_ids']=[]
        self.path.write_text(json.dumps(p)+'\n')
        self.apply(success=False)

    def test_repeat_apply_does_not_reclean(self):
        self.plan_doc();self.apply();self.apply(success=False)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'1')

    def test_runtime_has_no_python_or_jq(self):
        script=SCRIPT.read_text()
        self.assertNotRegex(script,r'(?m)^\s*(?:exec\s+)?(?:python[0-9.]*|jq)\s')
        run(['bash','-n',str(SCRIPT)])


    def add_other_model(self):
        model=json.loads(json.dumps(self.models[0]))
        model['id']=str(uuid.uuid4());model['name']='outside_pjm_business'
        model['idempotency_key']='fixture-other';model['import_reset_id']=None
        model['depends_on']=[];model['dimension_refs']=[]
        insert('modeling_model_spec',[model])
        revision=next(r.copy() for r in self.base['revisions'] if r['model_spec_id']==self.models[0]['id'])
        revision['id']=str(uuid.uuid4());revision['model_spec_id']=model['id'];revision['status']=model['status']
        revision['snapshot_json']=dict(revision['snapshot_json'],id=model['id'],name=model['name'],status=model['status'])
        insert('modeling_model_spec_revision',[revision])
        return model

    def test_mixed_candidate_does_not_clear_other_business(self):
        other=self.add_other_model()
        row=json.loads(sql("SELECT to_jsonb(e) FROM modeling_model_release_candidate_entry e LIMIT 1;"))
        row['id']=str(uuid.uuid4());row['model_spec_id']=other['id'];row['revision']=other['revision']
        row['sort_order']=99;row['active_claim_key']='d'*64
        insert('modeling_model_release_candidate_entry',[row])
        p=self.plan_doc()
        self.assertIn('MIXED_CANDIDATE',str(p['analysis']['blockers']))
        result=self.apply(success=False)
        self.assertIn('STALE_SCRIPT_OR_BLOCKED_PLAN',result.stderr)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')

    def test_mixed_binding_blocks(self):
        other=self.add_other_model()
        row=json.loads(sql("SELECT to_jsonb(e) FROM modeling_plan_execution_binding_entry e LIMIT 1;"))
        row['id']=str(uuid.uuid4());row['model_spec_id']=other['id']
        row['dbt_unique_id']='model.other.outside_pjm_business';row['target_identifier']=other['name']
        insert('modeling_plan_execution_binding_entry',[row])
        p=self.plan_doc()
        self.assertIn('MIXED_BINDING',str(p['analysis']['blockers']))

    def test_external_reference_blocks(self):
        other=self.add_other_model()
        refs=json.dumps([{'modelSpecId':self.ids[0]}])
        sql("UPDATE modeling_model_spec SET status='PUBLISHED',depends_on='"+refs+"'::jsonb WHERE id='"+other['id']+"';")
        p=self.plan_doc()
        self.assertIn('EXTERNAL_REFERENCE',str(p['analysis']['blockers']))

    def test_mixed_ingestion_task_blocks(self):
        sql("UPDATE ingestion_task SET table_mapping='[{\"target\":\"ods_budget_v2\"},{\"target\":\"other_business_table\"}]'::jsonb;")
        p=self.plan_doc()
        self.assertIn('MIXED_TASK',str(p['analysis']['blockers']))

    def test_transaction_failure_rolls_back_all_metadata(self):
        self.plan_doc()
        sql("CREATE FUNCTION fixture_delete_fail() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'FIXTURE_DELETE_BLOCKED'; END $$; CREATE TRIGGER fixture_delete_fail BEFORE DELETE ON modeling_plan_execution_binding_entry FOR EACH ROW EXECUTE FUNCTION fixture_delete_fail();")
        try:
            result=self.apply(success=False)
            self.assertIn('FIXTURE_DELETE_BLOCKED',result.stderr)
            self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'0')
            self.assertEqual(sql("SELECT count(*) FROM modeling_model_spec WHERE import_reset_id IS NULL;"),'53')
            self.assertEqual(sql("SELECT count(*) FROM modeling_model_spec WHERE status='PUBLISHED';"),'17')
        finally:
            sql('DROP TRIGGER fixture_delete_fail ON modeling_plan_execution_binding_entry; DROP FUNCTION fixture_delete_fail();')

    def test_rollback_refuses_changed_records(self):
        self.plan_doc();self.apply()
        sql("UPDATE modeling_model_spec SET version=version+1 WHERE id='"+self.ids[0]+"';")
        result=self.cli('rollback','--receipt',str(self.receipt),'--confirm','pm_analytics_v3',success=False)
        self.assertIn('STATE_CHANGED_AFTER_CLEANUP',result.stderr)
        self.assertEqual(sql("SELECT count(*) FROM modeling_model_import_reset;"),'1')

    def test_missing_current_revision_blocks(self):
        sql("UPDATE modeling_model_spec SET current_checksum=repeat('f',64);")
        p=self.plan_doc()
        self.assertIn('REVISION_INCONSISTENT',str(p['analysis']['blockers']))

    def test_recomputed_tampered_actions_are_rejected(self):
        self.plan_doc()
        p=json.loads(self.path.read_text());p['analysis']['retire_ids']=[]
        p.pop('checksum')
        payload=json.dumps(p).replace("'","''")
        checksum=sql("SELECT encode(sha256(convert_to('"+payload+"'::jsonb::text,'UTF8')),'hex');")
        p['checksum']=checksum
        self.path.write_text(json.dumps(p)+'\n')
        result=self.apply(success=False)
        self.assertIn('PLAN_ACTIONS_CHANGED',result.stderr)

    def test_cleared_generation_will_not_reuse_existing_ids(self):
        self.plan_doc();self.apply()
        identities=[]
        for model in self.models:
            unique='model.pm_analytics_v3.'+model['name']
            generations=int(sql("SELECT count(*) FROM modeling_model_implementation WHERE dbt_unique_id='"+unique+"' AND import_reset_id IS NOT NULL;"))
            self.assertGreater(generations,0)
            identity='default:'+self.plan+':pm_analytics_v3:'+unique+':generation:'+str(generations)
            target=str(uuid.UUID(bytes=hashlib.md5(identity.encode()).digest(),version=3))
            identities.append(target)
        self.assertEqual(len(set(identities)),53)
        self.assertFalse(set(identities)&set(self.ids))

if __name__=='__main__':unittest.main()
