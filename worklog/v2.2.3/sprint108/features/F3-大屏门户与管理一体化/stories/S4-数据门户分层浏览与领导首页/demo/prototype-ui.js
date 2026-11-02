(function () {
  'use strict';
  const D = window.PortalDemo, e = D.esc, icon = D.icon;
  const fmt = (n, digits = 0) => Number(n || 0).toLocaleString('zh-CN', { maximumFractionDigits: digits });
  const action = (name, text, extra = '', cls = 'btn') => `<button type="button" class="${cls}" data-action="${name}" ${extra}>${text}</button>`;
  const option = (value, label, current) => `<option value="${e(value)}" ${String(value) === String(current) ? 'selected' : ''}>${e(label)}</option>`;
  const status = value => `<span class="status-pill ${value === '延期' ? 'danger' : value === '关注' ? 'warning' : value === '草稿' ? 'neutral' : ''}">${e(value)}</span>`;
  function kpi(label, value, unit, foot, symbol, tone) {
    return `<article class="kpi"><div class="kpi-top"><span>${label}</span><span class="kpi-icon">${icon(symbol)}</span></div><div class="kpi-value number">${value}<small>${unit}</small></div><div class="kpi-foot"><span class="${tone || ''}">${icon('clock').replace('class="icon ', 'class="icon ')}</span><span>${foot}</span></div></article>`;
  }
  function kpis(rows) {
    const m = D.model.metrics(rows);
    return `<div class="kpi-grid">${kpi('管理项目', rows.length, '项', `覆盖 ${D.state.ctx.year} 年度项目`, 'folder')}${kpi('平均完成进度', fmt(m.progress, 1), '%', `${m.finished} 项已完成 · 其余持续推进`, 'chart', 'up')}${kpi('经费执行率', fmt(m.rate, 1), '%', `已执行 ${fmt(m.spent)} / ${fmt(m.budget)} 万元`, 'grid')}${kpi('重点关注项目', m.attention, '项', `${m.delayed} 项延期 · ${m.attention - m.delayed} 项需关注`, 'bell', 'warning')}</div>`;
  }
  function card(title, subtitle, body, extra = '', bodyClass = 'card-body') {
    return `<section class="card"><div class="card-head"><div><h2 class="card-title">${title}</h2>${subtitle ? `<p class="card-sub">${subtitle}</p>` : ''}</div>${extra}</div><div class="${bodyClass}">${body}</div></section>`;
  }
  function projectTable(rows, title = '项目运行明细', subtitle = '点击项目名称，查看业务明细', more = true) {
    const table = `<div class="table-wrap"><table class="data-table"><thead><tr><th>项目名称</th><th>责任部门</th><th>完成进度</th><th>经费执行</th><th>计划完成</th><th>运行状态</th><th></th></tr></thead><tbody>${rows.length ? rows.map(p => `<tr><td><button type="button" class="project-cell" data-action="project" data-id="${p.id}">${e(p.name)}</button><div class="project-code">PRJ-${p.year}-${p.id.slice(1)}</div></td><td>${e(D.data.departments[p.dept])}</td><td><div class="mini-progress"><div class="bar-track"><div class="bar-fill" style="width:${p.progress}%"></div></div><span class="number">${p.progress}%</span></div></td><td class="number">${fmt(p.spent)}<span class="muted"> / ${fmt(p.budget)} 万</span></td><td class="number">${p.deadline}</td><td>${status(p.status)}</td><td>${action('project', icon('arrow'), `data-id="${p.id}" aria-label="查看${e(p.name)}"`, 'text-button')}</td></tr>`).join('') : '<tr><td colspan="7" style="text-align:center;padding:30px">当前条件下没有项目</td></tr>'}</tbody></table></div><div class="table-foot"><span>共 ${rows.length} 个项目 · 所有数值均为演示数据</span><span>统计口径：当前年度与部门</span></div>`;
    return card(title, subtitle, table, more ? action('details', `查看全部项目 ${icon('arrow')}`, '', 'text-button') : '', '');
  }
  function donut(rows) {
    const labels = ['正常', '关注', '延期', '完成'], colors = ['#4c9d9d', '#e5b57e', '#dc8b7f', '#b4cbdc'];
    let sum = 0;
    const counts = labels.map(label => rows.filter(p => p.status === label).length);
    const segments = counts.map((n, i) => { const from = sum; sum += rows.length ? n / rows.length * 100 : 0; return `${colors[i]} ${from}% ${sum}%`; });
    return `<div class="donut-area"><div class="donut" style="background:conic-gradient(${rows.length ? segments.join(',') : '#edf2f5 0 100%'})" role="img" aria-label="项目状态分布"><div class="donut-center"><strong class="number">${rows.length}</strong><span>项目总数</span></div></div><div class="donut-list">${labels.map((l, i) => `<div class="legend-line"><span><i class="legend-dot" style="background:${colors[i]}"></i>${l}</span><strong class="number">${counts[i]} <span class="muted">项</span></strong></div>`).join('')}</div></div>`;
  }
  function departmentBars(rows) {
    const depts = D.model.role().scope === 'B' ? ['B'] : ['A', 'B'];
    return `<div class="chart-legend"><span><i class="legend-dot" style="background:#41969b"></i>平均完成进度</span><span>点击部门进入分析</span></div><div class="dept-compare">${depts.map((dept, i) => {
      const values = rows.filter(p => p.dept === dept), m = D.model.metrics(values);
      return `<button type="button" class="dept-row" data-action="department" data-dept="${dept}"><span class="dept-name">${D.data.departments[dept]}<small>${values.length} 个项目 · ${m.attention} 项关注</small></span><span class="bar-track"><span class="bar-fill ${i ? 'secondary' : ''}" style="display:block;width:${m.progress}%"></span></span><span class="dept-score number">${fmt(m.progress, 1)}<small>%</small></span><span class="row-link">进入 ${icon('chevron')}</span></button>`;
    }).join('')}</div><div class="axis-labels"><span>0%</span><span>25%</span><span>50%</span><span>75%</span><span>100%</span></div>`;
  }
  function filters() {
    const s = D.state, depts = D.model.role().scope === 'B' ? ['B'] : ['ALL', 'A', 'B'];
    return `<div class="filters"><div class="filter-box"><label for="yearFilter">年度</label><select id="yearFilter">${[2026, 2025].map(year => option(year, `${year} 年`, s.ctx.year)).join('')}</select></div><div class="filter-box"><label for="deptFilter">范围</label><select id="deptFilter">${depts.map(id => option(id, D.data.departments[id], s.ctx.dept)).join('')}</select></div>${action('reset-filters', '重置', '', 'btn ghost')}${action('fullscreen', `${icon('max')}<span class="button-label">全屏</span>`, '', 'btn')}${action('fullscreen', `${icon('close')}退出全屏`, 'id="fullscreenExit"', 'btn')}</div>`;
  }
  function breadcrumbs() {
    const s = D.state, selected = D.model.node(s.active);
    const parts = s.stack.map((snap, i) => action('breadcrumb', e(D.model.breadLabel(snap)), `data-index="${i}"`, ''));
    parts.push(`<span class="current">${e(s.ctx.project ? D.model.project(s.ctx.project)?.name || '项目明细' : D.model.label(selected) || '门户浏览')}</span>`);
    return `<div class="bread-row"><nav class="breadcrumbs" aria-label="当前位置">${action('home', icon('grid'), 'aria-label="门户首页"', '')}${icon('chevron')}${parts.join(icon('chevron'))}</nav><div class="live-label"><span class="live-dot"></span>演示数据 · 2026-10-31 10:30</div></div>`;
  }
  function contentHeading(title, subtitle, level) {
    const labels = { OVERVIEW: '一级 · 总览', DEPARTMENT: '二级 · 部门', DETAIL: '三级 · 明细' };
    return `<div class="content-heading"><div><h1>${e(title)}<span class="context-tag">${labels[level] || '专题'}</span></h1><p>${e(subtitle)}</p></div>${filters()}</div>`;
  }
  function overview(rows, node) {
    const m = D.model.metrics(rows), scope = D.data.departments[D.state.ctx.dept];
    const banner = `<div class="overview-banner"><div class="banner-main">${icon('chart')}<div><strong>${scope}项目运行态势 · 把握全局，关注关键变化</strong><p>从总体情况进入部门，再追踪到具体项目与任务。</p></div></div><span class="banner-badge">${m.attention} 项需要关注</span></div>`;
    const charts = `<div class="chart-grid">${card('部门运行对比', '同一年度口径下的项目完成情况', departmentBars(rows))}${card('项目状态分布', '全量项目按当前运行状态分类', donut(rows))}</div>`;
    const attention = rows.filter(p => p.status === '关注' || p.status === '延期');
    return contentHeading(D.model.label(node) || '项目运行总览', '全所项目进展、经费执行与重点风险，一屏掌握', 'OVERVIEW') + banner + kpis(rows) + charts + projectTable(attention.length ? attention : rows.slice(0, 4), attention.length ? '重点关注项目' : '本年度项目', '从异常发现问题，从明细追踪原因') + contextNote();
  }
  function department(rows) {
    const dept = D.state.ctx.dept, name = D.data.departments[dept], m = D.model.metrics(rows);
    const progress = `<div class="progress-list">${rows.map(p => `<button type="button" class="project-bar" data-action="project" data-id="${p.id}"><span class="project-name">${e(p.name)}</span><span class="bar-track"><span class="bar-fill" style="display:block;width:${p.progress}%"></span></span><span class="bar-score number">${p.progress}%</span></button>`).join('')}</div>`;
    const financial = `<div style="padding-top:20px"><div style="font-size:11px;color:#8ea2ae">年度经费执行 / 万元</div><div class="number" style="font-size:35px;color:#397e88;margin:8px 0 15px;letter-spacing:-1px">${fmt(m.spent)}<small style="font-size:14px;color:#a2b2bc"> / ${fmt(m.budget)}</small></div><div class="bar-track" style="height:12px"><div class="bar-fill" style="width:${m.rate}%"></div></div><div class="chart-legend" style="margin-top:15px"><span><i class="legend-dot" style="background:#41969b"></i>已执行 ${fmt(m.rate, 1)}%</span><span><i class="legend-dot" style="background:#edf2f5"></i>剩余预算 ${fmt(m.budget - m.spent)} 万</span></div><p class="card-sub" style="margin-top:17px">按当前年度、部门下全部项目汇总。</p></div>`;
    return contentHeading(`${name} · 部门分析`, '围绕本部门项目，查看进度偏差与经费执行', 'DEPARTMENT') + kpis(rows) + `<div class="chart-grid">${card('项目进度一览', '点击项目，进入同一年度和部门下的明细', progress)}${card('部门经费执行', '预算与执行保持同一统计范围', financial)}</div>` + projectTable(rows, `${name}项目清单`, '部门条件已带入，点击项目可继续下钻', false) + contextNote();
  }
  function details(rows) {
    const p = D.state.ctx.project ? rows.find(row => row.id === D.state.ctx.project) : null;
    if (!p) return contentHeading('项目执行明细', '选择项目查看任务、节点与经费；保留当前年度和部门', 'DETAIL') + kpis(rows) + projectTable(rows, '项目清单', '点击项目名称，查看执行明细', false) + contextNote();
    const milestones = ['立项论证', '方案设计', '研制实施', '集成验证', '验收交付'];
    const complete = Math.min(5, Math.floor(p.progress / 20));
    const track = `<div class="milestone-track">${milestones.map((name, i) => `<div class="milestone ${i < complete ? 'done' : i === complete ? 'current' : ''}"><div class="milestone-point">${i < complete ? icon('check') : i + 1}</div><span>${name}</span><small>${i < complete ? '已完成' : i === complete ? '进行中' : '待启动'}</small></div>`).join('')}</div>`;
    const tasks = `<div class="table-wrap"><table class="data-table"><thead><tr><th>任务节点</th><th>责任岗位</th><th>计划完成</th><th>执行状态</th></tr></thead><tbody>${milestones.map((name, i) => `<tr><td>${name}</td><td>${i < 2 ? '技术负责人' : i < 4 ? '项目执行组' : '项目负责人'}</td><td class="number">${p.year}-${String(3 + i * 2).padStart(2, '0')}-20</td><td>${status(i < complete ? '完成' : i === complete ? p.status === '延期' ? '延期' : '正常' : '草稿').replace('草稿', '待启动')}</td></tr>`).join('')}</tbody></table></div>`;
    const info = `<div class="info-list">${[['项目编号', `PRJ-${p.year}-${p.id.slice(1)}`], ['责任部门', D.data.departments[p.dept]], ['项目负责人', p.owner], ['计划完成', p.deadline], ['当前状态', p.status]].map(pair => `<div class="info-pair"><span>${pair[0]}</span><strong>${e(pair[1])}</strong></div>`).join('')}</div><div class="risk-note">${p.status === '延期' ? '本项目已出现进度偏差，建议核对关键节点并落实恢复计划。' : p.status === '关注' ? '关注计划节点与实际执行的差异，及时更新项目进展。' : '当前进度处于正常跟踪范围，请持续关注后续节点。'}</div>`;
    return contentHeading(p.name, `PRJ-${p.year}-${p.id.slice(1)} · ${D.data.departments[p.dept]} · ${p.owner}`, 'DETAIL') + kpis([p]) + `<div class="below-grid"><div>${card('项目关键里程碑', '当前节点与整体进度保持一致', track)}<div style="height:18px"></div>${card('任务执行明细', '示例任务仅用于体验明细浏览', tasks, '', '')}</div>${card('项目档案', '年度与部门条件已从上级带入', info, '', '')}</div>` + contextNote();
  }
  function contextNote() {
    const s = D.state;
    return `<div class="context-note">${icon('info')}当前范围：${s.ctx.year} 年 · ${D.data.departments[s.ctx.dept]}。${s.stack.length ? '返回上一级会恢复进入前的筛选条件。' : '页面内容与数据范围均为原型模拟。'}</div>`;
  }
  function empty(title, message, symbol, buttons = '') {
    return `<div class="empty-state" role="status"><div class="empty-icon">${icon(symbol || 'folder')}</div><h2>${title}</h2><p>${message}</p><div class="empty-actions">${buttons}</div></div>`;
  }
  function renderContent() {
    const s = D.state, n = D.model.node(s.active);
    if (s.scene === 'loading') return `<div class="empty-state" role="status"><div class="spinner"></div><h2>正在加载门户菜单</h2><p>正在读取当前身份可见的已发布内容。</p>${action('retry', '完成加载', '', 'btn')}</div>`;
    if (s.scene === 'error') return empty('数据门户暂不可用', '菜单读取失败，当前配置不会因此被清空。请重试。', 'refresh', action('retry', `${icon('refresh')}重新加载`, '', 'btn primary'));
    if (s.scene === 'unconfigured') return empty('门户尚未编排', '请先建立业务目录，将已发布的大屏加入门户并设置默认首页。', 'folder', D.model.role().edit ? action('open-editor', '开始编排门户', '', 'btn primary') : action('tab', '打开大屏管理', 'data-view="manage"', 'btn'));
    if (s.explicitError) return empty('目标内容不可用', e(s.explicitError), 'lock', action('home', '返回门户首页', '', 'btn primary'));
    if (s.scene === 'empty' || !D.model.visibleItems().length) return empty('暂无可查看的门户内容', '当前账号没有可访问的已发布内容，请联系内容维护人确认共享范围。', 'lock', action('open-controls', '切换体验角色', '', 'btn'));
    if (!n || !D.model.allowed(n)) return empty('请选择可查看的内容', '从左侧目录选择，或返回当前角色的默认首页。', 'screen', action('home', '打开默认首页', '', 'btn primary'));
    const rows = D.model.projects(s.ctx.dept, s.ctx.year), content = D.model.screen(n);
    return breadcrumbs() + (s.stack.length ? `<div style="margin-bottom:12px">${action('back', `${icon('back')}返回上一级`, '', 'text-button')}</div>` : '') + (content.kind === 'department' ? department(rows) : content.kind === 'detail' ? details(rows) : content.kind === 'private' ? `<div class="notice warning">${icon('lock')} 这是仅供创建人和系统管理员查看的未共享内容示例。</div>` + details(rows) : overview(rows, n));
  }
  function renderTree() {
    const s = D.state, cfg = s.config;
    if (['unconfigured', 'loading', 'error', 'empty'].includes(s.scene)) return `<div class="sidebar-help">${s.scene === 'loading' ? '正在读取目录…' : s.scene === 'error' ? '等待重新加载' : '当前没有可展示的目录'}</div>`;
    const keyword = s.search.toLowerCase();
    function branch(parent, depth, ancestorMatched = false) {
      return cfg.nodes.filter(n => n.parent === parent && n.kind === 'group').sort(D.model.compare).map(g => {
        const descendants = D.model.descendants(g.id, cfg), leaves = D.model.visibleItems().filter(n => descendants.includes(n.parent));
        const groupMatch = ancestorMatched || g.name.toLowerCase().includes(keyword), matching = leaves.filter(n => groupMatch || D.model.label(n).toLowerCase().includes(keyword));
        if (!leaves.length || keyword && !matching.length) return '';
        const collapsed = s.collapsed.includes(g.id) && !keyword;
        const ownLeaves = cfg.nodes.filter(n => n.parent === g.id && n.kind === 'item' && D.model.allowed(n)).filter(n => !keyword || groupMatch || D.model.label(n).toLowerCase().includes(keyword)).sort(D.model.compare);
        return `<div class="tree-group" style="margin-left:${depth * 9}px"><button type="button" class="group-toggle" data-action="toggle-group" data-id="${g.id}" aria-expanded="${!collapsed}">${icon('folder')}<span>${e(g.name)}</span>${icon(collapsed ? 'chevron' : 'down', 'chevron')}</button>${collapsed ? '' : ownLeaves.map(n => `<button type="button" class="tree-leaf ${s.active === n.id && !s.explicitError ? 'active' : ''}" data-action="select-node" data-id="${n.id}" ${s.active === n.id ? 'aria-current="page"' : ''}>${icon(n.level === 'OVERVIEW' ? 'chart' : n.level === 'DEPARTMENT' ? 'people' : 'screen')}<span>${e(D.model.label(n))}</span>${D.model.home() === n.id ? '<span class="home-label">首页</span>' : ''}</button>`).join('') + branch(g.id, depth + 1, groupMatch)}</div>`;
      }).join('');
    }
    return branch(null, 0) || '<div class="sidebar-help">没有匹配的可读菜单</div>';
  }
  function renderManagement() {
    const rows = D.data.screens.filter(D.model.canReadScreen).filter(p => !D.state.managementSearch || p.name.includes(D.state.managementSearch));
    return `<section class="management" id="workspace"><div class="content-heading"><div><h1>大屏管理</h1><p>按数据域管理内容；门户菜单只引用原大屏，不复制大屏。</p></div>${D.model.role().edit ? action('open-editor', `${icon('tune')}门户编排`, '', 'btn primary') : ''}</div><div class="management-note">大屏名称、所属数据域与发布版本独立管理。菜单别名和目录顺序的调整不会修改大屏本体。</div><div class="management-tools"><div class="search">${icon('search')}<input id="managementSearch" value="${e(D.state.managementSearch)}" placeholder="搜索大屏名称" aria-label="搜索大屏名称"></div><span class="muted" style="font-size:11px">当前可见 ${rows.length} 张大屏</span></div><section class="card"><div class="table-wrap"><table class="data-table"><thead><tr><th>大屏名称</th><th>数据域</th><th>发布状态</th><th>门户引用</th><th>共享范围</th><th>操作</th></tr></thead><tbody>${rows.map(screen => `<tr><td><strong style="font-weight:500;color:#3d5e70">${e(screen.name)}</strong><div class="project-code">大屏 #${screen.id} · ${screen.published ? `已发布 v${screen.version}` : '未发布'}</div></td><td>${e(screen.domain)}</td><td>${status(screen.published ? '已发布' : '草稿')}</td><td>${D.state.config.nodes.filter(n => n.screen === screen.id).length} 处</td><td>${screen.grants.length ? '已共享' : '仅创建人／系统管理员'}</td><td>${action('screen-info', '查看引用', `data-id="${screen.id}"`, 'text-button')}</td></tr>`).join('') || '<tr><td colspan="6" style="text-align:center;padding:40px">暂无可查看的大屏</td></tr>'}</tbody></table></div></section></section>`;
  }
  function renderPrototype() {
    const s = D.state, role = D.model.role();
    const rail = `<aside class="rail" aria-label="平台导航"><div class="brand-mark" title="DTS">D</div><div class="rail-links"><div class="rail-item" title="工作台，不在本原型范围">${icon('grid')}<span>工作台</span></div><div class="rail-item" title="数据资产，不在本原型范围">${icon('folder')}<span>数据资产</span></div><button type="button" class="rail-item active" data-action="home" aria-label="数据大屏">${icon('screen')}<span>数据大屏</span></button><div class="rail-item" title="数据分析，不在本原型范围">${icon('chart')}<span>数据分析</span></div></div><div class="rail-bottom">${icon('tune')}</div></aside>`;
    const header = `<header class="global-header"><div class="global-brand"><span class="wordmark">DTS<span style="font-weight:400;font-size:12px;letter-spacing:0;margin-left:9px;color:#778d9a">数据治理平台</span></span><span class="product-line">数据应用 / 数据大屏</span></div><div class="header-actions"><span class="demo-tag">HTML 交互原型 · 演示数据</span>${action('open-guide', `${icon('doc')}<span class="button-label">Feature / Story / Task</span>`, '', 'btn ghost')}<div class="role-picker"><span class="avatar">${role.short}</span><select id="roleSelect" aria-label="切换体验角色">${Object.keys(D.data.roles).map(id => option(id, D.data.roles[id].name, s.role)).join('')}</select></div></div></header>`;
    const top = `<section class="page-top"><div class="page-heading"><div><div class="eyebrow">DATA APPLICATIONS</div><h2 class="page-title">数据大屏</h2><p class="page-subtitle">先看全局，再看部门，逐级追踪业务明细</p></div><div class="top-tools">${action('mobile-menu', icon('menu'), 'aria-label="展开门户目录"', 'btn mobile-menu')}${role.edit ? action('open-editor', `${icon('tune')}<span class="button-label">门户编排</span>`, '', 'btn') : ''}${action('open-controls', `${icon('tune')}<span class="button-label">演示设置</span>`, '', 'btn ghost')}</div></div><div class="view-tabs" role="tablist" aria-label="大屏视图"><button type="button" class="view-tab ${s.view === 'portal' ? 'active' : ''}" data-action="tab" data-view="portal" role="tab" aria-selected="${s.view === 'portal'}">门户浏览</button><button type="button" class="view-tab ${s.view === 'manage' ? 'active' : ''}" data-action="tab" data-view="manage" role="tab" aria-selected="${s.view === 'manage'}">大屏管理</button></div></section>`;
    const sidebar = `<aside class="portal-sidebar ${s.mobileOpen ? 'mobile-open' : ''}" aria-label="门户目录"><div class="sidebar-heading"><span class="sidebar-title">项目管理门户</span><span class="portal-count">已发布</span></div><p class="sidebar-sub">按管理视角组织，一条清晰的阅读路径</p><div class="search">${icon('search')}<input id="menuSearch" placeholder="搜索菜单名称" value="${e(s.search)}" aria-label="搜索菜单名称"></div><nav class="tree">${renderTree()}</nav><div class="sidebar-help"><strong>从这里开始</strong>打开首页掌握总体情况，点击部门和项目继续查看。</div><div class="sidebar-footer">${icon('lock')}仅展示当前身份可读的内容</div></aside>`;
    document.getElementById('app').innerHTML = `<div class="app-shell">${rail}<div class="app-right">${header}${top}${s.view === 'manage' ? renderManagement() : `<div class="workspace">${sidebar}<main id="workspace" class="main-content">${renderContent()}</main></div>`}</div></div><button type="button" class="prototype-corner" data-action="open-guide">${icon('info')}S4 交互原型 · Story 与任务说明</button>`;
  }
  function field(label, control, help = '') { return `<label class="form-field"><span>${label}</span>${control}${help ? `<small>${help}</small>` : ''}</label>`; }
  function leafOptions(cfg, current, emptyLabel = '不设置') {
    const items = cfg.nodes.filter(n => n.kind === 'item' && D.model.allowed(n));
    let result = option('', emptyLabel, current);
    if (current && !items.some(n => n.id === Number(current))) result += option(current, '当前入口不可用（保留引用）', current);
    return result + items.map(n => option(n.id, D.model.label(n), current)).join('');
  }
  function renderEditor() {
    const s = D.state, ed = s.editor, cfg = ed.draft, selected = cfg.nodes.find(n => n.id === ed.selected);
    let body;
    if (ed.tab === 'homes') {
      body = `<div class="notice">首页规则只决定先打开哪张屏，不会增加任何内容或数据权限。不可读的默认页会跳过。</div>${field('门户默认首页', `<select id="homeGlobal">${leafOptions(cfg, cfg.home)}</select>`, '没有匹配的角色首页时使用；再无合法候选则按目录顺序选择。')}<div class="section-label">角色／部门首页</div>${Object.keys(D.data.roles).filter(r => r !== 'visitor').map(r => `<div class="rule-card"><h3>${e(D.data.roles[r].name)}</h3>${field('默认入口', `<select data-home-role="${r}">${leafOptions(cfg, cfg.homes[r])}</select>`)}<p class="rule-description">${r === 'department' ? '范围：科研二部。部门参数始终受当前账号的数据范围限制。' : '按角色选择入口，仍需检查原大屏的查看权。'}</p></div>`).join('')}`;
    } else {
      function editorBranch(parent, depth) {
        return cfg.nodes.filter(n => n.parent === parent).sort(D.model.compare).map(n => `<div class="editor-row ${n.id === ed.selected ? 'active' : ''} ${depth ? 'child' : ''}" style="margin-left:${depth * 12}px"><button type="button" class="select-node" data-action="editor-select" data-id="${n.id}">${icon(n.kind === 'group' ? 'folder' : 'screen')}${e(n.kind === 'item' && !D.model.allowed(n) ? '不可用内容' : D.model.label(n))}</button><div class="order-buttons">${action('editor-up', '↑', `data-id="${n.id}" aria-label="上移${n.kind === 'group' ? e(n.name) : '菜单'}"`, '')}${action('editor-down', '↓', `data-id="${n.id}" aria-label="下移${n.kind === 'group' ? e(n.name) : '菜单'}"`, '')}</div></div>${n.kind === 'group' ? editorBranch(n.id, depth + 1) : ''}`).join('');
      }
      const unavailable = selected?.kind === 'item' && !D.model.allowed(selected);
      let form = '<div class="sidebar-help">从左侧选择一个目录或内容入口进行编辑。</div>';
      if (selected) {
        const excluded = selected.kind === 'group' ? D.model.descendants(selected.id, cfg) : [];
        const groups = cfg.nodes.filter(n => n.kind === 'group' && !excluded.includes(n.id));
        form = unavailable ? '<div class="notice warning">此内容当前不可读。编排权限不提供内容查看权，您可以移除失效的门户引用。</div>' : `<div class="section-label" style="margin-top:0">${selected.kind === 'group' ? '目录设置' : '内容入口设置'}</div>${field(selected.kind === 'group' ? '目录名称' : '菜单显示名称', `<input id="nodeName" maxlength="64" value="${e(selected.kind === 'group' ? selected.name : selected.alias)}" placeholder="${selected.kind === 'group' ? '请输入目录名称' : e(D.model.screen(selected)?.name)}">`, selected.kind === 'item' ? '留空使用原大屏名称；别名不会修改大屏本体。' : '')}${field(selected.kind === 'group' ? '上级目录' : '所属目录', `<select id="nodeParent">${selected.kind === 'group' ? option('', '一级目录', selected.parent) : ''}${groups.map(g => option(g.id, g.name, selected.parent)).join('')}</select>`)}${selected.kind === 'item' ? `${field('业务层级', `<select id="nodeLevel">${[['OVERVIEW', '一级 · 总览'], ['DEPARTMENT', '二级 · 部门分析'], ['DETAIL', '三级 · 业务明细']].map(pair => option(pair[0], pair[1], selected.level)).join('')}</select>`, '层级是阅读提示，与密级、权限分别管理。')}<div class="notice">引用原大屏：<strong>${e(D.model.screen(selected)?.name)}</strong><br>大屏 #${selected.screen} · 已发布。保存只更新导航配置。</div>` : field('目录默认内容', `<select id="groupHome">${leafOptions({ nodes: cfg.nodes.filter(n => n.kind === 'item' && D.model.descendants(selected.id, cfg).includes(n.parent)) }, selected.defaultItem, '仅展开目录')}</select>`, '打开目录时，可展示其有效的默认内容。')}`;
        form += `<div style="margin-top:18px">${action('editor-remove', `${icon('close')}移除此${selected.kind === 'group' ? '目录' : '入口'}`, `data-id="${selected.id}"`, 'btn danger small')}</div>`;
      }
      body = `<div class="notice">先组织目录，再引用已发布内容。同一张屏可出现在多个目录，原内容和授权保持独立。</div><div class="editor-grid"><section class="editor-tree"><div class="editor-heading"><span>门户菜单</span><span>${action('new-group', '+', 'aria-label="新增分组"', '')}${action('new-item', icon('screen'), 'aria-label="添加已发布大屏"', '')}</span></div>${editorBranch(null, 0)}</section><section>${form}</section></div>`;
    }
    const conflict = ed.conflict ? `<div class="notice danger" role="alert">目录已被其他维护者更新，本次输入仍保留，尚未覆盖最新配置。${action('editor-reload', '读取最新配置', '', '')}</div>` : '';
    return drawer('门户编排', '维护统一的阅读路径，让不同角色找到合适的入口。', `<div class="drawer-tabs" role="tablist">${['目录编排', '首页规则'].map((title, i) => `<button type="button" class="drawer-tab ${ed.tab === (i ? 'homes' : 'tree') ? 'active' : ''}" data-action="editor-tab" data-tab="${i ? 'homes' : 'tree'}" role="tab" aria-selected="${ed.tab === (i ? 'homes' : 'tree')}">${title}</button>`).join('')}</div>`, conflict + body + (ed.backup ? `<div class="compare-input"><strong>重新加载前保留的输入</strong><br>${e(ed.backup)}</div>` : ''), `<span class="muted" style="font-size:10px">${action('simulate-conflict', '演示：他人同时修改', '', 'text-button')}</span><div>${action('close-drawer', '取消')}${action('editor-save', '保存编排', 'id="saveEditor" style="margin-left:8px"', 'btn primary')}</div>`);
  }
  function drawer(title, subtitle, tabs, body, footer = '', narrow = false) {
    return `<div class="overlay" data-action="backdrop"><section class="drawer ${narrow ? 'narrow' : ''}" role="dialog" aria-modal="true" aria-label="${title}" tabindex="-1"><header class="drawer-head"><div><h2>${title}</h2><p>${subtitle}</p></div>${action('close-drawer', icon('close'), 'aria-label="关闭面板"', 'btn icon-only ghost')}</header>${tabs}<div class="drawer-body">${body}</div>${footer ? `<footer class="drawer-footer">${footer}</footer>` : ''}</section></div>`;
  }
  function renderGuide() {
    const body = `<div class="guide-intro"><strong>F1 大屏重构 / S4 · 数据门户分层浏览与领导首页</strong>保留数据域与原大屏，通过门户组织管理层级，为不同角色提供清晰的阅读路径。<div class="steps"><span>全所总览</span>${icon('arrow')}<span>部门分析</span>${icon('arrow')}<span>业务明细</span></div></div><div class="checklist">${action('tour-home', '① 体验总览', '', 'btn small')}${action('tour-department', '② 下钻部门', '', 'btn small')}${action('tour-editor', '③ 编排门户', '', 'btn small')}${action('open-controls', '异常与权限场景', '', 'btn small')}</div><div class="section-label">FEATURE（EPIC） → STORY → TASK → 可体验的行为</div>${D.data.taskDescriptions.map(t => `<article class="task-card"><span class="task-code">${t[0]}</span><div class="task-text"><h3>${e(t[1])}</h3><p>${e(t[2])}</p><p>${e(t[3])}</p>${action('task-document', '阅读完整任务', `data-code="${t[0]}"`, 'text-button')}</div>${action('task-tour', '体验', `data-tour="${t[4]}"`, 'btn small')}</article>`).join('')}<div class="notice warning" style="margin-top:20px">这里的角色、数据、保存冲突和权限拒绝都在浏览器中模拟，不是后端安全证明。T03–T10 的产品实现、真实数据库、规模测试、正式包和业务验收仍按原任务计划执行。</div>${action('feature-document', '阅读 F1 大屏重构 EPIC 全文', '', 'text-button') + action('story-document', '阅读 S4 Story 全文', '', 'text-button')}`;
    return drawer('EPIC、Story与任务说明', 'F1大屏重构下的S4门户Story，含十个Task', '', body, '', true);
  }
  function renderControls() {
    const scenes = { normal: '正常浏览', unconfigured: '尚未编排门户', empty: '无可读内容', error: '读取失败', loading: '正在加载' };
    const body = `<div class="notice">本页为独立HTML原型。所有数字、部门、项目和身份均为示例，没有连接真实服务。</div>${field('体验场景', `<select id="sceneSelect">${Object.keys(scenes).map(key => option(key, scenes[key], D.state.scene)).join('')}</select>`)}<div class="section-label">权限与异常</div><div class="control-grid">${action('revoke-current', `${icon('lock')}撤销当前大屏共享`)}${action('restore-access', `${icon('refresh')}恢复演示授权`)}${action('forbidden-link', `${icon('lock')}打开无权部门链接`)}${action('forge-context', `${icon('tune')}尝试传入越权参数`)}${action('tour-conflict', `${icon('people')}演示并发保存冲突`)}${action('reset-demo', `${icon('refresh')}重置全部演示配置`, '', 'btn danger')}</div><div class="section-label">建议体验顺序</div><div class="guide-intro">1. 所级领导：总览 → 科研一部 → 任一项目 → 返回。<br>2. 科研二部负责人：默认部门首页，目录不显示科研一部。<br>3. 业务管理员：能编排，但看不到未共享的内部研判屏。<br>4. 大屏创建人／系统管理员：可查看未共享示例。<br>5. 打开编排修改别名和首页，再重载页面验证本地保存。</div><div class="notice warning">部门数据范围仅作交互模拟。正式产品仍依赖Sprint107的部门隔离与编码统一，不能用本原型作为权限验收。</div>`;
    return drawer('演示设置', '用于评审正常、权限与异常流程，不属于生产页面。', '', body, '', true);
  }
  function renderDialog() {
    const dialog = D.state.dialog;
    if (!dialog) return '';
    const cfg = D.state.editor?.draft || D.state.config;
    let body;
    if (dialog.type === 'group') body = field('目录名称', '<input id="newGroupName" maxlength="64" placeholder="例如：经营分析" autofocus>') + field('上级目录', `<select id="newGroupParent">${option('', '一级目录', dialog.parent)}${cfg.nodes.filter(n => n.kind === 'group').map(n => option(n.id, n.name, dialog.parent)).join('')}</select>`);
    else if (dialog.type === 'item') body = field('目标目录', `<select id="newItemParent">${cfg.nodes.filter(n => n.kind === 'group').map(n => option(n.id, n.name, dialog.parent)).join('')}</select>`) + field('已发布大屏', `<select id="newItemScreen">${D.data.screens.filter(screen => screen.published && D.model.canReadScreen(screen)).map(screen => option(screen.id, screen.name, dialog.screen)).join('')}</select>`) + field('菜单名称（可选）', '<input id="newItemAlias" maxlength="64" placeholder="留空使用原大屏名称">');
    else if (dialog.type === 'document') body = `<div class="document-copy"><pre>${e(dialog.message)}</pre></div>`;
    else body = `<p class="muted" style="font-size:12px">${e(dialog.message)}</p>`;
    return `<div class="overlay dialog-backdrop"><section class="dialog ${dialog.type === 'document' ? 'document-dialog' : ''}" role="dialog" aria-modal="true" aria-label="${dialog.title}"><h2>${dialog.title}</h2>${body}<div class="dialog-actions">${action('close-dialog', '取消')}${action(['info', 'document'].includes(dialog.type) ? 'close-dialog' : 'dialog-save', ['info', 'document'].includes(dialog.type) ? '知道了' : '确认添加', '', 'btn primary')}</div></section></div>`;
  }
  function renderOverlays() {
    let html = D.state.drawer === 'editor' ? renderEditor() : D.state.drawer === 'guide' ? renderGuide() : D.state.drawer === 'controls' ? renderControls() : '';
    document.getElementById('overlay-root').innerHTML = html + renderDialog();
  }
  D.ui = { renderPrototype, renderOverlays, empty, option, status };
}());
