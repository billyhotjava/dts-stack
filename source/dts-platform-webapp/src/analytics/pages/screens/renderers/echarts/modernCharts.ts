import type { ReactNode } from 'react';
import { formatOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

function isLightBgColor(textPrimary: string): boolean {
    const hex = textPrimary.trim().toLowerCase();
    if (/^#[0-9a-f]{6}$/.test(hex)) {
        const r = parseInt(hex.slice(1, 3), 16);
        const g = parseInt(hex.slice(3, 5), 16);
        const b = parseInt(hex.slice(5, 7), 16);
        return (r * 299 + g * 587 + b * 114) / 1000 < 140;
    }
    return false;
}

function parseFraction(raw: string): { num: number; den: number; ratio: number } | null {
    const m = /^\s*(-?\d+(?:\.\d+)?)\s*[/／]\s*(\d+(?:\.\d+)?)\s*$/.exec(raw);
    if (!m) return null;
    const num = Number(m[1]);
    const den = Number(m[2]);
    if (!Number.isFinite(num) || !Number.isFinite(den) || den <= 0) return null;
    return { num, den, ratio: num / den };
}

function parseNumericCell(raw: unknown): number | null {
    if (typeof raw === 'number') return Number.isFinite(raw) ? raw : null;
    if (typeof raw !== 'string') return null;
    const cleaned = raw.trim().replace(/,/g, '').replace(/%$/, '');
    if (!cleaned) return null;
    const n = Number(cleaned);
    return Number.isFinite(n) ? n : null;
}

function interpolateHexColor(startHex: string, endHex: string, ratio: number): string {
    const t = Math.max(0, Math.min(1, ratio));
    const parse = (hex: string): [number, number, number] => {
        const h = hex.replace('#', '');
        return [
            parseInt(h.slice(0, 2), 16) || 0,
            parseInt(h.slice(2, 4), 16) || 0,
            parseInt(h.slice(4, 6), 16) || 0,
        ];
    };
    const [r1, g1, b1] = parse(startHex);
    const [r2, g2, b2] = parse(endHex);
    const r = Math.round(r1 + (r2 - r1) * t);
    const g = Math.round(g1 + (g2 - g1) * t);
    const b = Math.round(b1 + (b2 - b1) * t);
    return `rgb(${r}, ${g}, ${b})`;
}

interface MatrixCell {
    x: string;
    y: string;
    raw: string;
    value: number | null;
    ratio: number | null;
    isSummary: boolean;
}

interface BulletItem {
    name: string;
    actual: number;
    target: number;
    max: number;
    displayLabel?: string;
    unit?: string;
}

interface RangeBarItem {
    name: string;
    start: number;
    end: number;
    milestone?: number;
    group?: string;
    label?: string;
}

export function renderModernChart(type: string, props: EChartsRendererProps): ReactNode | null {
    const {
        c,
        t,
        renderEChartWithHandles,
        themeOptions,
        chartMotionOption,
        chartTitleLayout,
        legendConfig,
        axisGrid,
        seriesColors,
        axisFontSize,
        seriesLabelFontSize,
        echartsClickHandler,
        orgShortNameMap,
    } = props;

    const formatLabel = (v: unknown) => formatOrgShortName(v, orgShortNameMap);
    const isLightTheme = isLightBgColor(t.textPrimary);
    const palette = seriesColors.length > 0 ? seriesColors : t.echarts.colorPalette;
    const cellFontSize = Math.max(11, Math.min(18, Number(c.cellFontSize) || seriesLabelFontSize || 13));
    const labelFontSize = Math.max(11, Math.min(18, Number(c.axisFontSize) || axisFontSize || 13));

    switch (type) {
        // =========================================================================
        // ECharts 6 原生 MatrixComponent — 矩阵热力/状态/覆盖率矩阵
        // =========================================================================
        case 'matrix-chart': {
            let xCategories: string[] = Array.isArray(c.xCategories)
                ? (c.xCategories as unknown[]).map((v) => String(v ?? ''))
                : [];
            let yCategories: string[] = Array.isArray(c.yCategories)
                ? (c.yCategories as unknown[]).map((v) => String(v ?? ''))
                : [];
            let cells: MatrixCell[] = [];

            const isSummaryName = (name: string) => /^(合计|总计|小计|total|sum)$/i.test(name.trim());

            if (Array.isArray(c.matrixRows) && c.matrixRows.length > 0 && xCategories.length > 0) {
                const rawMatrix = c.matrixRows as string[][];
                rawMatrix.forEach((row, ri) => {
                    const yName = yCategories[ri] ?? `行${ri + 1}`;
                    xCategories.forEach((xName, ci) => {
                        const raw = String(row?.[ci] ?? '');
                        const frac = parseFraction(raw);
                        const num = frac ? frac.num : parseNumericCell(raw);
                        cells.push({
                            x: xName,
                            y: yName,
                            raw,
                            value: num,
                            ratio: frac ? frac.ratio : null,
                            isSummary: isSummaryName(xName) || isSummaryName(yName),
                        });
                    });
                });
            } else if (Array.isArray(c.header) && Array.isArray(c.data)) {
                const header = (c.header as unknown[]).map((v) => String(v ?? ''));
                const rows = c.data as unknown[][];
                xCategories = header.slice(1);
                yCategories = rows.map((r, ri) => String(r?.[0] ?? `行${ri + 1}`));
                rows.forEach((r, ri) => {
                    const yName = yCategories[ri];
                    xCategories.forEach((xName, ci) => {
                        const raw = String(r?.[ci + 1] ?? '');
                        const frac = parseFraction(raw);
                        const num = frac ? frac.num : parseNumericCell(raw);
                        cells.push({
                            x: xName,
                            y: yName,
                            raw,
                            value: num,
                            ratio: frac ? frac.ratio : null,
                            isSummary: isSummaryName(xName) || isSummaryName(yName),
                        });
                    });
                });
            }

            if (xCategories.length === 0 || yCategories.length === 0) {
                xCategories = ['1月', '2月', '3月', '合计'];
                yCategories = ['机房设施', '服务器', '网络设备'];
                cells = [
                    { x: '1月', y: '机房设施', raw: '3', value: 3, ratio: null, isSummary: false },
                    { x: '2月', y: '机房设施', raw: '4', value: 4, ratio: null, isSummary: false },
                    { x: '3月', y: '机房设施', raw: '4', value: 4, ratio: null, isSummary: false },
                    { x: '合计', y: '机房设施', raw: '11', value: 11, ratio: null, isSummary: true },
                    { x: '1月', y: '服务器', raw: '3', value: 3, ratio: null, isSummary: false },
                    { x: '2月', y: '服务器', raw: '5', value: 5, ratio: null, isSummary: false },
                    { x: '3月', y: '服务器', raw: '4', value: 4, ratio: null, isSummary: false },
                    { x: '合计', y: '服务器', raw: '12', value: 12, ratio: null, isSummary: true },
                    { x: '1月', y: '网络设备', raw: '4', value: 4, ratio: null, isSummary: false },
                    { x: '2月', y: '网络设备', raw: '4', value: 4, ratio: null, isSummary: false },
                    { x: '3月', y: '网络设备', raw: '5', value: 5, ratio: null, isSummary: false },
                    { x: '合计', y: '网络设备', raw: '13', value: 13, ratio: null, isSummary: true },
                ];
            }

            // Compute numeric range per-column or global (excluding summary & fraction cells)
            const normalizeByColumn = c.normalizeByColumn === true;
            const regularNumeric = cells.filter((cell) => !cell.isSummary && cell.ratio == null && cell.value != null);
            const globalMin = regularNumeric.length > 0 ? Math.min(...regularNumeric.map((cell) => cell.value!)) : 0;
            const globalMax = regularNumeric.length > 0 ? Math.max(...regularNumeric.map((cell) => cell.value!)) : 1;

            const colBounds = new Map<string, { min: number; max: number }>();
            if (normalizeByColumn) {
                for (const xName of xCategories) {
                    const colVals = regularNumeric.filter((cell) => cell.x === xName).map((cell) => cell.value!);
                    if (colVals.length > 0) {
                        colBounds.set(xName, { min: Math.min(...colVals), max: Math.max(...colVals) });
                    }
                }
            }

            const lowColor = (typeof c.lowColor === 'string' && c.lowColor.trim())
                ? c.lowColor.trim()
                : (isLightTheme ? '#edf4ff' : '#172554');
            const highColor = (typeof c.highColor === 'string' && c.highColor.trim())
                ? c.highColor.trim()
                : (palette[0] || '#2563eb');
            const summaryBg = isLightTheme ? '#f1f5f9' : 'rgba(51, 65, 85, 0.55)';
            const borderColor = isLightTheme ? '#e2e8f0' : 'rgba(148, 163, 184, 0.25)';

            const seriesData = cells.map((cell) => {
                let bg = isLightTheme ? '#ffffff' : 'rgba(15, 23, 42, 0.5)';
                let textColor = t.textPrimary;
                let fontWeight: number | string = 500;

                if (cell.isSummary) {
                    bg = summaryBg;
                    textColor = isLightTheme ? '#0f172a' : '#f8fafc';
                    fontWeight = 700;
                } else if (cell.ratio != null) {
                    if (cell.ratio >= 0.999) {
                        bg = isLightTheme ? '#dcfce7' : 'rgba(16, 185, 129, 0.28)';
                        textColor = isLightTheme ? '#166534' : '#6ee7b7';
                    } else if (cell.ratio >= 0.85) {
                        bg = isLightTheme ? '#fef3c7' : 'rgba(245, 158, 11, 0.28)';
                        textColor = isLightTheme ? '#92400e' : '#fcd34d';
                    } else {
                        bg = isLightTheme ? '#fee2e2' : 'rgba(239, 68, 68, 0.30)';
                        textColor = isLightTheme ? '#991b1b' : '#fca5a5';
                    }
                    fontWeight = 700;
                } else if (cell.value != null) {
                    const bounds = normalizeByColumn ? (colBounds.get(cell.x) ?? { min: globalMin, max: globalMax }) : { min: globalMin, max: globalMax };
                    const span = bounds.max - bounds.min;
                    const norm = span > 0 ? (cell.value - bounds.min) / span : 0.65;
                    bg = interpolateHexColor(lowColor, highColor, norm);
                    if (isLightTheme) {
                        textColor = norm > 0.62 ? '#ffffff' : '#0f172a';
                    } else {
                        textColor = '#f8fafc';
                    }
                    fontWeight = norm > 0.5 ? 600 : 500;
                }

                return {
                    value: [cell.x, cell.y, cell.value ?? 0],
                    rawText: cell.raw,
                    ratio: cell.ratio,
                    isSummary: cell.isSummary,
                    itemStyle: { color: bg, borderColor, borderWidth: 1 },
                    label: {
                        show: true,
                        formatter: () => cell.raw,
                        color: textColor,
                        fontSize: cellFontSize,
                        fontWeight,
                    },
                };
            });

            const longestY = yCategories.reduce((max, s) => Math.max(max, s.length), 0);
            const yHeaderSize = Math.max(92, Math.min(180, longestY * labelFontSize + 24));

            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                visualMap: {
                    type: 'continuous',
                    min: globalMin,
                    max: Math.max(globalMin + 1, globalMax),
                    show: false,
                    inRange: { color: [lowColor, highColor] },
                },
                tooltip: {
                    ...themeOptions.tooltip,
                    confine: true,
                    formatter: (p: { data?: { value?: [string, string, number]; rawText?: string; ratio?: number | null } }) => {
                        const d = p?.data;
                        if (!d?.value) return '';
                        const [xName, yName] = d.value;
                        const pctText = d.ratio != null ? ` (${(d.ratio * 100).toFixed(1)}%)` : '';
                        return `<b>${formatLabel(yName)}</b> · ${xName}<br/>数值: ${d.rawText ?? d.value[2]}${pctText}`;
                    },
                },
                matrix: {
                    top: chartTitleLayout.titleOption?.show ? 36 : 8,
                    bottom: 8,
                    left: 8,
                    right: 8,
                    x: {
                        data: xCategories,
                        levelSize: Math.max(30, labelFontSize + 16),
                        itemStyle: { color: isLightTheme ? '#eff6ff' : 'rgba(30, 41, 59, 0.85)', borderColor },
                        label: {
                            color: isLightTheme ? '#1e293b' : t.textPrimary,
                            fontSize: labelFontSize,
                            fontWeight: 600,
                        },
                    },
                    y: {
                        data: yCategories,
                        levelSize: yHeaderSize,
                        itemStyle: { color: isLightTheme ? '#f8fafc' : 'rgba(15, 23, 42, 0.85)', borderColor },
                        label: {
                            color: isLightTheme ? '#1e293b' : t.textPrimary,
                            fontSize: labelFontSize,
                            fontWeight: 600,
                            overflow: 'truncate',
                            width: yHeaderSize - 14,
                        },
                    },
                    corner: {
                        itemStyle: { color: isLightTheme ? '#eff6ff' : 'rgba(30, 41, 59, 0.85)', borderColor },
                        label: {
                            color: isLightTheme ? '#475569' : t.textSecondary,
                            fontSize: Math.max(11, labelFontSize - 1),
                            fontWeight: 600,
                        },
                        data: [{ coord: [-1, -1], value: String(c.cornerLabel ?? (Array.isArray(c.header) ? c.header[0] : '') ?? '') }],
                    },
                    body: {
                        itemStyle: { borderColor },
                    },
                },
                series: [{
                    type: 'heatmap',
                    coordinateSystem: 'matrix',
                    data: seriesData,
                    emphasis: {
                        itemStyle: {
                            borderColor: palette[0] || '#2563eb',
                            borderWidth: 2,
                        },
                    },
                }],
            }, echartsClickHandler);
        }

        // =========================================================================
        // CustomChart — 子弹图（实际值 vs 目标刻度 vs 差/良/优区间带）
        // =========================================================================
        case 'bullet-chart': {
            const items: BulletItem[] = Array.isArray(c.items) && c.items.length > 0
                ? (c.items as Array<Record<string, unknown>>).map((item, idx) => {
                    const actual = Number(item.actual ?? item.value ?? 0) || 0;
                    const target = Number(item.target ?? 100) || 100;
                    const max = Math.max(actual, target, Number(item.max ?? 0) || 100);
                    return {
                        name: String(item.name ?? `指标${idx + 1}`),
                        actual,
                        target,
                        max,
                        displayLabel: typeof item.displayLabel === 'string' ? item.displayLabel : undefined,
                        unit: typeof item.unit === 'string' ? item.unit : undefined,
                    };
                })
                : [
                    { name: 'B网设备审计', actual: 13, target: 14, max: 14, displayLabel: '13/14 (92.9%)' },
                    { name: 'N网设备审计', actual: 24, target: 25, max: 25, displayLabel: '24/25 (96.0%)' },
                    { name: 'A网设备审计', actual: 9, target: 10, max: 10, displayLabel: '9/10 (90.0%)' },
                    { name: '关键系统主备', actual: 4, target: 5, max: 5, displayLabel: '4/5 (80.0%)' },
                ];

            const unitSuffix = typeof c.unit === 'string' ? c.unit : '%';
            const categories = items.map((it) => formatLabel(it.name));
            const normalized = items.map((it, idx) => {
                const max = it.max > 0 ? it.max : 100;
                const actualPct = Math.max(0, Math.min(100, (it.actual / max) * 100));
                const targetPct = Math.max(0, Math.min(100, (it.target / max) * 100));
                const ratioToTarget = it.target > 0 ? it.actual / it.target : 1;
                const labelText = it.displayLabel
                    || (it.max !== 100
                        ? `${it.actual}/${it.max} (${actualPct.toFixed(1)}%)`
                        : `${it.actual}${it.unit ?? unitSuffix}`);
                return [idx, actualPct, targetPct, it.actual, it.target, it.max, ratioToTarget, labelText];
            });

            const rangeColors = isLightTheme
                ? ['#e2e8f0', '#cbd5e1', '#dbeafe']
                : ['rgba(148,163,184,0.14)', 'rgba(148,163,184,0.22)', 'rgba(59,130,246,0.22)'];
            const goodColor = seriesColors[0] || '#2563eb';
            const warnColor = seriesColors[1] || '#f59e0b';
            const alertColor = seriesColors[2] || '#ef4444';
            const targetLineColor = isLightTheme ? '#0f172a' : '#f8fafc';

            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    confine: true,
                    trigger: 'axis',
                    axisPointer: { type: 'shadow' },
                    formatter: (params: unknown) => {
                        const row = (Array.isArray(params) ? params[0] : params) as { data?: unknown[]; name?: string };
                        const d = row?.data;
                        if (!Array.isArray(d)) return '';
                        const actual = d[3];
                        const target = d[4];
                        const max = d[5];
                        const pct = Number(d[1] ?? 0).toFixed(1);
                        return `<b>${row.name ?? ''}</b><br/>实际: ${actual} / 上限 ${max} (${pct}%)<br/>目标值: ${target}`;
                    },
                },
                grid: {
                    ...axisGrid,
                    left: Math.max(110, Number(axisGrid.left) || 110),
                    right: Math.max(108, Number(axisGrid.right) || 108),
                    top: chartTitleLayout.titleOption?.show ? 36 : 16,
                    bottom: 24,
                    containLabel: false,
                },
                xAxis: {
                    type: 'value',
                    min: 0,
                    max: 100,
                    axisLine: { show: false },
                    axisTick: { show: false },
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor, type: 'dashed' } },
                    axisLabel: { color: t.echarts.axisLabelColor, fontSize: Math.max(11, labelFontSize - 1), formatter: '{value}%' },
                },
                yAxis: {
                    type: 'category',
                    inverse: true,
                    data: categories,
                    axisLine: { show: false },
                    axisTick: { show: false },
                    axisLabel: {
                        color: t.textPrimary,
                        fontSize: labelFontSize,
                        fontWeight: 600,
                        width: 102,
                        overflow: 'truncate',
                    },
                },
                series: [{
                    type: 'custom',
                    name: String(c.title ?? '达成进度'),
                    data: normalized,
                    renderItem: (_params: unknown, api: {
                        value: (idx: number) => unknown;
                        coord: (val: [number, number]) => [number, number];
                        size: (val: [number, number]) => [number, number];
                    }) => {
                        const yIndex = Number(api.value(0));
                        const actualPct = Number(api.value(1));
                        const targetPct = Number(api.value(2));
                        const ratioToTarget = Number(api.value(6));
                        const textLabel = String(api.value(7) ?? '');

                        const [x0, yCenter] = api.coord([0, yIndex]);
                        const [x60] = api.coord([60, yIndex]);
                        const [x85] = api.coord([85, yIndex]);
                        const [x100] = api.coord([100, yIndex]);
                        const [xActual] = api.coord([actualPct, yIndex]);
                        const [xTarget] = api.coord([targetPct, yIndex]);
                        const bandHeight = Math.max(18, Math.min(30, api.size([0, 1])[1] * 0.56));
                        const barHeight = Math.max(10, bandHeight * 0.52);
                        const barColor = ratioToTarget >= 0.999 ? goodColor : (ratioToTarget >= 0.85 ? warnColor : alertColor);

                        return {
                            type: 'group',
                            children: [
                                {
                                    type: 'rect',
                                    shape: { x: x0, y: yCenter - bandHeight / 2, width: Math.max(0, x60 - x0), height: bandHeight, r: [4, 0, 0, 4] },
                                    style: { fill: rangeColors[0] },
                                },
                                {
                                    type: 'rect',
                                    shape: { x: x60, y: yCenter - bandHeight / 2, width: Math.max(0, x85 - x60), height: bandHeight },
                                    style: { fill: rangeColors[1] },
                                },
                                {
                                    type: 'rect',
                                    shape: { x: x85, y: yCenter - bandHeight / 2, width: Math.max(0, x100 - x85), height: bandHeight, r: [0, 4, 4, 0] },
                                    style: { fill: rangeColors[2] },
                                },
                                {
                                    type: 'rect',
                                    shape: { x: x0, y: yCenter - barHeight / 2, width: Math.max(2, xActual - x0), height: barHeight, r: 4 },
                                    style: { fill: barColor },
                                },
                                {
                                    type: 'line',
                                    shape: { x1: xTarget, y1: yCenter - bandHeight * 0.62, x2: xTarget, y2: yCenter + bandHeight * 0.62 },
                                    style: { stroke: targetLineColor, lineWidth: 2.5 },
                                },
                                {
                                    type: 'text',
                                    style: {
                                        text: textLabel,
                                        x: x100 + 8,
                                        y: yCenter,
                                        fill: t.textPrimary,
                                        font: `600 ${Math.max(11, cellFontSize - 1)}px sans-serif`,
                                        verticalAlign: 'middle',
                                    },
                                },
                            ],
                        };
                    },
                }],
            }, echartsClickHandler);
        }

        // =========================================================================
        // CustomChart — 轻量区间条 / 哑铃里程碑时间轴（替代透明偏移堆叠柱 hack）
        // =========================================================================
        case 'range-bar-chart': {
            const items: RangeBarItem[] = Array.isArray(c.items) && c.items.length > 0
                ? (c.items as Array<Record<string, unknown>>).map((item, idx) => ({
                    name: String(item.name ?? `任务${idx + 1}`),
                    start: Number(item.start ?? 1) || 1,
                    end: Math.max(Number(item.start ?? 1) || 1, Number(item.end ?? 2) || 2),
                    milestone: item.milestone != null && item.milestone !== '' ? Number(item.milestone) : undefined,
                    group: typeof item.group === 'string' && item.group.trim() ? item.group.trim() : undefined,
                    label: typeof item.label === 'string' ? item.label : undefined,
                }))
                : [
                    { name: 'ERP · 主数据治理', start: 1, end: 4, milestone: 4, group: 'ERP 三期' },
                    { name: 'PLM · 图文档受控', start: 2, end: 6, milestone: 6, group: 'PLM 二期' },
                    { name: 'BI · 指标口径确认', start: 3, end: 6, milestone: 6, group: 'BI 平台' },
                ];

            const axisMode = String(c.axisMode ?? 'month').trim().toLowerCase();
            const minAxis = typeof c.min === 'number' && Number.isFinite(c.min)
                ? c.min
                : (axisMode === 'month' ? 1 : Math.min(...items.map((it) => it.start)));
            const maxAxis = typeof c.max === 'number' && Number.isFinite(c.max)
                ? c.max
                : (axisMode === 'month' ? 12 : Math.max(...items.map((it) => Math.max(it.end, it.milestone ?? it.end))));
            const unitText = typeof c.unit === 'string' ? c.unit : (axisMode === 'month' ? '月' : '');

            const uniqueGroups = Array.from(new Set(items.map((it) => it.group || '默认')));
            const groupColorMap = new Map(uniqueGroups.map((g, gi) => [g, palette[gi % palette.length] || '#2563eb'] as const));
            const categories = items.map((it) => formatLabel(it.name));
            const dataRows = items.map((it, idx) => [
                idx,
                it.start,
                it.end,
                it.milestone ?? it.end,
                it.group || '默认',
                it.label || (axisMode === 'month' ? `${it.start}-${it.end}月` : `${it.start}~${it.end}${unitText}`),
            ]);

            const longestLabel = categories.reduce((m, s) => Math.max(m, s.length), 0);
            const leftMargin = Math.max(120, Math.min(220, longestLabel * Math.max(10, labelFontSize - 1) + 18));

            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: uniqueGroups.length > 1 ? legendConfig : { show: false },
                tooltip: {
                    ...themeOptions.tooltip,
                    confine: true,
                    formatter: (p: { data?: unknown[]; name?: string }) => {
                        const d = p?.data;
                        if (!Array.isArray(d)) return '';
                        const start = d[1];
                        const end = d[2];
                        const ms = d[3];
                        const grp = d[4];
                        return `<b>${categories[Number(d[0])] ?? ''}</b> (${grp})<br/>区间: ${start}${unitText} ~ ${end}${unitText}<br/>确认节点: ${ms}${unitText}`;
                    },
                },
                grid: {
                    ...axisGrid,
                    left: leftMargin,
                    right: Math.max(28, Number(axisGrid.right) || 28),
                    top: chartTitleLayout.titleOption?.show ? 38 : (uniqueGroups.length > 1 ? 34 : 16),
                    bottom: 28,
                    containLabel: false,
                },
                xAxis: {
                    type: 'value',
                    min: minAxis,
                    max: maxAxis,
                    interval: axisMode === 'month' ? 1 : undefined,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor, type: 'dashed' } },
                    axisLabel: {
                        color: t.echarts.axisLabelColor,
                        fontSize: Math.max(11, labelFontSize - 1),
                        formatter: (v: number) => `${v}${unitText}`,
                    },
                },
                yAxis: {
                    type: 'category',
                    inverse: true,
                    data: categories,
                    axisLine: { show: false },
                    axisTick: { show: false },
                    axisLabel: {
                        color: t.textPrimary,
                        fontSize: labelFontSize,
                        fontWeight: 500,
                        width: leftMargin - 16,
                        overflow: 'truncate',
                    },
                },
                series: uniqueGroups.map((grp) => {
                    const grpColor = groupColorMap.get(grp) || '#2563eb';
                    const grpRows = dataRows.filter((row) => row[4] === grp);
                    return {
                        type: 'custom',
                        name: grp,
                        itemStyle: { color: grpColor },
                        data: grpRows,
                        renderItem: (_params: unknown, api: {
                            value: (idx: number) => unknown;
                            coord: (val: [number, number]) => [number, number];
                            size: (val: [number, number]) => [number, number];
                        }) => {
                            const yIndex = Number(api.value(0));
                            const startVal = Number(api.value(1));
                            const endVal = Number(api.value(2));
                            const milestoneVal = Number(api.value(3));
                            const barText = String(api.value(5) ?? '');

                            const [xStart, yCenter] = api.coord([startVal, yIndex]);
                            const [xEnd] = api.coord([endVal, yIndex]);
                            const [xMs] = api.coord([milestoneVal, yIndex]);
                            const barHeight = Math.max(14, Math.min(24, api.size([0, 1])[1] * 0.54));
                            const widthPx = Math.max(10, xEnd - xStart);

                            return {
                                type: 'group',
                                children: [
                                    {
                                        type: 'rect',
                                        shape: { x: xStart, y: yCenter - barHeight / 2, width: widthPx, height: barHeight, r: barHeight / 2 },
                                        style: { fill: grpColor, opacity: 0.28, stroke: grpColor, lineWidth: 1.2 },
                                    },
                                    {
                                        type: 'rect',
                                        shape: { x: xStart, y: yCenter - barHeight / 2, width: Math.max(8, Math.min(widthPx, xMs - xStart)), height: barHeight, r: barHeight / 2 },
                                        style: { fill: grpColor, opacity: 0.88 },
                                    },
                                    {
                                        type: 'circle',
                                        shape: { cx: xMs, cy: yCenter, r: Math.max(5, barHeight * 0.32) },
                                        style: { fill: '#ffffff', stroke: grpColor, lineWidth: 2.5 },
                                    },
                                    ...(widthPx >= 52 ? [{
                                        type: 'text',
                                        style: {
                                            text: barText,
                                            x: xStart + widthPx / 2,
                                            y: yCenter,
                                            fill: '#ffffff',
                                            font: `600 ${Math.max(10, cellFontSize - 2)}px sans-serif`,
                                            textAlign: 'center',
                                            verticalAlign: 'middle',
                                        },
                                    }] : []),
                                ],
                            };
                        },
                    };
                }),
            }, echartsClickHandler);
        }

        // =========================================================================
        // ECharts 6 原生 ChordChart — 弦图（双向流向/系统交互关系）
        // =========================================================================
        case 'chord-chart': {
            let links: Array<{ source: string; target: string; value: number }> = [];
            let nodes: Array<{ name: string }> = [];

            if (Array.isArray(c.links) && c.links.length > 0) {
                links = (c.links as Array<Record<string, unknown>>).map((l) => ({
                    source: String(l.source ?? ''),
                    target: String(l.target ?? ''),
                    value: Number(l.value ?? 1) || 1,
                })).filter((l) => l.source && l.target);
            } else if (Array.isArray(c.rows) && c.rows.length > 0) {
                links = (c.rows as unknown[][]).map((r) => ({
                    source: String(r[0] ?? ''),
                    target: String(r[1] ?? ''),
                    value: Number(r[2] ?? 1) || 1,
                })).filter((l) => l.source && l.target);
            }

            if (Array.isArray(c.nodes) && c.nodes.length > 0) {
                nodes = (c.nodes as Array<Record<string, unknown>>).map((n) => ({ name: String(n.name ?? '') })).filter((n) => n.name);
            } else {
                const seen = new Set<string>();
                for (const l of links) {
                    seen.add(l.source);
                    seen.add(l.target);
                }
                nodes = Array.from(seen).map((name) => ({ name }));
            }

            if (nodes.length === 0) {
                nodes = [{ name: 'B 网' }, { name: 'N 网' }, { name: 'A 网' }, { name: '核心机房' }];
                links = [
                    { source: 'B 网', target: '核心机房', value: 18 },
                    { source: 'N 网', target: '核心机房', value: 32 },
                    { source: 'A 网', target: '核心机房', value: 14 },
                    { source: 'N 网', target: 'B 网', value: 6 },
                    { source: 'N 网', target: 'A 网', value: 10 },
                ];
            }

            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                color: palette,
                title: chartTitleLayout.titleOption,
                tooltip: { ...themeOptions.tooltip, trigger: 'item', confine: true },
                legend: legendConfig,
                series: [{
                    type: 'chord',
                    clockwise: true,
                    padAngle: typeof c.padAngle === 'number' ? c.padAngle : 2,
                    label: {
                        show: true,
                        color: t.textPrimary,
                        fontSize: labelFontSize,
                    },
                    lineStyle: {
                        color: 'gradient',
                        opacity: 0.62,
                    },
                    emphasis: {
                        focus: 'adjacency',
                    },
                    data: nodes,
                    links,
                }],
            }, echartsClickHandler);
        }

        default:
            return null;
    }
}
