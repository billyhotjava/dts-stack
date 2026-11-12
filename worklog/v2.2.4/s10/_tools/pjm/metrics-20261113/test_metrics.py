"""Development-only read-only formula tests against an isolated dbt project."""
from pathlib import Path
import datetime,decimal,io,json,os,re,subprocess,unittest,zipfile
ROOT=Path('/opt/prod/s10/v2.2.4')
PROJECT=Path(os.environ.get('PJM_METRIC_PROJECT','/var/tmp/pjm-r6-qa-20261113/project'))
PG=os.environ.get('PJM_METRIC_PG','pjm-metrics-r6-qa-20261113')
SCREENS=ROOT/'worklog/v2.2.4/s10/datagovernance/05-applications/pjm/current'
MANIFEST=json.loads((PROJECT/'target/manifest.json').read_text())
NODES={v['name']:v for v in MANIFEST['nodes'].values() if v['resource_type']=='model'}
def sql(query):
    r=subprocess.run(['docker','exec','-i',PG,'sh','-c',
      'u=$(printenv POSTGRES_USER); if [ -z "$u" ]; then u=postgres; fi; exec psql -XqAt -v ON_ERROR_STOP=1 -U "$u" -d biadmin'],
      input="BEGIN READ ONLY;SET LOCAL statement_timeout='30s';SET LOCAL lock_timeout='3s';\n"+query+"\nCOMMIT;",
      stdout=subprocess.PIPE,stderr=subprocess.PIPE,universal_newlines=True)
    if r.returncode:raise AssertionError(r.stderr)
    return [json.loads(line) for line in r.stdout.splitlines() if line.strip()]
def literal(value):
    if value is None:return 'NULL::numeric'
    if isinstance(value,bool):return 'true' if value else 'false'
    if isinstance(value,datetime.date):return "'"+value.isoformat()+"'::date"
    if isinstance(value,str):return "'"+value.replace("'","''")+"'"
    return str(value)
def model(name,sources):
    code=NODES[name]['compiled_code'].strip().rstrip(';');ctes=[]
    for i,(source,rows) in enumerate(sources.items()):
        cols=list(rows[0]);alias='sample_'+str(i)
        values=','.join('('+','.join(literal(row[col]) for col in cols)+')' for row in rows)
        ctes.append(alias+'('+','.join(cols)+') AS (VALUES '+values+')')
        code=code.replace(NODES[source]['relation_name'],alias)
    return sql('WITH '+','.join(ctes)+' SELECT row_to_json(t) FROM('+code+') t;')[0]
def render(query,params):
    query=re.sub(r'\[\[(.*?)\]\]',lambda m:m.group(1) if all(params.get(k) for k in re.findall(r'\{\{(\w+)\}\}',m.group(1))) else '',query,flags=re.S)
    return re.sub(r'\{\{(\w+)\}\}',lambda m:literal(params[m.group(1)]),query).strip().rstrip(';')
def pct(a,b):
    return float((decimal.Decimal(a)*100/decimal.Decimal(b)).quantize(decimal.Decimal('.01'),rounding=decimal.ROUND_HALF_UP)) if b else None
def expected(rows,params):
    completed=overdue=normal=total=outside=incomplete=ms_done=ms_open=high_open=late=abnormal=0
    for row in rows:
        if params.get('projectNo') and row['project_no']!=params['projectNo']:continue
        if params.get('deptId') and row['dept']!=params['deptId']:continue
        if params.get('riskLevel') and row['risk_level']!=params['riskLevel']:continue
        status=row['completion_status'];done=status in ['按时完成','超期已完成已变更','超期已完成未变更'];kind=row['node_type'];ms=kind in ['里程碑','里程碑节点'];nongeneral=kind not in ['一般','一般节点']
        if not params['dateFrom']<=row['plan_date']<=params['dateTo']:
            outside+=bool(done and row['actual_date'] and params['dateFrom']<=row['actual_date']<=params['dateTo']);continue
        total+=1;completed+=done;overdue+=status in ['超期已完成已变更','超期已完成未变更'];normal+=status=='正常待完成'
        opened=status in ['不正常待变更','超期未完成未变更','超期未完成已变更']
        incomplete+=opened;ms_done+=bool(ms and done);ms_open+=bool(ms and opened);high_open+=bool(opened and row['risk_level']=='高')
        late+=bool(nongeneral and status in ['超期未完成未变更','超期未完成已变更'])
        abnormal+=bool(nongeneral and status in ['不正常待变更','超期未完成未变更'])
    return {'pjm_prog_completion_rate':pct(completed+outside,total-normal+outside),
      'pjm_prog_milestone_completion_rate':pct(ms_done,ms_done+ms_open),'pjm_prog_abnormal_rate':pct(abnormal,total-normal),
      'pjm_prog_overdue_rate':pct(late,total-normal),'pjm_prog_overdue_completion_rate':pct(overdue+outside,total+outside),
      'pjm_prog_overdue_cnt':late,'pjm_prog_incomplete_cnt':incomplete,'pjm_prog_high_risk_incomplete':high_open,
      'pjm_risk_warning_index':ms_open*3+high_open*2+late}
