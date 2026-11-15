from pathlib import Path
from urllib.parse import unquote,urlsplit
import hashlib,json,re,csv,sys
root=Path(sys.argv[1]).resolve();b=root/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review';it=b/'it/f3-modeling';f1=b/'features/F1-协议差距界面补齐与评审';f3=b/'features/F3-数据建模完善与模块解耦'
r=json.loads((it/'prototype-verification-20261115.json').read_text())
for name,digest in r['inputs_sha256'].items():assert hashlib.sha256((root/name).read_bytes()).hexdigest()==digest,('Input changed',name)
assert len(list((f1/'demo').glob('*.html')))==42
assert len(list((f1/'stories').glob('*/T*.md')))==147
assert len(list((f3/'stories').glob('*/T*.md')))==57
assert len(list((f3/'stories').glob('*/README.md')))==15
assert all('状态：**DRAFT**' in p.read_text() for p in (f3/'stories').glob('*/T*.md'))
rows=list(csv.DictReader((f3/'assets/page-task-matrix.csv').open()));assert len(rows)==23
assert sum(any('STATIC_PROTOTYPE' in v for v in row.values()) for row in rows)==9
files=[f1/'README.md',f1/'assets/modeling-project-review-20261115.md',f3/'README.md',it/'README.md',b/'it/README.md']+list((f3/'stories').glob('S1[1-5]-*/T*.md'))
links=0
for p in files:
 for target in re.findall(r'\[[^\]]+\]\(([^\n)]+)\)',p.read_text()):
  parsed=urlsplit(target.strip('<>'))
  if parsed.scheme or not parsed.path:continue
  q=(p.parent/unquote(parsed.path)).resolve();assert q.exists(),('Broken link',str(p.relative_to(root)),target);links+=1
for mode in ['current','chromium95']:
 o=it/'prototype-20261115'/mode
 n=json.loads((o/'result.json').read_text());assert n['result']=='PASS' and len(n['checks'])==36 and not n['errors'] and not n['backendRequests']
 total=len(n['checks'])
 for name,count in [('lifecycle',22),('development',21),('governance',30)]:
  x=json.loads((o/'regression'/(name+'.json')).read_text());assert x['result']=='PASS' and len(x['checks'])==count;total+=len(x['checks'])
 assert total==109
 x=json.loads((o/'regression/navigation.json').read_text());assert x['result']=='PASS' and x['url_count']==161
assert r['graph_analysis']['status']=='UNRESOLVED'
assert r['production_tests']==r['build_package']==r['deployment']==r['business_acceptance']=='NOT_RUN'
assert r['full_platform_ui']=='GAP'
print(json.dumps({'result':'PASS','new_interaction_groups_per_browser':36,'related_groups_per_browser':109,'navigation_urls_per_browser':161,'task_status':'57 DRAFT','new_demo_mapping_rows':9,'current_document_links_checked':links,'full_platform_ui':'GAP','production_tests':'NOT_RUN','build_package':'NOT_RUN','deployment':'NOT_RUN','business_acceptance':'NOT_RUN'},ensure_ascii=False))
