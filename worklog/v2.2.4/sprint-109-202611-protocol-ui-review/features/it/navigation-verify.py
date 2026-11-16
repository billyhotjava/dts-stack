from pathlib import Path
from html.parser import HTMLParser
import hashlib
import json
import re
import sys

root=Path(sys.argv[1]).resolve()
feature=root/'worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F1-协议差距界面补齐与评审'
audit=json.loads((feature/'assets/page-navigation-audit.json').read_text())
manifest=json.loads((feature/'assets/ui-manifest.json').read_text())
assert len(audit['pages'])==len(manifest['pages'])==37
assert {p['key'] for p in audit['pages']}==set(manifest['pages'])
for name,expected in audit['source_files_sha256'].items():
    assert hashlib.sha256((root/name).read_bytes()).hexdigest()==expected,('Source changed; re-audit navigation',name)

seed=json.loads((root/'source/dts-admin/src/main/resources/config/data/portal-menu-seed.json').read_text())
menus={}
def collect(nodes,trail=()):
    for node in nodes:
        path=trail+(node['title'],)
        route=node.get('externalLink') or node.get('path','')
        if route.startswith('/'):menus[route]=list(path)
        collect(node.get('children',[]),path)
collect(seed['portalNavSections'])

class Navigation(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.inside=False
        self.links={}
        self.current=None
    def handle_starttag(self,tag,attrs):
        attrs=dict(attrs)
        if tag=='aside' and attrs.get('class')=='sidebar':self.inside=True
        if tag=='a' and self.inside and 'data-review-page' in attrs:
            key=attrs['data-review-page']
            assert key not in self.links,('Duplicate navigation',key)
            self.links[key]={'attrs':attrs,'text':''}
            self.current=key
    def handle_data(self,text):
        if self.current:self.links[self.current]['text']+=text
    def handle_endtag(self,tag):
        if tag=='a':self.current=None
        if tag=='aside':self.inside=False

embedded_integration={'queue-source','sync-plan','fill-forms','fill-tasks','fill-entry','fill-summary','file-import'}
expected={p['key']:p for p in audit['pages'] if p['key'] not in embedded_integration | {'standards','modeling','model-editor','metrics','scripts','query','alerts','assets','metadata','lifecycle','permissions','sensitive','masking','backup','quality-rules','quality-tasks','quality-report','apis','portal','reports','workbench','screens','screen-editor'}}
for page in audit['pages']:
    if page['host_menu_route'] in menus:
        assert menus[page['host_menu_route']]==page['menu_path'],page['key']
    assert (root/page['component']).is_file(),page['key']
    for evidence in page['route_evidence']:
        lines=(root/evidence['path']).read_text().splitlines()
        assert lines[evidence['line']-1].strip()==evidence['excerpt'],page['key']
    parser=Navigation();parser.feed((feature/'demo'/page['prototype']).read_text())
    assert set(parser.links)==set(expected),('Incomplete sidebar',page['key'])
    for key,link in parser.links.items():
        item=expected[key];attrs=link['attrs']
        assert attrs['href']==item['prototype']+('?view=business-domains' if key=='planning' else ''),key
        assert attrs['data-host-route']==item['host_menu_route'],key
        assert attrs['data-nav-kind']==item['navigation_kind'],key
        assert attrs['data-menu-trail']==' → '.join(item['menu_path']),key
        if item['navigation_kind'] in ['proposed_subview','admin_proposal']:assert '提案' in link['text'],key
        if item['navigation_kind']=='existing_route_without_menu':assert '无菜单' in link['text'],key
# All five existing planning entries must be retained in every business sidebar.
planning_menus={route:trail for route,trail in menus.items() if route.startswith('/data-architecture?view=')}
assert len(planning_menus)==5
assert {v['route'] for v in audit['planning_views']}==set(planning_menus)
for path in (feature/'demo').glob('*.html'):
    source=path.read_text()
    if '<aside class="sidebar">' not in source:continue
    sidebar=source.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    for view in audit['planning_views']:
        assert 'href="'+view['url']+'"' in sidebar,(path,view['key'])
        assert 'data-host-route="'+view['route']+'"' in sidebar,(path,view['key'])
        assert 'data-menu-trail="'+' → '.join(planning_menus[view['route']])+'"' in sidebar,(path,view['key'])
integration_menus={route:trail for route,trail in menus.items() if route.startswith('/foundation/')}
assert len(integration_menus)==8
assert {v['route'] for v in audit['integration_views']}==set(integration_menus)
for path in (feature/'demo').glob('*.html'):
    source=path.read_text()
    if '<aside class="sidebar">' not in source:continue
    group=re.search(r'<details class="nav-group"[^>]*><summary>(?:(?!</summary>).)*数据集成</summary>.*?</details>',source,re.S).group(0)
    assert len(re.findall('data-integration-menu=',group))==8
    assert '提案' not in group and '填报' not in group and '消息队列' not in group
    for view in audit['integration_views']:
        assert 'href="'+view['url']+'"' in group,(path,view['route'])
        assert 'data-host-route="'+view['route']+'"' in group,(path,view['route'])
        assert view['menu_path']==integration_menus[view['route']]
for key in embedded_integration:
    assert 'data-integration-subview' in (feature/'demo'/(key+'.html')).read_text()
# Existing modeling menus are preserved exactly; supplemental pages stay inside host views.
modeling_menus={route:trail for route,trail in menus.items() if route.startswith('/data-modeling/')}
assert len(modeling_menus)==19
assert {v['route'] for v in audit['modeling_views']}==set(modeling_menus)
for path in (feature/'demo').glob('*.html'):
    source=path.read_text()
    if '<aside class="sidebar">' not in source:continue
    group=re.search(r'<details class="nav-group"[^>]*><summary>(?:(?!</summary>).)*数据建模</summary>.*?</details>',source,re.S).group(0)
    assert group.count('data-modeling-menu=')==19,path
    assert '图形化数据加工' not in group
    for view in audit['modeling_views']:
        assert 'href="'+view['url']+'"' in group,(path,view['key'])
        assert 'data-host-route="'+view['route']+'"' in group,(path,view['key'])
        assert view['menu_path']==modeling_menus[view['route']]
        assert (root/view['component']).is_file()
development_menus={route:trail for route,trail in menus.items() if route.startswith('/ops/') or route in {'/explore/etl/scripts','/explore/workbench'}}
assert len(development_menus)==6
assert {v['route'] for v in audit['development_views']}==set(development_menus)
for path in (feature/'demo').glob('*.html'):
    source=path.read_text()
    if '<aside class="sidebar">' not in source:continue
    group=re.search(r'<details class="nav-group"[^>]*><summary>(?:(?!</summary>).)*数据开发与运维</summary>.*?</details>',source,re.S).group(0)
    assert group.count('data-development-menu=')==6,path
    for view in audit['development_views']:
        assert 'href="'+view['url']+'"' in group,(path,view['key'])
        assert view['menu_path']==development_menus[view['route']]
for view in audit['development_subviews']:
    assert (root/view['component']).is_file()
    assert view['route'] not in development_menus
# Asset governance retains three existing menus; child views have no new sidebar entries.
for view in audit['governance_views']:
    assert menus[view['route']]==view['menu_path']
    assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    source=path.read_text()
    if '<aside class="sidebar">' not in source:continue
    sidebar=source.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-governance-menu=')==11,path
    for view in audit['governance_views']:assert 'href="'+view['url']+'"' in sidebar,(path,view['key'])
for view in audit['governance_subviews']:
    assert (root/view['component']).is_file()
    assert view['route'] not in menus
model=(feature/'demo/model-editor.html').read_text()
for step in audit['model_steps']:
    assert 'data-tab="wb-'+step['key']+'"' in model
    assert step['label'] in model
assert '尚未执行构建' in model
print(json.dumps({'navigation_pages':37,'source_evidence':'PASS','host_menus':'PASS','sidebars_checked':37,'model_steps':'PASS'},ensure_ascii=False))

assert len(audit['quality_views'])==2 and len(audit['quality_subviews'])==17
for view in audit['quality_views']:
    assert menus[view['route']]==view['menu_path']
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-quality-menu=')==2,path
    for view in audit['quality_views']:assert 'href="'+view['url']+'"' in sidebar
for view in audit['quality_views']+audit['quality_subviews']:assert (root/view['component']).is_file()

assert len(audit['services_views'])==4
for view in audit['services_views']:
    assert menus[view['route']]==view['menu_path']
    assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-services-menu=')==4,path
    for view in audit['services_views']:assert 'href="'+view['url']+'"' in sidebar

assert len(audit['bi_views'])==2 and len(audit['bi_subviews'])==2
for view in audit['bi_views']:
    assert menus[view['route']]==view['menu_path']
for view in audit['bi_views']+audit['bi_subviews']:assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-bi-menu=')==2,path
    for view in audit['bi_views']:assert 'href="'+view['url']+'"' in sidebar

assert len(audit['dashboard_views'])==2 and len(audit['dashboard_subviews'])==7
for view in audit['dashboard_views']:assert menus[view['route']]==view['menu_path']
for view in audit['dashboard_views']+audit['dashboard_subviews']:assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-dashboard-menu=')==2,path
    assert 'data-review-page="portal"' not in sidebar and 'data-review-page="reports"' not in sidebar
    for view in audit['dashboard_views']:assert 'href="'+view['url']+'"' in sidebar

assert len(audit['workbench_views'])==2 and len(audit['workbench_subviews'])==2
for view in audit['workbench_views']:assert menus[view['route']]==view['menu_path']
for view in audit['workbench_views']+audit['workbench_subviews']:assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-workbench-menu=')==2,path
    assert 'data-review-page="workbench"' not in sidebar
    for view in audit['workbench_views']:assert 'href="'+view['url']+'"' in sidebar

assert len(audit['screens_views'])==1 and len(audit['screens_subviews'])==4
for view in audit['screens_views']:assert menus[view['route']]==view['menu_path']
for view in audit['screens_views']+audit['screens_subviews']:assert (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' not in text:continue
    sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
    assert sidebar.count('data-screens-menu=')==1,path
    assert 'data-review-page="screens"' not in sidebar and 'data-review-page="screen-editor"' not in sidebar
    for view in audit['screens_views']:assert 'href="'+view['url']+'"' in sidebar

assert len(audit['bi_semantic_subviews'])==6
for view in audit['bi_semantic_subviews']:
    assert view['route'] not in menus and not view['host_menu_route']
    assert view['kind']=='registered_no_menu' and (root/view['component']).is_file()
for path in (feature/'demo').glob('*.html'):
    text=path.read_text()
    if '<aside class="sidebar">' in text:
        sidebar=text.split('<aside class="sidebar">',1)[1].split('</aside>',1)[0]
        assert 'data-bi-semantic-menu=' not in sidebar

assert len(audit['bi_library_subviews'])==9
for view in audit['bi_library_subviews']:
    assert (root/view['component']).is_file()
    assert view['route'] not in menus
    assert view['host_menu_route'] in ('','/bi/data')

assert len(audit['bi_tools_subviews'])==3
for view in audit['bi_tools_subviews']:
    assert view['route'] not in menus and not view['host_menu_route']
    assert (root/view['component']).is_file()

assert len(audit['bi_cockpit_subviews'])==1
for view in audit['bi_cockpit_subviews']:
    assert view['route'] not in menus and not view['host_menu_route']
    assert (root/view['component']).is_file()
