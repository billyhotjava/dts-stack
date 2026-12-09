// @ts-nocheck — migrated from analytics-webapp, pending unused-import cleanup
import type { ReactNode } from 'react';
import {
    applyAxisOverridesToOption,
    buildAxisDataZoomOption,
    clampNumber,
    parseAxisLabelPolicy,
    pickFiniteNumber,
    pickPositiveFiniteNumber,
    pickTrimmedString,
    resolveCategoryAxisLabelOptions,
    resolveValueAxisLabelOptions,
} from '../shared/chartStyleConfig';
import { formatOrgShortName, hasMatchingOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

// ---- 小工具 ----
const pickNum = (v: unknown): number | undefined => {
    const n = Number(v);
    return Number.isFinite(n) ? n : undefined;
};

// 把 hex / rgb / rgba / hsl / var(--x) 颜色附加 alpha，生成 ECharts 可接受的颜色串。
// 当传入颜色本身已含 alpha（如 rgba），使用 global-composite 简化：直接返回原色（ECharts 会按原色计算）。
function toAlphaHex(color: string, alpha: number): string {
    if (typeof color !== 'string' || !color.trim()) return `rgba(99,102,241,${alpha})`;
    const c = color.trim();
    const a = Math.max(0, Math.min(1, alpha));
    if (c.startsWith('#')) {
        // 扩展 #abc → #aabbcc
        const hex = c.length === 4
            ? '#' + c.slice(1).split('').map((ch) => ch + ch).join('')
            : c;
        if (hex.length === 7) {
            const r = parseInt(hex.slice(1, 3), 16);
            const g = parseInt(hex.slice(3, 5), 16);
            const b = parseInt(hex.slice(5, 7), 16);
            if ([r, g, b].every(Number.isFinite)) return `rgba(${r},${g},${b},${a})`;
        }
    }
    if (c.startsWith('rgb(') || c.startsWith('rgba(')) {
        return c.replace(/rgba?\(([^)]+)\)/, (_, body) => {
            const parts = body.split(',').map((s: string) => s.trim());
            return `rgba(${parts[0]},${parts[1]},${parts[2]},${a})`;
        });
    }
    // 其他（hsl/var/命名色）直接返回原色——ECharts 仍可用，但无法注入 alpha。
    return c;
}

function escapeTooltipText(value: unknown): string {
    return String(value ?? '').replace(/[&<>"']/g, (ch) => {
        switch (ch) {
            case '&': return '&amp;';
            case '<': return '&lt;';
            case '>': return '&gt;';
            case '"': return '&quot;';
            case "'": return '&#39;';
            default: return ch;
        }
    });
}

