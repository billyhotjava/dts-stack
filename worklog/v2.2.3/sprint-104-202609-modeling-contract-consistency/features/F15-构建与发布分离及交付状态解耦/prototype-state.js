/* Standalone, browser-local simulation. No product APIs or database writes. */
(function (root) {
  'use strict';
  const ENV = {dev: '开发环境', test: '测试环境', prod: '生产环境'};
  const ROLES = {owner: '数据管理员', reviewer: '发布评审人', operator: '运行管理员', viewer: '只读用户'};
  const copy = value => JSON.parse(JSON.stringify(value));
  const stamp = () => new Date().toLocaleString('zh-CN', {hour12: false});
  function createStore(saved) {
    const S = saved && saved.schema === 4 ? saved : seed();
    function id(prefix) { S.serial += 1; return prefix + '-' + S.serial; }
    function model(key) { return S.models.find(m => m.id === key); }
    function build(key) { return S.builds.find(b => b.id === key); }
    function asset(key) { return S.assets.find(a => a.id === key); }
    function need(role) { if (S.settings.role !== role) throw new Error('此操作需要' + ROLES[role] + '办理'); }
    function target(m, env) { return 'warehouse_' + env + '.' + m.layer.toLowerCase() + '.' + m.name; }
    function latest(m, env) { return S.builds.filter(b => b.modelId === m.id && (!env || b.env === env)).slice(-1)[0]; }
    function publication(m, env) { return S.publications.filter(p => p.modelId === m.id && p.active && (!env || p.env === env)).slice(-1)[0]; }
    function sameTarget(a, b) { return a.env === b.env && a.target === b.target; }
    function record(action, detail) { S.audit.push({id: id('audit'), at: stamp(), actor: S.settings.role, action, detail}); }
    function pending(key, kind) { return S.jobs.some(j => j.key === key && j.kind === kind); }
    function job(kind, key, outcome, delay) { if (!pending(key, kind)) S.jobs.push({kind, key, outcome, due: Date.now() + delay}); }
    function validBuild(b) { return !!b && b.state === 'success' && b.valid; }
    function assetFor(b) { return b && S.assets.find(a => a.buildId === b.id && sameTarget(a, b)); }
    function report(a, b) { return a && S.qualityRuns.filter(q => q.assetId === a.id && q.buildId === b.id && q.ruleVersion === a.ruleVersion).slice(-1)[0]; }
    function proof(b) {
      const a = assetFor(b), q = a && report(a, b);
      return JSON.stringify([b.id, b.rev, b.implementation, b.env, b.target, b.mode, a && a.id, a && a.ruleVersion, q && q.id, q && q.execution, q && q.conclusion, S.settings.policy]);
    }
    function checks(b) {
      const m = b && model(b.modelId), a = assetFor(b), q = a && report(a, b), rows = [];
      rows.push({name: '构建结果', state: validBuild(b) ? 'ok' : 'bad', text: validBuild(b) ? '工程核验通过，目标有效' : '请选择已完成且目标仍有效的构建', route: 'workbench'});
      if (b && m && b.rev !== m.design) rows.push({name: '设计版本', state: 'bad', text: '这是旧设计的构建，请使用当前设计版本', route: 'workbench'});
      rows.push({name: '资产身份', state: a ? 'ok' : 'bad', text: a ? '已登记本次构建，访问权限单独管理' : '本次构建尚未登记成功', route: 'catalog'});
      const passed = q && q.execution === 'success' && q.conclusion === 'passed';
      let qt = !a || !a.rules.length ? '缺少质量规则' : !q ? '本次构建尚未验证，旧报告不可复用' : q.execution === 'failed' ? '质量任务执行失败' : q.execution === 'running' ? '质量任务执行中' : passed ? '本次构建验证通过' : '数据未通过规则';
      if (b && b.mode === 'SCHEMA_ONLY') qt += '；仅结构构建不代表已有数据';
      rows.push({name: '数据质量', state: passed ? 'ok' : S.settings.policy === 'BLOCKING' ? 'bad' : 'warn', text: qt, route: 'quality'});
      return rows;
    }
    function plan(m, options) {
      if (options.mode === 'SCHEMA_ONLY') return [{modelId: m.id, name: m.name, action: '只创建本模型结构', write: true}];
      const deps = (m.dependencies || []).map(key => {
        const up = model(key), b = latest(up, options.env);
        const reuse = validBuild(b) && b.rev === up.design && b.mode === 'DATA_BUILD';
        return {modelId: up.id, name: up.name, action: reuse ? '复用已验证结果' : options.dependency === 'EXISTING' ? '缺少有效上游，不能构建' : '构建缺失上游', write: !reuse, blocked: !reuse && options.dependency === 'EXISTING', buildId: reuse ? b.id : null};
      });
      return deps.concat({modelId: m.id, name: m.name, action: '加工当前模型', write: true});
    }
    function startBuild(modelId, options) {
      need('owner'); const m = model(modelId);
      if (m.lock) throw new Error('请到发布单详情处理占用；不能从构建窗口关闭他人发布单');
      if (S.builds.some(b => b.modelId === modelId && b.state === 'running')) throw new Error('本模型已有构建在执行，请查看本次运行');
      const rows = plan(m, options);
      if (rows.some(r => r.blocked)) throw new Error('缺少已验证上游，请调整依赖策略');
      if (rows.some(r => S.publications.some(p => p.active && p.target === target(model(r.modelId), options.env))) && !options.confirmOverwrite) throw new Error('本次写入可能影响已发布版本的物理目标，请先确认影响范围');
      const ids = [];
      rows.forEach(r => {
        if (!r.write) { ids.push(r.buildId); return; }
        const item = model(r.modelId);
        if (item.lock || S.builds.some(b => b.modelId === item.id && b.state === 'running')) throw new Error(item.cn + '被占用或正在构建');
      });
      rows.forEach(r => {
        if (!r.write) return;
        const item = model(r.modelId), b = {id: id('build'), seq: S.serial, modelId: item.id, rev: item.design, implementation: item.design, env: options.env, target: target(item, options.env), mode: options.mode, dependency: options.dependency, dependencies: item.id === m.id ? ids.slice() : [], state: 'running', phase: 0, valid: false, at: stamp(), reason: '', sqlExecutions: 0, dataWrites: 0, publishedImpact: false};
        S.builds.push(b); ids.push(b.id); job('build', b.id, S.settings.buildOutcome, 650);
      });
      record('发起构建', m.cn + ' r' + m.design + ' · ' + ENV[options.env] + ' · ' + options.mode);
      return ids[ids.length - 1];
    }
    function invalidateTarget(b) {
      S.builds.forEach(old => { if (old.id !== b.id && sameTarget(old, b) && old.valid) { old.valid = false; old.invalidReason = '相同物理目标已被后续构建写入，旧结果需重新核验'; } });
    }
    function handOffToCatalog(b) {
      if (S.registrations.some(r => r.buildId === b.id)) return;
      const r = {id: id('registration'), buildId: b.id, modelId: b.modelId, state: 'queued', attempt: 1, at: stamp(), reason: ''};
      S.registrations.push(r); job('catalog', r.id, S.settings.catalogOutcome, S.settings.catalogOutcome === 'slow' ? 6500 : 900);
    }
    function completeBuild(b) { b.state = 'success'; b.valid = true; b.finished = stamp(); b.phase = 4; handOffToCatalog(b); }
    function retryCatalog(key) {
      need('owner'); const r = S.registrations.find(x => x.id === key);
      if (!r || r.state !== 'failed') throw new Error('当前登记记录不可重试');
      r.state = 'queued'; r.attempt += 1; r.reason = ''; job('catalog', key, S.settings.catalogOutcome, 900);
    }
    function saveRules(key, rules) {
      need('owner'); const a = asset(key);
      if (!rules.length) throw new Error('至少选择一条质量规则');
      a.rules = rules.slice(); a.ruleVersion += 1; record('保存质量规则', a.id + ' · 规则版本 ' + a.ruleVersion);
    }
    function runQuality(key) {
      need('owner'); const a = asset(key), b = build(a.buildId);
      if (!a.rules.length) throw new Error('请先配置并保存规则');
      if (!validBuild(b)) throw new Error('当前资产目标需重新确认，不能验证旧结果');
      if (S.qualityRuns.some(q => q.assetId === key && q.execution === 'running')) throw new Error('质量任务正在执行');
      const q = {id: id('quality'), assetId: key, buildId: b.id, rev: b.rev, env: b.env, target: b.target, ruleVersion: a.ruleVersion, rules: a.rules.slice(), execution: 'running', conclusion: 'unknown', at: stamp()};
      S.qualityRuns.push(q); job('quality', q.id, b.mode === 'SCHEMA_ONLY' && a.rules.includes('hasRows') && S.settings.qualityOutcome !== 'error' ? 'fail' : S.settings.qualityOutcome, 1200); return q;
    }
    function requestReview(key) {
      need('owner'); const b = build(key), m = model(b.modelId);
      if (checks(b).some(r => r.state === 'bad')) throw new Error('请先处理阻止发布的事项');
      const fingerprint = proof(b);
      if (S.requests.some(r => r.buildId === key && r.proof === fingerprint && r.state === 'review')) throw new Error('本次发布已提交评审');
      S.requests.push({id: id('request'), modelId: m.id, buildId: key, proof: fingerprint, applicant: S.settings.role, state: 'review', at: stamp()});
      record('提交发布评审', key);
    }
    function requestFor(b) { return b && S.requests.filter(r => r.buildId === b.id && r.proof === proof(b)).slice(-1)[0]; }
    function decideRequest(key, approve, reason) {
      need('reviewer'); const r = S.requests.find(x => x.id === key), b = r && build(r.buildId);
      if (!r || r.state !== 'review' || r.applicant === S.settings.role) throw new Error('不能评审本人的申请或重复处理');
      if (r.proof !== proof(b) || checks(b).some(x => x.state === 'bad')) throw new Error('构建或证明已变化，请申请人重新提交');
      if (!approve && !reason.trim()) throw new Error('驳回时必须填写原因');
      r.state = approve ? 'approved' : 'rejected'; r.reviewer = S.settings.role; r.reason = reason; record(approve ? '评审通过' : '驳回评审', key);
    }
    function publish(key) {
      need('owner'); const b = build(key), m = b && model(b.modelId), r = requestFor(b);
      if (!m || checks(b).some(x => x.state === 'bad')) throw new Error('发布条件已变化，请重新检查');
      if (m.review && (!r || r.state !== 'approved')) throw new Error('本次构建尚未通过独立评审');
      const current = publication(m, b.env);
      if (current && current.buildId === b.id) throw new Error('该构建已经发布，无需重复发布');
      if (S.settings.publishOutcome === 'fail') { record('发布失败', b.id + ' · 发布服务暂不可用，旧正式版本保留'); throw new Error('发布服务暂不可用；旧正式版本保留，可单独重试发布'); }
      S.publications.forEach(p => { if (p.modelId === m.id && p.env === b.env) p.active = false; });
      const p = {id: id('publication'), modelId: m.id, buildId: b.id, rev: b.rev, env: b.env, target: b.target, mode: b.mode, active: true, at: stamp(), proof: proof(b)};
      S.publications.push(p); record('发布版本', m.cn + ' r' + b.rev + ' · ' + ENV[b.env]); return p;
    }
    function changePublication(key, action, reason) {
      need('owner'); const p = S.publications.find(x => x.id === key);
      if (!reason.trim()) throw new Error('请填写操作说明');
      if (action === 'withdraw') { if (!p.active) throw new Error('该版本已不是当前正式版本'); p.active = false; p.withdrawn = true; }
      else {
        if (!validBuild(build(p.buildId))) throw new Error('历史版本的物理目标已失效，不能直接回退');
        S.publications.forEach(x => { if (x.modelId === p.modelId && x.env === p.env) x.active = false; });
        S.publications.push(Object.assign({}, p, {id: id('publication'), active: true, withdrawn: false, at: stamp(), restoredFrom: p.id}));
      }
      record(action === 'withdraw' ? '撤销发布' : '回退正式版本', p.id + ' · ' + reason + '；运行版本未自动改变');
    }
    function applyAccess(key) {
      const a = asset(key), who = S.settings.role;
      if (a.grants.indexOf(who) >= 0 || S.access.some(r => r.assetId === key && r.applicant === who && r.state === 'pending')) throw new Error('已有权限或申请正在处理');
      S.access.push({id: id('access'), assetId: key, applicant: who, state: 'pending', at: stamp()});
    }
    function approveAccess(key) {
      need('reviewer'); const r = S.access.find(x => x.id === key);
      if (!r || r.state !== 'pending' || r.applicant === S.settings.role) throw new Error('不能审批本人申请或重复审批');
      r.state = 'approved'; asset(r.assetId).grants.push(r.applicant); record('授予资产访问权限', r.assetId + ' → ' + ROLES[r.applicant]);
    }
    function syncServing(key) {
      need('owner'); const a = asset(key);
      if (a.serving.state === 'syncing') throw new Error('同步正在执行');
      if (!validBuild(build(a.buildId))) throw new Error('当前目标不可用，不能同步');
      S.jobs = S.jobs.filter(j => j.kind !== 'serving' || j.key !== key);
      a.serving = {state: 'syncing', buildId: a.buildId}; job('serving', key, S.settings.servingOutcome, 1200);
    }
    function deploy(key, cron) {
      need('operator'); const p = S.publications.find(x => x.id === key), b = p && build(p.buildId);
      if (!p || !p.active || !validBuild(b)) throw new Error('请选择有效的正式发布版本');
      const d = S.deployments.find(x => x.modelId === p.modelId && x.env === p.env);
      if (d && d.state === 'deploying') throw new Error('正在部署，请等待结果');
      const item = d || {id: id('deployment'), modelId: p.modelId, env: p.env, activePublicationId: null, enabled: false};
      if (!d) S.deployments.push(item);
      item.desiredPublicationId = p.id; item.cron = cron || '每日 02:00'; item.state = 'deploying';
      job('deployment', item.id, S.settings.deployOutcome, 1200); record('部署运行版本', p.id);
    }
    function enable(key, enabled) {
      need('operator'); const d = S.deployments.find(x => x.id === key), p = S.publications.find(x => x.id === d.activePublicationId);
      if (enabled && (!p || !p.active || !validBuild(build(p.buildId)) || d.state !== 'ready')) throw new Error('当前部署未就绪、目标失效或版本已撤销，不能启用');
      d.enabled = enabled; record(enabled ? '启用调度' : '停用调度', key);
    }
    function runDeployment(key) {
      need('operator'); const d = S.deployments.find(x => x.id === key), p = d && S.publications.find(x => x.id === d.activePublicationId);
      if (!d || !d.enabled || !p || !validBuild(build(p.buildId))) throw new Error('运行未启用或部署目标不可用');
      if (S.runs.some(r => r.deploymentId === key && r.state === 'running')) throw new Error('同一计划已有任务在运行');
      const r = {id: id('run'), deploymentId: key, modelId: p.modelId, publicationId: p.id, rev: p.rev, env: p.env, state: 'running', at: stamp()};
      S.runs.push(r); job('run', r.id, S.settings.runOutcome, 1200);
    }
    function advance(time) {
      const due = S.jobs.filter(j => j.due <= time); if (!due.length) return false;
      S.jobs = S.jobs.filter(j => j.due > time);
      due.forEach(j => {
        if (j.kind === 'build') {
          const b = build(j.key); if (!b || b.state !== 'running') return;
          if (b.phase === 0) {
            if (b.dependencies.some(key => build(key).state === 'running')) { job('build', b.id, j.outcome, 650); return; }
            if (b.dependencies.some(key => !validBuild(build(key)))) { b.state = 'failed'; b.reason = '上游构建未成功；已完成的独立结果保留'; return; }
            b.sqlExecutions = 1; b.dataWrites = b.mode === 'DATA_BUILD' ? 1 : 0; invalidateTarget(b);
          }
          b.phase += 1;
          if (b.phase < 4) job('build', b.id, j.outcome, 650);
          else if (j.outcome === 'fail') { b.state = 'failed'; b.reason = '执行中断，当前目标有效性需重新确认'; b.finished = stamp(); }
          else if (j.outcome === 'pending') { b.state = 'pending'; b.reason = 'SQL 已执行，结果等待确认'; }
          else completeBuild(b);
        } else if (j.kind === 'catalog') {
          const r = S.registrations.find(x => x.id === j.key), b = r && build(r.buildId);
          if (!r || r.state !== 'queued') return;
          if (!validBuild(b)) { r.state = 'superseded'; r.reason = '目标已被新构建替换，不覆盖当前资产'; return; }
          if (j.outcome === 'fail') { r.state = 'failed'; r.reason = '元数据服务超时；可单独重试'; return; }
          let a = S.assets.find(x => sameTarget(x, b));
          if (a && build(a.buildId).seq > b.seq) { r.state = 'superseded'; return; }
          if (!a) { a = {id: id('asset'), modelId: b.modelId, env: b.env, target: b.target, level: model(b.modelId).level, grants: [], rules: [], ruleVersion: 0}; S.assets.push(a); }
          a.buildId = b.id; a.serving = {state: 'none', buildId: b.id}; r.state = 'ok'; r.assetId = a.id;
        } else if (j.kind === 'quality') {
          const q = S.qualityRuns.find(x => x.id === j.key); if (!q || q.execution !== 'running') return;
          q.execution = j.outcome === 'error' ? 'failed' : 'success'; q.conclusion = j.outcome === 'pass' ? 'passed' : j.outcome === 'error' ? 'unknown' : 'failed'; q.finished = stamp();
        } else if (j.kind === 'serving') {
          const a = asset(j.key); if (!a || a.serving.state !== 'syncing') return;
          a.serving.state = j.outcome === 'fail' ? 'failed' : 'ok';
        } else if (j.kind === 'deployment') {
          const d = S.deployments.find(x => x.id === j.key), p = S.publications.find(x => x.id === d.desiredPublicationId);
          if (!p || !p.active || !validBuild(build(p.buildId)) || j.outcome === 'fail') { d.state = 'failed'; d.reason = '部署未完成，原运行版本与启用状态保留'; }
          else { d.activePublicationId = p.id; d.state = 'ready'; d.enabled = false; d.reason = ''; }
        } else if (j.kind === 'run') { const r = S.runs.find(x => x.id === j.key); r.state = j.outcome === 'fail' ? 'failed' : 'success'; r.finished = stamp(); }
      });
      return true;
    }
    function continueVerify(key) {
      need('owner'); const b = build(key);
      if (!b || b.state !== 'pending') throw new Error('当前构建不需要继续核验');
      if (S.builds.some(other => other.seq > b.seq && sameTarget(other, b) && other.sqlExecutions > 0)) throw new Error('目标已被较新的构建写入，不能补认旧结果');
      completeBuild(b);
    }
    function abandonBuild(key) {
      need('owner'); const b = build(key);
      if (!b || b.state !== 'running') throw new Error('当前构建已结束，不能重复放弃');
      b.state = 'abandoned'; b.valid = false; b.finished = stamp(); b.reason = '用户放弃本次运行；已执行的 SQL 和已写入数据不回滚';
      S.jobs = S.jobs.filter(j => j.kind !== 'build' || j.key !== key); record('放弃构建', key);
    }
    function saveDesign(key, fields) {
      need('owner'); const m = model(key);
      if (!fields.cn.trim() || !fields.grain.trim() || !fields.fields.trim()) throw new Error('请填写业务名称、统计粒度和字段');
      m.design += 1; m.cn = fields.cn.trim(); m.grain = fields.grain.trim(); m.fields = fields.fields.trim(); m.designState = '已保存';
      m.versions.push({rev: m.design, cn: m.cn, grain: m.grain, fields: m.fields, at: stamp()}); record('保存模型设计', m.name + ' r' + m.design);
    }
    return {S, model, build, asset, target, latest, publication, validBuild, assetFor, report, proof, checks, plan, startBuild, retryCatalog, saveRules, runQuality, requestReview, requestFor, decideRequest, publish, changePublication, applyAccess, approveAccess, syncServing, deploy, enable, runDeployment, advance, continueVerify, abandonBuild, saveDesign, record, need};
  }
  function seed() {
    const S = {schema: 4, serial: 100, models: [], builds: [], assets: [], registrations: [], qualityRuns: [], requests: [], publications: [], deployments: [], runs: [], access: [], audit: [], jobs: [], settings: {policy: 'ADVISORY', role: 'owner', buildOutcome: 'success', catalogOutcome: 'success', qualityOutcome: 'pass', servingOutcome: 'success', deployOutcome: 'success', runOutcome: 'success', publishOutcome: 'success'}};
    const rows = [['m1','biz_dwd_budget_v2','预算明细','DWD',2,'财务部'],['m2','biz_dws_budget_v2','预算汇总','DWS',4,'财务部'],['m3','biz_ads_budget_derived_v2','预算执行派生指标','ADS',3,'财务部'],['m4','biz_dws_cost_v1','成本汇总','DWS',5,'成本中心'],['m5','biz_ads_risk_level','风险等级','ADS',8,'风控部'],['m6','biz_dim_org','组织维度','DIM',2,'人力资源部'],['m7','biz_dwd_contract','合同明细','DWD',1,'法务部'],['m8','biz_dws_income_v1','收入汇总','DWS',2,'财务部']];
    rows.forEach(r => S.models.push({id:r[0],name:r[1],cn:r[2],layer:r[3],design:r[4],owner:r[5],level:r[0]==='m4'?'秘密':'内部',designState:'已保存',review:r[0]==='m4',grain:'业务日期、组织',fields:'business_date, org_code, amount',versions:[{rev:r[4],at:'2026/9/24 09:00'}],dependencies:r[0]==='m3'?['m1','m2']:[]}));
    S.models.find(m=>m.id==='m6').lock = {id:'RC-20260921-0137',owner:'另一位发布申请人',models:'组织维度、部门维度、岗位维度'};
    function initial(modelId, rev, env, state, registered, quality) {
      const m=S.models.find(x=>x.id===modelId), key='build-seed-'+S.builds.length;
      const b={id:key,seq:S.builds.length,modelId,rev,implementation:rev,env,target:'warehouse_'+env+'.'+m.layer.toLowerCase()+'.'+m.name,mode:'DATA_BUILD',dependency:'AUTO',dependencies:[],state,phase:4,valid:state==='success',at:'2026/9/24 10:40',sqlExecutions:state==='failed'?0:1,dataWrites:state==='failed'?0:1,reason:state==='failed'?'字段类型与上游不兼容（执行前拒绝）':''}; S.builds.push(b);
      if(registered){ const a={id:'asset-'+modelId,modelId,env,target:b.target,buildId:b.id,level:m.level,grants:quality?['owner']:[],rules:quality?['notNull','positive']:[],ruleVersion:quality?1:0,serving:{state:quality?'ok':'none',buildId:b.id}};S.assets.push(a);if(quality)S.qualityRuns.push({id:'quality-'+modelId,assetId:a.id,buildId:b.id,rev,env,target:b.target,ruleVersion:1,execution:'success',conclusion:'passed',at:b.at}); }
      return b;
    }
    initial('m2',4,'dev','failed',false,false);
    const b3=initial('m3',3,'prod','success',false,false);S.registrations.push({id:'registration-seed',buildId:b3.id,modelId:'m3',state:'failed',attempt:1,at:b3.at,reason:'元数据服务超时'});
    initial('m4',5,'prod','success',true,false);
    ['m5','m6'].forEach((key,i)=>{const b=initial(key,i?1:7,'prod','success',true,true),p={id:'publication-'+key,modelId:key,buildId:b.id,rev:b.rev,env:'prod',target:b.target,mode:'DATA_BUILD',active:true,at:b.at};S.publications.push(p);S.deployments.push({id:'deployment-'+key,modelId:key,env:'prod',activePublicationId:p.id,desiredPublicationId:p.id,enabled:true,state:'ready',cron:'每日 02:00'});S.runs.push({id:'run-'+key,modelId:key,deploymentId:'deployment-'+key,publicationId:p.id,rev:p.rev,env:'prod',state:i?'success':'failed',at:b.at});});
    initial('m5',8,'prod','failed',false,false);
    const b7=initial('m7',1,'dev','running',false,false);b7.phase=0;S.jobs.push({kind:'build',key:b7.id,outcome:'success',due:Date.now()+15000});
    initial('m8',2,'prod','pending',false,false);
    return S;
  }
  root.F15Prototype = {createStore, ENV, ROLES};
})(typeof window === 'undefined' ? globalThis : window);
