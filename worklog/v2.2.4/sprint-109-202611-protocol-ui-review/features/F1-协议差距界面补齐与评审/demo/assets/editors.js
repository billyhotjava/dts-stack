(function () {
  'use strict';
  var ui = window.DTS_UI;
  var operatorIndex = 0;
  var fieldIndex = 0;
  var selectedNode;
  var operatorFields = {
  "输入": [
    [
      "来源连接",
      "text",
      "示例来源连接"
    ],
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "读取字段",
      "text",
      "business_code, amount"
    ]
  ],
  "输出": [
    [
      "目标连接",
      "text",
      "示例目标连接"
    ],
    [
      "目标模型",
      "text",
      "dwd_demo_business"
    ],
    [
      "输出字段",
      "text",
      "business_code, amount"
    ],
    [
      "写入方式",
      "select",
      [
        "覆盖指定范围",
        "按主键更新",
        "追加"
      ]
    ]
  ],
  "查询": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "查询字段",
      "text",
      "business_code, amount"
    ],
    [
      "查询条件",
      "textarea",
      "amount > 0"
    ]
  ],
  "转换": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "来源字段",
      "text",
      "amount"
    ],
    [
      "目标字段",
      "text",
      "amount"
    ],
    [
      "数据类型",
      "select",
      [
        "numeric(18,2)",
        "varchar(64)",
        "date"
      ]
    ],
    [
      "处理表达式",
      "textarea",
      "cast(amount as numeric(18,2))"
    ]
  ],
  "去重": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "去重字段",
      "text",
      "business_code"
    ],
    [
      "保留规则",
      "select",
      [
        "保留排序后第一条",
        "保留排序后最后一条"
      ]
    ],
    [
      "排序字段",
      "text",
      "updated_at DESC"
    ]
  ],
  "合并": [
    [
      "输入模型列表",
      "textarea",
      "ods_demo_business_a\nods_demo_business_b"
    ],
    [
      "合并方式",
      "select",
      [
        "保留全部记录",
        "按完整行去重"
      ]
    ],
    [
      "字段对应",
      "textarea",
      "a.business_code → business_code\nb.code → business_code"
    ]
  ],
  "拆分": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "拆分条件",
      "textarea",
      "amount > 0"
    ],
    [
      "匹配输出",
      "text",
      "dwd_demo_positive"
    ],
    [
      "其余输出",
      "text",
      "dwd_demo_other"
    ]
  ],
  "过滤": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "过滤条件",
      "textarea",
      "amount > 0"
    ],
    [
      "不满足条件处理",
      "select",
      [
        "排除并记录数量",
        "写入异常输出"
      ]
    ]
  ],
  "连接": [
    [
      "左输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "右输入模型",
      "text",
      "dim_demo_org"
    ],
    [
      "关联字段",
      "textarea",
      "left.org_code = right.org_code"
    ],
    [
      "连接方式",
      "select",
      [
        "内连接",
        "左连接",
        "右连接",
        "全连接"
      ]
    ],
    [
      "输出字段",
      "text",
      "left.business_code, right.org_name"
    ]
  ],
  "统计": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "分组字段",
      "text",
      "org_code, business_month"
    ],
    [
      "统计函数",
      "select",
      [
        "SUM",
        "COUNT",
        "AVG",
        "MAX",
        "MIN"
      ]
    ],
    [
      "统计字段",
      "text",
      "amount"
    ],
    [
      "结果字段",
      "text",
      "total_amount"
    ]
  ],
  "排序": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "排序字段",
      "text",
      "business_date, business_code"
    ],
    [
      "排序方向",
      "select",
      [
        "升序",
        "降序"
      ]
    ],
    [
      "空值位置",
      "select",
      [
        "空值在前",
        "空值在后"
      ]
    ]
  ],
  "批量加载": [
    [
      "输入模型",
      "text",
      "ods_demo_business"
    ],
    [
      "目标模型",
      "text",
      "dwd_demo_business"
    ],
    [
      "批次大小",
      "number",
      "1000"
    ],
    [
      "写入方式",
      "select",
      [
        "追加",
        "按主键更新",
        "覆盖指定范围"
      ]
    ]
  ]
};
  function showOperator(node) {
    selectedNode = node;
    var name = node.dataset.node;
    var saved = node.dataset.configuration ? JSON.parse(node.dataset.configuration) : {};
    document.querySelector('#operator-name').textContent = name + '配置';
    document.querySelector('.operator-config .form-grid').innerHTML = operatorFields[name].map(function (field, index) {
      return ui.fieldHtml(field, index + 100);
    }).join('');
    document.querySelectorAll('.operator-config [name]').forEach(function (input) {
      if (Object.prototype.hasOwnProperty.call(saved, input.name)) input.value = saved[input.name];
      input.required = true; input.disabled = ui.isLocked();
      if (input.name === '批次大小') { input.min = '1'; input.step = '1'; }
    });
    var applied = Boolean(node.dataset.configuration);
    var current = {};
    document.querySelectorAll('.operator-config [name]').forEach(function (input) { current[input.name] = input.value; });
    document.querySelector('#operator-preview code').textContent = JSON.stringify({算子: name, 状态: applied ? '已应用到节点' : '未应用，右侧为默认示例值', 配置: applied ? saved : current}, null, 2);
  }
  function changeScreenPage(name) {
    var canvas = document.querySelector('#screen-canvas');
    canvas.dataset.activePage = name;
    canvas.querySelector('.toolbar strong').textContent = name === '明细页' ? '业务明细示例' : '业务分析示例';
    var detail = document.querySelector('#screen-detail');
    if (!detail) {
      detail = document.createElement('div'); detail.id = 'screen-detail'; detail.className = 'preview-card';
      detail.innerHTML = '<h3>业务明细</h3><div class="table-wrap"><table><thead><tr><th>业务事项</th><th>金额（元）</th></tr></thead><tbody><tr><td>示例业务A</td><td>1,200.50</td></tr><tr><td>示例业务B</td><td>2,400.00</td></tr></tbody></table></div>';
      canvas.appendChild(detail);
    }
    detail.hidden = name !== '明细页';
    canvas.querySelector('.screen-kpis').hidden = name === '明细页';
    canvas.querySelector('#interactive-chart').hidden = name === '明细页';
    document.querySelector('#screen-action-result').textContent = '已切换到' + name + '（示例），当前月份与组织筛选保留。';
  }
  function updateApi() {
    var type = document.querySelector('#api-type');
    var format = document.querySelector('#api-format');
    if (!type || !format) return;
    var rows = type.value === '元数据查询' ? [{ field: 'business_code', type: 'varchar(64)', title: '业务编码' }] : type.value === '字典查询' ? [{ code: 'DEMO', name: '示例类别' }] : type.value === '数据更新' ? [{ business_code: 'DEMO-001', result: '仅展示授权更新反馈' }] : [{ business_code: 'DEMO-001', amount: 1200.50 }];
    var text;
    if (format.value === 'JSON') text = JSON.stringify({ rows: rows, example: true }, null, 2);
    else if (format.value === 'XML') text = '<?xml version="1.0" encoding="UTF-8"?>\n<result example="true">\n  <row>\n' + Object.entries(rows[0]).map(function (entry) { return '    <' + entry[0] + '>' + entry[1] + '</' + entry[0] + '>'; }).join('\n') + '\n  </row>\n</result>';
    else text = Object.keys(rows[0]).join(',') + '\n' + Object.values(rows[0]).join(',');
    document.querySelector('#api-response').textContent = text;
  }
  function updateReport() {
    var select = document.querySelector('#report-format');
    if (!select) return;
    var extension = { Word: 'docx', Excel: 'xlsx', PDF: 'pdf' }[select.value];
    var link = document.querySelector('#report-download');
    link.href = 'assets/report-sample.' + extension;
    link.textContent = '下载' + select.value + '示例';
    var name = document.querySelector('#report-form [name="报表名称"]');
    document.querySelector('#report-title').textContent = name.value.trim() || '月度业务汇总示例';
  }
  function runSample(kind) {
    var title;
    var body;
    if (kind === 'script') {
      var input = document.querySelector('#script-editor');
      if (!input.value.trim()) return ui.toast('请先填写示例脚本内容，当前输入保留。', true);
      var failure = input.value.includes('raise ') || input.value.includes('throw ');
      title = failure ? '脚本失败状态示例' : '脚本运行日志示例';
      body = '<div class="notice warn">静态日志示例：本稿不会解释、执行或发送脚本。</div><pre class="log">' + ui.escape('示例执行标识：DEMO-SCRIPT-001\n脚本版本：v3\n类型：' + document.querySelector('.toolbar select').value + '\n状态：' + (failure ? '失败（示例）\n原因：示例脚本中存在异常语句。保留内容并展示错误位置。' : '成功（示例）\n输入记录：1条\n输出记录：1条\n示例结果：DEMO-001 / 1200.50')) + '</pre>';
      document.querySelector('#script-result').innerHTML = '<div class="notice ' + (failure ? 'bad' : 'ok') + '">已展示' + (failure ? '失败' : '成功') + '日志示例；未实际执行脚本。</div>';
    } else if (kind === 'query') {
      var query = document.querySelector('#query-editor');
      if (!query.value.trim()) return ui.toast('请填写查询语句。当前页面没有发起数据库请求。', true);
      title = '查询结果示例';
      body = '<div class="notice">固定示例数据，仅用于结果区评审。输入的SQL不会执行或发送。</div><div class="table-wrap"><table><thead><tr><th>业务编码</th><th>业务日期</th><th>金额（元）</th></tr></thead><tbody><tr><td>DEMO-001</td><td>2026-11-01</td><td>1,200.50</td></tr><tr><td>DEMO-002</td><td>2026-11-02</td><td>2,400.00</td></tr></tbody></table></div>';
      document.querySelector('#query-result').innerHTML = '<div class="notice ok">已显示2条固定示例记录；真实查询未执行。</div>';
    } else {
      title = '加工配置与结果预览';
      var names = Array.from(document.querySelectorAll('.flow-node strong')).map(function (node) { return node.textContent; });
      body = '<div class="notice">当前画布共 ' + names.length + ' 个示例节点；不提交加工任务。</div><div class="timeline">' + names.map(function (name) { return '<div class="timeline-item"><strong>' + ui.escape(name) + '</strong><small>示例配置已保存到当前画布</small></div>'; }).join('') + '</div><pre class="log">示例输入：3条\n示例输出：2条\n结果用于检查配置与反馈布局，不是执行证据。</pre>';
    }
    ui.drawer(title, body, null, true);
  }
  document.addEventListener('click', function (event) {
    var sampleLink = event.target.closest('#report-download,[data-document-download]');
    if (sampleLink) {
      event.preventDefault();
      var extension = sampleLink.dataset.documentDownload || { Word: 'docx', Excel: 'xlsx', PDF: 'pdf' }[document.querySelector('#report-format').value];
      var raw = atob(window.DTS_SAMPLE_FILES[extension]);
      var bytes = new Uint8Array(raw.length);
      for (var i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
      var types = { doc: 'application/msword', docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', pdf: 'application/pdf' };
      var url = URL.createObjectURL(new Blob([bytes], { type: types[extension] }));
      var anchor = document.createElement('a'); anchor.href = url; anchor.download = (sampleLink.hasAttribute('data-document-download') ? 'DTS-制度文件样例.' : 'DTS-静态示例报表.') + extension;
      document.body.appendChild(anchor); anchor.click(); anchor.remove();
      setTimeout(function () { URL.revokeObjectURL(url); }, 2000);
      return;
    }
    var button = event.target.closest('button');
    if (button && (button.disabled || button.getAttribute('aria-disabled') === 'true')) return;
    if (button && button.hasAttribute('data-add-operator')) {
      var name = button.dataset.addOperator;
      operatorIndex++;
      var canvas = document.querySelector('#operator-canvas');
      var output = canvas.querySelector('[data-node="输出"]');
      var arrow = document.createElement('div'); arrow.className = 'flow-arrow';
      var node = document.createElement('div'); node.className = 'flow-node selected'; node.dataset.node = name;
      node.innerHTML = '<strong>' + ui.escape(name) + ' · 组件' + operatorIndex + '</strong><small>待配置输入、字段与处理规则</small>';
      canvas.querySelectorAll('.flow-node').forEach(function (x) { x.classList.remove('selected'); });
      canvas.insertBefore(node, output); canvas.insertBefore(arrow, output);
      showOperator(node);
      ui.toast('已添加' + name + '组件，可在右侧调整配置。');
    }
    var nodeTarget = event.target.closest('.flow-node');
    if (nodeTarget) {
      nodeTarget.parentElement.querySelectorAll('.flow-node').forEach(function (x) { x.classList.remove('selected'); });
      nodeTarget.classList.add('selected'); showOperator(nodeTarget);
    }
    if (!button) return;
    if (button.hasAttribute('data-apply-operator')) {
      selectedNode = selectedNode || document.querySelector('.flow-node.selected');
      var inputs = Array.from(document.querySelectorAll('.operator-config [name]'));
      if (!inputs.every(function (input) { return input.reportValidity(); })) return;
      var configuration = {};
      inputs.forEach(function (input) { configuration[input.name] = input.value; });
      selectedNode.dataset.configuration = JSON.stringify(configuration);
      selectedNode.querySelector('small').textContent = Object.values(configuration).join(' · ');
      document.querySelector('#operator-preview code').textContent = JSON.stringify({算子: selectedNode.dataset.node, 状态: '已应用到节点', 配置: configuration}, null, 2);
      ui.toast('当前画布节点的示例配置已更新。');
    }
    if (button.hasAttribute('data-run')) runSample(button.dataset.run);
    if (button.hasAttribute('data-api-preview')) updateApi();
    if (button.hasAttribute('data-report-preview')) { updateReport(); ui.toast('报表预览与示例下载格式已更新。'); }
    if (button.hasAttribute('data-preview-file')) ui.toast('已显示固定解析示例。未读取或上传实际文件内容。');
    if (button.hasAttribute('data-add-field')) {
      fieldIndex++;
      var name = button.dataset.addField;
      var type = name === '数值' ? 'number' : name === '日期' ? 'date' : 'text';
      var element = document.createElement('div'); element.className = 'field selected-field';
      var id = 'added-field-' + fieldIndex;
      element.innerHTML = '<label for="' + id + '">' + ui.escape(name) + fieldIndex + '</label>' + (name === '下拉选择' ? '<select id="' + id + '"><option>示例选项A</option><option>示例选项B</option></select>' : name === '多行说明' ? '<textarea id="' + id + '"></textarea>' : '<input id="' + id + '" type="' + type + '">');
      document.querySelectorAll('.selected-field').forEach(function (x) { x.classList.remove('selected-field'); });
      document.querySelector('#form-fields').appendChild(element);
      ui.toast('已添加' + name + '字段。');
    }
    if (button.hasAttribute('data-update-field')) {
      var selected = document.querySelector('.selected-field') || document.querySelector('#form-fields .field:last-child');
      var nameValue = document.querySelector('.editor-layout [name="字段名称"]').value.trim();
      if (!nameValue) return ui.toast('请填写字段名称。', true);
      selected.querySelector('label').textContent = nameValue;
      ui.toast('预览表单中的字段名称已更新。');
    }
    if (button.hasAttribute('data-save-form')) ui.toast('表单设计仅保留在本页示例中，未保存到业务系统。');
    if (button.hasAttribute('data-add-interaction')) {
      var fields = Array.from(button.closest('[data-panel]').querySelectorAll('select')).map(function (x) { return x.value; });
      document.querySelector('#interaction-chain').innerHTML = fields.map(function (x) { return '<span>' + ui.escape(x) + '</span>'; }).join('→');
      ui.toast('当前组件的示例交互链已更新。');
    }
    if (button.hasAttribute('data-screen-interaction')) {
      var box = document.querySelector('#interactive-chart');
      var action = document.querySelector('[name="动作"]').value;
      var output = document.querySelector('#screen-action-result');
      if (action === '显示或隐藏组件') {
        box.hidden = !box.hidden;
        output.textContent = box.hidden ? '示例交互结果：图表已隐藏，可点击“恢复组件显示”。' : '示例交互结果：图表已显示。';
      } else if (action === '页面切换') changeScreenPage('明细页');
      else if (action === '页面弹层') document.querySelector('[data-open="screen-panel"]').click();
      else if (action === '跳转') location.href = 'portal.html';
      else {
        var bars = Array.from(box.querySelectorAll('.bar'));
        bars.forEach(function (bar, index) { bar.style.height = (35 + index * 9) + '%'; });
        box.classList.toggle('selected');
        output.textContent = '示例' + action + '：月份变量改为2026-11，已更新图表示例范围。';
      }
    }
    if (button.hasAttribute('data-screen-show')) { document.querySelector('#interactive-chart').hidden = false; document.querySelector('#screen-action-result').textContent = '组件已恢复显示（示例）。'; }
    if (button.hasAttribute('data-screen-page')) {
      changeScreenPage(button.dataset.screenPage);
    }
    if (button.hasAttribute('data-screen-theme')) {
      var select = button.parentElement.querySelector('[name="主题配色"]');
      document.querySelector('#screen-canvas').classList.toggle('dark', select.value === '深色蓝');
      ui.toast('示例画布主题已更新。');
    }
    if (button.hasAttribute('data-device-preview')) {
      document.querySelector('#device-feedback').textContent = '已选择 ' + document.querySelector('#device-size').value + ' 的界面评审口径；实际设备适配与显示仍需后续验证。';
    }
  });
  var file = document.querySelector('#local-file');
  if (file) file.addEventListener('change', function () {
    var name = file.files[0] ? file.files[0].name : '';
    document.querySelector('#file-choice-note').textContent = name ? '已选择：' + name + '。未读取或上传，解析预览仍使用固定示例。' : '尚未选择文件。';
  });
  var report = document.querySelector('#report-format');
  if (report) report.addEventListener('change', updateReport);
  var apiFormat = document.querySelector('#api-format');
  var apiType = document.querySelector('#api-type');
  if (apiFormat) apiFormat.addEventListener('change', updateApi);
  if (apiType) apiType.addEventListener('change', updateApi);
  var login = document.querySelector('#key-login');
  if (login) login.addEventListener('submit', function (event) {
    event.preventDefault();
    if (!login.reportValidity()) return;
    var certificate = login.querySelector('select').value;
    var bad = certificate !== '示例证书（有效）';
    document.querySelector('#login-feedback').innerHTML = '<div class="notice ' + (bad ? 'bad' : 'ok') + '">' + (bad ? (certificate.includes('过期') ? '证书已过期，请更换有效证书。' : '未检测到USBKey，请插入设备后重试。') : '示例认证反馈通过；未提交PIN或执行真实认证。') + '</div>';
    login.querySelector('input[type=password]').value = '';
  });
  if (document.querySelector('.flow-node.selected')) showOperator(document.querySelector('.flow-node.selected'));
  var workbenchStep = new URLSearchParams(location.search).get('step');
  if (window.DTS_DEMO.page === 'model-editor' && ['definition','implementation','verification'].includes(workbenchStep)) ui.switchTab(document.querySelector('[data-tab="wb-' + workbenchStep + '"]'));
  var pg = new URLSearchParams(location.search).get('pg');
  if (pg && window.DTS_DEMO.page === 'screen-editor' && /PG-05[0-5]/.test(pg)) ui.switchTab(document.querySelector('[data-tab="interaction"]'));
  if (pg && window.DTS_DEMO.page === 'model-editor') {
    var number = Number(pg.slice(3));
    if (number >= 16 && number <= 27) document.querySelectorAll('[data-add-operator]')[number - 16].classList.add('primary');
  }
}());