class MetricTests(unittest.TestCase):
    def test_progress_denominator_and_missing_inputs(self):
        row={k:0 for k in NODES['biz_ads_progress_kpi_v2']['columns']}
        row.update(plan_year=2026,plan_month='2026-11',due_cnt=8,outside_completed_cnt=5,on_time_cnt=2,milestone_total_cnt=6,milestone_on_time_cnt=2,abnormal_pending_non_general_cnt=2,overdue_incomplete_unchanged_non_general_cnt=2)
        result=model('biz_ads_progress_derived_v2',{'biz_ads_progress_kpi_v2':[row]})
        self.assertEqual(result['pjm_prog_on_time_rate'],15.38);self.assertEqual(result['pjm_prog_health_score'],31.15)
        row.update(due_cnt=0,milestone_total_cnt=0,on_time_cnt=0)
        self.assertIsNone(model('biz_ads_progress_derived_v2',{'biz_ads_progress_kpi_v2':[row]})['pjm_prog_health_score'])
    def test_composite_weights_changed_overdue_and_missing_domains(self):
        p=dict(plan_year=2026,plan_month='2026-11',incomplete_milestone_cnt=3,incomplete_high_risk_cnt=4,overdue_incomplete_unchanged_non_general_cnt=2,overdue_incomplete_changed_non_general_cnt=5)
        sources={'biz_ads_progress_kpi_v2':[p],'biz_ads_progress_derived_v2':[dict(plan_year=2026,plan_month='2026-11',pjm_prog_health_score=50)],
          'biz_ads_quality_derived_v2':[dict(period_year=2026,period_month='2026-11',pjm_qual_health_score=60)],
          'biz_ads_tech_state_derived_v2':[dict(period_year=2026,period_month='2026-11',pjm_tech_health_score=70)]}
        r=model('biz_ads_composite_derived_v2',sources);self.assertEqual(r['pjm_composite_health'],59);self.assertEqual(r['pjm_risk_warning_index'],24)
        sources['biz_ads_quality_derived_v2'][0]['pjm_qual_health_score']=None
        r=model('biz_ads_composite_derived_v2',sources);self.assertIsNone(r['pjm_composite_health']);self.assertIsNone(r['health_warning_level'])
    def test_quality_stock_is_global(self):
        k=dict(period_year=2026,period_month='2026-11',new_issue_cnt=1,zero_completed_cnt=0,no_zero_plan_cnt=0)
        sources={'biz_ads_quality_kpi_v2':[k],'biz_dwd_quality_issue_v2':[dict(is_zero_completed=False,cat_design=True),dict(is_zero_completed=False,cat_design=False),dict(is_zero_completed=True,cat_design=False)]}
        r=model('biz_ads_quality_derived_v2',sources);self.assertEqual(r['pjm_qual_remaining_ratio'],200);self.assertEqual(r['pjm_qual_design_defect_ratio'],50);self.assertEqual(r['pjm_qual_health_score'],10)
        k['new_issue_cnt']=0;self.assertIsNone(model('biz_ads_quality_derived_v2',sources)['pjm_qual_health_score'])
    def test_tech_stock_includes_prior_month_and_excludes_future(self):
        k=dict(period_year=2026,period_month='2026-11',new_cat_i=1,total_change_cnt=1)
        rows=[]
        for date,signed,done,pending in [('2026-04-01',False,False,True),('2026-10-01',True,True,False),('2026-12-01',False,False,True)]:
            rows.append(dict(change_submit_time=datetime.date.fromisoformat(date),is_signature_completed=signed,is_cat_i=True,is_cat_ii=False,is_cat_iii=False,is_reform_done=done,is_reform_pending=pending))
        r=model('biz_ads_tech_state_derived_v2',{'biz_ads_tech_state_kpi_v2':[k],'biz_dwd_tech_state_v2':rows})
        self.assertEqual(r['pjm_tech_signature_rate'],50);self.assertEqual(r['pjm_tech_reform_rate'],50);self.assertEqual(r['pjm_tech_unsigned_ratio'],100);self.assertEqual(r['pjm_tech_health_score'],40)
    def test_five_averages_weight_actual_samples(self):
        for name in ['project_follow_up','quality_measure','risk_measure','tech_state_measure']:
            with self.subTest(model=name):
                rows=[dict(follow_up_year=2026,follow_up_month='2026-11',is_closed=True,measure_category='一般',closure_days=value,pending_days=0) for value in [1]+[10]*9]
                r=model('biz_ads_'+name+'_kpi_v2',{'biz_dwd_'+name+'_v2':rows})
                self.assertEqual(r['avg_closure_days'],9.1);self.assertEqual(r['measure_cnt'],10);self.assertEqual(r['closure_rate'],100)
        rows=[dict(contract_delivery_year=2026,contract_delivery_month='2026-11',dept_owner='D1',is_delivered=True,is_on_time_delivery=False,is_overdue_undelivered=False,is_long_cycle=False,is_high_risk=False,affects_major_node=False,delivery_delay_days=v) for v in [1]+[10]*9]
        r=model('biz_ads_material_delivery_kpi_v2',{'biz_dwd_material_delivery_v2':rows});self.assertEqual(r['avg_delay_days'],9.1);self.assertEqual(r['material_cnt'],10)
    def test_all_73_physical_schemas_match_r5(self):
        raw=subprocess.check_output(['git','-C',str(ROOT),'show','19c613c76f474ce2cd85a969fb0c37bb932458da:worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-r5-integrated.zip'])
        with zipfile.ZipFile(io.BytesIO(raw)) as z:old=json.loads(z.read('target/catalog.json'))
        new=json.loads((PROJECT/'target/catalog.json').read_text());self.assertEqual(set(old['nodes']),set(new['nodes']))
        for name,node in old['nodes'].items():
            self.assertEqual({k:v['type'] for k,v in node['columns'].items()},{k:v['type'] for k,v in new['nodes'][name]['columns'].items()},name)
    def test_screen_layout_and_parameter_bindings(self):
        for path in SCREENS.glob('*.json'):
            if path.name not in ['gpmc-overview-v4.json','gpmc-execution-board-v4.json','gpmc-drill-execution-v4.json']:continue
            current=json.loads(path.read_text());old=json.loads(subprocess.check_output(['git','-C',str(ROOT),'show','8c6c109de:'+str(path.relative_to(ROOT))]))
            before={c['id']:c for c in old['components']};self.assertEqual(set(before),{c['id'] for c in current['components']})
            for c in current['components']:
                for key in ['type','x','y','width','height','zIndex','visible','locked']:self.assertEqual(c.get(key),before[c['id']].get(key),(path.name,c['id'],key))
                conf=c.get('dataSource',{}).get('sqlConfig')
                if conf:self.assertEqual(set(re.findall(r'\{\{(\w+)\}\}',conf['query'])),{v['name'] for v in conf.get('parameterBindings',[])},c['id'])
    def test_three_screens_against_independent_ods_counts(self):
        raw=sql("SELECT row_to_json(t) FROM(SELECT project_no,dept,risk_level,completion_status,node_type,plan_date,actual_date FROM ods_project_subject_domain_v2)t;")
        filters=[{}]+[dict(projectNo=v) for v in sorted({r['project_no'] for r in raw})]+[dict(deptId=v) for v in sorted({r['dept'] for r in raw})]+[dict(riskLevel=v) for v in ['高','中','低']]
        cards=[]
        for name in ['gpmc-overview-v4.json','gpmc-execution-board-v4.json','gpmc-drill-execution-v4.json']:
            for c in json.loads((SCREENS/name).read_text())['components']:
                if c.get('type')=='number-card' and c.get('config',{}).get('metricCode','').startswith(('pjm_prog_','pjm_risk_warning_index')):cards.append(c)
        statements=[];expectations=[]
        for begin,end in [('2026-01-01','2026-12-31'),('2026-06-15','2026-10-15'),('2026-11-01','2026-11-30'),('2027-01-01','2027-05-31')]:
            for f in filters:
                params=dict(dateFrom=begin,dateTo=end,**f);values=expected(raw,params)
                for c in cards:
                    want=values[c['config']['metricCode']];idx=len(expectations);expectations.append((want,c['id'],params))
                    statements.append("SELECT json_build_object('i',"+str(idx)+",'v',row_to_json(t)) FROM("+render(c['dataSource']['sqlConfig']['query'],params)+") t;")
        rows=sql('\n'.join(statements));self.assertEqual(len(rows),len(expectations))
        for row in rows:
            want,name,params=expectations[row['i']];self.assertEqual(next(iter(row['v'].values())),want,(name,params,row['v']))
        print('Verified',len(rows),'screen query results from',len(raw),'ODS rows')
if __name__=='__main__':unittest.main()
