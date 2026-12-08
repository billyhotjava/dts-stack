import type { ReactNode } from 'react';
import { formatOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

export function renderPieChart(type: string, props: EChartsRendererProps): ReactNode | null {
    const {
        c, t,
        renderEChartWithHandles,
        themeOptions, chartMotionOption, chartTitleLayout, legendConfig, seriesColors,
        seriesLabelFontSize,
        plotCenterX, plotCenterY, pieInnerRadius, pieOuterRadius, pieLabelShow, pieLabelPosition,
        funnelLeft, funnelRight, funnelTop, funnelBottom, funnelLabelShow, funnelLabelPosition,
        seriesLabelLineLength, seriesLabelLineLength2, seriesLabelMinAngle,
        echartsClickHandler,
        orgShortNameMap,
    } = props;

    const formatDept = (value: unknown) => formatOrgShortName(value, orgShortNameMap);

    // pie 视觉增强开关：用户可配 c.roseType ('radius'|'area'|'') 切换南丁格尔；
    // c.padAngle 控制扇形之间的间隙；c.pieBorderRadius 让扇形出圆角。
    const roseType = (typeof c.roseType === 'string' && c.roseType.trim())
        ? c.roseType.trim() as 'radius' | 'area'
        : undefined;
    const padAngle = typeof c.padAngle === 'number' ? c.padAngle : 2;
    const pieBorderRadius = typeof c.pieBorderRadius === 'number' ? c.pieBorderRadius : 6;
    const halfDonut = c.halfDonut === true;

    switch (type) {
        case 'pie-chart':
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    trigger: 'item',
                    formatter: (params: { name?: unknown; value?: unknown; percent?: unknown }) =>
                        `${formatDept(params?.name)}: ${params?.value ?? ''} (${params?.percent ?? 0}%)`,
                },
                series: [{
                    type: 'pie',
                    center: halfDonut && c.plotCenterY == null ? [plotCenterX, '74%'] : [plotCenterX, plotCenterY],
                    radius: halfDonut && c.pieInnerRadius == null && c.pieOuterRadius == null
                        ? ['48%', '88%']
                        : [pieInnerRadius, pieOuterRadius],
                    ...(halfDonut ? { startAngle: 180, endAngle: 360 } : {}),
                    avoidLabelOverlap: true,
                    ...(roseType ? { roseType } : {}),
                    padAngle,
                    itemStyle: {
                        borderRadius: pieBorderRadius,
                        borderColor: t.echarts.tooltipBg || '#fff',
                        borderWidth: 2,
                    },
                    label: {
                        show: pieLabelShow,
                        position: pieLabelPosition,
                        color: t.pieLabelColor,
                        fontSize: seriesLabelFontSize,
                        formatter: pieLabelPosition === 'inside'
                            ? '{d}%'
                            : (params: { name?: unknown; percent?: unknown }) =>
                                `${formatDept(params?.name)}: ${params?.percent ?? 0}%`,
                    },
                    labelLine: {
                        show: pieLabelShow && pieLabelPosition !== 'inside',
                        length: seriesLabelLineLength,
                        length2: seriesLabelLineLength2,
                        smooth: 0.2,
                    },
                    minShowLabelAngle: seriesLabelMinAngle,
                    labelLayout: pieLabelPosition === 'inside'
                        ? { hideOverlap: true }
                        : { hideOverlap: true, moveOverlap: 'shiftY' },
                    emphasis: {
                        focus: 'self',
                        itemStyle: {
                            shadowBlur: 18,
                            shadowColor: 'rgba(0,0,0,0.22)',
                        },
                        scale: true,
                        scaleSize: 6,
                    },
                    data: c.data as Array<{ name: string; value: number }>,
                }],
            }, echartsClickHandler);

        case 'gauge-chart': {
            // 进度条渐变：用主题调色板前两色沿环向渐变，视觉更有层次
            const gaugeColor = (seriesColors && seriesColors.length >= 2)
                ? seriesColors
                : t.echarts.colorPalette.slice(0, 4);
            const gaugeVariant = String(c.gaugeVariant ?? 'default').trim().toLowerCase();
            const gaugeMin = typeof c.min === 'number' && Number.isFinite(c.min) ? c.min : 0;
            const gaugeMax = typeof c.max === 'number' && Number.isFinite(c.max) ? c.max : 100;
            const gaugeValue = c.value != null && Number.isFinite(Number(c.value)) ? Number(c.value) : 0;
            const gaugeUnit = typeof c.unit === 'string'
                ? c.unit
                : (typeof c.suffix === 'string' ? c.suffix : '%');
            const titleFontSize = (c.titleFontSize as number) || 14;
            const detailFontSize = (c.detailFontSize as number) || 26;
            const stageColors: Array<[number, string]> = Array.isArray(c.stageColors) && c.stageColors.length > 0
                ? (c.stageColors as Array<[number, string]>)
                : [[0.6, '#ef4444'], [0.85, '#f59e0b'], [1, '#10b981']];

            if (gaugeVariant === 'ring') {
                const rawRings = Array.isArray(c.rings) && c.rings.length > 0
                    ? (c.rings as Array<{ name?: string; value?: number }>)
                    : (Array.isArray(c.data) && c.data.length > 0 && typeof c.data[0] === 'object' && !Array.isArray(c.data[0])
                        ? (c.data as Array<{ name?: string; value?: number }>)
                        : [{ name: String(c.title ?? '完成率'), value: gaugeValue }]);
                const rings = rawRings.slice(0, 4).map((item, idx) => ({
                    name: String(item?.name ?? `指标${idx + 1}`),
                    value: Number(item?.value ?? 0) || 0,
                    title: {
                        offsetCenter: rawRings.length === 1
                            ? ['0%', '-14%']
                            : ['0%', `${-30 + idx * 24}%`],
                    },
                    detail: {
                        valueAnimation: true,
                        offsetCenter: rawRings.length === 1
                            ? ['0%', '14%']
                            : ['0%', `${-18 + idx * 24}%`],
                    },
                    itemStyle: { color: gaugeColor[idx % gaugeColor.length] },
                }));
                return renderEChartWithHandles({
                    ...themeOptions,
                    ...chartMotionOption,
                    ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                    title: chartTitleLayout.titleOption,
                    tooltip: {
                        ...themeOptions.tooltip,
                        trigger: 'item',
                        formatter: (p: { name?: string; value?: unknown }) => `${p?.name ?? ''}: ${p?.value ?? 0}${gaugeUnit}`,
                    },
                    series: [{
                        type: 'gauge',
                        min: gaugeMin,
                        max: gaugeMax,
                        startAngle: 90,
                        endAngle: -270,
                        radius: '88%',
                        pointer: { show: false },
                        progress: {
                            show: true,
                            overlap: false,
                            roundCap: true,
                            clip: false,
                            itemStyle: { borderWidth: 1, borderColor: t.echarts.tooltipBg || '#fff' },
                        },
                        axisLine: { lineStyle: { width: rings.length > 1 ? 10 : 14, color: [[1, t.gauge.axisLineColor]] } },
                        splitLine: { show: false },
                        axisTick: { show: false },
                        axisLabel: { show: false },
                        data: rings,
                        title: { fontSize: Math.max(11, titleFontSize - (rings.length > 1 ? 2 : 0)), color: t.gauge.titleColor },
                        detail: {
                            width: 64,
                            height: 18,
                            fontSize: rings.length > 1 ? Math.max(12, detailFontSize - 10) : detailFontSize,
                            color: 'inherit',
                            fontWeight: 700,
                            formatter: `{value}${gaugeUnit}`,
                        },
                    }],
                }, echartsClickHandler);
            }

            if (gaugeVariant === 'semicircle') {
                const ratio = gaugeMax > gaugeMin ? (gaugeValue - gaugeMin) / (gaugeMax - gaugeMin) : 0;
                const activeColor = (stageColors.find(([limit]) => ratio <= limit) ?? stageColors[stageColors.length - 1])?.[1]
                    ?? gaugeColor[0];
                return renderEChartWithHandles({
                    ...themeOptions,
                    ...chartMotionOption,
                    tooltip: {
                        ...themeOptions.tooltip,
                        formatter: () => `${String(c.title ?? '')}: ${gaugeValue}${gaugeUnit}`,
                    },
                    series: [{
                        type: 'gauge',
                        min: gaugeMin,
                        max: gaugeMax,
                        startAngle: 180,
                        endAngle: 0,
                        center: ['50%', '72%'],
                        radius: '94%',
                        pointer: { show: false },
                        progress: {
                            show: true,
                            width: 16,
                            roundCap: true,
                            itemStyle: { color: seriesColors[0] || activeColor },
                        },
                        axisLine: {
                            roundCap: true,
                            lineStyle: { width: 16, color: [[1, t.gauge.axisLineColor]] },
                        },
                        axisTick: { show: false },
                        splitLine: { show: false },
                        axisLabel: { show: false },
                        title: {
                            show: true,
                            offsetCenter: [0, '24%'],
                            fontSize: titleFontSize,
                            fontWeight: 600,
                            color: t.gauge.titleColor,
                        },
                        detail: {
                            valueAnimation: true,
                            fontSize: detailFontSize,
                            fontWeight: 700,
                            offsetCenter: [0, '-14%'],
                            color: t.gauge.detailColor,
                            formatter: `{value}${gaugeUnit}`,
                        },
                        data: [{ value: gaugeValue, name: String(c.title ?? '') }],
                    }],
                }, echartsClickHandler);
            }

            if (gaugeVariant === 'stage' || gaugeVariant === 'grade') {
                const isGrade = gaugeVariant === 'grade';
                const gradeZones: Array<[number, string]> = isGrade
                    ? [[0.25, '#ef4444'], [0.5, '#f59e0b'], [0.75, '#3b82f6'], [1, '#10b981']]
                    : stageColors;
                return renderEChartWithHandles({
                    ...themeOptions,
                    ...chartMotionOption,
                    series: [{
                        type: 'gauge',
                        min: gaugeMin,
                        max: gaugeMax,
                        startAngle: isGrade ? 180 : 210,
                        endAngle: isGrade ? 0 : -30,
                        center: isGrade ? ['50%', '72%'] : ['50%', '56%'],
                        radius: isGrade ? '92%' : '88%',
                        splitNumber: isGrade ? 4 : 5,
                        axisLine: { lineStyle: { width: 14, color: gradeZones } },
                        pointer: {
                            length: '56%',
                            width: 6,
                            itemStyle: { color: 'auto' },
                        },
                        axisTick: { distance: -14, length: 5, lineStyle: { color: '#fff', width: 1.5 } },
                        splitLine: { distance: -14, length: 14, lineStyle: { color: '#fff', width: 2 } },
                        axisLabel: {
                            color: isGrade ? 'inherit' : t.gauge.axisLabelColor,
                            distance: isGrade ? 22 : 20,
                            fontSize: 11,
                            ...(isGrade ? {
                                formatter: (v: number) => {
                                    const r = gaugeMax > gaugeMin ? (v - gaugeMin) / (gaugeMax - gaugeMin) : 0;
                                    if (r >= 0.875) return '优';
                                    if (r >= 0.625) return '良';
                                    if (r >= 0.375) return '中';
                                    if (r >= 0.125) return '差';
                                    return '';
                                },
                            } : {}),
                        },
                        title: {
                            show: true,
                            offsetCenter: [0, isGrade ? '22%' : '68%'],
                            fontSize: titleFontSize,
                            color: t.gauge.titleColor,
                        },
                        detail: {
                            valueAnimation: true,
                            fontSize: detailFontSize,
                            fontWeight: 700,
                            offsetCenter: [0, isGrade ? '-12%' : '40%'],
                            color: 'inherit',
                            formatter: `{value}${gaugeUnit}`,
                        },
                        data: [{ value: gaugeValue, name: String(c.title ?? '') }],
                    }],
                }, echartsClickHandler);
            }

            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                series: [{
                    type: 'gauge',
                    min: gaugeMin,
                    max: gaugeMax,
                    progress: {
                        show: true,
                        width: 18,
                        itemStyle: {
                            // 进度条圆角 + 同色系渐变
                            color: {
                                type: 'linear',
                                x: 0, y: 0, x2: 1, y2: 0,
                                colorStops: [
                                    { offset: 0, color: gaugeColor[0] },
                                    { offset: 1, color: gaugeColor[1] ?? gaugeColor[0] },
                                ],
                            },
                        },
                    },
                    axisLine: { lineStyle: { width: 18, color: [[1, t.gauge.axisLineColor]] } },
                    axisTick: { show: false },
                    splitLine: { length: 10, lineStyle: { width: 2, color: t.gauge.splitLineColor } },
                    axisLabel: { distance: 25, color: t.gauge.axisLabelColor, fontSize: 12 },
                    pointer: {
                        icon: 'path://M12.8,0.7l12,40.1H0.7L12.8,0.7z',
                        length: '12%',
                        width: 10,
                        itemStyle: { color: 'auto', shadowBlur: 6, shadowColor: 'rgba(0,0,0,0.25)' },
                    },
                    anchor: { show: true, showAbove: true, size: 18, itemStyle: { borderWidth: 6 } },
                    title: { show: true, offsetCenter: [0, '70%'], fontSize: titleFontSize, color: t.gauge.titleColor },
                    detail: { valueAnimation: true, fontSize: detailFontSize, offsetCenter: [0, '45%'], color: t.gauge.detailColor, formatter: `{value}${gaugeUnit}` },
                    data: [{ value: gaugeValue, name: c.title as string }],
                }],
            }, echartsClickHandler);
        }

        case 'funnel-chart': {
            const funnelData = (c.data as Array<{ name: string; value: number }>) || [];
            const autoMax = Math.max(1, ...funnelData.map((item) => Math.abs(Number(item?.value ?? 0))));
            const funnelMax = typeof c.funnelMax === 'number' && Number.isFinite(c.funnelMax) ? c.funnelMax : autoMax;
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'item',
                    formatter: (params: { name?: unknown; value?: unknown }) =>
                        `${formatDept(params?.name)}: ${params?.value ?? ''}`,
                },
                series: [{
                    type: 'funnel',
                    left: funnelLeft,
                    right: funnelRight,
                    top: funnelTop,
                    bottom: funnelBottom,
                    min: 0,
                    max: funnelMax,
                    minSize: typeof c.minSize === 'string' ? c.minSize : '22%',
                    maxSize: typeof c.maxSize === 'string' ? c.maxSize : '96%',
                    sort: (c.funnelSort as 'descending' | 'ascending' | 'none') || 'descending',
                    gap: 3,
                    label: {
                        show: funnelLabelShow,
                        position: funnelLabelPosition,
                        color: t.funnelLabelColor,
                        fontSize: seriesLabelFontSize,
                        formatter: (params: { name?: unknown; value?: unknown }) => {
                            const displayName = formatDept(params?.name);
                            return funnelLabelPosition === 'right' ? `${displayName}: ${params?.value ?? ''}` : displayName;
                        },
                    },
                    labelLine: {
                        show: funnelLabelShow && funnelLabelPosition === 'right',
                        length: seriesLabelLineLength,
                        length2: seriesLabelLineLength2,
                    },
                    data: funnelData,
                }],
            }, echartsClickHandler);
        }

        default:
            return null;
    }
}