export function renderAxisChart(type: string, props: EChartsRendererProps): ReactNode | null {
    const {
        c, t, width, height,
        renderEChartWithHandles: renderEChartRaw,
        themeOptions, chartMotionOption, chartTitleLayout, legendConfig, axisGrid, seriesColors,
        axisFontSize, xAxisFontSize: xAxisFontSizeProp, yAxisFontSize: yAxisFontSizeProp,
        xAxisLabelColor: xAxisLabelColorOverride, yAxisLabelColor: yAxisLabelColorOverride,
        seriesLabelFontSize,
        xAxisLabelRotate, yAxisLabelRotate,
        xAxisLabelPolicy, yAxisLabelPolicy, longestXAxisLabelLength,
        axisSeriesLabelShow, resolvedAxisSeriesLabelStrategy, axisSeriesLabelFormatter,
        axisLineLabelPosition, axisBarLabelPosition, axisBarLabelColor, axisTooltipFormatter,
        isCompactCanvas, isTinyCanvas, xAxisCategoryCount,
        echartsClickHandler,
        axisOverrides,
        orgShortNameMap,
    } = props;

    const xAxisFontSize = xAxisFontSizeProp ?? axisFontSize;
    const yAxisFontSize = yAxisFontSizeProp ?? axisFontSize;
    const xAxisLabelColor = xAxisLabelColorOverride || t.echarts.axisLabelColor;
    const yAxisLabelColor = yAxisLabelColorOverride || t.echarts.axisLabelColor;
    const gridLeft = Number(axisGrid?.left) || 0;
    const gridRight = Number(axisGrid?.right) || 0;
    const gridTop = Number(axisGrid?.top) || 0;
    const gridBottom = Number(axisGrid?.bottom) || 0;
    const plotWidthPx = Math.max(120, width - gridLeft - gridRight);
    const plotHeightPx = Math.max(80, height - gridTop - gridBottom);
    const legacyInterval = pickFiniteNumber(c.xAxisLabelInterval);
    const legacyMaxLength = pickFiniteNumber(c.xAxisLabelMaxLength);
    const dataZoomVisibleCount = pickPositiveFiniteNumber(c.dataZoomVisibleCount);
    const computeLongestLabel = (labels: unknown[]) => labels.reduce<number>(
        (max, item) => Math.max(max, formatOrgShortName(item, orgShortNameMap).trim().length),
        0,
    );
    const buildCategoryLabel = (
        axis: 'x' | 'y',
        orientation: 'horizontal' | 'vertical',
        labels: unknown[],
        visibleCategoryCount?: number,
    ) => {
        const labelMapper = hasMatchingOrgShortName(labels, orgShortNameMap)
            ? (value: unknown) => formatOrgShortName(value, orgShortNameMap)
            : undefined;
        return resolveCategoryAxisLabelOptions({
            color: axis === 'x' ? xAxisLabelColor : yAxisLabelColor,
            fontSize: axis === 'x' ? xAxisFontSize : yAxisFontSize,
            rotate: axis === 'x' ? xAxisLabelRotate : yAxisLabelRotate,
            policy: axis === 'x' ? xAxisLabelPolicy : yAxisLabelPolicy,
            orientation,
            axisSpanPx: orientation === 'vertical' ? plotHeightPx : plotWidthPx,
            canvasWidth: width,
            categoryCount: visibleCategoryCount !== undefined && visibleCategoryCount >= 2
                ? Math.min(labels.length, Math.round(visibleCategoryCount))
                : labels.length,
            longestLabelLength: labels.length > 0 ? computeLongestLabel(labels) : (longestXAxisLabelLength ?? 0),
            isCompactCanvas,
            isTinyCanvas,
            legacyInterval: orientation === 'horizontal' ? legacyInterval : undefined,
            legacyMaxLength: orientation === 'horizontal' ? legacyMaxLength : undefined,
            labelMapper,
        });
    };
    const buildValueLabel = (
        axis: 'x' | 'y',
        customFormatter?: (value: unknown) => string,
    ) => resolveValueAxisLabelOptions({
        color: axis === 'x' ? xAxisLabelColor : yAxisLabelColor,
        fontSize: axis === 'x' ? xAxisFontSize : yAxisFontSize,
        rotate: axis === 'x' ? xAxisLabelRotate : yAxisLabelRotate,
        policy: axis === 'x' ? xAxisLabelPolicy : yAxisLabelPolicy,
        customFormatter,
    });
    const categoryAxisLabelTooltip = {
        show: true,
        formatter: (params: { value?: unknown; name?: unknown }) => {
            const value = params?.value ?? params?.name;
            return escapeTooltipText(formatOrgShortName(value, orgShortNameMap));
        },
    };

    const renderEChartWithHandles = (
        option: Record<string, unknown>,
        onEvents?: Record<string, (params: Record<string, unknown>) => void>,
    ) => renderEChartRaw(applyAxisOverridesToOption(option, axisOverrides), onEvents);

    // ---- 通用视觉增强开关（由 schema 暴露，默认商业化观感） ----
    const showArea = c.showArea !== false;                 // line 是否显示区域填充渐变
    const smoothLine = c.smooth !== false;                 // line 是否平滑
    const lineWidth = pickNum(c.lineWidth) ?? 2.5;         // line 描边粗细
    const barBorderRadius = pickNum(c.barBorderRadius) ?? 6; // bar 顶部圆角
    // 把用户选 / 主题给出的色 + 透明版本组合为 LinearGradient，用于面积填充。
    // 透明度由 opacityTop -> opacityBottom，ECharts 支持 hex+alpha 或 rgba。
    const makeAreaGradient = (baseColor: string) => ({
        type: 'linear',
        x: 0, y: 0, x2: 0, y2: 1,
        colorStops: [
            { offset: 0, color: toAlphaHex(baseColor, 0.42) },
            { offset: 1, color: toAlphaHex(baseColor, 0.02) },
        ],
    });
    const enableDataZoom = c.enableDataZoom === true;      // 是否启用缩放滑块（大数据场景）

    switch (type) {
        case 'line-chart': {
            const lineCategories = Array.isArray(c.xAxisData) ? (c.xAxisData as string[]) : [];
            const lineStep = c.step === 'start' || c.step === 'middle' || c.step === 'end'
                ? c.step
                : (c.step === true ? 'middle' : false);
            const lineDataZoom = buildAxisDataZoomOption({
                enabled: enableDataZoom,
                horizontal: false,
                categoryCount: lineCategories.length,
                visibleCount: dataZoomVisibleCount,
            });
            const lineVisibleCount = lineDataZoom ? dataZoomVisibleCount : undefined;
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    confine: true,
                    axisPointer: { type: 'line' },
                    formatter: axisTooltipFormatter,
                },
                xAxis: {
                    type: 'category',
                    data: lineCategories,
                    tooltip: categoryAxisLabelTooltip,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildCategoryLabel('x', 'horizontal', lineCategories, lineVisibleCount),
                },
                yAxis: {
                    type: 'value',
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildValueLabel('y'),
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                },
                series: (Array.isArray(c.series) ? c.series as Array<{ name: string; data: number[] }> : []).map((s, idx) => {
                    const lineStackMode = String(c.stackMode ?? 'off');
                    const stackGroup = lineStackMode !== 'off' ? 'stack' : undefined;
                    const baseColor = seriesColors[idx] ?? t.echarts.colorPalette[idx % t.echarts.colorPalette.length];
                    return {
                        name: s.name,
                        type: 'line' as const,
                        data: s.data,
                        smooth: lineStep ? false : smoothLine,
                        ...(lineStep ? { step: lineStep } : {}),
                        stack: stackGroup,
                        showSymbol: !isCompactCanvas || xAxisCategoryCount <= 24,
                        symbolSize: 6,
                        label: {
                            show: axisSeriesLabelShow && (resolvedAxisSeriesLabelStrategy === 'all' || idx === 0),
                            position: axisLineLabelPosition,
                            color: t.textPrimary,
                            fontSize: seriesLabelFontSize,
                            distance: isTinyCanvas ? 2 : 6,
                            formatter: axisSeriesLabelFormatter,
                        },
                        labelLayout: {
                            hideOverlap: true,
                            moveOverlap: 'shiftY',
                        },
                        // 面积渐变：顶部不透明度 0.42，底部 0.02，和主线同色；用户 c.showArea=false 可关闭。
                        ...(showArea ? {
                            areaStyle: {
                                opacity: 1,
                                color: stackGroup
                                    ? toAlphaHex(baseColor, 0.6)
                                    : makeAreaGradient(baseColor),
                            },
                        } : {}),
                        lineStyle: { color: baseColor, width: lineWidth },
                        itemStyle: { color: baseColor, borderWidth: 2, borderColor: t.echarts.tooltipBg || '#fff' },
                        emphasis: { focus: 'series', lineStyle: { width: lineWidth + 1 } },
                    };
                }),
                grid: lineDataZoom ? { ...axisGrid, bottom: Math.max(gridBottom, 36) } : axisGrid,
                ...(lineDataZoom ? { dataZoom: lineDataZoom } : {}),
            }, echartsClickHandler);
        }

        case 'bar-chart': {
            const barHorizontal = Boolean(c.horizontal);
            const barStackMode = String(c.stackMode ?? 'off').trim().toLowerCase();
            const isPercentStack = barStackMode === 'percent';
            const rawBarSeries = Array.isArray(c.series)
                ? (c.series as Array<{ name: string; data: number[] }>)
                : [];
            const isDiverging = Boolean(c.diverging) && rawBarSeries.length >= 2 && !isPercentStack;
            const barStackGroup = isDiverging
                ? 'diverging'
                : (barStackMode !== 'off' ? 'stack' : undefined);
            const barShowBackground = c.showBackground === true;
            const barCategories = Array.isArray(c.xAxisData) ? (c.xAxisData as string[]) : [];
            const barYInverse = barHorizontal
                && !Array.isArray(c.yAxis)
                && Boolean((c.yAxis as Record<string, unknown> | undefined)?.inverse);
            const barDataZoom = buildAxisDataZoomOption({
                enabled: enableDataZoom,
                horizontal: barHorizontal,
                categoryCount: barCategories.length,
                visibleCount: dataZoomVisibleCount,
                inverse: barYInverse,
            });
            const barVisibleCount = barDataZoom ? dataZoomVisibleCount : undefined;

            // 100% 百分比堆叠归一化：保留原始值供 tooltip 展示
            const categoryTotals = isPercentStack
                ? barCategories.map((_, ci) =>
                    rawBarSeries.reduce((sum, s) => sum + Math.abs(Number(s.data?.[ci]) || 0), 0))
                : [];
            // 正负双向蝴蝶对比：若首系列为正数则自动取反到左侧，保持右系列为正
            const shouldAutoNegateFirst = isDiverging
                && rawBarSeries[0]?.data?.some((v) => Number(v) > 0)
                && !rawBarSeries[0]?.data?.some((v) => Number(v) < 0);
            const processedBarSeries = rawBarSeries.map((s, idx) => {
                const rawData = Array.isArray(s.data) ? s.data.map((v) => Number(v) || 0) : [];
                if (isPercentStack) {
                    const pctData = rawData.map((val, ci) => {
                        const total = categoryTotals[ci] || 0;
                        return total > 0 ? Number(((Math.abs(val) / total) * 100).toFixed(1)) : 0;
                    });
                    return { name: s.name, data: pctData, rawData };
                }
                if (shouldAutoNegateFirst && idx === 0) {
                    return { name: s.name, data: rawData.map((val) => -Math.abs(val)), rawData };
                }
                return { name: s.name, data: rawData, rawData };
            });

            // ECharts 6 原生断轴（axis.breaks）：支持手动配置或自动检测极端量级差
            const explicitBreaks = Array.isArray(c.axisBreaks)
                ? (c.axisBreaks as Array<Record<string, unknown>>)
                    .map((item) => {
                        const start = pickNum(item?.start);
                        const end = pickNum(item?.end);
                        if (start == null || end == null || end <= start) return null;
                        return { start, end, gap: typeof item?.gap === 'string' && item.gap.trim() ? item.gap.trim() : '2%' };
                    })
                    .filter((item): item is { start: number; end: number; gap: string } => item != null)
                : [];
            let resolvedAxisBreaks = explicitBreaks;
            if (resolvedAxisBreaks.length === 0 && c.enableAxisBreak === true && !isPercentStack && !isDiverging) {
                const positiveVals = processedBarSeries
                    .flatMap((s) => s.data)
                    .filter((v) => Number.isFinite(v) && v > 0)
                    .sort((a, b) => b - a);
                if (positiveVals.length >= 2) {
                    const topVal = positiveVals[0];
                    const secondVal = positiveVals.find((v) => v < topVal * 0.4);
                    if (secondVal && topVal >= secondVal * 6) {
                        const breakStart = Math.ceil(secondVal * 1.45);
                        const breakEnd = Math.floor(topVal * 0.82);
                        if (breakEnd > breakStart) {
                            resolvedAxisBreaks = [{ start: breakStart, end: breakEnd, gap: '2%' }];
                        }
                    }
                }
            }

            const divergingExtent = isDiverging
                ? Math.max(
                    1,
                    ...processedBarSeries.flatMap((s) => s.data.map((v) => Math.abs(v))),
                )
                : undefined;
            const divergingBound = divergingExtent != null ? Math.ceil(divergingExtent * 1.18) : undefined;

            const categoryAxisConfig = {
                type: 'category' as const,
                data: barCategories,
                tooltip: categoryAxisLabelTooltip,
                axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                // Vertical bar: categoryAxis = xAxis (horizontal); horizontal bar: categoryAxis = yAxis (vertical).
                axisLabel: buildCategoryLabel(
                    barHorizontal ? 'y' : 'x',
                    barHorizontal ? 'vertical' : 'horizontal',
                    barCategories,
                    barVisibleCount,
                ),
            };
            const absValueLabel = Boolean(c.absValueLabel) || isDiverging;
            const baseValueAxisLabel = buildValueLabel(barHorizontal ? 'x' : 'y');
            const valueAxisConfig = {
                type: 'value' as const,
                ...(isPercentStack ? { min: 0, max: 100 } : {}),
                ...(divergingBound != null ? { min: -divergingBound, max: divergingBound } : {}),
                ...(resolvedAxisBreaks.length > 0 ? { breaks: resolvedAxisBreaks } : {}),
                axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                // Vertical bar: valueAxis = yAxis; horizontal bar: valueAxis = xAxis.
                axisLabel: isPercentStack
                    ? { ...baseValueAxisLabel, formatter: (val: number | string) => `${Number(val) || 0}%` }
                    : absValueLabel
                        ? { ...baseValueAxisLabel, formatter: (val: number | string) => String(Math.abs(Number(val) || 0)) }
                        : baseValueAxisLabel,
                splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
            };
            const barGrid = barDataZoom
                ? (barHorizontal
                    ? { ...axisGrid, right: Math.max(gridRight, 28) }
                    : { ...axisGrid, bottom: Math.max(gridBottom, 36) })
                : axisGrid;
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    confine: true,
                    axisPointer: { type: 'shadow' },
                    formatter: isPercentStack
                        ? (params: unknown) => {
                            const items = Array.isArray(params) ? params : [params];
                            const first = items[0] as { axisValueLabel?: unknown; name?: unknown; dataIndex?: number };
                            const head = String(first?.axisValueLabel ?? first?.name ?? '');
                            const dataIdx = typeof first?.dataIndex === 'number' ? first.dataIndex : -1;
                            const lines = items.map((it) => {
                                const row = it as { marker?: string; seriesName?: string; seriesIndex?: number; value?: unknown };
                                const rawVal = dataIdx >= 0 && typeof row.seriesIndex === 'number'
                                    ? processedBarSeries[row.seriesIndex]?.rawData?.[dataIdx]
                                    : undefined;
                                const pct = Number(row.value) || 0;
                                return rawVal != null
                                    ? `${row.marker ?? ''}${row.seriesName ?? ''}: ${rawVal} (${pct}%)`
                                    : `${row.marker ?? ''}${row.seriesName ?? ''}: ${pct}%`;
                            });
                            return [head, ...lines].join('<br/>');
                        }
                        : absValueLabel
                            ? (params: unknown) => {
                                const items = Array.isArray(params) ? params : [params];
                                const head = String((items[0] as { axisValueLabel?: unknown; name?: unknown })?.axisValueLabel
                                    ?? (items[0] as { name?: unknown })?.name ?? '');
                                const lines = items.map((it) => {
                                    const row = it as { marker?: string; seriesName?: string; value?: unknown };
                                    return `${row.marker ?? ''}${row.seriesName ?? ''}: ${Math.abs(Number(row.value) || 0)}`;
                                });
                                if (isDiverging && c.showNetDiff !== false && items.length >= 2) {
                                    const v0 = Math.abs(Number((items[0] as { value?: unknown })?.value) || 0);
                                    const v1 = Math.abs(Number((items[1] as { value?: unknown })?.value) || 0);
                                    const diffLabel = typeof c.netDiffLabel === 'string'
                                        ? c.netDiffLabel.trim()
                                        : '差值';
                                    lines.push(diffLabel ? `${escapeTooltipText(diffLabel)}: ${v0 - v1}` : String(v0 - v1));
                                }
                                return [head, ...lines].join('<br/>');
                            }
                            : axisTooltipFormatter,
                },
                xAxis: barHorizontal ? valueAxisConfig : categoryAxisConfig,
                yAxis: barHorizontal ? categoryAxisConfig : valueAxisConfig,
                series: processedBarSeries.map((s, idx) => {
                    const baseColor = seriesColors[idx] ?? t.echarts.colorPalette[idx % t.echarts.colorPalette.length];
                    const isLeftDiverging = barHorizontal
                        && Array.isArray(s.data)
                        && s.data.length > 0
                        && s.data.every((v) => Number(v) <= 0)
                        && s.data.some((v) => Number(v) < 0);
                    return {
                        name: s.name,
                        type: 'bar',
                        data: s.data,
                        stack: barStackGroup,
                        ...(barShowBackground ? {
                            showBackground: true,
                            backgroundStyle: {
                                color: (c.barBackgroundColor as string) || 'rgba(148, 163, 184, 0.14)',
                                borderRadius: barBorderRadius,
                            },
                        } : {}),
                        label: {
                            show: axisSeriesLabelShow && (resolvedAxisSeriesLabelStrategy === 'all' || isPercentStack || isDiverging || idx === 0),
                            position: isPercentStack
                                ? 'inside'
                                : (barHorizontal ? (isLeftDiverging ? 'left' : 'right') : axisBarLabelPosition),
                            color: isPercentStack ? '#ffffff' : axisBarLabelColor,
                            fontSize: seriesLabelFontSize,
                            distance: isTinyCanvas ? 2 : 6,
                            formatter: isPercentStack
                                ? (p: { value?: unknown }) => {
                                    const pct = Number(p?.value) || 0;
                                    return pct >= 8 ? `${pct}%` : '';
                                }
                                : absValueLabel
                                    ? (p: { value?: unknown }) => String(Math.abs(Number(p?.value) || 0))
                                    : axisSeriesLabelFormatter,
                        },
                        labelLayout: { hideOverlap: String(c.axisSeriesLabelStrategy ?? 'auto').trim().toLowerCase() !== 'all' },
                        itemStyle: {
                            // c.barBorderRadius 控制圆角，横向柱子顶部在右(负向蝴蝶图在左)，纵向柱子顶部在上
                            borderRadius: isPercentStack
                                ? 0
                                : (barHorizontal
                                    ? (isLeftDiverging ? [barBorderRadius, 0, 0, barBorderRadius] : [0, barBorderRadius, barBorderRadius, 0])
                                    : [barBorderRadius, barBorderRadius, 0, 0]),
                            color: c.barGradient === false ? baseColor : seriesColors[idx]
                                ? {
                                    // 用户指定单色 → 做一个同色系渐变（浅到深）避免死板
                                    type: 'linear',
                                    x: 0, y: 0, x2: barHorizontal ? 1 : 0, y2: barHorizontal ? 0 : 1,
                                    colorStops: [
                                        { offset: 0, color: toAlphaHex(baseColor, 0.95) },
                                        { offset: 1, color: toAlphaHex(baseColor, 0.6) },
                                    ],
                                }
                                : {
                                    type: 'linear',
                                    x: 0, y: 0, x2: barHorizontal ? 1 : 0, y2: barHorizontal ? 0 : 1,
                                    colorStops: [
                                        { offset: 0, color: t.barGradient[0] },
                                        { offset: 1, color: t.barGradient[1] },
                                    ],
                                },
                        },
                        emphasis: {
                            focus: 'series',
                            itemStyle: {
                                shadowBlur: 10,
                                shadowColor: 'rgba(0,0,0,0.18)',
                            },
                        },
                    };
                }),
                grid: barGrid,
                ...(barDataZoom ? { dataZoom: barDataZoom } : {}),
            }, echartsClickHandler);
        }

        case 'scatter-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const RISK_COLORS: Record<string, string> = { '高': '#ff4d4f', '中': '#faad14', '低': '#52c41a' };
            const scatterSeries = c.series as Array<{ name: string; data: number[][] }> | undefined;
            const scatterData = c.data as number[][] | undefined;
            const scatterJitter = Math.max(0, pickNum(c.jitter) ?? 0);
            const quadrants = c.quadrants as { xMid?: number; yMid?: number; labels?: string[] } | undefined;
            const useFreeYAxis = Boolean(quadrants || c.freeYAxis === true || scatterJitter > 0);
            const builtSeries: Array<Record<string, unknown>> = scatterSeries?.length
                ? scatterSeries.map((s, idx) => ({
                    name: s.name,
                    type: 'scatter' as const,
                    data: s.data,
                    symbolSize: (val: number[]) => Math.max(Math.min((val[2] ?? 1) * 8, 46), 8),
                    itemStyle: { color: RISK_COLORS[s.name] || seriesColors[idx] || t.scatterColor },
                }))
                : [{
                    type: 'scatter' as const,
                    data: scatterData || [],
                    symbolSize: (val: number[]) => (Array.isArray(val) && val[2] != null ? Math.max(Math.min(Number(val[2]) * 6, 46), 8) : 10),
                    itemStyle: { color: seriesColors[0] || t.scatterColor },
                }];
            if (quadrants && builtSeries.length > 0) {
                const xMid = pickNum(quadrants.xMid);
                const yMid = pickNum(quadrants.yMid);
                const qLines: Array<Record<string, unknown>> = [];
                if (xMid != null) qLines.push({ xAxis: xMid, lineStyle: { color: 'rgba(148,163,184,0.65)', type: 'dashed' } });
                if (yMid != null) qLines.push({ yAxis: yMid, lineStyle: { color: 'rgba(148,163,184,0.65)', type: 'dashed' } });
                if (qLines.length > 0) {
                    builtSeries[0] = {
                        ...builtSeries[0],
                        markLine: { silent: true, symbol: ['none', 'none'], data: qLines },
                    };
                }
            }
            const scatterDataZoom = buildAxisDataZoomOption({
                enabled: enableDataZoom,
                horizontal: false,
                categoryCount: 0,
            });
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    formatter: (params: any) => {
                        const d = params.data || [];
                        if (useFreeYAxis) {
                            const xLabel = (c as any).xAxisName || 'X';
                            const yLabel = (c as any).yAxisName || 'Y';
                            return `${params.seriesName ? `${params.seriesName}<br/>` : ''}${xLabel}: ${d[0] ?? ''}<br/>${yLabel}: ${d[1] ?? ''}${d[2] != null ? `<br/>大小: ${d[2]}` : ''}`;
                        }
                        return `${params.seriesName}<br/>超期: ${d[0]}天<br/>节点数: ${d[2] ?? 1}`;
                    },
                },
                xAxis: {
                    name: (c as any).xAxisName || '',
                    ...(scatterJitter > 0 ? { jitter: scatterJitter } : {}),
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildValueLabel('x'),
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                },
                yAxis: useFreeYAxis
                    ? {
                        name: (c as any).yAxisName || '',
                        type: 'value' as const,
                        ...(scatterJitter > 0 ? { jitter: scatterJitter } : {}),
                        axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                        axisLabel: buildValueLabel('y'),
                        splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                    }
                    : {
                        name: (c as any).yAxisName || '',
                        type: 'value' as const,
                        axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                        axisLabel: buildValueLabel('y', (v: unknown) => ['', '低', '中', '高'][Number(v)] || String(v)),
                        splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                        min: 0,
                        max: 4,
                        interval: 1,
                    },
                series: builtSeries,
                grid: scatterDataZoom ? { ...axisGrid, bottom: Math.max(gridBottom, 36) } : axisGrid,
                // 启用 visualMap 时依据 value[2] 将数据按范围映射到调色板
                ...(c.enableVisualMap === true ? {
                    visualMap: {
                        min: pickNum(c.visualMapMin) ?? 0,
                        max: pickNum(c.visualMapMax) ?? 100,
                        dimension: 2,
                        calculable: true,
                        orient: 'horizontal',
                        left: 'center',
                        bottom: scatterDataZoom ? 32 : 8,
                        inRange: { color: t.echarts.colorPalette },
                        textStyle: { color: t.textSecondary },
                    },
                } : {}),
                ...(scatterDataZoom ? { dataZoom: scatterDataZoom } : {}),
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'combo-chart': {
            const comboSeries = Array.isArray(c.series) ? (c.series as Array<{ name: string; type: 'bar' | 'line'; yAxisIndex?: number; stack?: string; data: number[] }>) : [];
            const comboBarStack = String(c.stackMode ?? 'off') !== 'off' ? 'total' : undefined;
            const comboCategories = Array.isArray(c.xAxisData) ? (c.xAxisData as string[]) : [];
            const maxSeriesYAxisIdx = comboSeries.reduce(
                (max, s) => Math.max(max, typeof s.yAxisIndex === 'number' && s.yAxisIndex >= 0 ? Math.floor(s.yAxisIndex) : 0),
                0,
            );
            const baseComboYAxis = Array.isArray(c.yAxis) && c.yAxis.length > 0
                ? (c.yAxis as Array<Record<string, unknown>>)
                : [{}];
            const comboYAxis = baseComboYAxis.length > maxSeriesYAxisIdx
                ? baseComboYAxis
                : [...baseComboYAxis, ...Array.from({ length: maxSeriesYAxisIdx + 1 - baseComboYAxis.length }, () => ({}))];
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    confine: true,
                    axisPointer: { type: 'cross' },
                    formatter: axisTooltipFormatter,
                },
                xAxis: {
                    type: 'category',
                    data: comboCategories,
                    tooltip: categoryAxisLabelTooltip,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildCategoryLabel('x', 'horizontal', comboCategories),
                },
                yAxis: comboYAxis.map((rawY, i) => {
                    const y = (rawY && typeof rawY === 'object' ? rawY : {}) as Record<string, unknown>;
                    const itemFontSize = pickPositiveFiniteNumber(y.labelFontSize) ?? yAxisFontSize;
                    const itemColor = pickTrimmedString(y.labelColor) ?? yAxisLabelColor;
                    const itemRotateRaw = pickFiniteNumber(y.labelRotate);
                    const itemRotate = itemRotateRaw !== undefined
                        ? clampNumber(itemRotateRaw, 0, -90, 90)
                        : yAxisLabelRotate;
                    const parsedItemPolicy = parseAxisLabelPolicy(y);
                    const itemPolicy = {
                        intervalMode: y.labelIntervalMode !== undefined ? parsedItemPolicy.intervalMode : (yAxisLabelPolicy?.intervalMode ?? 'auto'),
                        interval: y.labelInterval !== undefined ? parsedItemPolicy.interval : yAxisLabelPolicy?.interval,
                        hideOverlap: typeof y.hideOverlap === 'boolean' ? y.hideOverlap : yAxisLabelPolicy?.hideOverlap,
                        overflow: y.labelOverflow !== undefined ? parsedItemPolicy.overflow : (yAxisLabelPolicy?.overflow ?? 'auto'),
                        width: y.labelWidth !== undefined ? parsedItemPolicy.width : yAxisLabelPolicy?.width,
                    };
                    const itemSplitLineShow = typeof y.splitLineShow === 'boolean' ? y.splitLineShow : (i === 0);
                    const itemSplitLineColor = pickTrimmedString(y.splitLineColor) ?? t.echarts.splitLineColor;
                    return {
                        ...(typeof y.show === 'boolean' ? { show: y.show } : {}),
                        type: pickTrimmedString(y.type) ?? 'value',
                        name: typeof y.name === 'string' ? y.name : undefined,
                        nameTextStyle: { color: itemColor, fontSize: itemFontSize },
                        min: y.min,
                        max: y.max,
                        position: i === 0 ? 'left' : 'right',
                        axisLine: { show: true, lineStyle: { color: t.echarts.axisLineColor } },
                        axisLabel: resolveValueAxisLabelOptions({
                            color: itemColor,
                            fontSize: itemFontSize,
                            rotate: itemRotate,
                            policy: itemPolicy,
                        }),
                        splitLine: { show: itemSplitLineShow, lineStyle: { color: itemSplitLineColor } },
                    };
                }),
                series: comboSeries.map((s, idx) => ({
                    name: s.name,
                    type: s.type || 'bar',
                    yAxisIndex: s.yAxisIndex || 0,
                    ...((s.type || 'bar') === 'bar' && (s.stack || comboBarStack) ? { stack: s.stack || comboBarStack } : {}),
                    data: s.data,
                    smooth: s.type === 'line',
                    label: {
                        show: axisSeriesLabelShow && (resolvedAxisSeriesLabelStrategy === 'all' || idx === 0),
                        position: s.type === 'line' ? axisLineLabelPosition : axisBarLabelPosition,
                        color: t.textPrimary,
                        fontSize: seriesLabelFontSize,
                    },
                    labelLayout: { hideOverlap: true },
                    ...(s.type === 'bar' ? {
                        itemStyle: {
                            borderRadius: [4, 4, 0, 0],
                            color: seriesColors[idx] || {
                                type: 'linear', x: 0, y: 0, x2: 0, y2: 1,
                                colorStops: [{ offset: 0, color: t.barGradient[0] }, { offset: 1, color: t.barGradient[1] }],
                            },
                        },
                    } : {
                        lineStyle: seriesColors[idx] ? { color: seriesColors[idx] } : {},
                        itemStyle: seriesColors[idx] ? { color: seriesColors[idx] } : {},
                        areaStyle: { opacity: 0.15, ...(seriesColors[idx] ? { color: seriesColors[idx] } : {}) },
                    }),
                })),
                grid: axisGrid,
            }, echartsClickHandler);
        }

        case 'waterfall-chart': {
            const waterfallData = (c.data as Array<{ name: string; value: number; isTotal?: boolean }>) || [];
            const wfCategories = waterfallData.map(d => d.name);
            let runningTotal = 0;
            const transparentBars: number[] = [];
            const positiveBars: (number | '-')[] = [];
            const negativeBars: (number | '-')[] = [];
            for (const item of waterfallData) {
                if (item.isTotal) {
                    transparentBars.push(0);
                    positiveBars.push(item.value >= 0 ? item.value : '-');
                    negativeBars.push(item.value < 0 ? Math.abs(item.value) : '-');
                    runningTotal = item.value;
                } else {
                    if (item.value >= 0) {
                        transparentBars.push(runningTotal);
                        positiveBars.push(item.value);
                        negativeBars.push('-');
                    } else {
                        transparentBars.push(runningTotal + item.value);
                        positiveBars.push('-');
                        negativeBars.push(Math.abs(item.value));
                    }
                    runningTotal += item.value;
                }
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: { show: false },
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    confine: true,
                    axisPointer: { type: 'shadow' },
                    formatter: (params: unknown) => {
                        const items = params as Array<{ seriesName: string; value: unknown; dataIndex: number }>;
                        const idx = items[0]?.dataIndex ?? 0;
                        const d = waterfallData[idx];
                        return d ? `${formatOrgShortName(d.name, orgShortNameMap)}: ${d.value >= 0 ? '+' : ''}${d.value}` : '';
                    },
                },
                xAxis: {
                    type: 'category',
                    data: wfCategories,
                    tooltip: categoryAxisLabelTooltip,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildCategoryLabel('x', 'horizontal', wfCategories),
                },
                yAxis: {
                    type: 'value',
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildValueLabel('y'),
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                },
                series: [
                    {
                        name: '辅助',
                        type: 'bar',
                        stack: 'waterfall',
                        data: transparentBars,
                        itemStyle: { borderColor: 'transparent', color: 'transparent' },
                        emphasis: { itemStyle: { borderColor: 'transparent', color: 'transparent' } },
                    },
                    {
                        name: '增加',
                        type: 'bar',
                        stack: 'waterfall',
                        data: positiveBars,
                        itemStyle: { color: '#10b981', borderRadius: [4, 4, 0, 0] },
                        label: {
                            show: true,
                            position: 'top',
                            color: t.textPrimary,
                            fontSize: seriesLabelFontSize,
                            formatter: (p: { value: unknown }) => p.value === '-' ? '' : `+${p.value}`,
                        },
                    },
                    {
                        name: '减少',
                        type: 'bar',
                        stack: 'waterfall',
                        data: negativeBars,
                        itemStyle: { color: '#ef4444', borderRadius: [4, 4, 0, 0] },
                        label: {
                            show: true,
                            position: 'bottom',
                            color: t.textPrimary,
                            fontSize: seriesLabelFontSize,
                            formatter: (p: { value: unknown; dataIndex: number }) => {
                                if (p.value === '-') return '';
                                const d = waterfallData[p.dataIndex];
                                return d ? String(d.value) : '';
                            },
                        },
                    },
                ],
                grid: axisGrid,
            }, echartsClickHandler);
        }

        case 'candlestick-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const candleRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            const candleDates: string[] = [];
            const ohlcData: number[][] = [];
            for (const row of candleRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                candleDates.push(String(vals[0] ?? ''));
                ohlcData.push([Number(vals[1] ?? 0), Number(vals[2] ?? 0), Number(vals[3] ?? 0), Number(vals[4] ?? 0)]);
            }
            const candleSeries: Array<Record<string, any>> = [
                {
                    type: 'candlestick',
                    data: ohlcData,
                    itemStyle: {
                        color: (c.upColor as string) || '#ec0000',
                        color0: (c.downColor as string) || '#00da3c',
                        borderColor: (c.upColor as string) || '#ec0000',
                        borderColor0: (c.downColor as string) || '#00da3c',
                    },
                },
            ];
            if (c.showMA) {
                const maPeriods = String(c.maPeriods ?? '5,10,20').split(',').map(Number).filter(n => n > 0);
                const maColors = ['#f5a623', '#f56c6c', '#409eff', '#67c23a'];
                for (let pi = 0; pi < maPeriods.length; pi++) {
                    const period = maPeriods[pi];
                    const maData: (number | null)[] = [];
                    for (let i = 0; i < ohlcData.length; i++) {
                        if (i < period - 1) {
                            maData.push(null);
                        } else {
                            let sum = 0;
                            for (let j = 0; j < period; j++) sum += ohlcData[i - j][1]; // close
                            maData.push(sum / period);
                        }
                    }
                    candleSeries.push({
                        name: `MA${period}`,
                        type: 'line',
                        data: maData,
                        smooth: true,
                        showSymbol: false,
                        lineStyle: { width: 1, color: maColors[pi % maColors.length] },
                        itemStyle: { color: maColors[pi % maColors.length] },
                    });
                }
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    axisPointer: { type: 'cross' },
                },
                xAxis: {
                    type: 'category',
                    data: candleDates,
                    tooltip: categoryAxisLabelTooltip,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildCategoryLabel('x', 'horizontal', candleDates),
                },
                yAxis: {
                    type: 'value',
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildValueLabel('y'),
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                },
                series: candleSeries,
                grid: axisGrid,
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'boxplot-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const boxRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            const boxCategories: string[] = [];
            const boxData: number[][] = [];
            const outlierData: Array<[number, number]> = [];
            for (let i = 0; i < boxRows.length; i++) {
                const row = boxRows[i];
                const vals = Array.isArray(row) ? row : Object.values(row);
                if (vals.length >= 6) {
                    boxCategories.push(String(vals[0] ?? ''));
                    boxData.push([Number(vals[1]), Number(vals[2]), Number(vals[3]), Number(vals[4]), Number(vals[5])]);
                    // outliers from index 6+
                    if (c.showOutliers) {
                        for (let j = 6; j < vals.length; j++) {
                            if (vals[j] != null) outlierData.push([i, Number(vals[j])]);
                        }
                    }
                } else if (vals.length >= 5) {
                    boxData.push([Number(vals[0]), Number(vals[1]), Number(vals[2]), Number(vals[3]), Number(vals[4])]);
                }
            }
            const boxHorizontal = c.orient === 'horizontal';
            const boxCategoryAxis = {
                type: 'category' as const,
                data: boxCategories,
                tooltip: categoryAxisLabelTooltip,
                axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                axisLabel: buildCategoryLabel(
                    boxHorizontal ? 'y' : 'x',
                    boxHorizontal ? 'vertical' : 'horizontal',
                    boxCategories,
                ),
            };
            const boxValueAxis = {
                type: 'value' as const,
                axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                axisLabel: buildValueLabel(boxHorizontal ? 'x' : 'y'),
                splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
            };
            const boxSeries: Array<Record<string, any>> = [
                { type: 'boxplot', data: boxData },
            ];
            if (c.showOutliers && outlierData.length > 0) {
                boxSeries.push({
                    type: 'scatter',
                    data: outlierData,
                    symbolSize: 6,
                    itemStyle: { color: seriesColors[0] || t.scatterColor },
                });
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: { ...themeOptions.tooltip, trigger: 'item' },
                xAxis: boxHorizontal ? boxValueAxis : boxCategoryAxis,
                yAxis: boxHorizontal ? boxCategoryAxis : boxValueAxis,
                series: boxSeries,
                grid: axisGrid,
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'pictorialBar-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const picRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            const picCategories: string[] = [];
            const picValues: number[] = [];
            for (const row of picRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                picCategories.push(String(vals[0] ?? ''));
                picValues.push(Number(vals[1] ?? 0));
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'axis',
                    axisPointer: { type: 'shadow' },
                    formatter: axisTooltipFormatter,
                },
                xAxis: {
                    type: 'category',
                    data: picCategories,
                    tooltip: categoryAxisLabelTooltip,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildCategoryLabel('x', 'horizontal', picCategories),
                },
                yAxis: {
                    type: 'value',
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: buildValueLabel('y'),
                    splitLine: { lineStyle: { color: t.echarts.splitLineColor } },
                },
                series: [{
                    type: 'pictorialBar',
                    data: picValues,
                    symbol: (c.symbol as string) || 'circle',
                    symbolRepeat: c.symbolRepeat ? 'fixed' : false,
                    barWidth: (c.barWidth as number) || 30,
                    symbolSize: ['100%', '100%'],
                    itemStyle: { color: seriesColors[0] || t.echarts.colorPalette[0] },
                }],
                grid: axisGrid,
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        default:
            return null;
    }
}
