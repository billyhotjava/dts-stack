/* The offline preview reads the same hydrated component data as the DTS export. */
/* A themed build (h5/v2) sets window.OM_THEME before this script; the default build leaves it unset. */
const omTheme = window.OM_THEME ?? {};
const omPalette = omTheme.palette ?? ['#4169cb', '#217b71', '#7656bd', '#6491ed'];
const omChartInk = omTheme.ink ?? '#354967';
const omChartStrong = omTheme.strong ?? '#17345b';
const omChartMuted = omTheme.muted ?? '#5a6e8b';
const omChartLine = omTheme.line ?? '#e3ebf5';
const omChartGrid = omTheme.grid ?? '#e7edf6';
const omSeriesTones = omTheme.seriesTones ?? {
  '#4169cb': '#315fc9',
  '#217b71': '#17786e',
  '#7656bd': '#6b50b7',
  '#6491ed': '#5585e5',
  '#6148ab': '#6147aa',
  '#146a5e': '#147167',
  '#2d55ac': '#315cbd',
  '#9eb6eb': '#9ab4ee',
  '#ad96cf': '#ad99d7',
};
const omTooltipStyle = omTheme.tooltip ?? {
  renderMode: 'richText',
  confine: true,
  backgroundColor: '#1a2d4e',
  borderWidth: 0,
  borderRadius: 8,
  padding: [9, 12],
  shadowColor: 'rgba(21,45,80,.16)',
  shadowBlur: 14,
  textStyle: { color: '#f6f9ff', fontSize: 13, lineHeight: 21 },
};

function omSeriesTone(color) {
  return omSeriesTones[String(color).toLowerCase()] ?? color;
}

/* h5/v2 sets OM_THEME.bars: { base, tip, radius, gap, track, barMaxWidth } for softer, rounded bars. */
const omBars = omTheme.bars;

function omBarFill(color, horizontal, reverse) {
  if (omBars) {
    /* Lighter next to the axis, deeper at the bar end. */
    const base = window.echarts.color.lift(color, omBars.base);
    const tip = window.echarts.color.lift(color, omBars.tip);
    const [start, end] = horizontal !== Boolean(reverse) ? [base, tip] : [tip, base];
    return {
      type: 'linear', x: 0, y: 0, x2: horizontal ? 1 : 0, y2: horizontal ? 0 : 1,
      colorStops: [{ offset: 0, color: start }, { offset: 1, color: end }],
    };
  }
  const highlight = window.echarts.color.lift(color, .07);
  return {
    type: 'linear', x: 0, y: 0, x2: horizontal ? 1 : 0, y2: horizontal ? 0 : 1,
    colorStops: [{ offset: 0, color: reverse ? color : highlight }, { offset: 1, color: reverse ? highlight : color }],
  };
}

function omLuminance(color) {
  const [r, g, b, alpha = 1] = window.echarts.color.parse(color) ?? [255, 255, 255];
  const linear = channel => {
    const level = (channel * alpha + 255 * (1 - alpha)) / 255;
    return level <= .04045 ? level / 12.92 : ((level + .055) / 1.055) ** 2.4;
  };
  return .2126 * linear(r) + .7152 * linear(g) + .0722 * linear(b);
}

function omInsideLabelColor(fill) {
  if (omTheme.insideLabel !== 'auto') return omTheme.insideLabel ?? '#fff';
  const backgrounds = (fill.colorStops?.map(stop => stop.color) ?? [fill]).map(omLuminance);
  const contrast = (text, background) => (Math.max(text, background) + .05) / (Math.min(text, background) + .05);
  const minContrast = text => Math.min(...backgrounds.map(background => contrast(text, background)));
  const whiteContrast = minContrast(1);
  const darkContrast = minContrast(omLuminance(omChartStrong));
  const best = Math.max(whiteContrast, darkContrast);
  const deeperInk = '#0b1220';
  if (best < 4.5 && minContrast(omLuminance(deeperInk)) > best) return deeperInk;
  return whiteContrast >= darkContrast ? '#fff' : omChartStrong;
}

function omNumber(value) {
  if (value == null || String(value).trim() === '') return null;
  const number = Number(String(value).replace(/[,%]/g, ''));
  return Number.isFinite(number) ? number : null;
}

function omDisplayedNumber(value) {
  return value == null ? '—' : Number(value.toFixed(1)).toLocaleString('zh-CN');
}

function omCompleteSum(values) {
  return values.includes(null) ? null : values.reduce((sum, value) => sum + value, 0);
}

function omLegend(config, visible) {
  const placement = config.legendPosition ?? 'top';
  return {
    show: config.legendDisplay === 'show' || (config.legendDisplay !== 'hide' && visible),
    [placement === 'bottom' ? 'bottom' : 'top']: 3,
    textStyle: { color: omChartInk, fontWeight: 500, fontSize: config.legendFontSize ?? 12 },
    itemGap: 15,
    itemWidth: 14,
    itemHeight: 7,
  };
}

function omUnit(label) {
  const match = /[（(]([^）)]+)[）)]\s*$/.exec(String(label ?? ''));
  return match ? match[1] : '';
}

