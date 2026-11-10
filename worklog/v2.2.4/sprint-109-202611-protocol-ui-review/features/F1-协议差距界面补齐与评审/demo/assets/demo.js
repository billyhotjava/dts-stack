(function () {
  'use strict';
  var data = window.DTS_DEMO;
  var lastFocus;
  var activeRecord;
  var activeForm;
  var toastTimer;
  var notes = [];
  function escape(value) {
    return String(value == null ? '' : value).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function toast(text, warning) {
    var old = document.querySelector('.toast');
    if (old) old.remove();
    clearTimeout(toastTimer);
    var element = document.createElement('div');
    element.className = 'toast' + (warning ? ' warn' : '');
    element.setAttribute('role', 'status');
    element.textContent = text;
    document.body.appendChild(element);
    toastTimer = setTimeout(function () { element.remove(); }, 4500);
  }
  function closeDrawer() {
    var shade = document.querySelector('.drawer-shade');
    if (!shade) return;
    shade.remove();
    document.body.style.overflow = '';
    if (lastFocus && document.contains(lastFocus)) lastFocus.focus();
  }
  function drawer(title, body, footer, wide) {
    closeDrawer();
    lastFocus = document.activeElement;
    var shade = document.createElement('div');
    shade.className = 'drawer-shade';
    shade.innerHTML = '<section class="drawer' + (wide ? ' wide' : '') + '" role="dialog" aria-modal="true" aria-labelledby="drawer-title" tabindex="-1">' +
      '<div class="drawer-header"><h2 id="drawer-title">' + escape(title) + '</h2><button class="icon-button" data-close-drawer aria-label="关闭抽屉">×</button></div>' +
      '<div class="drawer-content">' + body + '</div><div class="drawer-footer">' + (footer || '<button data-close-drawer>关闭</button>') + '</div></section>';
    document.body.appendChild(shade);
    document.body.style.overflow = 'hidden';
    shade.querySelector('.drawer').focus();
    shade.addEventListener('click', function (event) { if (event.target === shade) closeDrawer(); });
  }
  var interactionLocked = false;
  function readOnlyAction(button) {
    return button.dataset.open === 'destruction-proof' || /版本|对比|详情|明细|查看|运行记录|响应预览|测试反馈/.test(button.textContent);
  }
  function fieldHtml(field, index, record) {
    var label = field[0];
    var type = field[1];
    var value = field[2];
    var required = field[3] ? ' required' : '';
    var id = 'drawer-field-' + index;
    var control;
    if (record && index === 0 && type === 'text') value = record;
    if (type === 'file') {
      control = '<input id="' + id + '" name="' + escape(label) + '" type="file" accept="' + escape(field[4]) + '"' + required + '>';
    } else if (type === 'select') {
      control = '<select id="' + id + '" name="' + escape(label) + '">' + value.map(function (x) { return '<option>' + escape(x) + '</option>'; }).join('') + '</select>';
    } else if (type === 'textarea') {
      control = '<textarea id="' + id + '" name="' + escape(label) + '"' + required + '>' + escape(value) + '</textarea>';
    } else {
      control = '<input id="' + id + '" name="' + escape(label) + '" type="' + type + '" value="' + escape(value) + '"' + required + (type === 'number' ? ' step="any"' : '') + '>';
    }
    return '<div class="field' + (type === 'textarea' ? ' wide' : '') + '"><label for="' + id + '" class="' + (required ? 'required' : '') + '">' + escape(label) + '</label>' + control + '</div>';
  }
  function openForm(key, record, buttonText, operation) {
    var config = data.forms[key];
    if (!config) throw new Error('Missing form definition: ' + key);
    activeRecord = record || null;
    activeForm = key;
    var body = '<div class="notice"><span>ⓘ</span><div>' + escape(config.description) + '</div></div>';
    var versionView = buttonText && /版本|对比/.test(buttonText) && key !== 'metadata-approval';
    if (versionView) {
      body += '<h3>' + escape(record || config.title) + ' · 版本差异示例</h3><div class="details-grid"><div class="detail-box"><small>当前生效版本</small>v2</div><div class="detail-box"><small>本次待审版本</small>v3</div></div><br><div class="table-wrap"><table><thead><tr><th>内容</th><th>原版本</th><th>待审版本</th></tr></thead><tbody><tr><td>示例说明</td><td>原有业务定义</td><td>补充字段或定义</td></tr><tr><td>生效状态</td><td>继续生效</td><td>待审批后生效</td></tr></tbody></table></div>';
      drawer('版本与变更对比', body);
      return;
    }
    var readOnly = key === 'destruction-proof' || buttonText && /详情|明细|查看|运行记录|响应预览|测试反馈/.test(buttonText);
    if (readOnly) {
      body += '<dl class="kv">' + config.fields.map(function (field, index) {
        var value = Array.isArray(field[2]) ? field[2][0] : field[2];
        if (record && index === 0) value = record;
        return '<dt>' + escape(field[0]) + '</dt><dd>' + escape(value || '待确认') + '</dd>';
      }).join('') + '</dl><p class="small muted">以上为静态示例记录，不代表真实运行、联调或验收已完成。</p>';
      drawer(config.title, body);
      return;
    }
    body += '<form id="drawer-form"><div class="form-grid">' + config.fields.map(function (field, index) {
      if (key === 'destruction' && field[0] === '操作方式') field = [field[0], 'select', [operation], true];
      return fieldHtml(field, index, record);
    }).join('') + '</div>';
    if (key === 'file-review') body += '<p class="small muted">支持DOC、DOCX、PDF；本稿仅展示所选文件名，不读取或上传内容。删除申请无需选择文件，审批前生效版本保持不变。</p>';
    if (key === 'destruction') body += '<label class="check-row"><input type="checkbox" name="影响范围确认" required> 我已核对示例对象及影响范围</label>';
    if (key === 'fill-import') body += '<section id="fill-import-preview" hidden></section>';
    body += '<div class="field-error" id="drawer-error" role="alert"></div></form>';
    drawer(config.title, body, '<button data-close-drawer>取消</button><button class="primary" type="submit" form="drawer-form">确认示例操作</button>');
    if (key === 'file-review') {
      var maintenance = document.querySelector('#drawer-form [name="维护类型"]');
      var file = document.querySelector('#drawer-form input[type=file]');
      maintenance.addEventListener('change', function () {
        var deleting = maintenance.value === '删除生效文件';
        file.required = !deleting; file.disabled = deleting; file.closest('.field').hidden = deleting;
        document.querySelector('#drawer-error').textContent = '';
      });
      file.addEventListener('change', function () {
        document.querySelector('#drawer-error').textContent = '';
        if (file.files[0]) {
          var format = file.files[0].name.split('.').pop().toUpperCase();
          if (['DOC','DOCX','PDF'].includes(format)) document.querySelector('#drawer-form [name="文件格式"]').value = format;
        }
      });
    }
    if (key === 'fill-import') {
      document.querySelector('.drawer-footer').innerHTML = '<button data-close-drawer>取消</button><button type="button" data-preview-fill-import>校验示例</button><button class="primary" id="fill-import-save" type="submit" form="drawer-form" disabled>保存有效行草稿示例</button>';
      document.querySelector('#drawer-form input[type=file]').addEventListener('change', function () {
        document.querySelector('#fill-import-preview').hidden = true;
        document.querySelector('#fill-import-save').disabled = true;
        document.querySelector('#drawer-error').textContent = '';
      });
    }
    var input = document.querySelector('#drawer-form input:not([readonly])');
    if (input) input.focus();
  }
  function updateRecord(result) {
    if (!activeRecord) return;
    document.querySelectorAll('[data-table] tbody tr').forEach(function (row) {
      if (!row.textContent.includes(activeRecord)) return;
      var status = row.querySelector('.status');
      if (status) { status.className = 'status'; status.textContent = result; }
      row.classList.add('new-item-mark');
    });
  }
  function reviewInfo() {
    var page = data.pages[data.page];
    var items = data.items.filter(function (item) { return item.pages.includes(data.page); });
    var body = '<div class="notice"><span>ⓘ</span><div>仅评审界面布局、字段和交互。示例数据与操作状态不能作为产品能力或协议验收证明。</div></div>';
    if (page) {
      body += '<dl class="kv"><dt>现有入口</dt><dd>' + escape(page.route) + '</dd><dt>源码复用位置</dt><dd class="small">' + escape(page.source) + '</dd><dt>补充方式</dt><dd>' + escape(page.mode) + '</dd></dl><br><h3>关联任务 · ' + items.length + '项</h3>';
      body += items.map(function (item) { return '<div class="list-line"><div><strong>' + escape(item.id + ' · ' + item.title) + '</strong><p>' + escape(item.ref + ' · ' + item.scope) + '</p></div><a href="' + item.url + '" target="_blank" rel="noopener">' + escape(item.jira) + '</a></div>'; }).join('');
    }
    body += '<div class="review-note"><br><h3>记录本页评审意见</h3><textarea id="review-note" aria-label="本页评审意见" placeholder="记录布局、字段、入口、状态或业务规则的调整意见"></textarea><p class="small muted">意见仅保留在当前页面内；下载后可一起讨论，不回写Jira。</p></div>';
    drawer('界面评审说明', body, '<button data-close-drawer>关闭</button><button class="primary" data-export-note>下载本页意见</button>', true);
  }
  function download(name, content, mime) {
    var blob = new Blob([content], { type: mime || 'application/json;charset=utf-8' });
    var url = URL.createObjectURL(blob);
    var anchor = document.createElement('a');
    anchor.href = url; anchor.download = name; document.body.appendChild(anchor); anchor.click(); anchor.remove();
    setTimeout(function () { URL.revokeObjectURL(url); }, 2000);
  }
  function switchTab(button) {
    var group = button.closest('.tabs');
    group.querySelectorAll('[data-tab]').forEach(function (x) { x.classList.toggle('active', x === button); x.setAttribute('aria-selected', x === button ? 'true' : 'false'); });
    var scope = group.parentElement;
    var key = button.getAttribute('data-tab');
    Array.from(scope.children).forEach(function (x) { if (x.hasAttribute('data-panel')) x.hidden = x.getAttribute('data-panel') !== key; });
  }
  function state(mode) {
    var business = document.querySelector('.business-view');
    var surface = document.querySelector('.state-surface');
    if (!business || !surface) return;
    var disabled = mode === 'disabled';
    var locked = disabled || mode === 'permission' || mode === 'loading';
    interactionLocked = locked;
    closeDrawer();
    document.querySelector('.content').querySelectorAll('button.primary,button[type=submit],a.primary,[data-open],[data-add-operator],[data-add-field],[data-update-field],[data-save-form],[data-save-draft],[data-save-permissions],[data-add-interaction],[data-screen-theme],.business-view input:not([data-search]),.business-view textarea,.business-view select:not([data-filter]):not([data-page-size])').forEach(function (button) {
      if (button.hasAttribute('data-open') && readOnlyAction(button)) return;
      button.disabled = locked;
      if (locked) { button.title = mode === 'loading' ? '正在加载示例数据，暂不能操作' : '示例只读角色，当前不能执行此操作'; button.setAttribute('aria-disabled','true'); }
      else { button.removeAttribute('title'); button.removeAttribute('aria-disabled'); }
    });
    var normal = ['default', 'disabled', 'success'].includes(mode);
    business.hidden = !normal; surface.hidden = normal;
    if (normal) {
      var feedback = document.querySelector('#page-feedback');
      if (feedback) feedback.innerHTML = mode === 'success' ? '<div class="notice ok">示例操作已完成。此状态仅用于评审成功后的反馈。</div>' : disabled ? '<div class="notice warn">示例只读角色：可查看数据，维护操作不可用。禁用按钮保留原因。</div>' : '';
      return;
    }
    var messages = {
      empty: ['□', '当前没有可展示的数据', '调整筛选条件或从本页主操作开始；空数据与加载失败分别展示。'],
      loading: ['◌', '正在加载', '保持页面布局与当前筛选，等待数据返回。'],
      error: ['!', '读取失败', '保留当前输入和筛选。可重新查看示例，不将失败显示成正常无数据。'],
      permission: ['◇', '暂无访问权限', '当前示例角色无权查看此范围，请联系有权限的管理人员。']
    };
    var message = messages[mode];
    surface.innerHTML = '<section class="empty-state" role="status"><div class="empty-symbol">' + message[0] + '</div><h2>' + message[1] + '</h2><p>' + message[2] + '</p>' + (mode === 'loading' ? '<div class="skeleton"></div><div class="skeleton short"></div>' : '<button class="primary" data-return-normal>' + (mode === 'error' ? '重试示例' : '返回正常状态') + '</button>') + '</section>';
  }
  function initTables() {
    document.querySelectorAll('[data-table]').forEach(function (table) {
      var rows = Array.from(table.tBodies[0].rows);
      var pager = table.parentElement.nextElementSibling;
      var current = 1;
      var pageSize = 10;
      var container = table.closest('.tab-panel') || table.closest('.card') || document;
      var search = container.querySelector('[data-search]');
      var selects = Array.from(container.querySelectorAll('[data-filter]'));
      if (!pager || !pager.hasAttribute('data-pager')) return;
      function render() {
        var phrase = search ? search.value.trim().toLowerCase() : '';
        var filters = selects.map(function (x) { return x.selectedIndex ? x.value : ''; }).filter(Boolean);
        var matched = rows.filter(function (row) {
          var text = row.textContent.toLowerCase();
          return text.includes(phrase) && filters.every(function (value) { return text.includes(value.toLowerCase()); });
        });
        var totalPages = Math.max(1, Math.ceil(matched.length / pageSize));
        current = Math.min(current, totalPages);
        rows.forEach(function (row) { row.hidden = true; });
        matched.slice((current - 1) * pageSize, current * pageSize).forEach(function (row) { row.hidden = false; });
        var empty = table.parentElement.querySelector('.table-empty');
        if (empty) empty.remove();
        if (!matched.length) table.parentElement.insertAdjacentHTML('beforeend', '<div class="review-empty table-empty">没有匹配的示例记录，调整筛选后重试。</div>');
        pager.innerHTML = '<span>共 ' + matched.length + ' 条</span><button data-prev-page aria-label="上一页"' + (current === 1 ? ' disabled' : '') + '>‹</button><span class="page-current">' + current + '</span><button data-next-page aria-label="下一页"' + (current === totalPages ? ' disabled' : '') + '>›</button><select data-page-size aria-label="每页条数"><option value="10">10条/页</option><option value="20">20条/页</option><option value="50">50条/页</option></select>';
        pager.querySelector('[data-page-size]').value = String(pageSize);
      }
      if (search) search.addEventListener('input', function () { current = 1; render(); });
      selects.forEach(function (select) { select.addEventListener('change', function () { current = 1; render(); }); });
      container.querySelectorAll('[data-reset-filters]').forEach(function (button) {
        button.addEventListener('click', function () { if (search) search.value = ''; selects.forEach(function (x) { x.selectedIndex = 0; }); current = 1; render(); });
      });
      pager.addEventListener('click', function (event) { if (event.target.closest('[data-prev-page]')) current--; else if (event.target.closest('[data-next-page]')) current++; else return; render(); });
      pager.addEventListener('change', function (event) { if (event.target.matches('[data-page-size]')) { pageSize = Number(event.target.value); current = 1; render(); } });
      render();
    });
  }
  document.addEventListener('click', function (event) {
    var button = event.target.closest('button,a');
    if (!button) return;
    if(button.getAttribute('aria-disabled') === 'true') { event.preventDefault(); return; }
    if (button.hasAttribute('data-close-drawer')) return closeDrawer();
    if (button.hasAttribute('data-open')) return openForm(button.dataset.open, button.dataset.record, button.textContent.trim(), button.dataset.operation);
    if (button.hasAttribute('data-tab')) return switchTab(button);
    if (button.hasAttribute('data-review-info')) return reviewInfo();
    if (button.hasAttribute('data-menu-toggle')) {
      document.querySelector('.sidebar').classList.toggle('open');
      document.querySelector('.menu-backdrop').classList.toggle('open');
    }
    if (button.hasAttribute('data-return-normal')) { document.querySelector('#review-state').value = 'default'; state('default'); }
    if (button.hasAttribute('data-save-draft')) {
      var output = button.closest('form').querySelector('.state-feedback');
      output.innerHTML = '<div class="notice ok">已暂存本页示例输入，尚未提交；关闭或切换页面后不保留。</div>';
    }
    if (button.hasAttribute('data-fill-template')) download('DTS-填报模板.csv', '\ufeff业务编码,填报组织,统计月份,业务金额\r\nDEMO-001,示例一部,2026-11,1200.50', 'text/csv;charset=utf-8');
    if (button.hasAttribute('data-fill-errors')) download('DTS-导入错误明细示例.csv', '\ufeff行号,字段,错误原因\r\n3,业务编码,业务编码不能为空', 'text/csv;charset=utf-8');
    if (button.hasAttribute('data-preview-fill-import')) {
      var importForm = document.querySelector('#drawer-form');
      if (!importForm.reportValidity()) return;
      var importFile = importForm.querySelector('input[type=file]').files[0];
      if (!/\.(csv|xlsx)$/i.test(importFile.name)) { document.querySelector('#drawer-error').textContent = '请选择CSV或XLSX文件；本稿只演示校验流程。'; return; }
      document.querySelector('#drawer-error').textContent = '';
      var preview = document.querySelector('#fill-import-preview');
      preview.hidden = false;
      preview.innerHTML = '<div class="notice warn">固定校验示例：4条中3条有效，第3行失败；不读取所选文件，失败行不保存、不记为提交成功。</div><div class="table-wrap"><table><thead><tr><th>记录位置</th><th>字段</th><th>错误原因</th><th>处理建议</th></tr></thead><tbody><tr><td>第3行</td><td>业务编码</td><td>业务编码不能为空</td><td>下载明细，修正源文件后重新选择并校验</td></tr></tbody></table></div><button type="button" data-fill-errors>下载错误明细示例</button>';
      document.querySelector('#fill-import-save').disabled = false;
    }
    if (button.hasAttribute('data-save-permissions')) toast('本页示例权限选择已保存，实际授权未改变。');
    if (button.hasAttribute('data-export-note')) {
      var text = document.querySelector('#review-note').value.trim();
      if (!text) return toast('请先填写评审意见。', true);
      notes.push({ page: data.page, note: text, saved_at: new Date().toISOString() });
      download('DTS-界面评审意见-' + data.page + '.json', JSON.stringify(notes, null, 2));
    }
    if (button.hasAttribute('data-export-table')) {
      var table = button.closest('.card').querySelector('table');
      var csv = Array.from(table.rows).filter(function (row) { return !row.hidden; }).map(function (row) {
        return Array.from(row.cells).filter(function (cell) { return !cell.classList.contains('actions'); }).map(function (cell) { return '"' + cell.textContent.trim().replace(/"/g, '""') + '"'; }).join(',');
      }).join('\r\n');
      download('DTS-示例数据.csv', '\ufeff' + csv, 'text/csv;charset=utf-8');
    }
  });
  document.addEventListener('submit', function (event) {
    var form = event.target;
    if (form.id === 'drawer-form') {
      event.preventDefault();
      if (interactionLocked) return;
      if (activeForm === 'fill-import' && document.querySelector('#fill-import-save').disabled) return;
      if (!form.reportValidity()) return;
      if (activeForm === 'file-review') {
        var chosen = form.querySelector('input[type=file]');
        if (!chosen.disabled && !/\.(doc|docx|pdf)$/i.test(chosen.files[0].name)) {
          document.querySelector('#drawer-error').textContent = '请选择DOC、DOCX或PDF文件；文件内容校验在正式实现时完成。';
          return;
        }
      }
      var config = data.forms[activeForm];
      var record = Object.fromEntries(new FormData(form).entries());
      Object.keys(record).forEach(function (key) { if (record[key] instanceof File) record[key] = record[key].name || '未选择（删除无需文件）'; });
      var resultState = '已更新（示例）';
      if (activeForm === 'file-review' || activeForm === 'metadata') resultState = '待审批（示例）';
      if (activeForm === 'lifecycle-approval') resultState = record['审批结论'].includes('批准') ? '已批准（示例）' : '已驳回（示例）';
      if (activeForm === 'metadata-approval') resultState = record['审批结论'].includes('批准') ? '已发布（示例）' : '已驳回（示例）';
      if (activeForm === 'quality-assign') resultState = '已派发（示例）';
      if (activeForm === 'sensitive-confirm') resultState = '已确认（示例）';
      if (activeForm === 'alert-handle') resultState = record['处置状态'] + '（示例）';
      if (activeForm === 'destruction') resultState = record['操作方式'] === '一键还原' ? '已还原（示例）' : '待审批（示例）';
      updateRecord(resultState);
      var body = '<div class="notice ok"><span>✓</span><div><strong>' + escape(config.result) + '</strong><p>仅为当前浏览器内的交互演示，未调用后台或保存业务数据。</p></div></div><dl class="kv">' + Object.entries(record).map(function (x) { return '<dt>' + escape(x[0]) + '</dt><dd>' + escape(x[1]) + '</dd>'; }).join('') + '</dl>';
      drawer('示例操作结果', body);
      return;
    }
    if (form.hasAttribute('data-static-form')) {
      event.preventDefault();
      if (interactionLocked) return;
      if (!form.reportValidity()) return;
      var output = form.querySelector('.state-feedback');
      if (!output) { output = document.createElement('div'); output.className = 'state-feedback'; form.appendChild(output); }
      output.innerHTML = '<div class="notice ok">' + escape(form.dataset.submitState || form.dataset.staticForm + '已保存（示例）') + '。仅在当前页面演示，未提交到后台。</div>';
    }
  });
  document.addEventListener('keydown', function (event) {
    var modal = document.querySelector('.drawer');
    if (!modal) return;
    if (event.key === 'Escape') return closeDrawer();
    if (event.key === 'Tab') {
      var nodes = Array.from(modal.querySelectorAll('button,a,input,select,textarea,[tabindex="0"]')).filter(function (x) { return !x.disabled && x.getClientRects().length; });
      if (!nodes.length) return;
      if (event.shiftKey && document.activeElement === nodes[0]) { event.preventDefault(); nodes[nodes.length - 1].focus(); }
      else if (!event.shiftKey && document.activeElement === nodes[nodes.length - 1]) { event.preventDefault(); nodes[0].focus(); }
    }
  });
  var stateSelect = document.querySelector('#review-state');
  if (stateSelect) stateSelect.addEventListener('change', function () { state(this.value); });
  document.querySelectorAll('[data-select-all]').forEach(function (checkbox) {
    checkbox.addEventListener('change', function () {
      this.closest('table').querySelectorAll('tbody tr:not([hidden]) [data-row-check]').forEach(function (x) { x.checked = checkbox.checked; });
    });
  });
  document.querySelectorAll('[data-row-check]').forEach(function (checkbox) {
    checkbox.addEventListener('change', function () { toast('当前已选择 ' + document.querySelectorAll('[data-row-check]:checked').length + ' 项示例记录。'); });
  });
  var params = new URLSearchParams(location.search);
  var pg = params.get('pg');
  if (pg && ['PG-002','PG-003','PG-004'].includes(pg)) {
    var tab = document.querySelector('[data-tab="documents"]'); if (tab) switchTab(tab);
  }
  if (pg && data.page === 'workbench' && ['PG-138','PG-139'].includes(pg)) {
    var workTab = document.querySelector('[data-tab="' + (pg === 'PG-138' ? 'requests' : 'notifications') + '"]');
    if (workTab) switchTab(workTab);
  }
  if (pg === 'PG-136' && data.page === 'identity') switchTab(document.querySelector('[data-tab="sso"]'));
  initTables();
  if (params.has('state') && stateSelect) { stateSelect.value = params.get('state'); state(stateSelect.value); }
  window.DTS_UI = { fieldHtml: fieldHtml, isLocked: function () { return interactionLocked; }, escape: escape, toast: toast, drawer: drawer, closeDrawer: closeDrawer, download: download, switchTab: switchTab };
}());
