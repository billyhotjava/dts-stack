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
                    center: [plotCenterX, plotCenterY],
                    radius: [pieInnerRadius, pieOuterRadius],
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
                : t.echarts.colorPalette.slice(0, 3);
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                series: [{
                    type: 'gauge',
                    min: c.min as number,
                    max: c.max as number,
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
                    title: { show: true, offsetCenter: [0, '70%'], fontSize: (c.titleFontSize as number) || 14, color: t.gauge.titleColor },
                    detail: { valueAnimation: true, fontSize: 28, offsetCenter: [0, '45%'], color: t.gauge.detailColor, formatter: '{value}%' },
                    data: [{ value: c.value != null ? Number(c.value) : 0, name: c.title as string }],
                }],
            });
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
