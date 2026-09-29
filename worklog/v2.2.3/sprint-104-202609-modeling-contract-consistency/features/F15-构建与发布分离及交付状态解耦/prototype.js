(function () {
  'use strict';
  const KEY = 'dts-f15-prototype-v4', E = F15Prototype.ENV, roles = F15Prototype.ROLES;
  let saved; try { saved = JSON.parse(sessionStorage.getItem(KEY)); } catch (_) { saved = null; }
  let store = F15Prototype.createStore(saved);
  const U = {route: 'workbench', tab: {}, filters: {}, page: 1, size: 10, ctx: null, focus: null, dialog: null, trigger: null};
  const $ = id => document.getElementById(id);
  const esc = v => String(v == null ? '' : v).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const chip = (t, tone) => '<span class="chip chip--' + (tone || 'none') + '">' + esc(t) + '</span>';
  const note = t => '<span class="cell-note">' + esc(t) + '</span>';
  const btn = (text, action, id, tone, disabled) => '<button type="button" class="btn btn--sm ' + (tone ? 'btn--' + tone : '') + '" data-a="' + action + '" data-id="' + esc(id || '') + '"' + (disabled ? ' disabled' : '') + '>' + esc(text) + '</button>';
  const options = (rows, value) => rows.map(r => '<option value="' + esc(r[0]) + '"' + (r[0] === value ? ' selected' : '') + '>' + esc(r[1]) + '</option>').join('');
  const select = (label, id, rows, value) => '<label class="filter-label">' + label + '<select id="' + id + '" aria-label="' + label + '">' + options(rows, value) + '</select></label>';
  const envRows = [['ALL','全部环境']].concat(Object.entries(E));
  const table = (head, rows) => '<div class="table-wrap"><table><thead><tr>' + head.map(h=>'<th>'+h+'</th>').join('') + '</tr></thead><tbody>' + (rows.length ? rows.join('') : '<tr><td colspan="'+head.length+'" class="empty">暂无符合条件的记录</td></tr>') + '</tbody></table></div>';
  const row = cells => '<tr>' + cells.map(c=>'<td>'+c+'</td>').join('') + '</tr>';
  const header = (title, desc) => '<div class="page-header"><div><h1>' + title + '</h1><p>' + desc + '</p></div></div>';
  const card = body => '<section class="card">' + body + '</section>';
  const owner = () => store.S.settings.role === 'owner';
  const mode = b => b && b.mode === 'SCHEMA_ONLY' ? '仅结构' : '数据构建';
  const buildLabel = b => !b ? '未构建' : ({running:'构建中',pending:'待确认',success:b.mode==='SCHEMA_ONLY'?'结构已创建':'构建完成',failed:'构建失败',abandoned:'已放弃'}[b.state] || '未知');
  const tone = state => ({success:'ok',ready:'ok',passed:'ok',ok:'ok',failed:'bad',running:'run',syncing:'run',deploying:'run',pending:'warn',queued:'run'}[state] || 'none');
  function persist() { try { sessionStorage.setItem(KEY, JSON.stringify(store.S)); } catch (_) { toast('浏览器存储不可用，刷新将恢复初始场景'); } }
  function toast(text) { $('toast').textContent = text; $('toast').classList.add('show'); clearTimeout(toast.timer); toast.timer = setTimeout(()=>$('toast').classList.remove('show'), 4200); }
  function modelText(m) { return '<div class="model-name">' + esc(m.cn) + '</div><span class="sub mono">' + esc(m.name) + '</span>'; }
  function routeTitle(route) { return {workbench:'模型工作台',catalog:'数据资产目录',quality:'质量管控','quality/report':'质量报告',ops:'任务实例监控',access:'权限申请',todo:'待办事项'}[route]; }
  function go(route, ctx) {
    U.route = routeTitle(route) ? route : 'workbench'; U.ctx = ctx || null; U.focus = ctx && ctx.modelId;
    const params = new URLSearchParams(); if (ctx) Object.entries(ctx).forEach(([k,v])=>{if(v)params.set(k,v);});
    history.replaceState(null, '', '#/' + U.route + (params.toString() ? '?' + params.toString() : ''));
    if (ctx && ctx.env) { U.filters.catalogEnv = ctx.env; U.filters.qualityEnv = ctx.env; }
    $('moduleNav').classList.remove('open'); $('navToggle').setAttribute('aria-expanded','false'); render(); window.scrollTo(0,0);
  }
  function readRoute() {
    const bits = location.hash.replace(/^#\//,'').split('?'), params = new URLSearchParams(bits[1] || '');
    U.route = routeTitle(bits[0]) ? bits[0] : 'workbench'; U.ctx = params.has('modelId') ? Object.fromEntries(params) : null;
    if (U.ctx) { U.focus = U.ctx.modelId; U.filters.catalogEnv = U.ctx.env; U.filters.qualityEnv = U.ctx.env; }
  }
  function open(kind, id, extra) {
    U.trigger = document.activeElement && {action:document.activeElement.dataset.a,id:document.activeElement.dataset.id};
    U.dialog = Object.assign({kind,id,draft:{},error:'',dirty:false}, extra || {}); dialogs.prepare(); renderDialog();
    $('modalOverlay').classList.add('open'); $('modalOverlay').setAttribute('aria-hidden','false');
    document.querySelector('.shell').setAttribute('aria-hidden','true');
    const first = $('modalBody').querySelector('input:not([type=checkbox]),textarea,select') || $('modalFoot').querySelector('button:not([disabled])') || document.querySelector('.modal__close'); first.focus();
  }
  function close(force) {
    if (!force && U.dialog && U.dialog.dirty) { U.dialog.confirmDiscard = true; renderDialog(); return; }
    U.dialog = null; $('modalOverlay').classList.remove('open'); $('modalOverlay').setAttribute('aria-hidden','true'); document.querySelector('.shell').removeAttribute('aria-hidden');
    render(); const t=U.trigger;
    const trigger=t && t.action && Array.from(document.querySelectorAll('[data-a]')).find(el=>el.dataset.a===t.action && el.dataset.id===t.id);
    if(trigger){const details=trigger.closest('details');if(details&&!details.open)details.querySelector('summary').focus();else trigger.focus();} else $('consoleHead').focus();
  }
  function renderDialog() {
    if (!U.dialog) return;
    const active=document.activeElement, focusId=active&&active.id;
    const out = dialogs.render(); $('modalTitle').textContent = out.title;
    const body = (U.dialog.error ? '<div class="error-text" role="alert">' + esc(U.dialog.error) + '</div>' : '') + out.body;
    const foot = U.dialog.confirmDiscard ? '<p class="note">有未保存内容，是否放弃？</p>' + btn('继续编辑','keepDraft') + btn('放弃修改并关闭','discardDraft','','danger') : out.foot;
    if ($('modalBody').dataset.rendered !== body) { $('modalBody').innerHTML = body; $('modalBody').dataset.rendered = body; }
    if ($('modalFoot').dataset.rendered !== foot) { $('modalFoot').innerHTML = foot; $('modalFoot').dataset.rendered = foot; }
    if(focusId&&$(focusId))$(focusId).focus();
  }
  function buildCell(b) { return chip(buildLabel(b), b ? tone(b.state) : 'none') + (b ? note('r'+b.rev+' · '+E[b.env]+' · '+mode(b)) + (b.state==='success'&&!b.valid ? note('历史成功；当前目标需重新确认') : b.state==='failed'?note(b.reason):'') : ''); }
  function pageWorkbench() {
    const f=U.filters, query=(f.search||'').toLowerCase(), env=f.env||'ALL';
    const list=store.S.models.filter(m=>(!query || (m.cn+' '+m.name).toLowerCase().includes(query)) && (!f.layer||f.layer==='ALL'||m.layer===f.layer));
    const total=Math.max(1,Math.ceil(list.length/U.size));U.page=Math.min(U.page,total);
    const rows=list.slice((U.page-1)*U.size,U.page*U.size).map(m=>{
      const b=store.latest(m,env==='ALL'?null:env), pubs=store.S.publications.filter(p=>p.modelId===m.id&&p.active&&(env==='ALL'||p.env===env));
      const actions='<div class="row-actions">'+btn('编辑','edit',m.id,'',!owner())+btn(b&&b.state==='running'?'查看构建':'构建','build',m.id,'primary')+'<details class="more"><summary>更多</summary>'+btn('校验设计','validate',m.id,'',!owner())+btn('版本发布','publish',m.id)+btn('版本与构建记录','history',m.id)+'</details></div>';
      return '<tr'+(U.focus===m.id?' class="focus"':'')+'>'+[['模型','<span class="layer">'+m.layer+'</span>'+modelText(m)],['当前设计版本','<b>r'+m.design+'</b>'+note(m.designState)],['最近构建结果',m.lock?chip('暂不能构建','warn')+note('存在发布占用；历史记录仍保留'):buildCell(b)],['已发布版本',pubs.length?pubs.map(p=>'<b>r'+p.rev+'</b>'+note(E[p.env])).join(''):chip('未发布')],['操作',actions]].map(c=>'<td data-label="'+c[0]+'">'+c[1]+'</td>').join('')+'</tr>';
    });
    return header('模型工作台','保存设计即可结束；需要物理落地时再构建。发布版本按需办理。')+'<div class="filters"><input id="modelSearch" aria-label="搜索模型" placeholder="搜索业务名称或技术名称" value="'+esc(f.search||'')+'">'+select('数仓分层','modelLayer',[['ALL','全部分层'],...['DIM','DWD','DWS','ADS'].map(v=>[v,v])],f.layer||'ALL')+select('构建环境','modelEnv',envRows,env)+'</div>'+card('<table class="model-table" aria-label="模型列表"><colgroup><col class="model-col"><col class="version-col"><col class="build-col"><col class="published-col"><col class="actions-col"></colgroup><thead><tr><th>模型</th><th>当前设计版本</th><th>最近构建结果</th><th>已发布版本</th><th>操作</th></tr></thead><tbody>'+rows.join('')+'</tbody></table>'+(rows.length?'':'<p class="empty">没有匹配的模型</p>')+'<div class="pager"><span>共 '+list.length+' 项 · '+U.page+'/'+total+' 页</span>'+select('每页条数','pageSize',[['10','10 条'],['20','20 条']],String(U.size))+btn('上一页','prev','','',U.page===1)+btn('下一页','next','','',U.page===total)+'</div>');
  }
  function assetLabel(a) { const b=store.build(a.buildId);return modelText(store.model(a.modelId))+note(E[a.env]+' · r'+b.rev+' · '+mode(b))+note(a.target); }
  function qualityCell(a) {
    const b=store.build(a.buildId),q=store.report(a,b);
    if(!a.rules.length)return chip('未配置规则','warn');
    if(!q)return chip('本次构建未验证','none');
    return q.execution==='running'?chip('执行中','run'):q.execution==='failed'?chip('执行失败','bad'):chip(q.conclusion==='passed'?'数据合格':'数据不合格',q.conclusion==='passed'?'ok':'bad');
  }
  function filteredAssets(kind) {
    const env=U.filters[kind+'Env']||'prod', q=(U.filters.assetSearch||'').toLowerCase();
    return store.S.assets.filter(a=>(env==='ALL'||a.env===env)&&(!q||(store.model(a.modelId).cn+' '+a.target).toLowerCase().includes(q))&&(!U.filters.assetLayer||U.filters.assetLayer==='ALL'||store.model(a.modelId).layer===U.filters.assetLayer));
  }
  function pageCatalog() {
    const list=filteredAssets('catalog'), records=store.S.registrations.filter(r=>['queued','failed'].includes(r.state));
    let html=header('数据资产目录','技术产物按环境与目标独立登记；登记、分析同步与我的访问权限分别显示。');
    if(records.length) html+=card('<div class="card__head"><strong>模型产出登记</strong><span>所有环境的待处理项；不必先发起发布</span></div>'+table(['模型与构建','登记状态','原因','操作'],records.map(r=>{const b=store.build(r.buildId);return row([modelText(store.model(r.modelId))+note(E[b.env]+' · r'+b.rev+' · '+b.id),chip(r.state==='queued'?'登记排队中':'登记失败',tone(r.state)),esc(r.reason||'等待目录服务处理')+note('尝试 '+r.attempt+' 次'),btn('重试登记','retryCatalog',r.id,'',!owner()||r.state!=='failed')]);})));
    html+='<div class="filters spaced">'+select('资产环境','catalogEnv',envRows,U.filters.catalogEnv||'prod')+'<input id="assetSearch" aria-label="搜索资产" placeholder="搜索资产名称或目标表" value="'+esc(U.filters.assetSearch||'')+'">'+select('资产分层','assetLayer',[['ALL','全部分层'],...['DIM','DWD','DWS','ADS'].map(v=>[v,v])],U.filters.assetLayer||'ALL')+'</div>';
    html+=card(table(['资产 / 目标','密级 / 归属','我的访问权限','分析同步','质量','操作'],list.map(a=>{
      const labels={none:'未同步',syncing:'同步中',ok:'已同步',failed:'同步失败'}, owned=a.grants.includes(store.S.settings.role);
      return row([assetLabel(a),'<span class="tag '+(a.level==='秘密'?'tag--secret':'')+'">'+a.level+'</span>'+note(store.model(a.modelId).owner),chip(owned?'已授权':'未授权',owned?'ok':'none'),chip(labels[a.serving.state],tone(a.serving.state))+note('同步元数据不代表已获数据访问权'),qualityCell(a),'<div class="row-actions">'+btn('详情','asset',a.id)+btn(a.serving.state==='failed'?'重试同步':'同步到分析','syncServing',a.id,'',!owner()||a.serving.state==='syncing')+(!owned?btn('申请权限','applyAccess',a.id):'')+'</div>']);})));
    return html;
  }
  function pageAccess() {
    return header('权限申请','审批只授予申请人对指定环境、目标资产的访问权限。')+card(table(['资产','申请人','状态','操作'],store.S.access.map(r=>row([assetLabel(store.asset(r.assetId)),roles[r.applicant],chip(r.state==='approved'?'已通过':'待审批',r.state==='approved'?'ok':'warn'),btn('审批通过','approveAccess',r.id,'',store.S.settings.role!=='reviewer'||r.state!=='pending'||r.applicant===store.S.settings.role)]))));
  }
  function pageQuality() {
    const sub=U.route==='quality/report'?'report':U.tab.quality||'tables', list=filteredAssets('quality');
    const tabs='<div class="tabs">'+[['tables','按表配置'],['runs','运行记录'],['report','质量报告']].map(([key,label])=>'<button data-tab="quality" data-value="'+key+'" class="'+(key===sub?'on':'')+'">'+label+'</button>').join('')+'</div>';
    const filters='<div class="filters">'+select('质量资产环境','qualityEnv',envRows,U.filters.qualityEnv||'prod')+'</div>';
    let body;
    if(sub==='tables')body=table(['资产 / 目标','规则','最近结论','操作'],list.map(a=>row([assetLabel(a),a.rules.length+' 条 · 规则版本 '+a.ruleVersion,qualityCell(a),'<div class="row-actions">'+btn('配置规则','rules',a.id,'',!owner())+btn('执行检查','runQuality',a.id,'primary',!owner()||!a.rules.length)+btn('查看报告','report',a.id)+'</div>'])));
    else body=table(['资产 / 构建','规则版本','执行','数据结论','记录'],store.S.qualityRuns.filter(q=>list.some(a=>a.id===q.assetId)).slice().reverse().map(q=>row([modelText(store.model(store.asset(q.assetId).modelId))+note(E[q.env]+' · r'+q.rev+' · '+q.buildId),String(q.ruleVersion),chip({running:'执行中',success:'执行成功',failed:'执行失败'}[q.execution],tone(q.execution)),q.execution==='failed'?chip('未形成结论'):chip({passed:'合格',failed:'不合格',unknown:'待确认'}[q.conclusion],tone(q.conclusion)),esc(q.at)+(store.asset(q.assetId).buildId!==q.buildId?note('历史构建报告；不作为当前证明'):'')])));
    return header('质量管控','配置规则、执行检查、查看报告分别办理；执行失败与数据不合格分开记录。')+tabs+filters+card(body);
  }
  function pageOps() {
    const tab=U.tab.ops||'instances';
    let html=header('任务实例监控','构建和日常运行各自留存历史。部署成功后再启用调度；部署失败保留原运行版本。')+'<div class="tabs">'+[['instances','任务实例'],['schedule','调度计划']].map(([k,v])=>'<button data-tab="ops" data-value="'+k+'" class="'+(tab===k?'on':'')+'">'+v+'</button>').join('')+'</div>';
    if(tab==='schedule') {
      const groups=new Map();store.S.publications.forEach(p=>groups.set(p.modelId+'|'+p.env,{modelId:p.modelId,env:p.env}));
      return html+card(table(['模型 / 环境','正式版本','运行版本 / 状态','调度','操作'],Array.from(groups.values()).map(g=>{
        const m=store.model(g.modelId),p=store.publication(m,g.env),d=store.S.deployments.find(x=>x.modelId===g.modelId&&x.env===g.env),current=d&&store.S.publications.find(x=>x.id===d.activePublicationId), op=store.S.settings.role==='operator';
        return row([modelText(m)+note(E[g.env]),p?'r'+p.rev:chip('无正式版本'),(current?'r'+current.rev: '未部署')+note(d?({deploying:'部署中',ready:d.enabled?'已启用':'已部署，未启用',failed:'部署失败；旧运行状态保留'}[d.state]):'')+(current&&!store.validBuild(store.build(current.buildId))?note('运行目标已失效，需处理'):''),esc(d&&d.cron||'—'),'<div class="row-actions">'+btn('配置 / 切换版本','deployment',m.id+'|'+g.env,'',!op)+(d?btn(d.enabled?'停用':'启用','toggleRun',d.id,'',!op||d.state==='deploying')+btn('运行一次','runNow',d.id,'',!op||!d.enabled):'')+'</div>']);})));
    }
    const rows=store.S.builds.map(b=>({kind:'build',id:b.id,modelId:b.modelId,state:b.state,env:b.env,rev:b.rev,at:b.at,reason:b.reason||mode(b),sql:b.sqlExecutions})).concat(store.S.runs.map(r=>Object.assign({kind:'run'},r)));
    const q=(U.filters.opsSearch||'').toLowerCase(), state=U.filters.opsState||'ALL';
    html+='<div class="filters"><input id="opsSearch" aria-label="搜索任务" placeholder="搜索模型或执行编号" value="'+esc(U.filters.opsSearch||'')+'">'+select('执行状态','opsState',[['ALL','全部状态'],['running','执行中'],['success','成功'],['failed','失败'],['pending','待确认'],['abandoned','已放弃']],state)+'</div>';
    const visible=rows.filter(r=>(state==='ALL'||r.state===state)&&(!q||(store.model(r.modelId).cn+' '+r.id).toLowerCase().includes(q)));
    const resultRows=visible.slice().reverse().map(r=>row([
      modelText(store.model(r.modelId))+note(r.id),
      (r.kind==='build'?'模型构建':'调度运行')+note(E[r.env]+' · r'+r.rev),
      chip({running:'执行中',success:'成功',failed:'失败',pending:'待确认',abandoned:'已放弃'}[r.state]||r.state,tone(r.state)),esc(r.at),
      r.kind==='build'?note(r.reason||'')+note('SQL 执行 '+r.sql+' 次')+btn('构建记录','history',r.modelId):note('保留本次结果')+btn('重试运行','retryRun',r.id,'',r.state!=='failed'||store.S.settings.role!=='operator')
    ]));
    return html+card(table(['模型 / 执行编号','类别 / 环境','状态','时间','结果 / 操作'],resultRows));
  }
  function todos() {
    const list=[];
    store.S.registrations.filter(r=>r.state==='failed').forEach(r=>list.push({title:store.model(r.modelId).cn+' 登记失败',route:'catalog',modelId:r.modelId,env:store.build(r.buildId).env}));
    store.S.assets.forEach(a=>{const q=store.report(a,store.build(a.buildId));if(q&&(q.execution==='failed'||q.conclusion==='failed'))list.push({title:store.model(a.modelId).cn+' 质量待处理',route:'quality',modelId:a.modelId,env:a.env});if(a.serving.state==='failed')list.push({title:store.model(a.modelId).cn+' 分析同步失败',route:'catalog',modelId:a.modelId,env:a.env});});
    store.S.requests.filter(r=>r.state==='review'&&safelyReviewable(r)).forEach(r=>list.push({title:store.model(r.modelId).cn+' 发布待评审',route:'publish',modelId:r.modelId,buildId:r.buildId}));
    store.S.access.filter(r=>r.state==='pending').forEach(r=>list.push({title:'资产访问申请待审批',route:'access',modelId:store.asset(r.assetId).modelId}));
    store.S.deployments.filter(d=>d.state==='failed').forEach(d=>list.push({title:store.model(d.modelId).cn+' 部署失败',route:'ops',modelId:d.modelId,env:d.env}));
    return list;
  }
  function pageTodo() { return header('待办事项','只汇总需要处理的事项，具体操作仍在所属功能完成。')+card(table(['事项','所属功能','操作'],todos().map((t,i)=>row([esc(t.title)+note(t.env?E[t.env]:''),t.route==='publish'?'版本发布':routeTitle(t.route),btn('去处理','todo',String(i))])))); }
  function safelyReviewable(r) { const b=store.build(r.buildId);return store.validBuild(b)&&r.proof===store.proof(b)&&!store.checks(b).some(c=>c.state==='bad'); }
  function badges() {
    const counts={todo:todos().length,catalog:store.S.registrations.filter(r=>r.state==='failed').length,quality:store.S.assets.filter(a=>{const q=store.report(a,store.build(a.buildId));return q&&(q.execution==='failed'||q.conclusion==='failed');}).length,ops:store.S.deployments.filter(d=>d.state==='failed').length};
    Object.entries(counts).forEach(([key,n])=>$('badge-'+key).innerHTML=n?'<span class="badge">'+n+'</span>':'');
  }
  function render() {
    const active=document.activeElement, focusId=active&&active.id, pos=active&&active.selectionStart;
    $('crumbs').textContent=routeTitle(U.route);document.querySelectorAll('[data-route]').forEach(el=>el.classList.toggle('active',el.dataset.route===U.route));
    let html='';if(U.ctx&&store.model(U.ctx.modelId))html='<div class="ctx"><span>来自'+(U.ctx.from==='publish'?'版本发布':'关联操作')+' · '+esc(store.model(U.ctx.modelId).cn)+(U.ctx.env?' · '+E[U.ctx.env]:'')+'</span>'+btn('返回模型','backToModel')+'</div>';
    html+=({workbench:pageWorkbench,catalog:pageCatalog,access:pageAccess,quality:pageQuality,'quality/report':pageQuality,ops:pageOps,todo:pageTodo}[U.route])();$('page').innerHTML=html;
    document.querySelectorAll('[data-setting]').forEach(el=>el.value=store.S.settings[el.dataset.setting]);badges();renderDialog();
    if(focusId&&$(focusId)){const el=$(focusId);el.focus();if(typeof pos==='number'&&typeof el.setSelectionRange==='function'&&/^(INPUT|TEXTAREA)$/.test(el.tagName))try{el.setSelectionRange(pos,pos);}catch(_){/* selects and checkboxes do not have text selection */}}
  }
  const api={U, get store(){return store;}, E, roles, esc, chip, note, btn, options, table, row, card, header, modelText, assetLabel, buildLabel, tone, mode, open, close, go, toast, persist, render, owner};
  const dialogs=F15Dialogs(api);
  function act(action,id,el) {
    if(dialogs.handle(action,id,el))return;
    switch(action){
      case 'edit':open('edit',id);return;
      case 'validate':store.need('owner');store.model(id).designState='已校验';toast('设计校验通过；未触发构建、登记或发布');break;
      case 'build':open('build',id);return;
      case 'publish':open('publish',id);return;
      case 'history':open('history',id);return;
      case 'asset':open('asset',id);return;
      case 'rules':open('rules',id);return;
      case 'report':open('report',id);return;
      case 'deployment':open('deployment',id);return;
      case 'retryCatalog':store.retryCatalog(id);toast('已重试登记，构建 SQL 次数不变');break;
      case 'runQuality':store.runQuality(id);toast('质量检查已受理，可在运行记录查看');break;
      case 'syncServing':store.syncServing(id);toast('分析同步已受理；登记和构建结果保持');break;
      case 'applyAccess':store.applyAccess(id);toast('已提交当前身份的访问申请');break;
      case 'approveAccess':store.approveAccess(id);toast('仅申请人获得该资产权限');break;
      case 'toggleRun':{const d=store.S.deployments.find(x=>x.id===id);store.enable(id,!d.enabled);toast(d.enabled?'已启用调度':'已停用调度');break;}
      case 'runNow':store.runDeployment(id);toast('运行已受理，发布和构建结果保持');break;
      case 'retryRun':{const r=store.S.runs.find(x=>x.id===id),d=store.S.deployments.find(x=>x.id===r.deploymentId);if(d.activePublicationId!==r.publicationId)throw new Error('运行版本已切换，请先明确恢复原版本或选择当前版本运行');store.runDeployment(d.id);toast('已创建新的运行尝试，失败记录保留');break;}
      case 'prev':U.page-=1;break;
      case 'next':U.page+=1;break;
      case 'todo':{const t=todos()[Number(id)];if(t.route==='publish'){go('workbench');open('publish',t.modelId,{buildId:t.buildId});return;}if(t.route==='ops')U.tab.ops='schedule';go(t.route,{modelId:t.modelId,env:t.env,from:'todo'});return;}
      case 'backToModel':{const ctx=U.ctx;go('workbench');if(ctx&&ctx.from==='publish')open('publish',ctx.modelId,{buildId:ctx.buildId});return;}
    }
    persist();render();
  }
  document.addEventListener('click',event=>{
    const nav=event.target.closest('[data-route]');if(nav){go(nav.dataset.route);return;}
    const tab=event.target.closest('[data-tab]');if(tab){U.tab[tab.dataset.tab]=tab.dataset.value;if(U.route==='quality/report')U.route='quality';render();return;}
    const el=event.target.closest('[data-a]');if(!el||el.disabled)return;
    try{act(el.dataset.a,el.dataset.id,el);}catch(error){if(U.dialog){U.dialog.error=error.message;renderDialog();}else toast(error.message);persist();}
  });
  document.addEventListener('input',event=>{
    const el=event.target;if(el.dataset.form){dialogs.input(el);return;}
    const keys={modelSearch:'search',assetSearch:'assetSearch',opsSearch:'opsSearch'};
    if(keys[el.id]){U.filters[keys[el.id]]=el.value;U.page=1;render();}
  });
  document.addEventListener('change',event=>{
    const el=event.target;
    if(el.dataset.setting){store.S.settings[el.dataset.setting]=el.value;persist();render();return;}
    if(el.dataset.form){dialogs.input(el);if(el.tagName==='SELECT'||el.type==='checkbox')renderDialog();return;}
    if(el.id==='pageSize'){U.size=Number(el.value);U.page=1;render();return;}
    const keys={modelLayer:'layer',modelEnv:'env',catalogEnv:'catalogEnv',qualityEnv:'qualityEnv',assetLayer:'assetLayer',opsState:'opsState'};
    if(keys[el.id]){U.filters[keys[el.id]]=el.value;U.page=1;render();}
  });
  document.addEventListener('keydown',event=>{
    if(!U.dialog)return;
    if(event.key==='Escape'){event.preventDefault();close();return;}
    if(event.key==='Tab'){
      const els=Array.from($('modalOverlay').querySelectorAll('button:not([disabled]),input:not([disabled]),select:not([disabled]),textarea:not([disabled]),summary,[tabindex="0"]')).filter(el=>el.getClientRects().length);
      const first=els[0],last=els[els.length-1];if(event.shiftKey&&document.activeElement===first){event.preventDefault();last.focus();}else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first.focus();}
    }
  });
  $('navToggle').addEventListener('click',()=>{const open=$('moduleNav').classList.toggle('open');$('navToggle').setAttribute('aria-expanded',String(open));});
  $('consoleHead').addEventListener('click',()=>{const min=$('console').classList.toggle('min');$('consoleHead').setAttribute('aria-expanded',String(!min));$('consoleToggle').textContent=min?'展开场景设置':'收起场景设置';});
  $('reset').addEventListener('click',()=>{store=F15Prototype.createStore();U.dialog=null;close(true);U.filters={};U.ctx=null;U.page=1;go('workbench');persist();toast('已恢复初始场景与角色');});
  window.addEventListener('hashchange',()=>{if(U.dialog)close(true);readRoute();render();});
  readRoute();store.advance(Date.now());render();persist();
  setInterval(()=>{if(store.advance(Date.now())){persist();render();}},300);
})();
