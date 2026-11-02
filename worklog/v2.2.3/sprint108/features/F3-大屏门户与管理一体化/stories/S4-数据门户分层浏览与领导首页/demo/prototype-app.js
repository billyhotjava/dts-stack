(function () {
  'use strict';
  const D = window.PortalDemo, CONFIG_KEY = 'dts.sprint108.f4.prototype.config.v1', ROLE_KEY = 'dts.sprint108.f4.prototype.role.v1';
  const clone = D.clone;
  let stored = null, initialRole = 'leader', toastTimer, reloadTimer;
  try { stored = JSON.parse(localStorage.getItem(CONFIG_KEY)); initialRole = localStorage.getItem(ROLE_KEY) || 'leader'; } catch (_) { /* file:// or private mode may prohibit storage. */ }
  if (!stored || !Array.isArray(stored.nodes) || !stored.homes || typeof stored.revision !== 'number') stored = clone(D.data.initialConfig);
  if (!D.data.roles[initialRole]) initialRole = 'leader';
  D.state = { config: stored, role: initialRole, view: 'portal', scene: 'normal', active: null, ctx: { year: 2026, dept: 'ALL', project: null }, stack: [], revoked: [], collapsed: [], search: '', managementSearch: '', mobileOpen: false, drawer: null, dialog: null, editor: null, explicitError: '', full: false };
  const s = D.state;
  const M = D.model = {
    role: () => D.data.roles[s.role],
    compare: (a, b) => a.order - b.order || a.id - b.id,
    node: (id, cfg = s.config) => cfg.nodes.find(n => n.id === Number(id)),
    screen: n => n ? D.data.screens.find(screen => screen.id === n.screen) : undefined,
    project: id => D.data.projects.find(p => p.id === id),
    label: n => !n ? '' : n.kind === 'group' ? n.name : n.alias || M.screen(n)?.name || '不可用内容',
    canReadScreen: screen => Boolean(screen && (s.role === 'admin' || screen.owner === s.role || screen.grants.includes(s.role)) && !s.revoked.includes(s.role + ':' + screen.id)),
    allowed: n => Boolean(n && n.kind === 'item' && M.screen(n)?.published && M.canReadScreen(M.screen(n)) && !(M.role().scope === 'B' && n.dept && n.dept !== 'ALL' && n.dept !== 'B')),
    descendants: (id, cfg = s.config) => {
      const result = [Number(id)]; let changed = true;
      while (changed) { changed = false; cfg.nodes.forEach(n => { if (n.kind === 'group' && result.includes(n.parent) && !result.includes(n.id)) { result.push(n.id); changed = true; } }); }
      return result;
    },
    visibleItems: () => {
      const result = [], seen = new Set();
      function visit(parent) { s.config.nodes.filter(n => n.parent === parent).sort(M.compare).forEach(n => { if (seen.has(n.id)) return; seen.add(n.id); if (n.kind === 'group') visit(n.id); else if (M.allowed(n)) result.push(n); }); }
      visit(null); return result;
    },
    home: () => [s.config.homes[s.role], s.config.home].concat(M.visibleItems().map(n => n.id)).find(id => M.allowed(M.node(id))) || null,
    projects: (dept = s.ctx.dept, year = s.ctx.year) => D.data.projects.filter(p => p.year === Number(year) && (M.role().scope === 'ALL' || p.dept === M.role().scope) && (dept === 'ALL' || p.dept === dept)),
    metrics: rows => {
      const total = rows.reduce((a, p) => ({ progress: a.progress + p.progress, budget: a.budget + p.budget, spent: a.spent + p.spent }), { progress: 0, budget: 0, spent: 0 });
      return { progress: rows.length ? total.progress / rows.length : 0, budget: total.budget, spent: total.spent, rate: total.budget ? total.spent / total.budget * 100 : 0, finished: rows.filter(p => p.status === '完成').length, attention: rows.filter(p => ['关注', '延期'].includes(p.status)).length, delayed: rows.filter(p => p.status === '延期').length };
    },
    breadLabel: snap => snap.ctx.project ? M.project(snap.ctx.project)?.name || '项目明细' : M.label(M.node(snap.id)) || '门户首页'
  };
  function persist() {
    try { localStorage.setItem(CONFIG_KEY, JSON.stringify(s.config)); return true; } catch (_) { return false; }
  }
  function toast(message, error = false) {
    clearTimeout(toastTimer); document.getElementById('toast-root').innerHTML = `<div class="toast ${error ? 'error' : ''}" role="status">${D.esc(message)}</div>`;
    toastTimer = setTimeout(() => { document.getElementById('toast-root').innerHTML = ''; }, 4200);
  }
  function render(main = true) {
    const active = document.activeElement, id = active?.id, start = active?.selectionStart, end = active?.selectionEnd;
    if (main) D.ui.renderPrototype();
    D.ui.renderOverlays();
    document.body.classList.toggle('full-mode', s.full);
    document.body.style.overflow = s.drawer || s.dialog ? 'hidden' : '';
    if (id && (id === 'menuSearch' || id === 'managementSearch')) {
      const input = document.getElementById(id); if (input) { input.focus(); if (typeof start === 'number') input.setSelectionRange(start, end); }
    }
  }
  function writeHistory(replace = false) {
    const params = new URLSearchParams({ year: String(s.ctx.year), dept: s.ctx.dept });
    if (s.ctx.project) params.set('project', s.ctx.project);
    const hash = s.view === 'manage' ? '#/manage' : `#/portal/${s.active || ''}?${params}`;
    const state = { f4Demo: true, active: s.active, view: s.view, ctx: clone(s.ctx), stack: clone(s.stack) };
    try { history[replace ? 'replaceState' : 'pushState'](state, '', hash); } catch (_) { /* A restricted file viewer may disable History APIs. */ }
  }
  function validateContext(node, params) {
    const allowedKeys = ['year', 'dept', 'project'];
    if (Object.keys(params).some(key => !allowedKeys.includes(key))) throw Error('参数未被目标声明，已拒绝进入。');
    const year = Number(params.year || s.ctx.year), dept = params.dept || node.dept || 'ALL', project = params.project || null;
    if (![2025, 2026].includes(year) || !['ALL', 'A', 'B'].includes(dept)) throw Error('年度或部门参数不合法，已拒绝进入。');
    if (M.role().scope === 'B' && dept !== 'B' && dept !== 'ALL') throw Error('当前账号无权查看科研一部的数据。');
    const resolvedDept = M.role().scope === 'B' ? 'B' : node.dept !== 'ALL' ? node.dept : dept;
    if (project) {
      const p = M.project(project);
      if (!p || p.year !== year || resolvedDept !== 'ALL' && p.dept !== resolvedDept || M.role().scope === 'B' && p.dept !== 'B') throw Error('项目不在当前年度或获准部门范围内，已拒绝进入。');
    }
    return { year, dept: resolvedDept, project };
  }
  function navigatePrototype(id, params = {}, options = {}) {
    const node = M.node(id);
    try {
      if (!M.allowed(node)) throw Error('该入口不存在、未发布或当前身份无权查看。');
      const next = validateContext(node, params);
      if (options.pushParent && s.active && !s.explicitError) s.stack.push({ id: s.active, ctx: clone(s.ctx) });
      if (options.resetStack) s.stack = [];
      s.active = node.id; s.ctx = next; s.view = 'portal'; s.explicitError = ''; s.scene = 'normal'; s.mobileOpen = false;
      if (!options.noHistory) writeHistory(Boolean(options.replace));
      render(); if (!options.noScroll) window.scrollTo(0, 0); return true;
    } catch (error) {
      s.explicitError = error.message; s.view = 'portal'; s.mobileOpen = false; render(); toast(error.message, true); return false;
    }
  }
  function goHome(replace = false) {
    s.stack = []; s.explicitError = ''; s.scene = 'normal'; s.view = 'portal'; s.search = '';
    const id = M.home();
    if (id) navigatePrototype(id, { year: s.ctx.year, dept: M.role().scope === 'B' ? 'B' : M.node(id).dept || 'ALL' }, { resetStack: true, replace });
    else { s.active = null; s.ctx.project = null; s.ctx.dept = M.role().scope === 'B' ? 'B' : 'ALL'; writeHistory(replace); render(); }
  }
  function changeRole(role) {
    if (!D.data.roles[role]) return;
    s.role = role; s.drawer = null; s.dialog = null; s.editor = null; s.collapsed = []; s.full = false;
    try { localStorage.setItem(ROLE_KEY, role); } catch (_) { /* local role is a demo preference, not an authenticated identity. */ }
    goHome(true); toast(`已切换为${M.role().name}，默认入口与可见内容已更新。`);
  }
  function openDrawer(type) {
    if (type === 'editor') {
      if (!M.role().edit) { toast('当前体验身份没有门户编排权限。', true); return; }
      s.editor = { draft: clone(s.config), baseRevision: s.config.revision, selected: 101, tab: 'tree', conflict: false, backup: '' };
    }
    s.drawer = type; s.dialog = null; render(false);
    setTimeout(() => document.querySelector('.drawer')?.focus(), 0);
  }
  function closeDrawer() { s.drawer = null; s.dialog = null; render(false); document.getElementById('roleSelect')?.focus(); }
  function validateConfig(cfg) {
    const ids = new Set();
    if (cfg.nodes.filter(n => n.kind === 'group').length > 200 || cfg.nodes.filter(n => n.kind === 'item').length > 1000) throw Error('目录或内容数量达到上限。');
    cfg.nodes.forEach(n => {
      if (ids.has(n.id)) throw Error('存在重复的菜单位置。'); ids.add(n.id);
      if (n.parent != null && !cfg.nodes.some(p => p.id === n.parent && p.kind === 'group')) throw Error('请选择有效的上级目录。');
      if (n.kind === 'item') {
        if (!M.screen(n)?.published) throw Error('只能引用已发布的大屏。');
        if (!['OVERVIEW', 'DEPARTMENT', 'DETAIL'].includes(n.level)) throw Error('请选择有效的业务层级。');
      } else if (!n.name?.trim()) throw Error('目录名称不能为空。');
      const visited = new Set([n.id]); let parent = n.parent, depth = n.kind === 'group' ? 1 : 0;
      while (parent != null) { if (visited.has(parent)) throw Error('目录不能移动到自身或后代下面。'); visited.add(parent); depth++; parent = cfg.nodes.find(p => p.id === parent)?.parent; }
      if (depth > 6) throw Error('目录层级不能超过6层。');
      const same = cfg.nodes.filter(p => p.kind === n.kind && p.parent === n.parent && (n.kind === 'group' ? p.name.trim().toLowerCase() === n.name.trim().toLowerCase() : p.screen === n.screen && (p.dept || 'ALL') === (n.dept || 'ALL')));
      if (same.length > 1) throw Error(n.kind === 'group' ? '同级目录名称不能重复。' : '该目录已经引用了这张大屏及相同部门条件。');
      if (n.defaultItem && !cfg.nodes.some(p => p.id === n.defaultItem && p.kind === 'item' && M.descendants(n.id, cfg).includes(p.parent))) throw Error('目录默认内容必须位于其后代中。');
    });
    [cfg.home].concat(Object.values(cfg.homes)).filter(Boolean).forEach(id => { if (!cfg.nodes.some(n => n.id === Number(id) && n.kind === 'item')) throw Error('首页引用已被移除，请先调整首页规则。'); });
  }
  function savePrototypePortal() {
    if (!s.editor || !M.role().edit) { toast('当前身份无权保存门户。', true); return; }
    try { validateConfig(s.editor.draft); } catch (error) { toast(error.message, true); return; }
    let latest = s.config;
    try { const item = JSON.parse(localStorage.getItem(CONFIG_KEY)); if (item?.revision > latest.revision) latest = item; } catch (_) { /* Continue in memory. */ }
    if (latest.revision !== s.editor.baseRevision) { s.config = latest; s.editor.conflict = true; render(); toast('保存冲突：未覆盖其他人的配置，当前输入已保留。', true); return; }
    s.config = clone(s.editor.draft); s.config.revision = latest.revision + 1;
    const saved = persist(); s.drawer = null; s.editor = null; s.scene = 'normal'; s.dialog = null;
    if (s.active && !M.allowed(M.node(s.active))) s.explicitError = '当前入口已被调整，请返回门户选择可查看的内容。';
    render(); toast(saved ? '门户编排已保存。菜单别名与原大屏保持独立。' : '本次修改已生效；浏览器不允许本地存储，关闭页面后不会保留。');
  }
  function reorder(id, direction) {
    const n = M.node(id, s.editor.draft); if (!n) return;
    const siblings = s.editor.draft.nodes.filter(p => p.parent === n.parent && p.kind === n.kind).sort(M.compare), index = siblings.indexOf(n), target = index + direction;
    if (target < 0 || target >= siblings.length) { toast('已到达当前分组边界。'); return; }
    [siblings[index], siblings[target]] = [siblings[target], siblings[index]]; siblings.forEach((p, i) => { p.order = (i + 1) * 10; }); render(false);
  }
  function removeNode(id) {
    const cfg = s.editor.draft, n = M.node(id, cfg); if (!n) return;
    if (cfg.nodes.some(p => p.parent === n.id)) { toast('请先移除或移走该目录下的内容。', true); return; }
    if (cfg.home === id || Object.values(cfg.homes).includes(id) || cfg.nodes.some(p => p.defaultItem === id)) { toast('此入口仍被首页规则引用，请先调整默认页。', true); return; }
    cfg.nodes = cfg.nodes.filter(p => p.id !== id); s.editor.selected = cfg.nodes[0]?.id || null; render(false); toast('已移除门户引用，原大屏没有被删除。保存后生效。');
  }
  function simulateConflict() {
    if (!s.editor) return;
    s.config = clone(s.config); s.config.revision++;
    const n = M.node(101); if (n) n.alias = '项目运行总览 · 他人已更新';
    persist(); toast('已模拟另一位维护者保存。请再点击“保存编排”体验冲突。');
  }
  function resetDemo() {
    clearTimeout(reloadTimer); s.config = clone(D.data.initialConfig); s.revoked = []; s.role = 'leader'; s.drawer = null; s.dialog = null; s.editor = null; s.collapsed = []; s.full = false; persist();
    try { localStorage.setItem(ROLE_KEY, 'leader'); } catch (_) { /* Continue without storage. */ }
    goHome(true); toast('演示目录、首页与授权已恢复初始状态。');
  }
  function showDialog(type) {
    if (!s.editor || !M.role().edit) return;
    const selected = M.node(s.editor.selected, s.editor.draft), groups = s.editor.draft.nodes.filter(n => n.kind === 'group');
    if (type === 'item' && !groups.length) { toast('请先新建一个目录。'); return; }
    s.dialog = { type, title: type === 'group' ? '新增目录分组' : '添加已发布大屏', parent: selected?.kind === 'group' ? selected.id : selected?.parent || groups[0]?.id || null }; render(false);
    setTimeout(() => document.querySelector('.dialog input,.dialog select')?.focus(), 0);
  }
  function saveDialog() {
    if (!s.editor || !s.dialog || !M.role().edit) return;
    const cfg = s.editor.draft, nextId = Math.max(...cfg.nodes.map(n => n.id), 600) + 1;
    let n;
    if (s.dialog.type === 'group') n = { id: nextId, kind: 'group', name: document.getElementById('newGroupName').value.trim(), parent: Number(document.getElementById('newGroupParent').value) || null, order: 1000 };
    else {
      const screen = D.data.screens.find(p => p.id === Number(document.getElementById('newItemScreen').value));
      if (!screen?.published || !M.canReadScreen(screen)) { toast('只能添加当前身份可读的已发布大屏。', true); return; }
      n = { id: nextId, kind: 'item', parent: Number(document.getElementById('newItemParent').value), screen: screen.id, alias: document.getElementById('newItemAlias').value.trim(), level: screen.kind === 'department' ? 'DEPARTMENT' : screen.kind === 'detail' ? 'DETAIL' : 'OVERVIEW', dept: 'ALL', order: 1000 };
    }
    const candidate = clone(cfg); candidate.nodes.push(n);
    try { validateConfig(candidate); } catch (error) { toast(error.message, true); return; }
    s.editor.draft = candidate; s.editor.selected = nextId; s.dialog = null; render(false);
  }
  function tour(kind) {
    closeDrawer();
    if (kind === 'editor') { changeRole('admin'); openDrawer('editor'); }
    else if (kind === 'department') { changeRole('leader'); navigatePrototype(201, { year: 2026, dept: 'A' }, { pushParent: true }); }
    else if (kind === 'controls' || kind === 'revoke') openDrawer('controls');
    else if (kind === 'home') { changeRole('leader'); goHome(true); }
    else openDrawer('guide');
  }
  async function fullscreen() {
    s.full = !s.full; render();
    try { if (s.full && document.documentElement.requestFullscreen && !document.fullscreenElement) await document.documentElement.requestFullscreen(); else if (!s.full && document.fullscreenElement) await document.exitFullscreen(); }
    catch (_) { toast('已切换为页面内全屏视图；浏览器全屏不可用。'); }
  }
  const actions = {
    'home': () => goHome(),
    'select-node': el => { const n = M.node(el.dataset.id); navigatePrototype(n.id, { year: s.ctx.year, dept: n.dept === 'ALL' ? s.ctx.dept : n.dept }, { resetStack: true }); },
    'department': el => navigatePrototype(el.dataset.dept === 'A' ? 201 : 202, { year: s.ctx.year, dept: el.dataset.dept }, { pushParent: true }),
    'project': el => { const p = M.project(el.dataset.id); if (p) navigatePrototype(301, { year: p.year, dept: p.dept, project: p.id }, { pushParent: true }); },
    'details': () => navigatePrototype(301, { year: s.ctx.year, dept: s.ctx.dept }, { pushParent: true }),
    'back': () => { const previous = s.stack.pop(); if (previous) navigatePrototype(previous.id, previous.ctx); else goHome(); },
    'breadcrumb': el => { const index = Number(el.dataset.index), previous = s.stack[index]; if (previous) { s.stack = s.stack.slice(0, index); navigatePrototype(previous.id, previous.ctx); } },
    'tab': el => { s.view = el.dataset.view; s.mobileOpen = false; if (s.view === 'portal' && !s.active) goHome(); else { writeHistory(); render(); } },
    'toggle-group': el => { const id = Number(el.dataset.id), group = M.node(id); s.collapsed = s.collapsed.includes(id) ? s.collapsed.filter(x => x !== id) : s.collapsed.concat(id); if (group?.defaultItem && M.allowed(M.node(group.defaultItem))) navigatePrototype(group.defaultItem, { year: s.ctx.year, dept: s.ctx.dept }, { resetStack: true }); else render(); },
    'mobile-menu': () => { s.mobileOpen = !s.mobileOpen; render(); },
    'reset-filters': () => { s.ctx = { year: 2026, dept: M.role().scope === 'B' ? 'B' : M.node(s.active)?.dept || 'ALL', project: null }; writeHistory(); render(); },
    'fullscreen': fullscreen,
    'open-guide': () => openDrawer('guide'), 'open-controls': () => openDrawer('controls'), 'open-editor': () => openDrawer('editor'),
    'close-drawer': closeDrawer, 'close-dialog': () => { s.dialog = null; render(false); },
    'backdrop': el => { if (el === document.activeElement) closeDrawer(); },
    'editor-tab': el => { s.editor.tab = el.dataset.tab; render(false); },
    'editor-select': el => { s.editor.selected = Number(el.dataset.id); render(false); },
    'editor-up': el => reorder(Number(el.dataset.id), -1), 'editor-down': el => reorder(Number(el.dataset.id), 1),
    'editor-remove': el => removeNode(Number(el.dataset.id)), 'editor-save': savePrototypePortal,
    'simulate-conflict': simulateConflict,
    'editor-reload': () => { const old = s.editor.draft.nodes.find(n => n.id === s.editor.selected); s.editor.backup = old ? `${old.kind === 'group' ? '目录名称' : '菜单名称'}：${old.kind === 'group' ? old.name : old.alias}` : '没有选中内容'; s.editor.draft = clone(s.config); s.editor.baseRevision = s.config.revision; s.editor.conflict = false; render(false); },
    'new-group': () => showDialog('group'), 'new-item': () => showDialog('item'), 'dialog-save': saveDialog,
    'revoke-current': () => { const n = M.node(s.active), screen = M.screen(n); if (!screen || s.role === 'admin' || screen.owner === s.role) { toast('创建人／系统管理员仍可读取自己的未共享屏，请先切换所级领导体验。'); return; } s.revoked.push(s.role + ':' + screen.id); s.drawer = null; s.explicitError = '该大屏的共享权限已撤销，当前画面和对应菜单已清理。'; render(); toast('演示：共享已撤销，同一大屏在所有目录下的入口同步移除。'); },
    'restore-access': () => { s.revoked = []; s.drawer = null; goHome(); toast('演示授权已恢复。'); },
    'forbidden-link': () => { changeRole('department'); navigatePrototype(201, { year: s.ctx.year, dept: 'A' }); },
    'forge-context': () => { changeRole('department'); navigatePrototype(301, { year: 2026, dept: 'A', project: 'P001', databaseId: 'forbidden' }); },
    'reset-demo': resetDemo,
    'retry': () => { s.scene = 'loading'; render(); clearTimeout(reloadTimer); reloadTimer = setTimeout(() => { s.scene = 'normal'; goHome(true); }, 400); },
    'tour-home': () => tour('home'), 'tour-department': () => tour('department'), 'tour-editor': () => tour('editor'), 'task-tour': el => tour(el.dataset.tour),
    'tour-conflict': () => { changeRole('admin'); openDrawer('editor'); simulateConflict(); },
    'task-document': el => { const task = D.data.taskDescriptions.find(t => t[0] === el.dataset.code); if (!task) return; s.dialog = { type: 'document', title: `${task[0]} · ${task[1]}`, message: D.documents?.[task[0]] || '任务原文未随原型加载，请在仓库中查看。' }; render(false); },
    'feature-document': () => { s.dialog = { type: 'document', title: 'F1 · 大屏重构 Feature（EPIC）详细说明', message: D.documents?.feature || '请在仓库中查看 Feature。' }; render(false); },
    'story-document': () => { s.dialog = { type: 'document', title: 'S4 · 数据门户分层浏览与领导首页 Story', message: D.documents?.story || '请在仓库中查看 S4 Story。' }; render(false); },
    'screen-info': el => { const screen = D.data.screens.find(p => p.id === Number(el.dataset.id)); if (!M.canReadScreen(screen)) return; const refs = s.config.nodes.filter(n => n.screen === screen.id).map(M.label); s.dialog = { type: 'info', title: screen.name, message: refs.length ? `当前门户引用：${refs.join('、')}。修改菜单别名不会修改这张大屏的名称、数据域或发布版本。` : '这张大屏尚未加入门户。未发布内容不会出现在门户浏览中。' }; render(false); }
  };
  document.addEventListener('click', event => {
    const el = event.target.closest('[data-action]'); if (!el || el.disabled) return;
    if (el.dataset.action === 'backdrop') { if (event.target === el) closeDrawer(); return; }
    const handler = actions[el.dataset.action]; if (handler) handler(el);
  });
  document.addEventListener('input', event => {
    const el = event.target;
    if (el.id === 'menuSearch') { s.search = el.value; render(); }
    else if (el.id === 'managementSearch') { s.managementSearch = el.value; render(); }
    else if (el.id === 'nodeName' && s.editor) { const n = M.node(s.editor.selected, s.editor.draft); if (n) n[n.kind === 'group' ? 'name' : 'alias'] = el.value; }
  });
  document.addEventListener('change', event => {
    const el = event.target;
    if (el.id === 'roleSelect') changeRole(el.value);
    else if (el.id === 'yearFilter' || el.id === 'deptFilter') { const next = clone(s.ctx); next.year = Number(document.getElementById('yearFilter').value); next.dept = document.getElementById('deptFilter').value; next.project = null; navigatePrototype(s.active, next); }
    else if (el.id === 'sceneSelect') { s.scene = el.value; s.explicitError = ''; s.drawer = null; render(); }
    else if (s.editor) {
      const cfg = s.editor.draft, n = M.node(s.editor.selected, cfg);
      if (el.id === 'nodeName') { if (n) n[n.kind === 'group' ? 'name' : 'alias'] = el.value.trim(); return; } // Keep the pending button click intact on input blur.
      else if (el.id === 'nodeParent' && n) n.parent = Number(el.value) || null;
      else if (el.id === 'nodeLevel' && n) n.level = el.value;
      else if (el.id === 'groupHome' && n) n.defaultItem = Number(el.value) || null;
      else if (el.id === 'homeGlobal') cfg.home = Number(el.value) || null;
      else if (el.dataset.homeRole) cfg.homes[el.dataset.homeRole] = Number(el.value) || null;
      else return; // Nested dialog fields are read on submit; do not rebuild and clear them.
      render(false);
    }
  });
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape') { if (s.dialog) { s.dialog = null; render(false); } else if (s.drawer) closeDrawer(); else if (s.full) { s.full = false; render(); } else if (s.mobileOpen) { s.mobileOpen = false; render(); } }
    if (event.key === '/' && !['INPUT', 'TEXTAREA', 'SELECT'].includes(document.activeElement?.tagName)) { event.preventDefault(); document.getElementById('menuSearch')?.focus(); }
    if (event.key === 'Tab' && (s.drawer || s.dialog)) {
      const dialog = s.dialog ? document.querySelector('.dialog') : document.querySelector('.drawer');
      const focusable = Array.from(dialog.querySelectorAll('button:not([disabled]),input:not([disabled]),select:not([disabled]),a[href]')).filter(el => el.offsetParent !== null), first = focusable[0], last = focusable[focusable.length - 1];
      if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus(); } else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus(); }
    }
  });
  document.addEventListener('fullscreenchange', () => { if (!document.fullscreenElement && s.full) { s.full = false; render(); } });
  window.addEventListener('popstate', event => {
    const h = event.state;
    if (h?.f4Demo) { s.stack = clone(h.stack); s.view = h.view; s.active = h.active; s.ctx = clone(h.ctx); s.explicitError = M.allowed(M.node(s.active)) || s.view === 'manage' ? '' : '历史入口当前不可用，请返回门户。'; render(); }
    else readRoute();
  });
  window.addEventListener('hashchange', () => { if (!history.state?.f4Demo) readRoute(); });
  window.addEventListener('storage', event => {
    if (event.key !== CONFIG_KEY || !event.newValue) return;
    try { const cfg = JSON.parse(event.newValue); validateConfig(cfg); s.config = cfg; if (!M.allowed(M.node(s.active))) s.explicitError = '当前入口已失效，请返回门户。'; render(); } catch (_) { /* Invalid external demo settings are ignored. */ }
  });
  function readRoute() {
    if (location.hash.startsWith('#/manage')) { s.view = 'manage'; render(); return; }
    const match = location.hash.match(/^#\/portal\/(\d+)(?:\?(.*))?$/);
    if (!match) { goHome(true); return; }
    const params = {}; new URLSearchParams(match[2] || '').forEach((value, key) => { params[key] = value; });
    const historyState = history.state;
    if (historyState?.f4Demo && historyState.active === Number(match[1])) s.stack = clone(historyState.stack || []);
    navigatePrototype(Number(match[1]), params, { replace: true });
  }
  D.controller = { navigatePrototype, savePrototypePortal, resetDemo };
  try { validateConfig(s.config); } catch (_) { s.config = clone(D.data.initialConfig); persist(); }
  readRoute();
}());
