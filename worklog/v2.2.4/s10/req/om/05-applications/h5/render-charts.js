/* The offline preview reads the same hydrated component data as the DTS export. */
const omPalette = ['#4169cb', '#217b71', '#7656bd', '#6491ed'];
const omChartInk = '#354967';
const omChartLine = '#e3ebf5';

function omNumber(value) {
  if (value == null || String(value).trim() === '') return null;
  const number = Number(String(value).replace(/[,%]/g, ''));
  return Number.isFinite(number) ? number : null;
}

function omDisplayedNumber(value) {
  return value == null ? '—' : Number(value.toFixed(1)).toLocaleString('zh-CN');
}

function omLegend(config, visible) {
  const placement = config.legendPosition ?? 'top';
  return {
    show: config.legendDisplay === 'show' || (config.legendDisplay !== 'hide' && visible),
    [placement === 'bottom' ? 'bottom' : 'top']: 3,
    textStyle: { color: omChartInk, fontSize: config.legendFontSize ?? 12 },
    itemWidth: 15,
    itemHeight: 8,
  };
}

function omPieOption(component, config, rows, colors) {
  const half = config.halfDonut === true;
  const inside = config.seriesLabelPosition === 'inside';
  const showLabel = config.seriesLabelPosition !== 'none';
  const size = Math.min(component.width, component.height);
  const radius = half ? 0.43 * size : Math.min(0.39 * size, 0.31 * size * (config.chartScalePercent ?? 100) / 100);
  const data = rows.map(row => ({ name: String(row[0] ?? ''), value: omNumber(row[1]) }));
  return {
    color: colors,
    legend: omLegend(config, false),
    tooltip: { trigger: 'item', renderMode: 'richText', formatter: '{b}\n{c}（{d}%）' },
    series: [{
      type: 'pie',
      radius: [radius * 0.61, radius],
      center: ['50%', half ? '74%' : '53%'],
      endAngle: half ? 360 : 'auto',
      startAngle: half ? 180 : 90,
      stillShowZeroSum: false,
      itemStyle: { borderColor: '#fff', borderWidth: 3, borderRadius: config.pieBorderRadius ?? 6 },
      label: {
        show: showLabel,
        position: inside ? 'inside' : 'outside',
        formatter: inside ? '{d}%' : '{b}  {d}%',
        fontSize: config.seriesLabelFontSize ?? 12,
        color: inside ? '#fff' : omChartInk,
        textBorderColor: inside ? '#283956' : undefined,
        textBorderWidth: inside ? 2 : 0,
      },
      emphasis: { scaleSize: 4 },
      labelLayout: { hideOverlap: true },
      data,
    }],
  };
}

