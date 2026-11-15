from pathlib import Path
from urllib.parse import urlsplit,unquote
import json,csv,re,hashlib,subprocess
root=Path(__file__).resolve().parents[5]
b=root/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review';f=b/'features/F3-数据建模完善与模块解耦';it=b/'it/f3-modeling'
tasks=list((f/'stories').glob('*/T*.md'));stories=list((f/'stories').glob('*/README.md'));assert len(tasks)==57 and len(stories)==15
index=list(csv.DictReader((f/'assets/task-index.csv').open()));assert len(index)==57
ids={r['Task'] for r in index};assert len(ids)==57
old=[r for r in index if int(r['Story'][1:])<=10];new=[r for r in index if int(r['Story'][1:])>=11];assert len(old)==37 and len(new)==20
old_counts={1:3,2:4,3:4,4:4,5:4,6:5,7:4,8:3,9:3,10:3};new_counts={11:4,12:4,13:5,14:4,15:3}
for number,count in old_counts.items():assert sum(r['Story']=='S'+str(number) for r in index)==count
for number,count in new_counts.items():assert sum(r['Story']=='S'+str(number) for r in index)==count
edges={r['Task']:re.findall(r'F3/S\d+/T\d+',r['条件依赖']) for r in index}
def walk(key,chain):
 assert key not in chain,chain+[key]
 for dep in edges[key]:assert dep in ids,(key,dep);walk(dep,chain+[key])
for key in ids:walk(key,[])
for r in index:
 s=(f/r['文档']).read_text();assert r['Task'] in s and r['状态']=='DRAFT' and re.search(r'状态：\*\*DRAFT',s),(r['Task'],'status')
 assert r['测试场景'] in s
 for token in ['详细工作','验收条件','关键失败','NOT_RUN']:assert token in s,(r['Task'],token)
 if r in new:
  for token in ['优先级/切片','输入与条件依赖','输出与复用位置','测试数据与验证方法','新增F1 Demo交互/Chrome95验收：**NOT_RUN**']:assert token in s,(r['Task'],token)
old_cases=set(re.findall(r'`(TC-S\d+-T\d+)`',(it/'README.md').read_text()));new_cases=set(re.findall(r'`(TC-S\d+-T\d+)`',(it/'dbt-elt-test-plan-20261114.md').read_text()));assert len(old_cases)==37 and len(new_cases)==20 and not old_cases&new_cases
assert {r['测试场景'] for r in old}==old_cases and {r['测试场景'] for r in new}==new_cases
matrix=list(csv.DictReader((f/'assets/dbt-discussion-task-matrix.csv').open()));assert len(matrix)==12
mapped=set()
for r in matrix:
 refs=re.findall(r'F3/S\d+/T\d+',r['F3 Task']);assert all(x in ids for x in refs);mapped.update(refs)
assert {r['Task'] for r in new}<=mapped
pages=list(csv.DictReader((f/'assets/page-task-matrix.csv').open()));assert len(pages)==22
assert sum(r['本次交互状态'].startswith('PLANNED') for r in pages)==8
links=0;missing=[]
for p in list(f.rglob('*.md'))+[it/'dbt-elt-test-plan-20261114.md',b/'README.md',root/'worklog/v2.2.4/sprint-queue.md']:
 for raw in re.findall(r'\[[^\]]*\]\(([^)]+)\)',p.read_text()):
  u=urlsplit(raw)
  if u.scheme or not u.path:continue
  links+=1;target=(p.parent/unquote(u.path)).resolve()
  if not target.is_file() and target!=(it/'documentation-dbt-review-20261114.json').resolve():missing.append({'file':str(p.relative_to(root)),'target':raw})
assert not missing,missing
protected=json.loads((it/'dbt-plan-protected-inputs-20261114.json').read_text())
for name,sha in protected['sha256'].items():assert hashlib.sha256((root/name).read_bytes()).hexdigest()==sha,('protected input changed',name)
f1=b/'features/F1-协议差距界面补齐与评审';f2=b/'features/F2-数据集成完善与稳定性治理';scount=13+len(list((f2/'stories').glob('*/README.md')))+15;tcount=147+len(list((f2/'stories').glob('*/T*.md')))+57
assert '3 Feature、'+str(scount)+' Story、'+str(tcount)+' Task' in (b/'README.md').read_text()
assert '3 Feature、'+str(scount)+' Story、'+str(tcount)+' Task' in (root/'worklog/v2.2.4/sprint-queue.md').read_text()
assert '15个Story、57个Task，全部DRAFT' in (f/'README.md').read_text()
readme=(f/'README.md').read_text();story_table=readme.split('## Story与详细Task\n',1)[1].split('## 可并存的事实',1)[0];assert len(re.findall(r'^\| \[S\d+ ',story_table,re.M))==15;assert '\n\n| [S11' not in story_table
assert subprocess.check_output(['git','status','--porcelain','--','source','builds','services'],cwd=root).decode()==''
source=json.loads((f/'assets/dbt-source-review-20261114.json').read_text());assert source['repo_pins']=={'dbt-core':'1.10.22','dbt-postgres':'1.10.0'}
for fact in source['facts']:
 lines=(root/fact['path']).read_text().splitlines();assert lines[fact['line']-1].strip()==fact['snippet']
assert '编译器当前989行' in (f/'assets/dbt-elt-modeling-design-20261114.md').read_text()
result={'result':'PASS_DOCUMENTATION_ONLY','date':'2026-11-14','source_commit':protected['source_commit'],'feature_stories':15,'feature_tasks':57,'original_tasks_preserved':37,'new_tasks':20,'all_task_states':'DRAFT','main_product_cases':57,'new_cases':'20 NOT_RUN','requirements_mapped':12,'page_matrix_rows':22,'new_page_rows':'8 PLANNED / NOT_RUN','internal_links_checked':links,'dependency_cycle':'NONE','sprint_totals':{'features':3,'stories':scount,'tasks':tcount},'protected_inputs_unchanged':len(protected['sha256']),'source_evidence_files':len(source['source_files']),'runtime_versions':'NOT_VERIFIED','new_product_tests':'NOT_RUN','new_demo_tests':'NOT_RUN','formal_build_deploy_business_acceptance':'NOT_RUN','graph_analysis':'UNRESOLVED_NO_INDEX','previous_phase_evidence':'UNCHANGED'}
result['changed_plan_sha256']={str(p.relative_to(root)):hashlib.sha256(p.read_bytes()).hexdigest() for p in f.rglob('*') if p.is_file()}
(it/'documentation-dbt-review-20261114.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n');print(json.dumps({k:v for k,v in result.items() if k!='changed_plan_sha256'},ensure_ascii=False))