/* Donuts name each slice and show the total in the middle, so edited values never need re-labelling. */
function omPieOption(component, config, header, rows, colors) {
  const showLabel = config.seriesLabelPosition !== 'none';
  const unit = omUnit(header[1]);
  const size = Math.min(component.width, component.height);
  const radius = showLabel ? 0.34 * size : Math.min(0.39 * size, 0.31 * size * (config.chartScalePercent ?? 100) / 100);
  const data = rows.map(row => ({ name: String(row[0] ?? ''), value: omNumber(row[1]) }));
  const total = data.reduce((sum, item) => sum + (item.value ?? 0), 0);
  const share = percent => Math.round(percent) + '%';
  return {
    color: colors.map(omSeriesTone),
    legend: { show: false },
    title: {
      text: omDisplayedNumber(total),
      subtext: unit ? '合计（' + unit + '）' : '合计',
      left: 'center',
      top: 'middle',
      itemGap: 3,
      textStyle: { color: omChartStrong, fontSize: Math.round(Math.max(18, Math.min(34, radius * 0.34))), fontWeight: 750 },
      subtextStyle: { color: omChartMuted, fontSize: radius < 70 ? 11 : 13, fontWeight: 500 },
    },
    tooltip: {
      ...omTooltipStyle,
      trigger: 'item',
      formatter: ({ name, value, percent }) => name + '\n' + omDisplayedNumber(value) + unit + '（' + share(percent) + '）',
    },
    series: [{
      type: 'pie',
      radius: [radius * .72, radius],
      center: ['50%', '50%'],
      startAngle: 90,
      stillShowZeroSum: false,
      itemStyle: { borderColor: '#fff', borderWidth: 3, borderRadius: config.pieBorderRadius ?? 6 },
      label: {
        show: showLabel,
        position: 'outside',
        formatter: ({ name, value, percent }) => '{name|' + name + '}\n{value|' + omDisplayedNumber(value) + unit + ' · ' + share(percent) + '}',
        rich: {
          name: { color: omChartInk, fontSize: config.seriesLabelFontSize ?? 13, fontWeight: 600, lineHeight: 20 },
          value: { color: omChartMuted, fontSize: Math.max(11, (config.seriesLabelFontSize ?? 13) - 1), lineHeight: 18 },
        },
      },
      labelLine: { length: 10, length2: 14, lineStyle: { color: '#b8c6dc' } },
      emphasis: { scaleSize: 4 },
      labelLayout: { hideOverlap: true },
      data,
    }],
  };
}

