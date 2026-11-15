from pathlib import Path
import json,csv,re,hashlib,subprocess
from urllib.parse import urlsplit,unquote
root=Path(__file__).resolve().parents[5]
b=root/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review'
f=b/'features/F3-数据建模完善与模块解耦'
readmes=list((f/'stories').glob('*/README.md'));tasks=list((f/'stories').glob('*/T*.md'))
assert len(readmes)==10 and len(tasks)==37
index=list(csv.DictReader((f/'assets/task-index.csv').open()))
assert len(index)==len(tasks)==len({row['Task'] for row in index})==37
ids={row['Task'] for row in index};edges={row['Task']:re.findall(r'F3/S\d+/T\d+',row['条件依赖']) for row in index}
for task,deps in edges.items():assert all(dep in ids and dep!=task for dep in deps),(task,deps)
def visit(task,chain):
 assert task not in chain,chain+[task]
 for dep in edges[task]:visit(dep,chain+[task])
for task in ids:visit(task,[])
for row in index:
 p=f/row['文档'];s=p.read_text();assert row['状态']=='DRAFT' and row['Task'] in s and row['测试场景'] in s
 for token in ['详细工作','输入、输出与接口','验收条件','关键失败','NOT_RUN']:
  assert token in s,(p,token)
errors=[];links=0
for p in list(f.rglob('*.md'))+[b/'it/f3-modeling/README.md',b/'features/F1-协议差距界面补齐与评审/assets/modeling-lifecycle-review-20261114.md']:
 for raw in re.findall(r'\[[^\]]*\]\(([^)]+)\)',p.read_text()):
  u=urlsplit(raw)
  if u.scheme or not u.path:continue
  target=(p.parent/unquote(u.path)).resolve();links+=1
  if not target.is_file():errors.append({'file':str(p.relative_to(root)),'link':raw})
assert not errors,errors
matrix=list(csv.DictReader((f/'assets/page-task-matrix.csv').open()));assert len(matrix)==14
assert len(re.findall(r'\| `TC-S\d+-T\d+`', (b/'it/f3-modeling/README.md').read_text()))==37
out={'result':'PASS','stories':10,'tasks':37,'all_product_statuses':'DRAFT','product_tests':'NOT_RUN','internal_links_checked':links,'dependency_cycle':'NONE','ui_matrix_rows':len(matrix),'source_commit':subprocess.check_output(['git','rev-parse','HEAD'],cwd=root).decode().strip()}
(b/'it/f3-modeling/documentation-review-20261114.json').write_text(json.dumps(out,ensure_ascii=False,indent=2)+'\n');print(json.dumps(out,ensure_ascii=False))
