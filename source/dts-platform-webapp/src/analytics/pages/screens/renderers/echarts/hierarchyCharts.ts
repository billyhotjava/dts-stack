import type { ReactNode } from 'react';
import { formatOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

export function renderHierarchyChart(type: string, props: EChartsRendererProps): ReactNode | null {
    const {
        c, t,
        renderEChartWithHandles,
        themeOptions, chartMotionOption, chartTitleLayout, seriesColors,
        seriesLabelFontSize,
        echartsClickHandler,
        orgShortNameMap,
    } = props;

    const formatDept = (value: unknown) => formatOrgShortName(value, orgShortNameMap);
    const formatItemName = (params: { name?: unknown }) => formatDept(params?.name);
    const formatItemTooltip = (params: { name?: unknown; value?: unknown }) =>
        `${formatDept(params?.name)}: ${params?.value ?? ''}`;

    switch (type) {
        case 'treemap-chart':
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: { formatter: formatItemTooltip },
                series: [{
                    type: 'treemap',
                    data: c.data as Array<{ name: string; value?: number; children?: unknown[] }>,
                    leafDepth: 1,
                    roam: false,
                    breadcrumb: { show: true, itemStyle: { textStyle: { color: t.textPrimary } } },
                    label: { show: true, color: '#fff', fontSize: seriesLabelFontSize || 12, formatter: formatItemName },
                    upperLabel: { show: true, height: 20, color: '#fff', fontSize: 11, formatter: formatItemName },
                    levels: [
                        { itemStyle: { borderColor: t.echarts.splitLineColor, borderWidth: 2, gapWidth: 2 } },
                        { itemStyle: { borderColor: t.echarts.splitLineColor, borderWidth: 1, gapWidth: 1 }, upperLabel: { show: true } },
                    ],
                }],
            }, echartsClickHandler);

        case 'sunburst-chart': {
            const sunburstRadius = Array.isArray(c.sunburstRadius) && c.sunburstRadius.length === 2
                ? [String(c.sunburstRadius[0]), String(c.sunburstRadius[1])]
                : ['28%', '90%'];
            const centerText = typeof c.centerText === 'string' ? c.centerText : '';
            const centerSubtext = typeof c.centerSubtext === 'string' ? c.centerSubtext : '';
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: centerText
                    ? {
                        text: centerText,
                        subtext: centerSubtext || undefined,
                        left: 'center',
                        top: 'middle',
                        itemGap: 4,
                        textStyle: { color: t.textPrimary, fontSize: 16, fontWeight: 700 },
                        subtextStyle: { color: t.textSecondary, fontSize: 12, fontWeight: 500 },
                    }
                    : chartTitleLayout.titleOption,
                tooltip: { trigger: 'item', formatter: formatItemTooltip },
                series: [{
                    type: 'sunburst',
                    data: c.data as Array<{ name: string; value?: number; children?: unknown[] }>,
                    radius: sunburstRadius,
                    label: { show: true, color: t.textPrimary, fontSize: seriesLabelFontSize || 11, rotate: 'radial', formatter: formatItemName },
                    itemStyle: { borderWidth: 2, borderRadius: 4, borderColor: '#ffffff' },
                    emphasis: { focus: 'ancestor' },
                }],
            }, echartsClickHandler);
        }

        case 'sankey-chart': {
            const hasMappedRows = Array.isArray(c.rows);
            const sankeyRows = hasMappedRows ? (c.rows as Array<Record<string, unknown>>) : [];
            const sankeyNodeSet = new Set<string>();
            const sankeyLinks: Array<{ source: string; target: string; value: number }> = [];
            for (const row of sankeyRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                const source = String(vals[0] ?? '');
                const target = String(vals[1] ?? '');
                const value = Number(vals[2] ?? 1);
                if (source && target) {
                    sankeyNodeSet.add(source);
                    sankeyNodeSet.add(target);
                    sankeyLinks.push({ source, target, value });
                }
            }
            const sankeyNodes = Array.from(sankeyNodeSet).map(name => ({ name }));
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'item',
                    renderMode: 'richText',
                    formatter: (params: { dataType?: string; name?: unknown; value?: unknown; data?: { source?: unknown; target?: unknown } }) => {
                        if (params?.dataType === 'edge' && params.data) {
                            return `${formatDept(params.data.source)} -> ${formatDept(params.data.target)}: ${params?.value ?? ''}`;
                        }
                        return `${formatDept(params?.name)}: ${params?.value ?? ''}`;
                    },
                },
                series: [{
                    type: 'sankey',
                    left: typeof c.chartPaddingLeft === 'number' ? c.chartPaddingLeft : 24,
                    right: typeof c.chartPaddingRight === 'number' ? c.chartPaddingRight : 120,
                    top: typeof c.chartPaddingTop === 'number' ? c.chartPaddingTop : 16,
                    bottom: typeof c.chartPaddingBottom === 'number' ? c.chartPaddingBottom : 16,
                    data: !hasMappedRows && Array.isArray(c.nodes) ? c.nodes : sankeyNodes,
                    links: !hasMappedRows && Array.isArray(c.links) ? c.links : sankeyLinks,
                    nodeAlign: (c.nodeAlign as string) || 'justify',
                    orient: (c.orient as string) || 'horizontal',
                    draggable: c.draggable !== false,
                    lineStyle: { color: 'gradient', curveness: 0.5 },
                    emphasis: { focus: 'adjacency' },
                    label: { color: t.textPrimary, fontSize: seriesLabelFontSize, formatter: formatItemName },
                }],
            }, echartsClickHandler);
        }

        case 'tree-chart': {
            let treeData: Record<string, unknown> = { name: 'root', children: [] };
            if (typeof c.data === 'string') {
                try {
                    const parsed: unknown = JSON.parse(c.data);
                    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
                        treeData = parsed as Record<string, unknown>;
                    }
                } catch { /* use default */ }
            } else if (c.data && typeof c.data === 'object' && !Array.isArray(c.data)) {
                treeData = c.data as Record<string, unknown>;
            }
            const treeOrient = (c.orient as string) || 'LR';
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'item',
                    renderMode: 'richText',
                    formatter: (params: { name?: unknown; value?: unknown }) =>
                        params?.value !== undefined
                            ? `${formatDept(params?.name)}: ${params.value}`
                            : formatDept(params?.name),
                },
                series: [{
                    type: 'tree',
                    left: typeof c.chartPaddingLeft === 'number' ? c.chartPaddingLeft : (treeOrient === 'LR' ? '16%' : '8%'),
                    right: typeof c.chartPaddingRight === 'number' ? c.chartPaddingRight : (treeOrient === 'LR' ? '26%' : '8%'),
                    top: typeof c.chartPaddingTop === 'number' ? c.chartPaddingTop : '8%',
                    bottom: typeof c.chartPaddingBottom === 'number' ? c.chartPaddingBottom : '8%',
                    data: [treeData],
                    layout: (c.layout as string) || 'orthogonal',
                    orient: treeOrient,
                    expandAndCollapse: c.expandAndCollapse !== false,
                    symbolSize: (c.symbolSize as number) || 14,
                    label: {
                        position: 'left',
                        verticalAlign: 'middle',
                        align: 'right',
                        color: t.textPrimary,
                        fontSize: seriesLabelFontSize,
                        formatter: formatItemName,
                    },
                    leaves: {
                        label: {
                            position: 'right',
                            align: 'left',
                            color: t.textPrimary,
                            fontSize: seriesLabelFontSize,
                            formatter: formatItemName,
                        },
                    },
                    lineStyle: { color: t.echarts.splitLineColor },
                    animationDurationUpdate: 750,
                }],
            }, echartsClickHandler);
        }

        default:
            return null;
    }
}
