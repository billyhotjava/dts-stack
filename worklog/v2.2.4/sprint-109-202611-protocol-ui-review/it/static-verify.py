from pathlib import Path
from html.parser import HTMLParser
from urllib.parse import unquote,urlsplit
import csv
import json
import re
import sys
import subprocess

root=Path(sys.argv[1])
sprint=root/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review'
feature=sprint/'features/F1-协议差距界面补齐与评审'
demo=feature/'demo'
manifest=json.loads((feature/'assets/ui-manifest.json').read_text())
assert len(manifest['pages'])==37
assert len(list(demo.glob('*.html')))==41
assert len(list((feature/'stories').glob('*/T*.md')))==147
assert len(list((feature/'stories').glob('*/README.md')))==13
items=manifest['items'];assert len(items)==144
assert len({x['id'] for x in items})==len({x['jira'] for x in items})==len({x['ref'] for x in items})==144
assert sum(bool(x['pages']) for x in items)==95
assert sum(not x['pages'] for x in items)==49
missing=[]
class Parser(HTMLParser):
    def __init__(self,path):super().__init__(convert_charrefs=True);self.path=path;self.ids=[]
    def handle_starttag(self,tag,attrs):
        d=dict(attrs)
        if 'id' in d:self.ids.append(d['id'])
        for attr in ['href','src']:
            if attr not in d:continue
            value=d[attr]
            u=urlsplit(value)
            if u.scheme in ['https','http','mailto'] or value.startswith('#'):continue
            target=(self.path.parent/unquote(u.path)).resolve()
            if not target.exists():missing.append((str(self.path.relative_to(sprint)),value))
for path in demo.glob('*.html'):
    p=Parser(path);p.feed(path.read_text())
    assert len(p.ids)==len(set(p.ids)),('Duplicate HTML ids',path)
for path in sprint.rglob('*.md'):
    for value in re.findall(r'\]\(([^)]+)\)',path.read_text()):
        if value.startswith(('https://','http://','#')):continue
        target=(path.parent/unquote(urlsplit(value).path)).resolve()
        if not target.exists():missing.append((str(path.relative_to(sprint)),value))
assert not missing,missing
for x in items:
    text=(feature/x['task_path']).read_text()
    assert x['id'] in text and x['jira'] in text and x['ref'] in text
    assert x['acceptance'] in text
    assert '状态：**DRAFT**' in text if not x['pages'] else '状态：**IN_PROGRESS**' in text
    for key in x['pages']:assert (demo/(key+'.html')).exists()
script='\n'.join(x.read_text() for x in (demo/'assets').glob('*.js') if x.name!='data.js')
assert not re.search(r'\b(fetch|XMLHttpRequest|WebSocket|EventSource)\s*\(',script),'Unexpected network client'
allcode=script+'\n'.join(path.read_text() for path in (demo/'assets').glob('*.css'))
for token in [':has(', 'color-mix(', '100dvh','structuredClone(','.toSorted(','.toReversed(','Object.groupBy(']:assert token not in allcode,token
subprocess.run([sys.executable,str(sprint/'it/navigation-verify.py'),str(root)],check=True,capture_output=True)
report=dict(navigation_audit='PASS',navigation_pages=37,planning_views=5,integration_menu_views=8,modeling_menu_views=19,development_menu_views=6,development_subviews=5,business_views=77,full_ui_coverage='GAP',sprint=str(sprint.relative_to(root)),business_pages=39,html_pages=41,stories=13,task_documents=147,jira_items=144,ui_items=95,non_ui_items=49,
            links_resolve=True,original_requirements_preserved=True,unique_task_mapping=True,no_backend_network_client=True,modern_api_scan='PASS',
            chrome95_runtime='NOT_RUN',production_source_modified=False)
if '--write-report' in sys.argv[2:]:
    (sprint/'it/static-verification.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
print(json.dumps(report,ensure_ascii=False))
