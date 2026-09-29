/* Modal content and commands for the standalone F15 prototype. */
window.F15Dialogs = function (A) {
  'use strict';
  const {U,E,roles,esc,chip,note,btn,options,table,row,modelText,assetLabel,buildLabel,tone,mode} = A;
  const rules = [['hasRows','至少存在一行业务数据'],['notNull','业务日期与组织编码不能为空'],['positive','金额不得为负数']];
  const s = () => A.store;
  const d = () => U.dialog;
  const owner = () => s().S.settings.role === 'owner';
  const facts = rows => '<dl class="facts">' + rows.map(r=>'<dt>'+r[0]+'</dt><dd>'+r[1]+'</dd>').join('') + '</dl>';
  const field = (label,key,value,area) => '<div class="field"><label for="form-'+key+'">'+label+'</label>'+(area?'<textarea':'<input type="text"')+' id="form-'+key+'" data-form="'+key+'"'+(area?'>'+esc(value)+'</textarea>':' value="'+esc(value)+'">')+'</div>';
  const choice = (label,key,rows,value,disabled) => '<div class="field"><label for="form-'+key+'">'+label+'</label><select id="form-'+key+'" data-form="'+key+'"'+(disabled?' disabled':'')+'>'+options(rows,value)+'</select></div>';
  const check = (label,key,value) => '<label class="rule-choice"><input type="checkbox" id="form-'+key+'" data-form="'+key+'"'+(value?' checked':'')+'> '+label+'</label>';
  const closeButton = () => btn('关闭','close');
  function prepare() {
    const D=d(),m=s().model(D.id);
    if(D.kind==='edit')D.draft={cn:m.cn,grain:m.grain,fields:m.fields};
    if(D.kind==='build'){
      const b=s().latest(m);D.draft={env:b?b.env:'dev',mode:b?b.mode:'DATA_BUILD',dependency:'AUTO',confirmOverwrite:false};
    }
    if(D.kind==='publish'){
      const b=D.buildId?s().build(D.buildId):s().latest(m);D.buildId=b&&b.id;D.draft={reason:'',showChecks:false};
    }
    if(D.kind==='rules') {const a=s().asset(D.id);D.draft={rules:a.rules.slice()};}
    if(D.kind==='deployment'){
      const [key,env]=D.id.split('|'),p=s().publication(s().model(key),env),current=s().S.deployments.find(x=>x.modelId===key&&x.env===env);
      D.draft={publicationId:p?p.id:'',cron:current?current.cron:'每日 02:00'};
    }
  }
  function edit() {
    const D=d(),m=s().model(D.id);
    return {title:'编辑模型 · '+m.cn,body:'<p class="note">最小设计样例：保存后返回模型工作台，不自动构建。完整设计器仍复用现有功能。</p>'+note('当前 r'+m.design+'；内容变化后保存为 r'+(m.design+1))+field('业务名称','cn',D.draft.cn)+field('统计粒度','grain',D.draft.grain)+field('字段（逗号分隔）','fields',D.draft.fields,true)+(D.checked?'<p role="status" class="summary-ok">设计校验通过，可保存并结束</p>':''),foot:closeButton()+btn('校验设计','validateDraft','','',!owner())+btn('保存设计','saveDesign','','primary',!owner())};
  }
  function buildPanel() {
    const D=d(),m=s().model(D.id),form=D.draft,b=s().latest(m,form.env),active=b&&['running','pending'].includes(b.state),rows=s().plan(m,form);
    const progress=b&&b.state==='running'?['准备',b.mode==='SCHEMA_ONLY'?'创建结构':'执行加工','工程核验','结果回写'][Math.min(b.phase,3)]:'';
    let body='';
    if(m.lock) body='<div class="state state--hold"><div><strong>暂不能构建：存在发布占用</strong><p>'+esc(m.lock.id)+' · '+esc(m.lock.owner)+'</p><p>涉及 '+esc(m.lock.models)+'。查看发布单，由有权人员处理。</p></div></div>';
    else if(b)body='<div class="state state--'+(b.state==='success'?'ok':b.state==='failed'?'bad':'run')+'"><div><strong>'+esc(buildLabel(b))+(progress?' · '+progress:'')+'</strong><p>'+esc('r'+b.rev+' · '+E[b.env]+' · '+mode(b)+' · '+b.id)+'</p><p>'+esc(b.state==='pending'?'SQL 已执行；继续核验不会再次执行 SQL':['failed','abandoned'].includes(b.state)?b.reason:b.state==='success'?(b.mode==='SCHEMA_ONLY'?'结构已创建，尚未加工数据':'本次建模已完成'):'关闭窗口不取消本次运行')+'</p>'+(b.state==='success'&&!b.valid?'<p>历史成功；物理目标已经变化，不能用旧结果发布。</p>':'')+'</div></div>';
    body+=choice('执行环境','env',Object.entries(E),form.env,active)+choice('构建模式','mode',[['DATA_BUILD','数据构建'],['SCHEMA_ONLY','仅结构（不写入数据）']],form.mode,active)+facts([['目标数仓',esc('默认数仓 · warehouse_'+form.env)],['目标表','<span class="mono">'+esc(s().target(m,form.env))+'</span>']]);
    if(form.mode==='DATA_BUILD')body+=choice('上游依赖策略','dependency',[['AUTO','缺失上游一并构建'],['EXISTING','仅使用已验证的上游']],form.dependency,active);
    body+='<details class="fold" open><summary>本次构建计划 · '+rows.filter(r=>r.write).length+' 个写入对象</summary><div class="fold__body">'+table(['模型','本次动作'],rows.map(r=>row([esc(r.name),esc(r.action)])))+'</div></details>';
    const affected=s().S.publications.filter(p=>p.active&&rows.some(r=>r.write&&p.target===s().target(s().model(r.modelId),form.env)));
    if(affected.length&&!active)body+='<div class="confirm"><p>下列已发布版本使用相同物理目标：'+affected.map(p=>esc(s().model(p.modelId).cn+' r'+p.rev)).join('、')+'。执行可能使旧版本的目标失效，历史发布记录不会删除。</p>'+check('已确认目标覆盖影响','confirmOverwrite',form.confirmOverwrite)+'</div>';
    if(b&&b.state==='success')body+='<p class="handoff">已形成独立登记任务。可直接关闭；登记、质量和发布不是本次建模的后续必填步骤。</p>';
    if(D.confirmAbandon)body+='<div class="confirm"><p>只停止本次运行；已执行的 SQL、已写入的数据和其他上游构建不会回滚。确认放弃？</p></div>';
    if(b&&b.state==='abandoned')body+='<p class="note">'+esc(b.reason)+'</p>';
    let foot=closeButton();
    if(m.lock)foot+=btn('查看占用发布单','showLock');
    else if(b&&b.state==='running')foot+=D.confirmAbandon?btn('继续等待','cancelAbandon')+btn('确认放弃','abandonBuild',b.id,'danger',!owner()):btn('放弃本次构建','askAbandon',b.id,'danger',!owner());
    else if(b&&b.state==='pending')foot+=btn('继续核验','continueVerify',b.id,'primary',!owner());
    else if(!active)foot+=btn('开始构建','startBuild',m.id,'primary',!owner()||rows.some(r=>r.blocked)||(affected.length&&!form.confirmOverwrite));
    return {title:'构建 · '+m.cn+' r'+m.design,body,foot};
  }
  function publishPanel() {
    const D=d(),m=s().model(D.id),b=s().build(D.buildId),checks=s().checks(b),blocked=checks.filter(c=>c.state==='bad'),warnings=checks.filter(c=>c.state==='warn'),r=b&&s().requestFor(b),current=b&&s().publication(m,b.env);
    const candidates=s().S.builds.filter(x=>x.modelId===m.id&&x.rev===m.design).slice().reverse();
    let body=choice('发布构建','buildId',candidates.map(x=>[x.id,'r'+x.rev+' · '+E[x.env]+' · '+mode(x)+' · '+buildLabel(x)+' · '+x.id]),D.buildId||'',false);
    if(b)body+=facts([['目标表',esc(b.target)],['当前正式版本',current?'r'+current.rev+' · '+E[current.env]:'无']]);
    const needReview=m.review&&(!r||r.state!=='approved'),reviewing=r&&r.state==='review',alreadyPublished=current&&current.buildId===D.buildId;
    body+='<div class="inline-note"><strong>'+(alreadyPublished?'所选构建已发布':blocked.length?'需处理 '+blocked.length+' 项':reviewing?'等待独立评审':needReview?'检查可通过，需提交评审':'具备发布条件')+'</strong>'+note('当前身份：'+roles[s().S.settings.role])+'</div>';
    if(blocked.length)body+='<ul class="checklist">'+blocked.map(c=>'<li class="check check--bad"><span>×</span><b>'+c.name+'</b><span>'+esc(c.text)+'</span>'+btn('去处理','resolveCheck',c.route)+'</li>').join('')+'</ul>';
    if(warnings.length)body+='<p class="note">'+warnings.map(c=>esc(c.name+'：'+c.text)).join('；')+'。提示策略下不阻止发布。</p>';
    if(needReview&&!reviewing)body+='<p class="note">本次构建需要独立评审。旧构建、不同环境或证明变化后的审批不可复用。</p>';
    if(r&&r.state==='rejected')body+='<p class="error-text">已驳回：'+esc(r.reason)+'</p>';
    body+=btn(D.draft.showChecks?'收起检查明细':'查看检查明细','toggleChecks');
    if(D.draft.showChecks)body+=table(['检查项','结论'],checks.map(c=>row([c.name,chip(c.state==='ok'?'通过':c.state==='bad'?'需处理':'提示',c.state==='ok'?'ok':c.state==='bad'?'bad':'warn')+note(c.text)])));
    let foot=closeButton();
    if(reviewing&&s().S.settings.role==='reviewer') {body+=field('评审意见（驳回必填）','reason',D.draft.reason,true);foot+=btn('驳回','reject',r.id,'danger')+btn('审核通过','approve',r.id,'primary',!!blocked.length);}
    else if(owner())foot+=alreadyPublished?btn('已发布','publishBuild',D.buildId,'primary',true):needReview?btn(reviewing?'评审中':'提交评审','submitReview',D.buildId,'primary',!!blocked.length||reviewing):btn('发布所选版本','publishBuild',D.buildId,'primary',!!blocked.length);
    else body+='<p class="note">'+(s().S.settings.role==='reviewer'?'评审完成后由数据管理员发布。':'当前身份只可查看发布信息。')+'</p>';
    body+='<p class="note">发布只确认正式版本；资产访问、分析同步、部署和启用在所属功能办理。</p>';
    return {title:'版本发布 · '+m.cn,body,foot};
  }
  function historyPanel() {
    const m=s().model(d().id),builds=s().S.builds.filter(b=>b.modelId===m.id).slice().reverse(),pubs=s().S.publications.filter(p=>p.modelId===m.id).slice().reverse();
    let body='<h3>设计版本</h3>'+table(['版本','保存时间'],m.versions.slice().reverse().map(v=>row(['r'+v.rev,esc(v.at)])))+'<h3>构建记录</h3>'+table(['构建 / 环境','模式 / 结果','目标 / 执行'],builds.map(b=>row([esc(b.id)+note('r'+b.rev+' · '+E[b.env]),mode(b)+note(buildLabel(b))+(b.state==='success'&&!b.valid?note('历史成功，目标已失效'):''),esc(b.target)+note('SQL '+b.sqlExecutions+' 次；数据写入 '+b.dataWrites+' 次')])));
    body+='<h3>发布记录</h3>'+table(['版本 / 环境','状态 / 构建','操作'],pubs.map(p=>row(['r'+p.rev+' · '+E[p.env]+note(p.at),(p.active?chip('当前正式版本','ok'):chip(p.withdrawn?'已撤销':'历史版本'))+note(p.buildId),btn(p.active?'撤销发布':'回退到此版本',p.active?'withdraw':'rollback',p.id,'',!owner()||(!p.active&&!s().validBuild(s().build(p.buildId))))])));
    const requests=s().S.requests.filter(r=>r.modelId===m.id);
    body+='<h3>评审记录</h3>'+table(['申请 / 构建','结论'],requests.map(r=>row([esc(r.id)+note(r.buildId),esc({review:'待评审',approved:'评审通过',rejected:'已驳回'}[r.state])+(r.proof!==s().proof(s().build(r.buildId))||!s().validBuild(s().build(r.buildId))?note('证明已变化，仅保留历史，不用于当前发布'):'')])));
    return {title:'版本与构建记录 · '+m.cn,body,foot:closeButton()};
  }
  function rulesPanel() {
    const D=d(),a=s().asset(D.id);
    return {title:'配置质量规则 · '+s().model(a.modelId).cn,body:note(E[a.env]+' · '+a.target)+'<p>选择规则后保存，再在质量管控发起检查。保存本身不执行质量或构建。</p>'+rules.map(r=>'<label class="rule-choice"><input type="checkbox" id="rule-'+r[0]+'" data-form="rules" value="'+r[0]+'"'+(D.draft.rules.includes(r[0])?' checked':'')+'> '+r[1]+'</label>').join(''),foot:closeButton()+btn('保存规则','saveRules',a.id,'primary',!owner())};
  }
  function assetPanel() {
    const a=s().asset(d().id),b=s().build(a.buildId);
    return {title:'资产详情 · '+s().model(a.modelId).cn,body:facts([['环境',E[a.env]],['目标表',esc(a.target)],['资产标识',esc(a.id)],['构建引用',esc(b.id)+' · r'+b.rev],['数据状态',b.mode==='SCHEMA_ONLY'?'结构已创建；尚未加工数据':s().validBuild(b)?'构建结果已确认':'目标需重新确认'],['当前身份',roles[s().S.settings.role]],['我的权限',a.grants.includes(s().S.settings.role)?'已授权':'未授权'],['已授权主体',a.grants.map(r=>roles[r]).join('、')||'无']])+'<p class="note">登记身份不等于开放数据；本原型仅模拟角色授权。</p>',foot:closeButton()};
  }
  function reportPanel() {
    const a=s().asset(d().id),runs=s().S.qualityRuns.filter(q=>q.assetId===a.id).slice().reverse();
    return {title:'质量报告 · '+s().model(a.modelId).cn,body:note(E[a.env]+' · '+a.target)+table(['构建 / 规则版本','执行结果','数据结论'],runs.map(q=>row([esc(q.buildId)+note('规则版本 '+q.ruleVersion),esc({running:'执行中',failed:'执行失败',success:'执行成功'}[q.execution]),q.execution==='failed'?'未形成数据结论；请修复执行故障后重试':esc({passed:'合格',failed:'不合格',unknown:'待确认'}[q.conclusion])+(a.buildId!==q.buildId?note('历史报告，不用于当前构建'):'')]))),foot:closeButton()};
  }
  function deploymentPanel() {
    const D=d(),[key,env]=D.id.split('|'),m=s().model(key),pubs=s().S.publications.filter(p=>p.modelId===key&&p.env===env&&p.active),current=s().S.deployments.find(x=>x.modelId===key&&x.env===env),active=current&&s().S.publications.find(p=>p.id===current.activePublicationId);
    const body=facts([['执行环境',E[env]],['当前运行版本',active?'r'+active.rev+' · '+active.id:'未部署'],['当前调度',current?(current.enabled?'已启用':'未启用'):'无']])+choice('目标正式版本','publicationId',pubs.map(p=>[p.id,'r'+p.rev+' · '+p.id]),D.draft.publicationId,false)+choice('运行计划','cron',[['每日 02:00','每日 02:00'],['每日 06:00','每日 06:00'],['仅手动','仅手动']],D.draft.cron,false)+'<p class="note">部署成功后先保持未启用；确认后在调度计划启用。部署失败保留原运行版本和启用状态。切换历史版本前，先在版本记录中将有效历史版本恢复为正式版本。</p>'+(current&&current.state==='failed'?'<p class="error-text">'+esc(current.reason)+'</p>':'');
    return {title:'部署与运行配置 · '+m.cn,body,foot:closeButton()+btn(current&&current.state==='failed'?'重试部署':'部署所选版本','deploy',key,'primary',s().S.settings.role!=='operator'||!pubs.length||!!(current&&current.state==='deploying'))};
  }
  function publicationChange() {
    const D=d(),p=s().S.publications.find(x=>x.id===D.id),withdraw=D.draft.action==='withdraw';
    return {title:(withdraw?'撤销当前发布':'回退正式版本')+' · r'+p.rev,body:'<p>'+esc(s().model(p.modelId).cn+' · '+E[p.env]+' · '+p.buildId)+'</p><p>'+(withdraw?'撤销后该环境暂时没有正式版本。':'将此历史构建重新确认为正式版本；目标失效时不允许回退。')+'不会删除物理数据，也不会自动切换或停止当前运行版本。</p>'+field('操作说明（必填）','reason',D.draft.reason,true),foot:closeButton()+btn(withdraw?'确认撤销':'确认回退','changePublication',p.id,'danger',!owner()||!D.draft.reason.trim())};
  }
  function render() {
    const D=d();
    if(D.kind==='lock'){const m=s().model(D.id);return {title:'占用发布单详情',body:facts([['发布单',esc(m.lock.id)],['申请人',esc(m.lock.owner)],['涉及模型',esc(m.lock.models)],['允许处理','请发布单申请人或有管理权限人员在发布管理中撤销；当前身份不能关闭他人发布单。']]),foot:closeButton()};}
    return {edit,build:buildPanel,publish:publishPanel,history:historyPanel,rules:rulesPanel,asset:assetPanel,report:reportPanel,deployment:deploymentPanel,publicationChange}[D.kind]();
  }
  function input(el) {
    const D=d();if(!D)return;
    if(el.dataset.form==='rules'){D.draft.rules=Array.from(document.querySelectorAll('[data-form="rules"]:checked')).map(x=>x.value);}
    else if(el.dataset.form==='buildId'){D.buildId=el.value;D.draft.reason='';}
    else D.draft[el.dataset.form]=el.type==='checkbox'?el.checked:el.value;
    if(['env','mode','dependency'].includes(el.dataset.form))D.draft.confirmOverwrite=false;
    D.error='';D.checked=false;D.dirty=['edit','rules','publicationChange','deployment'].includes(D.kind);
    if(D.kind==='publicationChange'){const button=document.querySelector('[data-a="changePublication"]');if(button)button.disabled=!owner()||!D.draft.reason.trim();}
  }
  function handle(action,id) {
    const D=d();
    if(action==='close'){A.close();return true;}
    if(action==='keepDraft'){D.confirmDiscard=false;A.render();return true;}
    if(action==='discardDraft'){A.close(true);return true;}
    if(!D)return false;
    switch(action){
      case 'validateDraft':if(!D.draft.cn.trim()||!D.draft.grain.trim()||!D.draft.fields.trim())throw new Error('请填写业务名称、统计粒度和字段');D.checked=true;A.render();return true;
      case 'saveDesign':s().saveDesign(D.id,D.draft);D.dirty=false;A.toast('设计已保存，可以结束本次建模；没有自动构建');A.persist();A.close(true);return true;
      case 'startBuild':s().startBuild(D.id,D.draft);A.toast('已冻结本次环境、目标、模式和依赖计划');break;
      case 'continueVerify':s().continueVerify(id);A.toast('核验已完成，SQL 执行次数未增加');break;
      case 'askAbandon':D.confirmAbandon=true;break;
      case 'cancelAbandon':D.confirmAbandon=false;break;
      case 'abandonBuild':s().abandonBuild(id);D.confirmAbandon=false;A.toast('本次构建已放弃，历史记录和已写入数据保留');break;
      case 'showLock':A.open('lock',D.id);return true;
      case 'toggleChecks':D.draft.showChecks=!D.draft.showChecks;break;
      case 'resolveCheck':{
        const b=s().build(D.buildId),ctx={modelId:D.id,buildId:D.buildId,env:b&&b.env,from:'publish'};
        A.close(true);if(id==='workbench')A.open('build',ctx.modelId);else A.go(id,ctx);return true;
      }
      case 'submitReview':s().requestReview(id);A.toast('已提交独立评审；申请绑定本次构建及证明');break;
      case 'approve':s().decideRequest(id,true,D.draft.reason||'');A.toast('评审通过，由数据管理员完成发布');break;
      case 'reject':s().decideRequest(id,false,D.draft.reason||'');A.toast('已驳回，构建结果保留');break;
      case 'publishBuild':s().publish(id);A.toast('正式版本已发布；未开放资产、未同步分析、未上线');break;
      case 'withdraw':case 'rollback':A.open('publicationChange',id,{draft:{action:action==='withdraw'?'withdraw':'rollback',reason:''}});return true;
      case 'changePublication':s().changePublication(id,D.draft.action,D.draft.reason);D.dirty=false;A.persist();A.toast('发布记录已更新，运行版本未自动改变');A.close(true);return true;
      case 'saveRules':s().saveRules(id,D.draft.rules);D.dirty=false;A.persist();A.toast('规则已保存；请在质量管控单独执行检查');A.close(true);return true;
      case 'deploy':s().deploy(D.draft.publicationId,D.draft.cron);D.dirty=false;A.persist();A.toast('部署已受理，完成后仍需单独启用');A.close(true);return true;
      default:return false;
    }
    A.persist();A.render();return true;
  }
  return {prepare,render,input,handle};
};
