(function () {
  'use strict';
  if(!document.querySelector('#operator-canvas'))return;
  var ui=window.DTS_UI,sample=window.DTS_ETL_SAMPLE,e=ui.escape;
  var extra={
    '去重':[['稳定唯一字段','text','record_id'],['唯一字段排序','select',['降序','升序']]],
    '拆分':[['第二分支条件','textarea','amount > 0'],['第二分支输出','text','dwd_demo_small']],
    '批量加载':[['写入主键','text','record_id']]
  };
  var descriptions={
    '输入':'选择来源与读取字段。此处读取固定的六条样例，不访问连接。',
    '输出':'核对字段与目标写入方式。目标结构部署和加工写入分别确认。',
    '查询':'选择字段并设置查询条件；真实 SQL 应由仓内引擎执行。',
    '转换':'设置字段映射和类型。此处仅演示简单 CAST 与字段乘数。',
    '去重':'先按业务键分组，再按更新时间与稳定唯一字段确定保留记录。',
    '合并':'两个输入先对齐字段和类型，再选择保留全部或完整行去重。',
    '拆分':'从上到下首次匹配；未匹配和 NULL 进入其余输出，避免记录丢失。',
    '过滤':'满足条件进入主输出；其余记录统计数量或进入异常输出。',
    '连接':'核对两侧关联键、连接方式和输出字段，保留未匹配记录的空值。',
    '统计':'按分组键计算聚合值。COUNT 与 COUNT DISTINCT 均忽略 NULL。',
    '排序':'设置最终结果多列顺序与空值位置；不改变去重的保留规则。',
    '批量加载':'预估批次与写入方式；提交批次、写入数量与水位须等待真实执行。'
  };
  function table(data){
    if(!data.length)return '<p class="etl-empty">0 条记录；本次样例正常无数据。</p>';
    var columns=Object.keys(data[0]);return '<div class="table-wrap"><table class="etl-table"><thead><tr>'+columns.map(function(k){return '<th>'+e(k)+'</th>';}).join('')+'</tr></thead><tbody>'+data.map(function(row){return '<tr>'+columns.map(function(k){return '<td>'+(row[k]===null?'<span class="etl-null">NULL</span>':e(String(row[k])))+'</td>';}).join('')+'</tr>';}).join('')+'</tbody></table></div>';
  }
  function current(){var c={};document.querySelectorAll('.operator-config [name]').forEach(function(input){c[input.name]=input.value;});return c;}
  function mount(){
    if(document.querySelector('#etl-workspace'))return;
    var panel=document.createElement('section');panel.id='etl-workspace';panel.className='card etl-workspace';
    panel.innerHTML='<div class="card-header"><h2>加工结果核对</h2><span class="status">本地样例</span></div><p class="etl-caption">当前业务以先接入、后在目标库加工为主。以下仅预览所选节点的固定样例，不串联提交任务。</p>'+ 
      '<div class="etl-facts"><div><small>接入提交</small><strong>批次 B-11013 已提交</strong><span>最近一次接入失败，上次成功批次仍有效</span></div><div><small>目标结构</small><strong>已部署修订 r2</strong><span>当前设计 r3 未部署，原目标继续有效</span></div><div><small>加工运行</small><strong>未提交</strong><span>节点预览不产生业务运行</span></div><div><small>质量结果</small><strong>未检查</strong><span>接入成功与质量通过分别确认</span></div></div>'+ 
      '<div class="etl-actions"><button type="button" data-etl-action="check">检查整个设计</button><button type="button" data-etl-action="input">查看输入样例</button><button type="button" data-etl-action="preview">预览当前节点</button></div><p id="etl-design-feedback" role="status">可检查节点配置是否完整；通过配置检查不代表已部署或已运行。</p>'+ 
      '<div id="etl-node-result" aria-live="polite"><p class="etl-empty">选择节点、应用配置后预览样例结果。</p></div><details><summary>输入样例与空值说明</summary><p>六条记录包含重复业务编码、相同更新时间、负金额、NULL 和未匹配机构；record_id 为稳定唯一字段。</p>'+table(sample.rows)+'</details>';
    document.querySelector('#operator-preview').closest('section').after(panel);
    var help=document.createElement('p');help.id='etl-operator-help';help.className='etl-caption';document.querySelector('#operator-name').after(help);
    var error=document.createElement('p');error.id='etl-config-error';error.className='etl-error';error.setAttribute('role','alert');document.querySelector('.operator-config .form-actions').before(error);
    var save=document.querySelector('[data-open="model"]');if(save){save.removeAttribute('data-open');save.dataset.etlAction='save';}
  }
  function shown(node){
    mount();document.querySelector('#etl-operator-help').textContent=descriptions[node.dataset.node];document.querySelector('#etl-config-error').textContent='';
    document.querySelector('#etl-node-result').innerHTML='<p class="etl-empty">当前节点：'+e(node.dataset.node)+'。应用配置后点击“预览当前节点”；上一节点结果已清除。</p>';
  }
  function validate(kind,c){
    var error='';if(kind==='去重'||kind==='拆分'||kind==='批量加载'){var result=sample.preview(kind,c);error=result.error||'';}
    document.querySelector('#etl-config-error').textContent=error;return !error;
  }
  function preview(asDialog){
    var node=document.querySelector('.flow-node.selected'),host=document.querySelector('#etl-node-result');
    if(!node.dataset.configuration){host.innerHTML='<p class="etl-error" role="alert">当前节点尚未应用配置，请先应用到节点。输入已保留。</p>';return;}
    var saved=JSON.parse(node.dataset.configuration);
    if(JSON.stringify(saved)!==JSON.stringify(current())){host.innerHTML='<p class="etl-error" role="alert">右侧配置有未应用的修改，请先应用到节点。不会用旧配置生成新结果。</p>';return;}
    var result=sample.preview(node.dataset.node,saved);
    if(result.error){host.innerHTML='<p class="etl-error" role="alert">'+e(result.error)+'</p><p>本次预览未完成，不能将其视为 0 条成功输出。节点配置和输入保留。</p>';return;}
    host.innerHTML='<h3>'+e(node.dataset.node)+' · 样例结果</h3><div class="etl-totals"><span>输入 <b data-etl-count="input">'+result.input+'</b> 条</span><span>输出 <b data-etl-count="output">'+result.rows.length+'</b> 条</span><span>排除 / 去重 <b data-etl-count="rejected">'+result.rejected+'</b> 条</span></div>'+result.notes.map(function(n){return '<p class="etl-caption">'+e(n)+'</p>';}).join('')+ 
      (result.branches.length?result.branches.map(function(branch){return '<section class="etl-branch"><h4>'+e(branch.name)+' · '+branch.rows.length+' 条</h4>'+table(branch.rows)+'</section>';}).join(''):table(result.rows))+ 
      '<details><summary>查看规则表达示例</summary><pre class="etl-code">'+e(result.sql)+'</pre><p class="etl-caption">用于核对配置含义，未经数据库方言校验，不是可交付的执行产物。</p></details>';
    if(asDialog)ui.drawer('加工配置与结果预览','<div class="notice">当前节点本地样例，不提交加工任务。</div>'+host.innerHTML,null,true);
  }
  function check(save){
    var nodes=Array.from(document.querySelectorAll('.flow-node')),missing=nodes.filter(function(n){return !n.dataset.configuration;});
    var message=missing.length?'尚有 '+missing.length+' 个节点未应用配置：'+missing.map(function(n){return n.dataset.node;}).join('、'):'当前 '+nodes.length+' 个节点已应用配置；连线、方言和真实执行尚待后台检查。';
    if(save)message='已保留当前画布设计（本页内存，刷新恢复）。'+message;
    document.querySelector('#etl-design-feedback').textContent=message;ui.toast(message,missing.length>0&&!save);
  }
  window.DTS_ETL_OPERATOR={extendFields:function(fields){Object.keys(extra).forEach(function(kind){fields[kind]=fields[kind].concat(extra[kind]);});fields['拆分'][1][2]='amount >= 1500';fields['统计'][2][2].push('COUNT DISTINCT');},shown:shown,validate:validate,preview:preview};
  document.addEventListener('click',function(event){
    var button=event.target.closest('[data-etl-action]');if(!button||button.disabled)return;
    if(button.dataset.etlAction==='preview')preview();else if(button.dataset.etlAction==='input')ui.drawer('固定输入样例',table(sample.rows)+'<p>仅在浏览器内使用，不读取业务连接。</p>',null,true);else if(button.dataset.etlAction==='save'&&!ui.isLocked())check(true);else if(button.dataset.etlAction==='check')check(false);
  });
  document.addEventListener('change',function(event){if(event.target.id==='review-state'){var save=document.querySelector('[data-etl-action=save]');if(save){save.disabled=ui.isLocked();save.setAttribute('aria-disabled',String(save.disabled));}}});
  document.addEventListener('input',function(event){if(event.target.closest('.operator-config')){document.querySelector('#etl-node-result').innerHTML='<p class="etl-empty">配置已修改，先应用再重新预览。旧结果已清除。</p>';document.querySelector('#etl-config-error').textContent='';}});
}());
