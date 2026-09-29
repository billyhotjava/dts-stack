/* Interpreted prototype regression only; does not build or call DTS services. */
const {test} = require('node:test');
const assert = require('node:assert/strict');
require('./prototype-state.js');
const fresh = () => F15Prototype.createStore();
const config = (env = 'dev', mode = 'DATA_BUILD') => ({env,mode,dependency:'AUTO',confirmOverwrite:true});
function settle(s) {
  for(let n=0;s.S.jobs.length && n<50;n++)s.advance(Number.MAX_SAFE_INTEGER);
  assert.equal(s.S.jobs.length,0,'all simulated jobs reach a terminal state');
}
function build(s,id='m1',env='dev',mode='DATA_BUILD') {
  const key=s.startBuild(id,config(env,mode));settle(s);return s.build(key);
}
function approvedCost(s) {
  const b=s.latest(s.model('m4'),'prod'),a=s.assetFor(b);
  s.saveRules(a.id,['hasRows','notNull']);s.runQuality(a.id);settle(s);
  s.requestReview(b.id);s.S.settings.role='reviewer';s.decideRequest(s.requestFor(b).id,true,'已核对');s.S.settings.role='owner';return b;
}
test('structure-only preserves parameters and does not claim data was written',()=>{
  const s=fresh(),b=build(s,'m1','test','SCHEMA_ONLY');
  assert.equal(b.env,'test');assert.equal(b.mode,'SCHEMA_ONLY');assert.equal(b.dataWrites,0);assert.equal(b.sqlExecutions,1);
  const a=s.assetFor(b);s.saveRules(a.id,['hasRows']);s.runQuality(a.id);settle(s);
  assert.equal(s.report(a,b).conclusion,'failed');assert.equal(s.report(a,b).execution,'success');
});
test('dependency strategy changes the plan and does not silently build missing upstreams',()=>{
  const s=fresh(),m=s.model('m3');
  assert.throws(()=>s.startBuild(m.id,{...config(),dependency:'EXISTING'}),/缺少/);
  const b=build(s,m.id);assert.equal(b.dependencies.length,2);
  b.dependencies.forEach(id=>assert.equal(s.build(id).state,'success'));
});
test('cross-environment rebuild cannot reuse quality reports or approval',()=>{
  const s=fresh(),prod=approvedCost(s),oldAsset=s.assetFor(prod),dev=build(s,'m4','dev');
  assert.equal(s.requestFor(dev),undefined);assert.equal(s.report(s.assetFor(dev),dev),undefined);
  assert.equal(s.assetFor(prod).id,oldAsset.id);assert.ok(s.validBuild(prod));
  assert.throws(()=>s.publish(dev.id),/独立评审/);
  assert.equal(s.requestFor(prod).state,'approved');
});
test('rebuild history remains while same-target old evidence loses validity',()=>{
  const s=fresh(),old=approvedCost(s),next=build(s,'m4','prod');
  assert.equal(old.state,'success');assert.equal(old.valid,false);assert.equal(next.valid,true);
  assert.equal(s.requestFor(next),undefined);assert.throws(()=>s.publish(old.id),/条件已变化/);
  assert.ok(s.S.builds.includes(old));
});
test('only the proper roles can build, approve, publish and deploy',()=>{
  const s=fresh(),b=approvedCost(s);
  s.S.settings.role='reviewer';assert.throws(()=>s.publish(b.id),/数据管理员/);assert.throws(()=>s.startBuild('m1',config()),/数据管理员/);
  s.S.settings.role='owner';assert.throws(()=>s.startBuild('m6',config()),/占用/);
  const p=s.publish(b.id);assert.throws(()=>s.deploy(p.id),/运行管理员/);
});
test('rules are saved separately, and execution failure is not data failure',()=>{
  const s=fresh(),b=s.latest(s.model('m4'),'prod'),a=s.assetFor(b),count=s.S.qualityRuns.length;
  assert.throws(()=>s.runQuality(a.id),/先配置/);s.saveRules(a.id,['notNull']);assert.equal(s.S.qualityRuns.length,count);
  s.S.settings.qualityOutcome='error';s.runQuality(a.id);settle(s);
  assert.equal(s.report(a,b).execution,'failed');assert.equal(s.report(a,b).conclusion,'unknown');
  s.S.settings.qualityOutcome='fail';s.runQuality(a.id);settle(s);
  assert.equal(s.report(a,b).execution,'success');assert.equal(s.report(a,b).conclusion,'failed');
});
test('changed rules or policy invalidate the approved publication proof',()=>{
  const s=fresh(),b=approvedCost(s);s.saveRules(s.assetFor(b).id,['positive']);
  assert.equal(s.requestFor(b),undefined);s.S.settings.policy='BLOCKING';assert.throws(()=>s.publish(b.id),/条件已变化/);
});
test('registration retry changes neither build execution count nor asset identity',()=>{
  const s=fresh();s.S.settings.catalogOutcome='fail';const b=build(s),r=s.S.registrations.find(x=>x.buildId===b.id);
  assert.equal(r.state,'failed');assert.equal(b.state,'success');const count=b.sqlExecutions;
  s.S.settings.catalogOutcome='success';s.retryCatalog(r.id);assert.throws(()=>s.retryCatalog(r.id),/不可重试/);settle(s);
  assert.equal(b.sqlExecutions,count);assert.equal(s.S.assets.filter(a=>a.buildId===b.id).length,1);
});
test('late registration from an older build cannot overwrite the latest target',()=>{
  const s=fresh();const first=build(s);const second=build(s);
  const old=s.S.registrations.find(r=>r.buildId===first.id);old.state='queued';s.S.jobs.push({kind:'catalog',key:old.id,outcome:'success',due:0});settle(s);
  assert.equal(old.state,'superseded');assert.ok(s.assetFor(second));assert.equal(s.assetFor(first),undefined);
});
test('asset permission belongs to the applicant, not every user or environment',()=>{
  const s=fresh(),dev=build(s),testBuild=build(s,'m1','test'),a=s.assetFor(dev);
  s.applyAccess(a.id);assert.throws(()=>s.applyAccess(a.id),/正在处理/);
  s.S.settings.role='reviewer';s.approveAccess(s.S.access[0].id);
  assert.deepEqual(a.grants,['owner']);assert.equal(s.assetFor(testBuild).grants.length,0);
});
test('analysis synchronization failure and retry do not alter build or publication',()=>{
  const s=fresh(),b=build(s),a=s.assetFor(b);s.S.settings.servingOutcome='fail';s.syncServing(a.id);settle(s);
  assert.equal(a.serving.state,'failed');assert.equal(b.state,'success');assert.equal(b.sqlExecutions,1);
  s.S.settings.servingOutcome='success';s.syncServing(a.id);settle(s);assert.equal(a.serving.state,'ok');
});
test('publish, deploy, enable and run have independent outcomes',()=>{
  const s=fresh(),b=build(s),before=s.S.deployments.length,p=s.publish(b.id);
  assert.equal(s.S.deployments.length,before);assert.equal(s.assetFor(b).grants.length,0);
  s.S.settings.role='operator';s.deploy(p.id,'仅手动');settle(s);
  const d=s.S.deployments.find(x=>x.modelId==='m1');assert.equal(d.enabled,false);assert.equal(d.state,'ready');
  s.enable(d.id,true);s.S.settings.runOutcome='fail';s.runDeployment(d.id);settle(s);
  assert.equal(s.S.runs.slice(-1)[0].state,'failed');assert.equal(p.active,true);assert.equal(b.state,'success');
});
test('withdrawal, historical restoration and deployment failure preserve runtime choice',()=>{
  const s=fresh(),m=s.model('m5'),p=s.publication(m,'prod'),d=s.S.deployments.find(x=>x.modelId==='m5');
  s.changePublication(p.id,'withdraw','测试撤销');assert.equal(d.activePublicationId,p.id);assert.equal(d.enabled,true);
  s.changePublication(p.id,'rollback','恢复历史版本');const restored=s.publication(m,'prod');assert.notEqual(restored.id,p.id);
  s.S.settings.role='operator';s.S.settings.deployOutcome='fail';s.deploy(restored.id);settle(s);
  assert.equal(d.state,'failed');assert.equal(d.activePublicationId,p.id);assert.equal(d.enabled,true);assert.equal(restored.active,true);
});
test('failed publication does not replace the currently published version',()=>{
  const s=fresh(),old=s.publication(s.model('m5'),'prod'),b=build(s,'m5','dev');s.S.settings.publishOutcome='fail';
  assert.throws(()=>s.publish(b.id),/暂不可用/);assert.equal(old.active,true);assert.equal(s.publication(s.model('m5'),'dev'),undefined);
});
test('confirming an uncertain build never reruns SQL; saved jobs resume after reload',()=>{
  const s=fresh(),b=s.latest(s.model('m8'),'prod');s.continueVerify(b.id);assert.equal(b.sqlExecutions,1);
  s.startBuild('m1',config());const resumed=F15Prototype.createStore(JSON.parse(JSON.stringify(s.S)));settle(resumed);
  assert.equal(resumed.latest(resumed.model('m1')).state,'success');assert.equal(resumed.latest(resumed.model('m1')).sqlExecutions,1);
});
test('saving design keeps existing publication and does not start other modules',()=>{
  const s=fresh(),m=s.model('m5'),p=s.publication(m),counts=[s.S.builds.length,s.S.registrations.length,s.S.qualityRuns.length,s.S.publications.length];
  s.saveDesign(m.id,{cn:m.cn,grain:'组织、月份',fields:'org_code, month, amount'});
  assert.equal(m.design,9);assert.equal(p.rev,7);assert.deepEqual([s.S.builds.length,s.S.registrations.length,s.S.qualityRuns.length,s.S.publications.length],counts);
});
test('late confirmation cannot restore evidence after a newer same-target write',()=>{
  const s=fresh(),old=s.latest(s.model('m8'),'prod');build(s,'m8','prod');
  assert.throws(()=>s.continueVerify(old.id),/较新的构建/);assert.equal(old.state,'pending');
});
test('abandoning a running build retains its executed facts and does not publish',()=>{
  const s=fresh(),key=s.startBuild('m1',config());s.advance(Number.MAX_SAFE_INTEGER);
  const b=s.build(key),count=b.sqlExecutions;s.abandonBuild(key);settle(s);
  assert.equal(b.state,'abandoned');assert.equal(b.sqlExecutions,count);assert.equal(s.S.registrations.some(r=>r.buildId===key),false);
  assert.throws(()=>s.abandonBuild(key),/已结束/);
});