function omAxisChartOption(component, config, header, rows, colors) {
  const horizontal = config.horizontal === true;
  const percent = config.stackMode === 'percent';
  const diverging = config.diverging === true;
  const fontSize = config.axisFontSize ?? 12;
  const dimensionIndex = Math.max(header.indexOf(config.xAxisField), 0);
  const categoryAxisConfig = (horizontal ? config.yAxis : config.xAxis) ?? {};
  const categories = rows.map(row => String(row[dimensionIndex] ?? ''));
  const descriptors = component.type === 'combo-chart' && Array.isArray(config.series)
    ? config.series.map(series => ({ ...series, fieldIndex: header.indexOf(series.field) }))
    : header.flatMap((name, fieldIndex) => fieldIndex === dimensionIndex ? [] : [{
      name, fieldIndex, type: component.type === 'line-chart' ? 'line' : 'bar',
    }]);
  const total = rows.map(row => descriptors.reduce((sum, spec) => sum + (omNumber(row[spec.fieldIndex]) ?? 0), 0));
  const axisConfig = horizontal ? [config.xAxis] : Array.isArray(config.yAxis) ? config.yAxis : [config.yAxis];
  const labelStrategy = config.showSeriesLabel === false ? 'none' : config.axisSeriesLabelStrategy ?? 'all';
  const showLegend = omLegend(config, descriptors.length > 1);
  const valueAxes = axisConfig.map((axis = {}, i) => ({
    type: 'value',
    name: axis.name ?? '',
    nameTextStyle: { color: omChartInk, fontSize: Math.max(10, fontSize - 1) },
    min: percent ? 0 : axis.min == null ? undefined : ({ min }) => Math.min(axis.min, Math.floor(min)),
    max: percent ? 100 : axis.max == null ? undefined : ({ max }) => Math.max(axis.max, Math.ceil(max)),
    show: axis.show !== false,
    minInterval: percent ? 20 : undefined,
    axisLabel: {
      color: omChartInk,
      fontSize,
      formatter: percent ? '{value}%' : diverging ? value => String(Math.abs(value)) : undefined,
    },
    splitLine: { show: i === 0, lineStyle: { color: omChartLine } },
  }));
  const categoryAxis = {
    type: 'category',
    data: categories,
    axisTick: { show: false },
    axisLine: { lineStyle: { color: omChartLine } },
    axisLabel: {
      color: omChartInk,
      fontSize,
      hideOverlap: true,
      width: categoryAxisConfig.labelWidth,
      overflow: categoryAxisConfig.labelOverflow,
      interval: categoryAxisConfig.labelIntervalMode === 'all' ? 0 : 'auto',
      rotate: horizontal ? 0 : categoryAxisConfig.labelRotate ?? 0,
    },
  };
  const stack = percent || config.stackMode === 'normal' || diverging ? 'work' : undefined;
  const series = descriptors.map((spec, i) => {
    const isLine = spec.type === 'line';
    const color = colors[i % colors.length];
    const data = rows.map((row, index) => {
      const count = omNumber(row[spec.fieldIndex]);
      const raw = count == null ? null : diverging && i === 0 ? -count : count;
      const value = percent && raw != null ? (total[index] > 0 ? raw / total[index] * 100 : 0) : raw;
      return { value, count };
    });
    return {
      name: spec.name,
      type: isLine ? 'line' : 'bar',
      yAxisIndex: spec.yAxisIndex ?? 0,
      stack: isLine ? undefined : spec.stack ?? stack,
      data,
      smooth: isLine && Boolean(config.smooth),
      symbolSize: isLine ? 5 : undefined,
      barWidth: isLine ? undefined : config.barWidth,
      barMaxWidth: isLine ? undefined : 52,
      showBackground: !isLine && !!config.showBackground,
      backgroundStyle: { color: '#eef2f8', borderRadius: 4 },
      areaStyle: isLine && (config.showArea || component.type === 'combo-chart') ? { color, opacity: 0.13 } : undefined,
      itemStyle: { color, borderRadius: isLine || stack || spec.stack ? 0 : horizontal ? [0, 4, 4, 0] : [4, 4, 0, 0] },
      label: {
        show: labelStrategy === 'all' || (labelStrategy === 'first' && i === 0),
        position: stack ? 'inside' : horizontal ? 'right' : 'top',
        color: stack ? '#fff' : omChartInk,
        fontSize: config.seriesLabelFontSize ?? 11,
        formatter: ({ data: point }) => {
          if (point.count === 0 || point.count == null || (percent && point.value < 9)) return '';
          return percent ? String(Math.round(point.value)) + '%' : omDisplayedNumber(point.count);
        },
      },
      labelLayout: { hideOverlap: true },
    };
  });
  return {
    color: colors,
    legend: showLegend,
    grid: {
      top: config.chartPaddingTop ?? (showLegend.show ? 33 : 17),
      bottom: config.chartPaddingBottom ?? 16,
      left: config.chartPaddingLeft ?? 14,
      right: config.chartPaddingRight ?? (horizontal ? 37 : 23),
      containLabel: true,
    },
    xAxis: horizontal ? valueAxes[0] : categoryAxis,
    yAxis: horizontal ? categoryAxis : valueAxes,
    tooltip: {
      trigger: 'axis',
      renderMode: 'richText',
      axisPointer: { type: horizontal || component.type === 'bar-chart' ? 'shadow' : 'line' },
      formatter: points => [
        points[0]?.name ?? '',
        ...points.map(({ data, seriesName }) => {
          const value = omDisplayedNumber(data?.count);
          return seriesName + '  ' + value + (percent && data?.value != null ? '（' + data.value.toFixed(1) + '%）' : '');
        }),
      ].join('\n'),
    },
    series,
  };
}

function omAppend(parent, tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text != null) node.textContent = String(text);
  parent.append(node);
  return node;
}

