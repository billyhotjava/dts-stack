(function () {
  'use strict';
  const converter = window.NodePlanConverter;
  const input = document.getElementById('workbook-file');
  const status = document.getElementById('status');
  const download = document.getElementById('download');
  const resultPanel = document.getElementById('result');
  let currentResult = null;
  let currentFilename = '';
  let requestId = 0;

  function setStatus(message, kind) {
    status.textContent = message;
    status.className = 'status' + (kind ? ' ' + kind : '');
  }

  function showIssues(error) {
    const list = document.getElementById('issues');
    list.textContent = '';
    const issues = error.issues || [];
    issues.slice(0, 20).forEach(function (issue) {
      const item = document.createElement('li');
      item.textContent = issue.message;
      list.appendChild(item);
    });
    if (issues.length > 20) {
      const item = document.createElement('li');
      item.textContent = '另有 ' + (issues.length - 20) + ' 处问题，请逐批修正后重新检查。';
      list.appendChild(item);
    }
    list.hidden = issues.length === 0;
  }

  function showResult(result) {
    document.getElementById('device-count').textContent = result.stats.devices;
    document.getElementById('record-count').textContent = result.stats.nodes;
    document.getElementById('warning-count').textContent = result.warnings.length;
    const warnings = document.getElementById('warning-list');
    warnings.textContent = '';
    result.warnings.slice(0, 20).forEach(function (warning) {
      const item = document.createElement('li');
      item.textContent = warning.message;
      warnings.appendChild(item);
    });
    if (result.warnings.length > 20) {
      const item = document.createElement('li');
      item.textContent = '仅显示前 20 条提示，全部异常记录均保留在导出文件中。';
      warnings.appendChild(item);
    }
    document.getElementById('warnings').hidden = result.warnings.length === 0;
    document.getElementById('normalization').textContent = '已跳过 ' + result.stats.skipped + ' 个计划与实际日期都为空的节点。'
      + (result.stats.monthDates ? '其中 ' + result.stats.monthDates + ' 个仅到月份的日期已按月末处理。' : '')
      + ' 日期统一为 YYYY-MM-DD，空日期保持为空。';
    const body = document.getElementById('preview-body');
    body.textContent = '';
    result.rows.slice(0, 50).forEach(function (row) {
      const tr = document.createElement('tr');
      row.forEach(function (value) {
        const td = document.createElement('td');
        td.textContent = value;
        tr.appendChild(td);
      });
      body.appendChild(tr);
    });
    document.getElementById('preview-count').textContent = '显示前 ' + Math.min(result.rows.length, 50)
      + ' 条，共 ' + result.rows.length + ' 条；下载文件包含全部记录。';
    resultPanel.hidden = false;
  }

  input.addEventListener('change', async function () {
    const id = ++requestId;
    currentResult = null;
    download.disabled = true;
    resultPanel.hidden = true;
    document.getElementById('issues').hidden = true;
    const file = input.files[0];
    if (!file) { setStatus('请选择文件，检查结果将在这里显示。'); return; }
    currentFilename = file.name;
    setStatus('正在检查：' + file.name);
    try {
      if (file.size > converter.MAX_BYTES) throw new converter.ConversionError('文件不能超过 20 MB。');
      const bytes = await file.arrayBuffer();
      if (id !== requestId) return;
      await new Promise(function (resolve) { setTimeout(resolve, 0); });
      if (id !== requestId) return;
      const result = converter.convertWorkbook(converter.readWorkbook(bytes, file.name));
      currentResult = result;
      showResult(result);
      download.disabled = false;
      setStatus('检查完成：' + file.name + '，可生成 ' + result.rows.length + ' 条导入记录。', 'ready');
    } catch (error) {
      if (id !== requestId) return;
      setStatus(error instanceof converter.ConversionError ? error.message : '处理失败，请在 WPS 中另存为 .xlsx 文件后重试。', 'error');
      showIssues(error);
    }
  });

  download.addEventListener('click', function () {
    if (!currentResult) return;
    download.disabled = true;
    let url;
    try {
      const bytes = converter.writeOutput(currentResult);
      const blob = new Blob([bytes], { type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' });
      url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      const base = currentFilename.replace(/\.xlsx$/i, '').replace(/[\\/:*?"<>|\u0000-\u001f]/g, '_').slice(0, 100);
      link.href = url;
      link.download = base + '_节点计划导入.xlsx';
      document.body.appendChild(link);
      link.click();
      link.remove();
      setStatus('已生成 ' + currentResult.rows.length + ' 条记录。请从浏览器下载位置找到 Excel，导入“项目节点计划-导入”sheet。', 'ready');
    } catch (error) {
      setStatus('生成失败，请重新选择文件后再试。', 'error');
    } finally {
      if (url) setTimeout(function () { URL.revokeObjectURL(url); }, 30000);
      download.disabled = currentResult === null;
    }
  });
})();
