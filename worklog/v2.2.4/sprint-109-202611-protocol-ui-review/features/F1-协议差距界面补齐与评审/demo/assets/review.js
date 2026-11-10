(function () {
  'use strict';
  var data = window.DTS_DEMO;
  var ui = window.DTS_UI;
  var select = document.querySelector('#review-scope');
  var search = document.querySelector('#task-search');
  var list = document.querySelector('#task-rows');
  var mode = document.body.dataset.catalogMode;
  if (!list) return;
  var all = data.items.filter(function (item) { return mode === 'non-ui' ? !item.pages.length : true; });
  function render() {
    var phrase = search ? search.value.trim().toLowerCase() : '';
    var scope = select ? select.value : '';
    var rows = all.filter(function (item) {
      return (!scope || item.scope === scope) && (item.id + ' ' + item.jira + ' ' + item.title + ' ' + item.clauses + ' ' + item.ref).toLowerCase().includes(phrase);
    });
    list.innerHTML = rows.map(function (item) {
      var pages = item.pages.length ? item.pages.map(function (key) { return '<a href="' + key + '.html?pg=' + item.id + '">' + ui.escape(data.pages[key].title) + '</a>'; }).join('') : '<span class="scope-note">本期不新建产品页面</span>';
      return '<tr><td>' + ui.escape(item.id) + '<div class="small muted">' + ui.escape(item.ref) + '</div></td><td><a href="' + item.url + '" target="_blank" rel="noopener">' + item.jira + '</a></td><td><strong>' + ui.escape(item.title) + '</strong><div class="small muted">' + ui.escape(item.scope) + '</div></td><td>' + ui.escape(item.clauses) + '</td><td class="task-pages">' + pages + '</td><td><a href="../' + item.task_path + '">Task文档</a><br><button class="text-button compact" data-task-detail="' + item.id + '">评审要点</button></td></tr>';
    }).join('');
    document.querySelector('#task-count').textContent = '显示 ' + rows.length + ' / ' + all.length + ' 项';
    document.querySelector('#no-task-results').hidden = rows.length > 0;
  }
  if (search) search.addEventListener('input', render);
  if (select) select.addEventListener('change', render);
  document.addEventListener('click', function (event) {
    var button = event.target.closest('[data-task-detail]');
    if (!button) return;
    var item = data.items.find(function (x) { return x.id === button.dataset.taskDetail; });
    var body = '<div class="notice"><span>ⓘ</span><div>' + ui.escape(item.scope === '非界面待办' ? '本项保留原Jira，不增加产品子系统；本轮只确认后续责任与证据要求。' : '本轮只评审界面设计，Jira原有业务验收条件仍保留。') + '</div></div><dl class="kv"><dt>唯一任务</dt><dd>' + ui.escape(item.ref) + '</dd><dt>原问题单</dt><dd><a href="' + item.url + '" target="_blank" rel="noopener">' + item.jira + '</a></dd><dt>协议条款</dt><dd>' + ui.escape(item.clauses) + '</dd><dt>当前依据</dt><dd>' + ui.escape(item.current) + '</dd><dt>业务验收要求</dt><dd>' + ui.escape(item.acceptance) + '</dd><dt>本期交付</dt><dd>' + (item.pages.length ? item.pages.map(function (key) { return '<a class="button compact" href="' + key + '.html?pg=' + item.id + '">' + ui.escape(data.pages[key].title) + '</a>'; }).join(' ') : '界面不适用说明、原Jira及后续取证责任；不伪造测评或履约结果。') + '</dd></dl>';
    ui.drawer(item.id + ' · ' + item.title, body, null, true);
  });
  var params = new URLSearchParams(location.search);
  if (params.get('pg') && search) search.value = params.get('pg');
  render();
}());