function omTree(node, component, config, header, rows, colors) {
  const depth = Math.max(1, header.length - 1);
  const roots = new Map();
  for (const row of rows) {
    let branch = roots;
    for (let i = 0; i < depth; i++) {
      const label = String(row[i] ?? '').trim();
      if (!label) break;
      if (!branch.has(label)) branch.set(label, { label, children: new Map() });
      branch = branch.get(label).children;
    }
  }
  const forest = Array.from(roots.values());
  const leafCount = branch => branch.children.size
    ? Array.from(branch.children.values()).reduce((sum, child) => sum + leafCount(child), 0) : 1;
  const leaves = forest.reduce((sum, branch) => sum + leafCount(branch), 0);
  if (!leaves) return;

  const width = component.width;
  const height = component.height;
  const padding = height <= 160 ? 12 : 20;
  const columnWidth = (width - padding * 2) / depth;
  const rowHeight = (height - padding * 2) / leaves;
  const labelHeight = Math.min(rowHeight - 3, height <= 160 ? 29 : 34);
  const deviceRatio = Math.min(window.devicePixelRatio || 1, 2);
  const canvas = omAppend(node, 'canvas', 'om-tree-links');
  canvas.width = Math.round(width * deviceRatio);
  canvas.height = Math.round(height * deviceRatio);
  canvas.style.width = width + 'px';
  canvas.style.height = height + 'px';
  canvas.setAttribute('aria-hidden', 'true');
  const ctx = canvas.getContext('2d');
  ctx.scale(deviceRatio, deviceRatio);
  ctx.lineWidth = height <= 160 ? 1.2 : 1.5;

  let leafIndex = 0;
  function place(branch, level, color) {
    const children = Array.from(branch.children.values()).map((child, i) =>
      place(child, level + 1, level === 0 ? colors[i % colors.length] : color));
    const y = children.length
      ? children.reduce((sum, child) => sum + child.y, 0) / children.length
      : padding + (leafIndex++ + 0.5) * rowHeight;
    const x = padding + level * columnWidth;
    const labelWidth = columnWidth * (children.length ? 0.72 : 1) - 4;
    for (const child of children) {
      ctx.beginPath();
      ctx.moveTo(x + labelWidth, y);
      const mid = (x + labelWidth + child.x) / 2;
      ctx.bezierCurveTo(mid, y, mid, child.y, child.x, child.y);
      ctx.strokeStyle = child.color;
      ctx.globalAlpha = 0.58;
      ctx.stroke();
    }
    const label = omAppend(node, 'span', 'om-tree-label' + (children.length ? ' om-tree-branch' : ''), branch.label);
    label.title = branch.label;
    Object.assign(label.style, {
      left: x + 'px',
      top: (y - labelHeight / 2) + 'px',
      width: labelWidth + 'px',
      fontSize: (config.seriesLabelFontSize ?? 13) + 'px',
      height: labelHeight + 'px',
      lineHeight: (labelHeight - 2) + 'px',
    });
    label.style.setProperty('--branch-color', color);
    return { x, y, color };
  }
  forest.forEach((branch, i) => place(branch, 0, colors[i % colors.length]));
}