function omAxisChartOption(component, config, header, rows, colors) {
  colors = colors.map(omSeriesTone);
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
  const totals = percent ? rows.map(row => omCompleteSum(descriptors.map(spec => omNumber(row[spec.fieldIndex])))) : [];
  const axisConfig = horizontal ? [config.xAxis] : Array.isArray(config.yAxis) ? config.yAxis : [config.yAxis];
  const labelStrategy = config.showSeriesLabel === false ? 'none' : config.axisSeriesLabelStrategy ?? 'all';
  const showLegend = omLegend(config, descriptors.length > 1);
  const integerAxis = index => descriptors
    .filter(spec => (horizontal ? 0 : spec.yAxisIndex ?? 0) === index)
    .every(spec => rows.every(row => {
      const value = omNumber(row[spec.fieldIndex]);
      return value == null || Number.isInteger(value);
    }));
  const valueAxes = axisConfig.map((axis = {}, i) => ({
    type: 'value',
    name: axis.name ?? '',
    nameTextStyle: { color: omChartMuted, fontSize: Math.max(10, fontSize - 1), fontWeight: 500 },
    min: percent ? 0 : axis.min == null ? undefined : ({ min }) => Math.min(axis.min, Math.floor(min)),
    max: percent ? 100 : axis.max == null ? undefined : ({ max }) => Math.max(axis.max, Math.ceil(max)),
    show: axis.show !== false,
    minInterval: percent ? 20 : integerAxis(i) ? 1 : undefined,
    axisLabel: {
      color: omChartMuted,
      fontSize,
      margin: 10,
      formatter: percent ? '{value}%' : diverging ? value => String(Math.abs(value)) : undefined,
    },
    axisLine: { show: false },
    axisTick: { show: false },
    splitLine: { show: i === 0, lineStyle: { color: omChartGrid, type: omTheme.gridType ?? 'solid' } },
  }));
  const categoryAxis = {
    type: 'category',
    data: categories,
    axisTick: { show: false },
    axisLine: { lineStyle: { color: omChartLine } },
    axisLabel: {
      color: omChartInk,
      fontSize,
      margin: 10,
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
    /* A running total only needs its end value; per-point labels collide with the bars below. */
    const lastOnly = isLine && component.type === 'combo-chart' && String(spec.name).includes('累计');
    const lastIndex = rows.reduce((last, row, index) => omNumber(row[spec.fieldIndex]) == null ? last : index, -1);
    const color = colors[i % colors.length];
    const fill = isLine ? color : omBarFill(color, horizontal, diverging && i === 0);
    const data = rows.map((row, index) => {
      const count = omNumber(row[spec.fieldIndex]);
      const raw = count == null ? null : diverging && i === 0 ? -count : count;
      const value = percent ? (totals[index] > 0 && raw != null ? raw / totals[index] * 100 : null) : raw;
      return { value, count };
    });
    return {
      name: spec.name,
      type: isLine ? 'line' : 'bar',
      yAxisIndex: spec.yAxisIndex ?? 0,
      stack: isLine ? undefined : spec.stack ?? stack,
      data,
      smooth: isLine && Boolean(config.smooth),
      symbol: isLine ? 'circle' : undefined,
      symbolSize: isLine ? 6 : undefined,
      barWidth: isLine ? undefined : config.barWidth,
      barMaxWidth: isLine ? undefined : omBars?.barMaxWidth ?? 46,
      barGap: isLine ? undefined : omBars?.gap,
      showBackground: !isLine && !!config.showBackground,
      backgroundStyle: { color: omBars?.track ?? '#f2f5fb', borderRadius: omBars?.radius ?? 5 },
      areaStyle: isLine && (config.showArea || component.type === 'combo-chart') ? {
        color: {
          type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
          colorStops: [
            { offset: 0, color: window.echarts.color.modifyAlpha(color, .19) },
            { offset: 1, color: window.echarts.color.modifyAlpha(color, .025) },
          ],
        },
      } : undefined,
      lineStyle: isLine ? { width: 2.6 } : undefined,
      itemStyle: {
        color: fill,
        borderColor: isLine || (omBars && (stack || spec.stack)) ? '#fff' : undefined,
        borderWidth: isLine ? 1.25 : omBars && (stack || spec.stack) ? 1 : 0,
        borderRadius: isLine || stack || spec.stack ? 0 : omBars?.radius ?? (horizontal ? [0, 5, 5, 0] : [5, 5, 0, 0]),
      },
      label: {
        show: labelStrategy === 'all' || (labelStrategy === 'first' && i === 0),
        position: isLine ? 'top' : stack || spec.stack ? 'inside' : horizontal ? 'right' : 'top',
        distance: isLine ? 7 : 5,
        color: isLine ? omTheme.lineLabel ?? window.echarts.color.lift(color, -.25) : stack || spec.stack ? omInsideLabelColor(fill) : omChartInk,
        textBorderColor: isLine ? '#fff' : undefined,
        textBorderWidth: isLine ? 3 : 0,
        fontWeight: 600,
        fontSize: config.seriesLabelFontSize ?? 11,
        formatter: ({ data: point, dataIndex }) => {
          if (lastOnly && dataIndex !== lastIndex) return '';
          if (point.count === 0 || point.count == null || (percent && (point.value == null || point.value < 9))) return '';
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
      ...omTooltipStyle,
      trigger: 'axis',
      axisPointer: {
        type: horizontal || component.type === 'bar-chart' ? 'shadow' : 'line',
        lineStyle: { color: '#9aafce', type: 'dashed' },
        shadowStyle: { color: 'rgba(48,92,176,.055)' },
      },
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

function omFill(template, values) {
  return String(template).replace(/\{(\w+)\}/g, (_, key) => values[key] ?? '');
}

/*
 * Columns before the last one are tree levels (config.treeDepth may stop earlier); the last column is
 * summed into {total}. Optional notes: treeRootNote / treeBranchNote ({children}, {total}) and
 * treeLeafNote (a column index) shown through treeLeafNoteFormat ({note}).
 */
function omTree(node, component, config, header, rows, colors) {
  colors = colors.map(omSeriesTone);
  const card = omTheme.treeStyle === 'card';
  const depth = Math.max(1, config.treeDepth ?? header.length - 1);
  const valueColumn = header.length - 1;
  const roots = new Map();
  for (const row of rows) {
    let branch = roots;
    for (let i = 0; i < depth; i++) {
      const label = String(row[i] ?? '').trim();
      if (!label) break;
      if (!branch.has(label)) branch.set(label, { label, children: new Map(), total: 0 });
      const item = branch.get(label);
      item.total += omNumber(row[valueColumn]) ?? 0;
      if (i === depth - 1 && config.treeLeafNote != null) item.note = row[config.treeLeafNote];
      branch = item.children;
    }
  }
  const forest = Array.from(roots.values());
  const leafCount = branch => branch.children.size
    ? Array.from(branch.children.values()).reduce((sum, child) => sum + leafCount(child), 0) : 1;
  const leaves = forest.reduce((sum, branch) => sum + leafCount(branch), 0);
  if (!leaves) return;

  if (card) node.classList.add('om-tree--card');
  const width = component.width;
  const height = component.height;
  const compact = height <= 160;
  const padding = compact ? 12 : 20;
  const columnWidth = (width - padding * 2) / depth;
  const rowHeight = (height - padding * 2) / leaves;
  const labelHeight = Math.min(rowHeight - 3, compact ? 29 : card ? 40 : 34);
  const fontSize = Math.max(10, Math.min(config.seriesLabelFontSize ?? 13, labelHeight - 6));
  const deviceRatio = Math.min(window.devicePixelRatio || 1, 2);
  const canvas = omAppend(node, 'canvas', 'om-tree-links');
  canvas.width = Math.round(width * deviceRatio);
  canvas.height = Math.round(height * deviceRatio);
  canvas.style.width = width + 'px';
  canvas.style.height = height + 'px';
  canvas.setAttribute('aria-hidden', 'true');
  const ctx = canvas.getContext('2d');
  ctx.scale(deviceRatio, deviceRatio);
  ctx.lineWidth = compact ? 1.15 : card ? 2 : 1.65;

  let leafIndex = 0;
  function place(branch, level, color) {
    const children = Array.from(branch.children.values()).map((child, i) =>
      place(child, level + 1, level === 0 ? colors[i % colors.length] : color));
    const y = children.length
      ? children.reduce((sum, child) => sum + child.y, 0) / children.length
      : padding + (leafIndex++ + 0.5) * rowHeight;
    const x = padding + level * columnWidth;
    const maxWidth = columnWidth * (children.length ? 0.72 : 1) - 4;
    const style = level === 0 ? ' om-tree-root' : children.length ? ' om-tree-branch' : ' om-tree-leaf';
    const label = omAppend(node, 'span', 'om-tree-label' + style);
    const values = { children: children.length, total: omDisplayedNumber(branch.total), note: branch.note ?? '' };
    const leafNote = !children.length && branch.note != null && String(branch.note).trim() !== ''
      ? omFill(config.treeLeafNoteFormat ?? '{note}', values) : '';
    if (leafNote) omAppend(label, 'span', 'om-tree-note', leafNote + ' · ');
    omAppend(label, 'span', 'om-tree-text', branch.label);
    const note = level === 0 && children.length ? config.treeRootNote : level > 0 && children.length ? config.treeBranchNote : null;
    if (note) omAppend(label, 'span', 'om-tree-note', omFill(note, values));
    label.title = label.textContent;
    const boxHeight = card && level === 0 && note ? Math.min(labelHeight * 1.6, rowHeight * 2 - 6) : labelHeight;
    Object.assign(label.style, {
      left: x + 'px',
      top: (y - boxHeight / 2) + 'px',
      fontSize: fontSize + 'px',
      height: boxHeight + 'px',
    });
    if (card) label.style.maxWidth = maxWidth + 'px';
    else Object.assign(label.style, { width: maxWidth + 'px', lineHeight: (labelHeight - 2) + 'px' });
    label.style.setProperty('--branch-color', color);
    label.style.setProperty('--branch-wash', window.echarts.color.modifyAlpha(color, card ? .18 : .07));
    const right = x + (card ? label.offsetWidth : maxWidth);
    for (const child of children) {
      ctx.beginPath();
      ctx.moveTo(right, y);
      const mid = (right + child.x) / 2;
      ctx.bezierCurveTo(mid, y, mid, child.y, child.x, child.y);
      ctx.strokeStyle = child.color;
      ctx.globalAlpha = card ? .62 : .46;
      ctx.stroke();
    }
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
  /* h5/v2 shows the project as the first column, so rows get the height group header rows would take. */
  const grouped = omTheme.ganttGroupColumn === true;
  if (grouped) columns.unshift({ field: fields.project, width: settings.projectColumnWidth ?? 112 });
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
  const headerHeight = Math.max(26, Math.ceil(Math.max(leftFont, monthFont) * 1.15 + 4));
  const groupHeight = Math.max(22, Math.ceil(leftFont * 1.15 + 4));
  const taskCount = Array.from(groups.values()).reduce((sum, tasks) => sum + tasks.length, 0);
  let rowHeight = Math.max(settings.rowHeight ?? 23, Math.ceil(leftFont * 1.15 + 2));
  if (settings.viewMode !== 'scroll' && taskCount) {
    /* Extra tasks shrink the rows first, so a wall display still shows the whole year plan. */
    const fitted = Math.floor((component.height - headerHeight - (grouped ? 0 : groups.size * groupHeight + 28)) / taskCount);
    rowHeight = Math.max(18, Math.min(rowHeight, fitted));
  }
  const barHeight = Math.min(settings.barHeight ?? 12, rowHeight - 4);

  node.classList.add('om-gantt');
  if (grouped) node.classList.add('om-gantt--grouped');
  node.style.setProperty('--og-left-font', leftFont + 'px');
  node.style.setProperty('--og-month-font', monthFont + 'px');
  node.style.setProperty('--og-columns', columns.map(column => (column.width ?? 130) + 'px').join(' '));
  node.style.setProperty('--og-fixed-width', fixedWidth + 'px');
  node.style.setProperty('--og-row-height', rowHeight + 'px');
  node.style.setProperty('--og-head-height', headerHeight + 'px');
  node.style.setProperty('--og-group-height', groupHeight + 'px');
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
    const color = omSeriesTone(settings.projectColors?.[project] ?? colors[groupIndex % colors.length]);
    groupIndex++;
    let groupTasks = grid;
    if (!grouped) {
      const groupRow = omAppend(grid, 'div', 'om-gantt-row om-gantt-group');
      groupRow.style.setProperty('--og-project', color);
      const groupLabel = omAppend(groupRow, 'div', 'om-gantt-fixed om-gantt-group-name');
      const control = omAppend(groupLabel, settings.collapsible ? 'button' : 'span', '', project + '  ' + tasks.length + ' 项');
      groupTasks = omAppend(grid, 'div', 'om-gantt-group-tasks');
      if (settings.collapsible) {
        control.type = 'button';
        groupTasks.hidden = Boolean(settings.defaultCollapsed);
        control.setAttribute('aria-expanded', String(!groupTasks.hidden));
        control.addEventListener('click', () => {
          groupTasks.hidden = !groupTasks.hidden;
          control.setAttribute('aria-expanded', String(!groupTasks.hidden));
        });
      }
    }
    for (const [taskIndex, { row, start, finish }] of tasks.entries()) {
      const task = String(byField(row, fields.task) ?? '');
      const lead = grouped && taskIndex === 0 ? ' om-gantt-task--lead' : '';
      const taskRow = omAppend(groupTasks, 'div', 'om-gantt-row om-gantt-task' + lead);
      taskRow.style.setProperty('--og-project', color);
      const labels = omAppend(taskRow, 'div', 'om-gantt-fixed');
      for (const column of columns) {
        const text = grouped && column.field === fields.project ? (taskIndex === 0 ? project : '') : byField(row, column.field);
        const cell = omAppend(labels, 'span', 'om-gantt-cell', text);
        cell.title = grouped && column.field === fields.project ? project : cell.textContent;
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
  for (const [color, label] of omTheme.ganttKey ?? [['#bed0f6', '实施'], ['#315fc9', '验收'], ['#7c94bd', '进行中']]) {
    const item = omAppend(legend, 'span');
    const mark = omAppend(item, 'i');
    if (label === '进行中') mark.style.border = '1px dashed ' + color;
    else mark.style.background = color;
    omAppend(item, 'span', '', label);
  }
}

/* Value + unit split out of a header such as "审批办结（单）". */
function omHeading(label) {
  const match = /^(.*?)\s*[（(]([^）)]+)[）)]\s*$/.exec(String(label ?? ''));
  return match ? [match[1], match[2]] : [String(label ?? ''), ''];
}

function omRingSvg(parent, ratio, color, size, stroke) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 ' + size + ' ' + size);
  svg.setAttribute('width', size);
  svg.setAttribute('height', size);
  const r = (size - stroke) / 2;
  const circumference = 2 * Math.PI * r;
  for (const [className, length] of [['om-ring-track', circumference], ['om-ring-value', circumference * Math.max(0, Math.min(1, ratio))]]) {
    const circle = document.createElementNS(ns, 'circle');
    circle.setAttribute('class', className);
    circle.setAttribute('cx', size / 2);
    circle.setAttribute('cy', size / 2);
    circle.setAttribute('r', r);
    circle.setAttribute('stroke-width', stroke);
    circle.setAttribute('stroke-dasharray', length + ' ' + circumference);
    circle.setAttribute('transform', 'rotate(-90 ' + size / 2 + ' ' + size / 2 + ')');
    if (className === 'om-ring-value') circle.setAttribute('stroke', color);
    svg.append(circle);
  }
  parent.append(svg);
}

/*
 * One progress ring per value column of the config.ringRow row (default: the first row), out of
 * config.ringMax (default 100). The other rows are listed under each ring.
 */
function omRings(node, component, config, header, rows, colors) {
  const summary = rows.find(row => row[0] === config.ringRow) ?? rows[0];
  const others = rows.filter(row => row !== summary);
  const max = config.ringMax ?? 100;
  const suffix = config.ringSuffix ?? '';
  const columns = header.map((_, index) => index).slice(1);
  const size = Math.min(Math.floor(component.width / columns.length) - 36, component.height - 46 - others.length * 24, 170);
  node.classList.add('om-rings');
  columns.forEach((column, index) => {
    const color = colors[index % colors.length];
    const item = omAppend(node, 'div', 'om-ring');
    const dial = omAppend(item, 'div', 'om-ring-dial');
    const value = omNumber(summary[column]);
    omRingSvg(dial, (value ?? 0) / max, color, size, Math.max(10, Math.round(size * .1)));
    const center = omAppend(dial, 'div', 'om-ring-center');
    omAppend(center, 'strong', '', omDisplayedNumber(value) + suffix);
    omAppend(center, 'span', '', String(summary[0] ?? ''));
    omAppend(item, 'div', 'om-ring-label', header[column]);
    const detail = omAppend(item, 'div', 'om-ring-detail');
    for (const row of others) {
      const line = omAppend(detail, 'span');
      omAppend(line, 'em', '', row[0]);
      omAppend(line, 'b', '', omDisplayedNumber(omNumber(row[column])) + suffix);
    }
  });
}

/*
 * A completion ring (rows whose config.statusPendingColumn is 0) beside one status line per row,
 * e.g. key systems with both primary and backup posts staffed.
 */
function omStatusRing(node, component, config, header, rows, colors) {
  const pendingColumn = config.statusPendingColumn ?? header.length - 1;
  const doneColumn = config.statusDoneColumn ?? 1;
  const unit = config.statusUnit ?? '';
  const pendingCounts = rows.map(row => omNumber(row[pendingColumn]));
  const done = pendingCounts.filter(pending => pending === 0).length;
  const unreported = pendingCounts.filter(pending => pending === null).length;
  const [good, warn] = [colors[0], colors[1] ?? colors[0]];
  node.classList.add('om-status');
  const dial = omAppend(node, 'div', 'om-ring-dial om-status-dial');
  const size = Math.min(component.height - 40, Math.round(component.width * .4), 210);
  omRingSvg(dial, rows.length ? done / rows.length : 0, good, size, Math.round(size * .1));
  const center = omAppend(dial, 'div', 'om-ring-center');
  omAppend(center, 'strong', '', done + ' / ' + rows.length);
  omAppend(center, 'span', '', config.statusCaption ?? '');
  if (unreported) omAppend(center, 'span', '', unreported + ' 项未填报');
  const list = omAppend(node, 'ul', 'om-status-list');
  for (const [index, row] of rows.entries()) {
    const pending = pendingCounts[index];
    const staffed = omNumber(row[doneColumn]);
    const item = omAppend(list, 'li', pending ? 'om-status-item om-status-item--pending' : 'om-status-item');
    item.style.setProperty('--status-color', pending === null ? omChartMuted : pending ? warn : good);
    omAppend(item, 'span', 'om-status-name', row[0]);
    let status = '未填报';
    if (pending !== null) {
      const template = pending
        ? (staffed === null ? '待配 {pending}' + unit : config.statusPendingText ?? '待配 {pending}' + unit)
        : (staffed === null ? '已配齐' : config.statusDoneText ?? '已配齐 {done}' + unit);
      status = omFill(template, { pending, done: staffed });
    }
    omAppend(item, 'span', 'om-status-tag', status);
  }
}

/*
 * One card per row; every other column is a figure with its unit taken from the heading.
 * config.cardLayout 'rows' stacks the cards as full-width rows with the figures side by side.
 */
function omStatCards(node, component, config, header, rows, colors) {
  node.classList.add('om-cards');
  if (config.cardLayout === 'rows') node.classList.add('om-cards--rows');
  node.style.setProperty('--om-card-count', rows.length);
  node.style.setProperty('--om-card-figures', header.length - 1);
  node.style.setProperty('--om-card-value', (config.cardValueFontSize ?? 30) + 'px');
  rows.forEach((row, index) => {
    const card = omAppend(node, 'div', 'om-card');
    card.style.setProperty('--card-color', colors[index % colors.length]);
    omAppend(card, 'div', 'om-card-title', row[0]);
    header.slice(1).forEach((label, offset) => {
      const [name, unit] = omHeading(label);
      const figure = omAppend(card, 'div', 'om-card-figure');
      omAppend(figure, 'span', '', name);
      const amount = omAppend(figure, 'strong', '', omDisplayedNumber(omNumber(row[offset + 1])));
      if (unit) omAppend(amount, 'small', '', unit);
    });
  });
}

/*
 * Rows × config.heatColumns, each cell tinted by its share of the row (config.heatTotal column, or
 * the sum of the heat columns), so rows with different units compare by distribution.
 */
function omHeatTable(node, component, config, header, rows, colors) {
  const columns = config.heatColumns ?? header.map((_, index) => index).slice(1);
  const totalColumn = config.heatTotal;
  node.classList.add('om-heat');
  const table = omAppend(node, 'table');
  const head = omAppend(omAppend(table, 'thead'), 'tr');
  omAppend(head, 'th', '', header[0]);
  columns.forEach(column => omAppend(head, 'th', '', header[column]));
  if (totalColumn != null) omAppend(head, 'th', 'om-heat-total', header[totalColumn]);
  const body = omAppend(table, 'tbody');
  for (const row of rows) {
    const line = omAppend(body, 'tr');
    omAppend(line, 'th', '', row[0]);
    const values = columns.map(column => omNumber(row[column]));
    const sum = omCompleteSum(values);
    const total = sum == null || totalColumn == null ? sum : omNumber(row[totalColumn]);
    values.forEach((value, index) => {
      const share = total > 0 ? value / total : null;
      const cell = omAppend(line, 'td');
      if (share !== null) cell.style.background = window.echarts.color.modifyAlpha(colors[index % colors.length], .1 + share * .75);
      cell.style.color = omChartStrong;
      omAppend(cell, 'strong', '', omDisplayedNumber(value));
      if (share !== null) omAppend(cell, 'small', '', Math.round(share * 100) + '%');
    });
    if (totalColumn != null) omAppend(line, 'td', 'om-heat-total', omDisplayedNumber(total));
  }
  table.style.fontSize = (config.fontSize ?? 15) + 'px';
}

/* Inner ring: each row's total; outer ring: the row split by column, shaded from the row colour. */
function omNestedPieOption(component, config, header, rows, colors) {
  colors = colors.map(omSeriesTone);
  const size = Math.min(component.width, component.height);
  const radius = 0.38 * size;
  const parts = header.slice(1).map(label => omHeading(label)[0]);
  const unit = omUnit(header[1]);
  const inner = rows.map((row, index) => {
    const color = colors[index % colors.length];
    return {
      name: String(row[0] ?? ''),
      value: header.slice(1).reduce((sum, _, column) => sum + (omNumber(row[column + 1]) ?? 0), 0),
      itemStyle: { color },
      label: omTheme.insideLabel === 'auto' ? { color: omInsideLabelColor(color) } : undefined,
    };
  });
  const outer = rows.flatMap((row, index) => parts.map((part, column) => ({
    name: row[0] + ' · ' + part,
    part,
    value: omNumber(row[column + 1]),
    itemStyle: { color: window.echarts.color.modifyAlpha(colors[index % colors.length], column ? .45 : .9) },
  })));
  const total = inner.reduce((sum, item) => sum + item.value, 0);
  const fontSize = config.seriesLabelFontSize ?? 13;
  return {
    title: {
      text: omDisplayedNumber(total),
      subtext: unit ? '合计（' + unit + '）' : '合计',
      left: 'center',
      top: 'middle',
      itemGap: 2,
      textStyle: { color: omChartStrong, fontSize: 24, fontWeight: 750 },
      subtextStyle: { color: omChartMuted, fontSize: 12, fontWeight: 500 },
    },
    tooltip: {
      ...omTooltipStyle,
      trigger: 'item',
      formatter: ({ name, value, percent }) => name + '\n' + omDisplayedNumber(value) + unit + '（' + Math.round(percent) + '%）',
    },
    series: [{
      type: 'pie',
      radius: [radius * .46, radius * .77],
      startAngle: 90,
      itemStyle: { borderColor: '#fff', borderWidth: 2 },
      label: {
        position: 'inside',
        formatter: ({ name, value }) => name + '\n' + omDisplayedNumber(value),
        color: '#fff', fontSize: fontSize - 1, fontWeight: 700, lineHeight: 16,
      },
      data: inner,
    }, {
      type: 'pie',
      radius: [radius * .8, radius],
      startAngle: 90,
      itemStyle: { borderColor: '#fff', borderWidth: 2 },
      label: {
        position: 'outside',
        formatter: ({ data }) => '{name|' + data.part + '}  {value|' + omDisplayedNumber(data.value) + '}',
        rich: {
          name: { color: omChartMuted, fontSize: fontSize - 1 },
          value: { color: omChartStrong, fontSize, fontWeight: 700 },
        },
      },
      labelLine: { length: 8, length2: 12, lineStyle: { color: '#b8c6dc' } },
      labelLayout: { hideOverlap: true },
      data: outer,
    }],
  };
}

function omChartStyles() {
  if (document.getElementById('om-chart-styles')) return;
  const style = omAppend(document.head, 'style');
  style.id = 'om-chart-styles';
  style.textContent = `
    .om-tree-links,.om-tree-label{position:absolute;pointer-events:none}
    .om-tree-label{--branch-color:#315fc9;box-sizing:border-box;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:#263953;padding:0 6px 0 13px;border-radius:7px;pointer-events:auto}
    .om-tree-label::before{content:"";position:absolute;left:1px;top:calc(50% - 3px);width:6px;height:6px;border-radius:50%;background:var(--branch-color);box-shadow:0 0 0 2px var(--branch-wash)}
    .om-tree-branch{padding-left:10px;background:var(--branch-wash);box-shadow:inset 3px 0 var(--branch-color);font-weight:650}
    .om-tree-root{padding-left:10px;background:#e9effe;color:#25488f;font-weight:700}
    .om-tree-branch::before,.om-tree-root::before{display:none}
    .om-gantt{display:flex;flex-direction:column;color:#263952;line-height:1.15}
    .om-gantt-scroll{min-height:0;flex:1;overflow:auto;overscroll-behavior:contain}
    .om-gantt-grid{width:100%}
    .om-gantt-row{display:grid;grid-template-columns:var(--og-fixed-width) minmax(0,1fr)}
    .om-gantt-fixed{position:sticky;left:0;z-index:1;display:grid;grid-template-columns:var(--og-columns);align-items:center;background:#fff;box-shadow:1px 0 #e1e9f5;min-width:0;font-size:var(--og-left-font)}
    .om-gantt-heading,.om-gantt-heading .om-gantt-fixed{background:#eaf0fc;color:#294473}
    .om-gantt-group,.om-gantt-group .om-gantt-fixed{background:#f1f5fd}
    .om-gantt-heading{position:sticky;top:0;z-index:3;height:var(--og-head-height);font-weight:650;font-variant-numeric:tabular-nums}
    .om-gantt-months,.om-gantt-track{display:grid;grid-template-columns:repeat(12,minmax(0,1fr));align-items:center}
    .om-gantt-months{font-size:var(--og-month-font);text-align:center;white-space:nowrap}
    .om-gantt-cell{padding:0 8px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .om-gantt-group-name{display:flex;align-items:center;height:var(--og-group-height);padding:0 10px;font-weight:700;white-space:nowrap;box-shadow:inset 3px 0 var(--og-project),1px 0 #e1e9f5}
    .om-gantt-group-name button{font:inherit;color:inherit;border:0;background:transparent;cursor:pointer;padding:0;text-align:left}
    .om-gantt-group-name button::before{content:"▾ ";color:#4169cb}
    .om-gantt-group-name button[aria-expanded="false"]::before{content:"▸ "}
    .om-gantt-task{height:var(--og-row-height);border-bottom:1px solid #e8eef7}
    .om-gantt-task:nth-child(even),.om-gantt-task:nth-child(even) .om-gantt-fixed{background:#fbfcff}
    .om-gantt-task:hover,.om-gantt-task:hover .om-gantt-fixed{background:#f2f6ff}
    .om-gantt-task .om-gantt-cell:first-child{padding-left:16px}
    .om-gantt-track{background-image:linear-gradient(to right,#e4ebf7 1px,transparent 1px);background-size:calc(100% / 12) 100%}
    .om-gantt-bar{grid-row:1;height:var(--og-bar-height);border-radius:5px;margin:0 1px;background:var(--og-color)}
    .om-gantt-implementation{opacity:.27}
    .om-gantt-ongoing{background:transparent;border:1px dashed var(--og-color);color:var(--og-color);font-weight:650;font-size:10px;line-height:calc(var(--og-bar-height) - 2px);white-space:nowrap;overflow:hidden;text-align:center}
    .om-gantt-key{display:flex;gap:16px;padding:6px 8px 2px;color:#4c617e;font-size:13px}
    .om-gantt-key>span{display:inline-flex;align-items:center;gap:5px}
    .om-gantt-key i{display:block;width:16px;height:8px;border-radius:2px}
    .om-rings{display:flex;justify-content:space-around;align-items:flex-start;height:100%;padding-top:4px;color:#1e2833}
    .om-ring{display:flex;flex-direction:column;align-items:center;gap:6px;min-width:0}
    .om-ring-dial{position:relative;display:grid;place-items:center}
    .om-ring-track{fill:none;stroke:rgba(30,40,51,.07)}
    .om-ring-value{fill:none;stroke-linecap:round}
    .om-ring-center{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:2px}
    .om-ring-center strong{font-size:26px;font-weight:750;color:#1e2833;font-variant-numeric:tabular-nums}
    .om-ring-center span{font-size:13px;color:#3a4a5e}
    .om-ring-label{font-size:16px;font-weight:700;color:#1e2833}
    .om-ring-detail{display:flex;flex-direction:column;gap:3px;font-size:14px}
    .om-ring-detail span{display:flex;justify-content:space-between;gap:14px;min-width:120px}
    .om-ring-detail em{font-style:normal;color:#3a4a5e}
    .om-ring-detail b{font-weight:650;font-variant-numeric:tabular-nums}
    .om-status{display:flex;align-items:center;justify-content:space-around;gap:18px;height:100%;color:#1e2833}
    .om-status-list{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:9px;min-width:0;flex:0 1 270px}
    .om-status-item{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:7px 12px;border-radius:8px;background:rgba(30,40,51,.035);box-shadow:inset 3px 0 var(--status-color);font-size:15px}
    .om-status-name{font-weight:650;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .om-status-tag{flex:none;font-size:13px;font-weight:650;color:var(--status-color)}
    .om-status-item--pending{background:rgba(251,191,36,.12)}
    .om-cards{display:grid;grid-template-columns:repeat(var(--om-card-count),minmax(0,1fr));gap:14px;height:100%;color:#1e2833}
    .om-card{display:flex;flex-direction:column;justify-content:center;gap:16px;padding:14px 16px;border-radius:10px;background:linear-gradient(180deg,rgba(255,255,255,.9),rgba(245,248,252,.9));border:1px solid #dce4ee;box-shadow:inset 0 3px var(--card-color)}
    .om-card-title{display:flex;align-items:center;gap:8px;font-size:17px;font-weight:750;color:#1e2833}
    .om-card-title::before{content:"";width:9px;height:9px;border-radius:50%;background:var(--card-color)}
    .om-card-figure{display:flex;flex-direction:column;gap:2px}
    .om-card-figure span{font-size:14px;color:#3a4a5e}
    .om-card-figure strong{font-size:var(--om-card-value);font-weight:750;color:#1e2833;font-variant-numeric:tabular-nums}
    .om-card-figure small{margin-left:4px;font-size:14px;font-weight:600;color:#3a4a5e}
    .om-cards--rows{grid-template-columns:1fr;grid-template-rows:repeat(var(--om-card-count),minmax(0,1fr));gap:12px}
    .om-cards--rows .om-card{display:grid;grid-template-columns:minmax(0,1.15fr) repeat(var(--om-card-figures),minmax(0,1fr));align-items:center;gap:0 20px;padding:0 22px;box-shadow:inset 4px 0 var(--card-color)}
    .om-cards--rows .om-card-title{font-size:19px}
    .om-cards--rows .om-card-figure{flex-direction:row;align-items:baseline;justify-content:space-between;gap:10px;padding-left:20px;border-left:1px solid #dce4ee}
    .om-cards--rows .om-card-figure span{font-size:15px}
    .om-heat{height:100%;overflow:auto}
    .om-heat table{width:100%;height:100%;border-collapse:separate;border-spacing:4px;color:#1e2833}
    .om-heat th{font-weight:650;color:#1e2833;white-space:nowrap;text-align:center;padding:2px 6px}
    .om-heat tbody th{text-align:left}
    .om-heat td{border-radius:6px;text-align:center;padding:2px 6px;font-variant-numeric:tabular-nums}
    .om-heat td strong{font-size:1.1em;font-weight:750}
    .om-heat td small{margin-left:6px;font-size:.8em;opacity:.8}
    .om-heat .om-heat-total{background:transparent;font-weight:750;color:#1e2833}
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
  const htmlCharts = { 'ring-chart': omRings, 'status-chart': omStatusRing, 'stat-cards': omStatCards, 'heat-table': omHeatTable };
  if (htmlCharts[component.type]) {
    htmlCharts[component.type](node, component, config, header, rows, colors.map(omSeriesTone));
    return;
  }
  const chart = window.echarts.init(node, null, {
    renderer: 'canvas',
    width: component.width,
    height: component.height,
    /* h5/v2 scales the whole page, so its charts draw at a fixed higher ratio and stay sharp when scaled. */
    devicePixelRatio: omTheme.chartPixelRatio
      ? Math.max(omTheme.chartPixelRatio, window.devicePixelRatio || 1) : Math.min(window.devicePixelRatio || 1, 2),
  });
  chartInstances.push(chart);
  const option = component.type === 'pie-chart'
    ? (config.pieNested ? omNestedPieOption : omPieOption)(component, config, header, rows, colors)
    : omAxisChartOption(component, config, header, rows, colors);
  chart.setOption({ animation: false, textStyle: { fontFamily: omTheme.fontFamily ?? 'system-ui, sans-serif' }, ...option });
}
