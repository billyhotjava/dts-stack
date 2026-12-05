(function () {
  'use strict';
  const data = window.ERP_DEMO;
  const state = {project: '', material: '', month: '11', quantityMaterial: data.materials[0].id, trend: 'amount', price: 'order', detail: 'orders', relationsAvailable: true};
  const colors = ['#3A7BDB', '#2FAE5E', '#E39A2D', '#9AAAC0'];
  const labels = {requests:'请购',contracts:'合同',orders:'订单',receipts:'入库',issues:'领用'};
  const $ = id => document.getElementById(id);
  const escape = value => String(value == null ? '' : value).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const fmt = (value, precision = 2) => Number(value).toLocaleString('zh-CN', {minimumFractionDigits: precision, maximumFractionDigits: precision});
  const money = value => fmt(value / 1000000);
  const sum = (rows, field) => rows.reduce((total, row) => total + row[field], 0);
  const ratio = (numerator, denominator) => denominator > 0 ? numerator / denominator * 100 : null;
  const percent = value => value == null ? '—' : fmt(value, 1) + '%';
  const mat = id => data.materials.find(item => item.id === id);
  const proj = id => data.projects.find(item => item.id === id);
  const byId = (kind, id) => data[kind].find(row => row.id === id);
  const uniqueCount = rows => new Set(rows.map(row => row.no).filter(Boolean)).size;
  const empty = message => '<div class="empty">' + escape(message) + '<small>可调整项目预算、物料或截至月份</small></div>';
  function cutoff() {
    const monthEnd = new Date(Date.UTC(2026, Number(state.month), 0)).toISOString().slice(0,10);
    return monthEnd < data.asOf ? monthEnd : data.asOf;
  }
  function scoped(kind, project = state.project) {
    return data[kind].filter(row => (!project || row.project === project) && row.date <= cutoff() && (!state.material || (kind === 'contracts' ? row.materialIds.includes(state.material) : row.material === state.material)));
  }
  function nodeRows() { return data.pbs.filter(row => !state.project || row.project === state.project); }
  function leafRows(rows) { const parents = new Set(rows.map(row => row.parent)); return rows.filter(row => !parents.has(row.code)); }
  function donut(value, color, label) {
    const progress = value == null ? 0 : Math.max(0, Math.min(value, 100));
    return '<svg class="donut" viewBox="0 0 100 100" role="img" aria-label="' + escape(label + ' ' + percent(value)) + '"><circle cx="50" cy="50" r="39" fill="none" stroke="#EDF2F8" stroke-width="8"/><circle cx="50" cy="50" r="39" fill="none" stroke="' + color + '" stroke-width="8" stroke-linecap="round" stroke-dasharray="' + (progress * 2.45044) + ' 245.044" transform="rotate(-90 50 50)"/><text x="50" y="55" text-anchor="middle">' + percent(value) + '</text></svg>';
  }
  function renderKpis() {
    const kinds = ['requests','orders','receipts','issues'];
    $('kpis').innerHTML = kinds.map((kind, i) => '<article class="kpi" data-metric="' + ['L1-02','L1-04','L1-06','L1-07'][i] + '"><h2>' + labels[kind] + '金额</h2><span class="dot" style="background:' + colors[i] + '"></span><div class="value" data-value="' + sum(scoped(kind),'amountCents') + '">' + money(sum(scoped(kind),'amountCents')) + '<span class="unit">万元</span></div><div class="caption">' + ['有效请购记录','仅订单路径','按有效入库批次','按材料出库确认'][i] + ' · 累计截至 ' + cutoff() + '</div></article>').join('');
    const all = ['requests','orders','receipts','issues'].flatMap(kind => scoped(kind));
    const materialCount = new Set(all.map(row => row.material).filter(Boolean)).size;
    const nodes = nodeRows();
    const counters = ['requests','contracts','orders','receipts','issues'].map(kind => ({label:kind === 'issues' ? '出库单' : labels[kind] + '单', count:kind==='contracts'?'待确认':uniqueCount(scoped(kind)), action:'kind', kind:kind, unit:kind==='contracts'?'':'张', pending:kind==='contracts'}));
    counters.push({label:'物料种类',count:materialCount,action:'materials',unit:'种'});
    counters.push({label:'PBS 节点 / 末级',count:nodes.length + ' / ' + leafRows(nodes).length,action:'pbs',unit:'个'});
    $('counters').innerHTML = counters.map(item => '<button class="counter" data-action="' + item.action + '"' + (item.kind ? ' data-kind="' + item.kind + '"' : '') + '><span class="label">' + item.label + '</span><span class="count' + (item.pending?' pending-count':'') + '">' + item.count + ' <small>' + item.unit + '</small></span></button>').join('');
  }
  function renderComparison() {
    const projects = data.projects.filter(item => !state.project || item.id === state.project);
    const totals = projects.map(p => ({project:p, values:['requests','orders','receipts','issues'].map(kind => sum(scoped(kind, p.id),'amountCents'))}));
    const max = Math.max(1, ...totals.flatMap(row => row.values));
    $('comparison').innerHTML = totals.every(row => row.values.every(value => value === 0)) ? empty('所选范围暂无采购金额') : totals.map(row => '<section class="project-group"><button class="project-label" data-project="' + row.project.id + '" title="按此项目预算筛选">' + escape(row.project.name) + ' <small>↗</small></button>' + row.values.map((value, i) => '<div class="group-bar" title="' + ['请购','订单','入库','领用'][i] + ' ' + money(value) + ' 万元"><span class="name">' + ['请购','订单','入库','领用'][i] + '</span><div class="bar-track"><i style="width:' + (value / max * 100) + '%;background:' + colors[i] + '"></i></div><span class="number">' + money(value) + '</span></div>').join('') + '</section>').join('');
  }
  function renderProgress() {
    $('progress-precondition').textContent=state.relationsAvailable?'另需行级关联 · 当前样例已显式提供':'缺少行级关联 · 暂不计算';
    if(!state.relationsAvailable){
      $('quantity-material').disabled=true;
      $('amount-progress').innerHTML='<div class="precondition-state"><strong>待补行级关联，不计算入库率</strong><span>请提供订单行、入库批次及分配关系（T-08），不能用全部入库除以部分订单。</span></div>';
      $('quantity-progress').innerHTML='<div class="precondition-state"><strong>下单 / 入库数量进度暂不计算</strong><span>请购行—订单行—入库行的对应及分配数量未满足。</span></div>';
      return;
    }
    const orderRows=scoped('orders'), orderIds=new Set(orderRows.map(row=>row.id));
    const receivedRows=scoped('receipts').filter(row=>orderIds.has(row.orderId));
    const excluded=scoped('receipts').length-receivedRows.length;
    const received=sum(receivedRows,'amountCents'), ordered=sum(orderRows,'amountCents');
    $('amount-progress').innerHTML=donut(ratio(received,ordered),colors[0],'订单金额入库率')+'<div class="amount-caption"><h3>订单金额入库率</h3><p>对应入库 '+money(received)+' / 订单 '+money(ordered)+' 万元</p><p>'+(ordered?'只比较已关联的订单路径；不代表全部采购':'订单金额为零，比例不计算')+'</p><p>无订单关联入库 '+excluded+' 行，未纳入本比例</p></div>';
    const selected=state.material||state.quantityMaterial;
    $('quantity-material').value=selected;$('quantity-material').disabled=Boolean(state.material);
    const material=mat(selected);
    const req=scoped('requests').filter(row=>row.material===selected&&row.purchasePath==='order');
    const ord=orderRows.filter(row=>row.material===selected);
    const rec=receivedRows.filter(row=>row.material===selected);
    if(!req.length&&!ord.length&&!rec.length){$('quantity-progress').innerHTML=empty('所选物料暂无订单路径的可比业务');return;}
    const values=[{label:'订单数量入库率',n:sum(rec,'quantity'),d:sum(ord,'quantity'),color:colors[2]},{label:'下单完成率（订单路径）',n:sum(ord,'quantity'),d:sum(req,'quantity'),color:colors[1]}];
    $('quantity-progress').innerHTML=values.map(v=>'<div class="quantity-line"><div class="row"><span>'+v.label+'</span><strong>'+percent(ratio(v.n,v.d))+' <span class="quantity-values">('+v.n+' / '+v.d+' '+material.unit+')</span></strong></div><div class="bar-track"><i style="background:'+v.color+';width:'+Math.min(100,ratio(v.n,v.d)||0)+'%"></i></div></div>').join('')+'<p class="quantity-footnote">仅同物料、同单位及订单路径；合同直采候选记录另列。零分母显示“—”。</p>';
  }

  function renderTrend() {
    const months = Array.from({length:Number(state.month)}, (_, i) => i + 1);
    const series = ['receipts','issues'].map(kind => months.map(month => {
      const rows = scoped(kind).filter(row => Number(row.date.slice(5,7)) === month);
      return state.trend === 'amount' ? sum(rows,'amountCents') / 1000000 : uniqueCount(rows);
    }));
    $('trend-amount').classList.toggle('active',state.trend === 'amount');
    $('trend-count').classList.toggle('active',state.trend === 'count');
    $('trend-unit').textContent = state.trend === 'amount' ? '单位：万元' : '单位：张';
    const peak = Math.max(...series.flat());
    if (!peak) { $('trend-chart').innerHTML = empty('所选范围暂无入库或领用记录'); return; }
    const ceiling = Math.max(1,Math.ceil(peak / 4)) * 4;
    const left = 44, top = 18, width = 475, height = 158;
    const x = i => left + (months.length === 1 ? width/2 : i * width/(months.length-1));
    const y = v => top + height * (1-v/ceiling);
    let svg = '<svg viewBox="0 0 550 220" role="img" aria-label="月度入库与领用' + (state.trend === 'amount' ? '金额' : '单据数') + '趋势">';
    for (let i=0;i<5;i++) { const v=ceiling*i/4; svg += '<line x1="' + left + '" x2="' + (left+width) + '" y1="' + y(v) + '" y2="' + y(v) + '" stroke="#E8EEF6" stroke-dasharray="3 4"/><text x="34" y="' + (y(v)+4) + '" fill="#8C9AAD" font-size="10" text-anchor="end">' + fmt(v, state.trend === 'amount' ? 1 : 0) + '</text>'; }
    series.forEach((values, n) => {
      const points = values.map((v,i) => x(i)+','+y(v)).join(' ');
      if (n===0) svg += '<polygon points="' + x(0)+','+(top+height)+' '+points+' '+x(months.length-1)+','+(top+height) + '" fill="#3A7BDB" opacity=".07"/>';
      svg += '<polyline points="' + points + '" fill="none" stroke="' + colors[n] + '" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"/>';
      values.forEach((v,i) => { svg += '<circle cx="' + x(i) + '" cy="' + y(v) + '" r="3.2" fill="white" stroke="' + colors[n] + '" stroke-width="2"><title>' + months[i] + '月 ' + (n?'领用':'入库') + '：' + fmt(v,state.trend==='amount'?2:0) + (state.trend==='amount'?'万元':'张') + '</title></circle>'; });
    });
    months.forEach((m,i) => { svg += '<g data-month="' + m + '" tabindex="0" role="button" aria-label="累计截至 ' + m + ' 月"><rect x="' + (x(i)-17) + '" y="184" width="34" height="26" rx="5" fill="' + (m===Number(state.month)?'#EAF2FF':'transparent') + '"/><text x="' + x(i) + '" y="201" fill="' + (m===Number(state.month)?'#3A7BDB':'#7C8DA3') + '" font-size="10" text-anchor="middle">' + m + '月</text></g>'; });
    $('trend-chart').innerHTML = svg + '</svg>';
  }
  function priceRows() {
    const kind=state.price==='order'?'orders':'receipts';
    const baseKind=state.price==='order'?'requests':'orders';
    const linkKey=state.price==='order'?'reqId':'orderId';
    return scoped(kind).filter(row=>row[linkKey]&&byId(baseKind,row[linkKey])).map(row=>{
      const base=byId(baseKind,row[linkKey]);
      return {row,base,rate:ratio(row.priceCents-base.priceCents,base.priceCents)};
    });
  }

  function renderPrices() {
    $('price-precondition').textContent=state.relationsAvailable?'另需行级关联 · 逐行 / 逐批比较':'缺少行级关联 · 暂不计算';
    if(!state.relationsAvailable){$('price-chart').innerHTML='<div class="precondition-state"><strong>待补行级关联，不计算价差</strong><span>需确认同物料、同单位、币税及请购—订单—入库的对应。</span></div>';return;}
    const rows = priceRows();
    if (!rows.length) { $('price-chart').innerHTML = empty('所选范围暂无可对比价格'); return; }
    const max = Math.max(1,...rows.map(row => Math.abs(row.rate || 0)));
    $('price-chart').innerHTML = rows.map(({row,rate}) => {
      const value=rate || 0, width=Math.abs(value)/max*45, color=value<=0?'#2FAE5E':'#E39A2D';
      return '<div class="price-row"><div class="price-label"><strong>' + escape(mat(row.material).name) + '</strong><button data-row="' + row.id + '" data-kind="' + (state.price==='order'?'orders':'receipts') + '" title="查看价格依据">' + row.id + ' ↗</button></div><div class="price-bar"><i style="left:' + (value<0?50-width:50) + '%;width:' + width + '%;background:' + color + '"></i><b style="' + (value<0?'right:calc(50% + '+width+'% + 5px)':'left:calc(50% + '+width+'% + 5px)') + ';color:' + color + '">' + (value>0?'+':'') + percent(rate) + '</b></div></div>';
    }).join('');
    if(state.price==='receipt'){const excluded=scoped('receipts').length-rows.length;if(excluded)$('price-chart').insertAdjacentHTML('afterbegin','<p class="quantity-footnote unlinked-note">'+excluded+' 条无订单关联入库未纳入订单→入库价差。</p>');}
  }
  function timelyFacts() {
    const rows=scoped('receipts');
    const valid=rows.filter(row => row.plannedDate);
    const days = row => Math.round((Date.parse(row.date+'T00:00:00Z')-Date.parse(row.plannedDate+'T00:00:00Z'))/86400000);
    const delays=valid.map(days).filter(value => value>0);
    return {rows,valid,days,delays,onTime:valid.filter(row=>days(row)<=0).length,missing:rows.length-valid.length};
  }
  function renderTimeliness() {
    $('timeliness-precondition').textContent=state.relationsAvailable?'另需计划与入库关联 · 样例已提供':'缺少行级关联 · 暂不计算';
    if(!state.relationsAvailable){$('timeliness').innerHTML='<div class="precondition-state"><strong>待补计划行与入库批次的对应</strong><span>暂不计算及时率、平均或最大延期天数；不能把缺数据展示为 0 天。</span></div>';return;}
    const facts=timelyFacts(), avg=facts.delays.length?facts.delays.reduce((a,b)=>a+b,0)/facts.delays.length:null;
    $('timeliness').innerHTML = '<div class="timely-top">' + donut(ratio(facts.onTime,facts.valid.length),colors[1],'入库及时率') + '<div><h3>入库及时率</h3><p>及时 <b>' + facts.onTime + '</b> / 日期齐全 <b>' + facts.valid.length + '</b> 批次行</p><p>已入库延期 ' + facts.delays.length + ' 批次行</p><span class="pill">缺计划日期 ' + facts.missing + ' 行，未计入分母</span></div></div><div class="delay-grid"><div class="delay-card"><span>已入库延期 · 平均</span><strong>' + (avg==null?'—':fmt(avg,1)) + '<small>天</small></strong></div><div class="delay-card"><span>已入库延期 · 最大</span><strong>' + (facts.delays.length?Math.max(...facts.delays):'—') + '<small>天</small></strong></div></div><p class="timeliness-note">仅计算已发生的有效入库批次；不代表全部订单已完成。' + (facts.delays.length?'延期天数只包含延期样本。':'无延期样本时平均 / 最大不计算。') + '</p>';
  }
  function detailMarkup(kind, rows) {
    if (!rows.length) return empty('所选范围暂无'+labels[kind]+'记录');
    if (kind==='contracts') return '<table><thead><tr><th>合同号</th><th>项目预算</th><th>业务日期</th></tr></thead><tbody>'+rows.map(row=>'<tr data-row="'+row.id+'" data-kind="contracts"><td>'+row.no+'</td><td>'+escape(proj(row.project).name)+'</td><td>'+row.date+'</td></tr>').join('')+'</tbody></table><p class="quantity-footnote" style="padding:8px">合同稳定标识、路径与金额待确认；仅列候选示例，不展示正式合同单据数。</p>';
    return '<table><thead><tr><th>单号 / 行标识</th><th>物料 / 单位</th><th class="numeric">数量</th><th class="numeric">金额(万)</th><th>业务日期</th></tr></thead><tbody>'+rows.map(row=>'<tr data-row="'+row.id+'" data-kind="'+kind+'" tabindex="0"><td>'+row.no+'<span class="secondary">'+row.id+'</span></td><td>'+escape(mat(row.material).name)+'<span class="secondary">'+row.material+' · '+mat(row.material).unit+'</span></td><td class="numeric">'+row.quantity+'</td><td class="numeric">'+money(row.amountCents)+'</td><td>'+row.date.slice(5)+'</td></tr>').join('')+'</tbody></table>';
  }
  function renderDetail() {
    $('detail-tabs').innerHTML = ['requests','contracts','orders','receipts','issues'].map(kind=>'<button data-kind="'+kind+'" class="'+(state.detail===kind?'active':'')+'">'+labels[kind]+'</button>').join('');
    const rows=scoped(state.detail);
    $('detail-count').textContent=state.detail==='contracts'?'合同单据数待确认 · '+rows.length+' 条候选示例记录':uniqueCount(rows)+' 张单据 / '+rows.length+' 条记录 · 点击记录查看依据';
    $('detail-table').innerHTML=detailMarkup(state.detail,rows);
  }
  function render() {
    $('project').value=state.project;$('material').value=state.material;$('month').value=state.month;
    renderKpis();renderComparison();renderProgress();renderTrend();renderPrices();renderTimeliness();renderDetail();
    $('scope-note').textContent=(state.project?proj(state.project).name:'全部项目预算')+' · '+(state.material?mat(state.material).name:'全部物料')+' · 累计截至 '+cutoff();
  }
  function showDialog(title, html, wide=false) {
    $('dialog-title').textContent=title;$('dialog-content').innerHTML=html;$('dialog').style.width=wide?'1460px':'1100px';
    if (!$('dialog').open) $('dialog').showModal();
  }
  function showPbs() {
    const nodes=nodeRows();
    showDialog('PBS 项目结构 · '+nodes.length+' 个节点 / '+leafRows(nodes).length+' 个末级','<p class="dialog-note">示例完整树，仅跟随项目预算筛选，不受物料或截至月份裁剪。节点数按正式 Code / Fcode 结构演示；生产唯一范围、快照及版本仍需确认。预算名称与节点关联是本 Demo 的显式测试设定。</p>'+data.projects.filter(p=>!state.project||p.id===state.project).map(p=>'<div class="tree-root"><strong>'+escape(p.name)+'</strong>'+nodes.filter(n=>n.project===p.id).map(n=>'<div class="'+(n.parent?'tree-node':'')+'">'+escape(n.name)+' <code>'+n.code+'</code> · '+(n.parent?'Fcode: '+n.parent:'根节点')+'</div>').join('')+'</div>').join(''));
  }
  function showDefinitions() {
    const baseMetrics=data.metrics.filter(m=>m.category==='base'),linkedMetrics=data.metrics.filter(m=>m.category==='linked');
    showDialog('v0.3 · 数据前提与用友接口交付要求','<p class="dialog-note">所有数据均为静态示例。15 项条件可算不代表现场已具备：9 项无需跨环节关联，但仍须补齐基础数据；6 项在基础条件之外还须有行级对应（T-08）。</p><div class="readiness-grid"><section><strong>9 项 · 无需跨环节关联</strong><p>仍须完整采集、稳定单据 / 行标识、状态、币税、退货退库及适用历史数据；PBS 还需完整树与版本。缺字段须补齐，不是仅口头确认。</p><small>'+baseMetrics.map(m=>m.id).join('、')+'</small></section><section><strong>6 项 · 另需跨环节关联</strong><p>另须请购行—订单行—入库批次 / 计划行的稳定对应和分配量。字段在同一宽行不证明关联完整。</p><small>'+linkedMetrics.map(m=>m.id).join('、')+'</small></section></div><div class="simulation-control"><span>当前演示：'+(state.relationsAvailable?'样例显式提供行级关联':'模拟未提供行级关联，6 项暂不计算')+'</span><button data-action="toggle-relations">'+(state.relationsAvailable?'模拟缺少行级关联':'恢复样例关联')+'</button></div><p>合同稳定标识未确认，合同单据数不填数；候选示例保留在明细中。订单金额和订单入库率仅覆盖订单路径，不能视作全部采购，也不与合同金额相加。固定样例的业务日期过滤不代表历史快照回算。</p><h3>本次由用友实现并交付</h3><div class="table-scroll"><table><thead><tr><th>交付项</th><th>要求与证据</th></tr></thead><tbody>'+data.interfaceRequirements.map(item=>'<tr><td>'+escape(item.name)+'</td><td>'+escape(item.requirement)+'</td></tr>').join('')+'</tbody></table></div><p class="quantity-footnote">以上是接口交付要求，不是已完成状态。DTS 根据正式协议核对配置或必要适配，完成可调用样例与全量 / 连续增量对账后再验收。</p><h3>15 项指标与组件</h3><div class="table-scroll"><table><thead><tr><th>编号 / 指标</th><th>关联依赖</th><th>组件 / 展示</th><th>实际数据前提</th></tr></thead><tbody>'+data.metrics.map(m=>'<tr><td>'+m.id+'<br>'+escape(m.name)+'</td><td>'+(m.category==='base'?'基础数据仍须补齐':'另需行级关联')+'</td><td>'+m.components+'<br>'+escape(m.chart)+'</td><td>'+escape(m.condition)+'</td></tr>').join('')+'</tbody></table></div><p><a href="../../../ERP项目预算执行指标设计-讨论稿-v0.3.docx">打开修订后的 v0.3 讨论稿</a> · 预算总额、预算执行率、库存余额及逾期卡点尚待确认，本 Demo 不填数。</p>');
  }

  function showRecord(kind,id) {
    const row=byId(kind,id);if(!row)return;
    const fields=[['记录标识',row.id],['单据号',row.no],['项目预算',proj(row.project).name],['业务日期',row.date]];
    if(kind!=='contracts')fields.push(['物料 / 单位',mat(row.material).name+' / '+mat(row.material).unit],['数量',row.quantity],['单价（元，示例含税）',fmt(row.priceCents/100)],['金额（元）',fmt(row.amountCents/100)],['数量 × 单价',row.quantity+' × '+fmt(row.priceCents/100)+' = '+fmt(row.amountCents/100)],['PBS 节点',row.pbs]);
    fields.push(['采购路径',row.purchasePath==='contract-only'?'合同直采候选样例（实际路径待用友确认）':'订单路径样例']);
    if(kind==='orders'){
      const base=byId('requests',row.reqId);
      if(state.relationsAvailable&&base)fields.push(['关联请购行',row.reqId],['请购单价（元）',fmt(base.priceCents/100)],['采购价差率',percent(ratio(row.priceCents-base.priceCents,base.priceCents))],['采购价差金额（元）',fmt((row.priceCents-base.priceCents)*row.quantity/100)],['计划入库日期',row.plannedDate]);
      else fields.push(['关联计算','当前模拟缺少行级关联，不出采购价差']);
    }
    if(kind==='receipts'){
      const base=row.orderId?byId('orders',row.orderId):null;
      if(state.relationsAvailable&&base)fields.push(['关联订单行',row.orderId],['订单单价（元）',fmt(base.priceCents/100)],['入库价差率',percent(ratio(row.priceCents-base.priceCents,base.priceCents))]);
      else fields.push(['订单关联',row.orderId?'当前模拟缺少行级关联，不出入库价差':'无订单关联；未纳入订单入库率或订单→入库价差']);
      fields.push(['计划入库日期',row.plannedDate||'缺失，不计入及时率分母']);
    }
    if(kind==='issues')fields.push(['关联入库批次',row.receiptId]);
    showDialog(labels[kind]+'记录 · 计算依据','<p class="dialog-note">示例稳定行标识用于去重。同物料、同金额不能合并真实业务行；合同候选路径仅测试隔离，不代表用友已确认。两条路径不合并为未经约定的“总执行金额”。</p><dl class="record-grid">'+fields.map(([k,v])=>'<dt>'+escape(k)+'</dt><dd>'+escape(v)+'</dd>').join('')+'</dl>');
  }

  function showTimeliness() {
    if(!state.relationsAvailable){showDialog('入库及时性 · 待补数据','<p class="dialog-note">当前模拟未提供计划行与入库批次的对应，暂不计算及时率与延期天数。请补齐 T-08 对应、日期来源及有效状态后再核对。</p>');return;}
    const f=timelyFacts();
    showDialog('入库及时性 · 批次核对','<p>截至 '+cutoff()+'，有效入库 '+f.rows.length+' 批次行；日期齐全 '+f.valid.length+' 行，其中及时 '+f.onTime+' 行。只按实际入库日期核对计划入库日期，收货不等于入库。</p><div class="table-scroll"><table><thead><tr><th>批次行</th><th>物料</th><th>计划入库</th><th>实际入库</th><th>判断</th></tr></thead><tbody>'+f.rows.map(row=>'<tr data-kind="receipts" data-row="'+row.id+'"><td>'+row.id+'</td><td>'+escape(mat(row.material).name)+'</td><td>'+(row.plannedDate||'缺失')+'</td><td>'+row.date+'</td><td>'+(!row.plannedDate?'未计入分母':f.days(row)>0?'延期 '+f.days(row)+' 天':'提前或按期')+'</td></tr>').join('')+'</tbody></table></div>');
  }
  function showMaterials() {
    const ids=new Set(['requests','orders','receipts','issues'].flatMap(kind=>scoped(kind).map(row=>row.material)));
    showDialog('所选范围物料 · '+ids.size+' 种','<p>按非空物料编码去重，未将不同单位数量相加。</p><div class="table-scroll"><table><thead><tr><th>物料编码</th><th>物料名称</th><th>计量单位</th></tr></thead><tbody>'+data.materials.filter(m=>ids.has(m.id)).map(m=>'<tr><td>'+m.id+'</td><td>'+escape(m.name)+'</td><td>'+m.unit+'</td></tr>').join('')+'</tbody></table></div>');
  }
  function toast(message) {$('toast').textContent=message;$('toast').classList.add('visible');setTimeout(()=>$('toast').classList.remove('visible'),4000);}
  document.addEventListener('click',async event=>{
    const target=event.target.closest('[data-action],[data-kind],[data-project],[data-trend],[data-month],[data-row]');if(!target)return;
    if(target.dataset.row){showRecord(target.dataset.kind,target.dataset.row);return;}
    if(target.dataset.kind){state.detail=target.dataset.kind;renderDetail();return;}
    if(target.dataset.project){state.project=target.dataset.project;render();return;}
    if(target.dataset.trend){state.trend=target.dataset.trend;renderTrend();return;}
    if(target.dataset.month){state.month=String(target.dataset.month).padStart(2,'0');render();return;}
    const action=target.dataset.action;
    if(action==='definitions')showDefinitions();
    if(action==='toggle-relations'){state.relationsAvailable=!state.relationsAvailable;render();showDefinitions();}
    if(action==='pbs')showPbs();
    if(action==='materials')showMaterials();
    if(action==='timeliness')showTimeliness();
    if(action==='reset-project'){state.project='';render();}
    if(action==='reset'){Object.assign(state,{project:'',material:'',month:'11',quantityMaterial:data.materials[0].id});render();}
    if(action==='progress-note')showDialog('采购执行进度 · 计算说明','<p>金额入库率 = 同范围入库金额 ÷ 订单金额。数量入库率 = 同物料入库数量 ÷ 订单数量；下单完成率 = 同物料订单数量 ÷ 请购数量。</p><p>使用同一截至日的累计量，不以物料混合数量或行级比率平均代替。分母为零时显示“—”。本示例显式提供行级对应，不表示实际 ERP 已具备全部关联。</p>');
    if(action==='flow')showDialog('采购流程 · 用友接口 V2.0 附录','<p class="dialog-note">原图取自 ERP-BI系统接口V2.0.docx。到货、合格入库、出库申请与材料出库是不同节点；合同与订单有不同分支，不作为严格金额漏斗。图中出现节点不等于接口已提供其数据。</p><div class="flow-scroll"><img class="flow-image" src="assets/procurement-flow.png" alt="用友采购流程图：项目预算与PBS控制需求，询购分支到合同及订单，到货后合格入库，入库后分发票应付及材料出库分支"></div>',true);
    if(action==='fullscreen'){
      try {if(document.fullscreenElement)await document.exitFullscreen();else if(document.documentElement.requestFullscreen)await document.documentElement.requestFullscreen();else toast('当前浏览器不支持页面全屏，可按 F11。');}
      catch(error){toast('浏览器未允许切换全屏，可使用 F11。');}
    }
  });
  document.addEventListener('keydown',event=>{const target=event.target.closest('[data-month],[data-row]');if(target&&(event.key==='Enter'||event.key===' ')){event.preventDefault();target.dispatchEvent(new MouseEvent('click',{bubbles:true}));}});
  $('dialog-close').addEventListener('click',()=>$('dialog').close());
  $('dialog').addEventListener('click',event=>{if(event.target===$('dialog')){const r=$('dialog').getBoundingClientRect();if(event.clientX<r.left||event.clientX>r.right||event.clientY<r.top||event.clientY>r.bottom)$('dialog').close();}});
  $('project').innerHTML='<option value="">全部项目预算</option>'+data.projects.map(p=>'<option value="'+p.id+'">'+escape(p.name)+'</option>').join('');
  $('material').innerHTML='<option value="">全部物料</option>'+data.materials.map(m=>'<option value="'+m.id+'">'+escape(m.name)+'（'+m.unit+'）</option>').join('');
  $('quantity-material').innerHTML=data.materials.map(m=>'<option value="'+m.id+'">'+escape(m.name)+'（'+m.unit+'）</option>').join('');
  $('month').innerHTML=Array.from({length:11},(_,i)=>'<option value="'+String(i+1).padStart(2,'0')+'">2026-'+String(i+1).padStart(2,'0')+(i===10?'-11':' 月末')+'</option>').join('');
  ['project','material','month'].forEach(key=>$(key).addEventListener('change',()=>{state[key]=$(key).value;render();}));
  $('quantity-material').addEventListener('change',()=>{state.quantityMaterial=$('quantity-material').value;renderProgress();});
  $('price-stage').addEventListener('change',()=>{state.price=$('price-stage').value;renderPrices();});
  render();
})();