function omGantt(node, component, config, header, rows, colors) {
  const settings = config.annualGantt ?? {};
  const fields = {
    project: '项目',
    task: '阶段事项',
    start: '开始月份',
    finish: '验收月份',
  };
  const byField = (row, field) => row[header.indexOf(field)];
  const columns = (settings.columns ?? []).filter(column => !column.hidden && header.includes(column.field));
  if (!columns.length) columns.push({ field: fields.task, width: component.width < 760 ? 172 : 230 });
  const groups = new Map();
  for (const row of rows) {
    const project = String(byField(row, fields.project) ?? '其他');
    const start = omNumber(byField(row, fields.start));
    const finish = omNumber(byField(row, fields.finish));
    if (!Number.isInteger(start) || start < 1 || start > 12) continue;
    if (!groups.has(project)) groups.set(project, []);
    groups.get(project).push({ row, start, finish });
  }
  const fixedWidth = columns.reduce((sum, column) => sum + (column.width ?? 130), 0);
  const leftFont = settings.taskFontSize ?? 13;
  const monthFont = settings.monthFontSize ?? 13;
  const monthWidth = settings.viewMode === 'scroll' ? settings.monthWidth ?? 86 : Math.max(24, monthFont * 2.5 + 6);
  const rowHeight = Math.max(settings.rowHeight ?? 23, Math.ceil(leftFont * 1.15 + 2));
  const headerHeight = Math.max(26, Math.ceil(Math.max(leftFont, monthFont) * 1.15 + 4));
  const barHeight = Math.min(settings.barHeight ?? 12, rowHeight - 4);

  node.classList.add('om-gantt');
  node.style.setProperty('--og-left-font', leftFont + 'px');
  node.style.setProperty('--og-month-font', monthFont + 'px');
  node.style.setProperty('--og-columns', columns.map(column => (column.width ?? 130) + 'px').join(' '));
  node.style.setProperty('--og-fixed-width', fixedWidth + 'px');
  node.style.setProperty('--og-row-height', rowHeight + 'px');
  node.style.setProperty('--og-head-height', headerHeight + 'px');
  node.style.setProperty('--og-group-height', Math.max(22, Math.ceil(leftFont * 1.15 + 4)) + 'px');
  node.style.setProperty('--og-bar-height', barHeight + 'px');

  const scroller = omAppend(node, 'div', 'om-gantt-scroll');
  scroller.tabIndex = 0;
  scroller.setAttribute('aria-label', '年度甘特图，滚动查看月份和事项');
  const grid = omAppend(scroller, 'div', 'om-gantt-grid');
  grid.style.minWidth = (fixedWidth + 12 * monthWidth) + 'px';
  if (settings.viewMode === 'scroll') grid.style.width = grid.style.minWidth;
  const heading = omAppend(grid, 'div', 'om-gantt-row om-gantt-heading');
  const columnHead = omAppend(heading, 'div', 'om-gantt-fixed');
  for (const column of columns) omAppend(columnHead, 'span', 'om-gantt-cell', column.title || column.field);
  const months = omAppend(heading, 'div', 'om-gantt-months');
  for (let month = 1; month <= 12; month++) omAppend(months, 'span', '', month + ' 月');
  let groupIndex = 0;
  for (const [project, tasks] of groups) {
    const color = settings.projectColors?.[project] ?? colors[groupIndex % colors.length];
    groupIndex++;
    const groupRow = omAppend(grid, 'div', 'om-gantt-row om-gantt-group');
    const groupLabel = omAppend(groupRow, 'div', 'om-gantt-fixed om-gantt-group-name');
    const control = omAppend(groupLabel, settings.collapsible ? 'button' : 'span', '', project + '  ' + tasks.length + ' 项');
    const groupTasks = omAppend(grid, 'div', 'om-gantt-group-tasks');
    if (settings.collapsible) {
      control.type = 'button';
      groupTasks.hidden = Boolean(settings.defaultCollapsed);
      control.setAttribute('aria-expanded', String(!groupTasks.hidden));
      control.addEventListener('click', () => {
        groupTasks.hidden = !groupTasks.hidden;
        control.setAttribute('aria-expanded', String(!groupTasks.hidden));
      });
    }
    for (const { row, start, finish } of tasks) {
      const task = String(byField(row, fields.task) ?? '');
      const taskRow = omAppend(groupTasks, 'div', 'om-gantt-row om-gantt-task');
      const labels = omAppend(taskRow, 'div', 'om-gantt-fixed');
      for (const column of columns) {
        const cell = omAppend(labels, 'span', 'om-gantt-cell', byField(row, column.field));
        cell.title = cell.textContent;
      }
      const tracking = omAppend(taskRow, 'div', 'om-gantt-track');
      const accepted = Number.isInteger(finish) && finish >= start && finish <= 12;
      const tooltip = [project + ' · ' + task, start + ' 月开始',
        accepted ? finish + ' 月验收' : '进行中',
        ...(settings.tooltipFields ?? []).filter(field => byField(row, field) != null)
          .map(field => field + ' ' + byField(row, field))].join('\n');
      tracking.title = tooltip;
      const addBar = (first, end, status, text) => {
        const bar = omAppend(tracking, 'span', 'om-gantt-bar om-gantt-' + status, text);
        bar.style.gridColumn = first + ' / ' + end;
        bar.style.setProperty('--og-color', settings.colors?.[status] ?? color);
      };
      if (accepted && finish > start) addBar(start, finish, 'implementation');
      if (accepted) addBar(finish, finish + 1, 'acceptance');
      else addBar(start, 13, 'ongoing', '进行中');
    }
  }
  const legend = omAppend(node, 'div', 'om-gantt-key');
  for (const [color, label] of [['#b9caef', '实施'], ['#4169cb', '验收'], ['#99acc8', '进行中']]) {
    const item = omAppend(legend, 'span');
    const mark = omAppend(item, 'i');
    mark.style.background = color;
    omAppend(item, 'span', '', label);
  }
}

function omChartStyles() {
  if (document.getElementById('om-chart-styles')) return;
  const style = omAppend(document.head, 'style');
  style.id = 'om-chart-styles';
  style.textContent = `
    .om-tree-links,.om-tree-label{position:absolute;pointer-events:none}
    .om-tree-label{--branch-color:#4169cb;box-sizing:border-box;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:#273b56;padding:0 6px 0 10px;border-radius:5px;pointer-events:auto}
    .om-tree-label::before{content:"";position:absolute;left:1px;top:calc(50% - 3px);width:6px;height:6px;border-radius:50%;background:var(--branch-color)}
    .om-tree-branch{padding-left:8px;background:#f2f6fc;border:1px solid var(--branch-color);font-weight:600}
    .om-tree-branch::before{display:none}
    .om-gantt{display:flex;flex-direction:column;color:#203454;line-height:1.15}
    .om-gantt-scroll{min-height:0;flex:1;overflow:auto;overscroll-behavior:contain}
    .om-gantt-grid{width:100%}
    .om-gantt-row{display:grid;grid-template-columns:var(--og-fixed-width) minmax(0,1fr)}
    .om-gantt-fixed{position:sticky;left:0;z-index:1;display:grid;grid-template-columns:var(--og-columns);align-items:center;background:#fff;box-shadow:1px 0 #dbe7f5;min-width:0;font-size:var(--og-left-font)}
    .om-gantt-heading,.om-gantt-group,.om-gantt-heading .om-gantt-fixed,.om-gantt-group .om-gantt-fixed{background:#e9f1fb}
    .om-gantt-heading{position:sticky;top:0;z-index:3;height:var(--og-head-height);font-weight:650}
    .om-gantt-months,.om-gantt-track{display:grid;grid-template-columns:repeat(12,minmax(0,1fr));align-items:center}
    .om-gantt-months{font-size:var(--og-month-font);text-align:center;white-space:nowrap}
    .om-gantt-cell{padding:0 8px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .om-gantt-group-name{display:flex;align-items:center;height:var(--og-group-height);padding:0 8px;font-weight:650;white-space:nowrap}
    .om-gantt-group-name button{font:inherit;color:inherit;border:0;background:transparent;cursor:pointer;padding:0;text-align:left}
    .om-gantt-group-name button::before{content:"▾ ";color:#4169cb}
    .om-gantt-group-name button[aria-expanded="false"]::before{content:"▸ "}
    .om-gantt-task{height:var(--og-row-height);border-bottom:1px solid #e3edf9}
    .om-gantt-task .om-gantt-cell:first-child{padding-left:16px}
    .om-gantt-track{background-image:linear-gradient(to right,#e3edf9 1px,transparent 1px);background-size:calc(100% / 12) 100%}
    .om-gantt-bar{grid-row:1;height:var(--og-bar-height);border-radius:3px;margin:0 1px;background:var(--og-color)}
    .om-gantt-implementation{opacity:.31}
    .om-gantt-ongoing{background:transparent;border:1px dashed var(--og-color);font-size:10px;line-height:calc(var(--og-bar-height) - 2px);white-space:nowrap;overflow:hidden;text-align:center}
    .om-gantt-key{display:flex;gap:13px;padding:5px 8px 2px;color:#4b6181;font-size:11px}
    .om-gantt-key>span{display:inline-flex;align-items:center;gap:5px}
    .om-gantt-key i{display:block;width:13px;height:7px;border-radius:2px}
    .om-chart-empty{display:grid;place-items:center;height:100%;color:#64748b;font-size:13px}
  `;
}

function renderOmChart(node, component, chartInstances) {
  const config = component.config ?? {};
  const header = Array.isArray(config.header) ? config.header : [];
  const rows = Array.isArray(config.data) ? config.data : [];
  const colors = Array.isArray(config.seriesColors) && config.seriesColors.length ? config.seriesColors : omPalette;
  omChartStyles();
  if (!header.length || !rows.length) {
    omAppend(node, 'span', 'om-chart-empty', '暂无数据');
    return;
  }
  if (component.type === 'gantt-chart') {
    omGantt(node, component, config, header, rows, colors);
    return;
  }
  if (component.type === 'tree-chart') {
    omTree(node, component, config, header, rows, colors);
    return;
  }
  const chart = window.echarts.init(node, null, {
    renderer: 'canvas',
    width: component.width,
    height: component.height,
    devicePixelRatio: Math.min(window.devicePixelRatio || 1, 2),
  });
  chartInstances.push(chart);
  const option = component.type === 'pie-chart'
    ? omPieOption(component, config, rows, colors)
    : omAxisChartOption(component, config, header, rows, colors);
  chart.setOption({ animation: false, textStyle: { fontFamily: 'system-ui, sans-serif' }, ...option });
}
