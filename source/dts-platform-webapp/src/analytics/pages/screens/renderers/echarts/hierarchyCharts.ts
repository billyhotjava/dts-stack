import type { ReactNode } from 'react';
import { formatOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

type TreeNode = Record<string, unknown> & { children?: TreeNode[] };

function measureUnstyledTree(node: TreeNode): { depth: number; leafCount: number } | null {
    if (node.symbol != null || node.symbolSize != null || node.label || node.itemStyle || node.lineStyle) {
        return null;
    }
    if (!Array.isArray(node.children) || node.children.length === 0) {
        return { depth: 1, leafCount: 1 };
    }
    let depth = 0;
    let leafCount = 0;
    for (const child of node.children) {
        const branch = measureUnstyledTree(child);
        if (!branch) return null;
        depth = Math.max(depth, branch.depth);
        leafCount += branch.leafCount;
    }
    return { depth: depth + 1, leafCount };
}

function treeCardFill(accent: string, background: string): string {
    const hexColor = /^#[0-9a-f]{6}$/i;
    if (!hexColor.test(accent) || !hexColor.test(background)) return background;
    const channels = [1, 3, 5].map((start) => {
        const base = Number.parseInt(background.slice(start, start + 2), 16);
        const tint = Number.parseInt(accent.slice(start, start + 2), 16);
        return Math.round(base * 0.87 + tint * 0.13);
    });
    return `rgb(${channels.join(', ')})`;
}

function horizontalTreeCards(root: TreeNode, props: EChartsRendererProps) {
    const { c, width, height, seriesColors, seriesLabelFontSize, t } = props;
    const treeSize = measureUnstyledTree(root);
    if (!treeSize) return undefined;
    const { depth, leafCount } = treeSize;
    const leftPadding = typeof c.chartPaddingLeft === 'number' ? c.chartPaddingLeft : width * 0.14;
    const rightPadding = typeof c.chartPaddingRight === 'number' ? c.chartPaddingRight : width * 0.30;
    const left = Math.round(Math.min(width * 0.23, Math.max(width * 0.12, leftPadding)));
    const right = Math.round(Math.min(width * 0.40, Math.max(width * 0.23, rightPadding)));
    const columnGap = (width - left - right) / Math.max(1, depth - 1);
    const cardWidth = Math.floor(Math.min(216, left * 2 - 14, columnGap - 18));
    const rowHeight = Math.floor((height - 28) / leafCount);
    if (cardWidth < 54 || rowHeight < 16) return undefined;

    const fontSize = Math.min(
        seriesLabelFontSize,
        Math.max(10, Math.floor(cardWidth / 5)),
        Math.floor((rowHeight - 4) / 1.25),
    );
    const lineHeight = Math.ceil(fontSize * 1.25);
    const labelHeight = rowHeight >= lineHeight * 2 + 10 ? lineHeight * 2 : lineHeight;
    const cardHeight = Math.min(rowHeight - 4, labelHeight + 12);
    const leafSize = Math.min(typeof c.symbolSize === 'number' ? c.symbolSize : 14, rowHeight - 6);
    const background = t.echarts.tooltipBg || '#ffffff';
    const palette = ['#4184d2', '#23886f', '#8063c7'];
    const label = {
        color: t.textPrimary,
        verticalAlign: 'middle',
        fontSize,
        lineHeight,
        height: labelHeight,
        overflow: 'breakAll',
        lineOverflow: 'truncate',
    };

    const decorate = (node: TreeNode, accent: string, isRoot = false): TreeNode => {
        const children = Array.isArray(node.children) ? node.children : [];
        const edgeStyle = { color: accent, width: 1.8, opacity: 0.72 };
        if (!isRoot && children.length === 0) {
            return {
                ...node,
                symbol: 'circle',
                symbolSize: leafSize,
                itemStyle: { color: '#2e9b73', borderColor: '#2e9b73', borderWidth: 1 },
                lineStyle: edgeStyle,
                label: {
                    ...label,
                    position: 'right',
                    align: 'left',
                    distance: 9,
                    width: Math.max(20, right - Math.ceil(leafSize / 2) - 15),
                    backgroundColor: 'transparent',
                    padding: 0,
                },
            };
        }
        return {
            ...node,
            symbol: 'roundRect',
            symbolSize: [cardWidth, cardHeight],
            itemStyle: { color: treeCardFill(accent, background), borderColor: accent, borderWidth: 1.6 },
            lineStyle: edgeStyle,
            label: {
                ...label,
                position: 'inside',
                align: 'center',
                width: cardWidth - 16,
                fontWeight: 600,
                padding: 0,
                backgroundColor: 'transparent',
            },
            children: children.map((child, index) => decorate(
                child,
                isRoot ? seriesColors[index] || palette[index % palette.length] : accent,
            )),
        };
    };
    return { left, right, data: [decorate(root, '#6b55b3', true)] };
}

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
            const sunburstLabelRotate = (c.sunburstLabelRotate === 'radial' || c.sunburstLabelRotate === 'tangential' || c.sunburstLabelRotate === 0)
                ? c.sunburstLabelRotate
                : 'tangential';
            const sunburstLabelShow = c.sunburstLabelShow !== false;
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: centerText
                    ? {
                        text: centerText,
                        subtext: centerSubtext || undefined,
                        left: 'center',
                        top: centerSubtext ? '43%' : 'middle',
                        itemGap: 4,
                        textStyle: { color: t.textPrimary, fontSize: 16, fontWeight: 700 },
                        subtextStyle: { color: t.textSecondary, fontSize: 12, fontWeight: 500 },
                    }
                    : chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    trigger: 'item',
                    renderMode: 'richText',
                    formatter: formatItemTooltip,
                },
                series: [{
                    type: 'sunburst',
                    data: c.data as Array<{ name: string; value?: number; children?: unknown[] }>,
                    radius: sunburstRadius,
                    label: {
                        show: sunburstLabelShow,
                        color: t.textPrimary,
                        fontSize: seriesLabelFontSize || 11,
                        rotate: sunburstLabelRotate,
                        overflow: 'truncate',
                        formatter: formatItemName,
                    },
                    itemStyle: { borderWidth: 2, borderRadius: 4, borderColor: '#ffffff' },
                    emphasis: { focus: 'ancestor' },
                }],
            }, echartsClickHandler);
        }

        case 'sankey-chart': {
            const hasMappedRows = Array.isArray(c.rows);
            const sankeyRows = hasMappedRows ? (c.rows as Array<Record<string, unknown>>) : [];
            const sankeyNodeSet = new Set<string>();
            const mergedEdges = new Map<string, { source: string; target: string; value: number }>();
            for (const row of sankeyRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                const source = String(vals[0] ?? '').trim();
                const target = String(vals[1] ?? '').trim();
                const value = Number(vals[2] ?? 1);
                if (!source || !target || source === target || !Number.isFinite(value) || value <= 0) {
                    continue;
                }
                const key = `${source}\u0000${target}`;
                const existing = mergedEdges.get(key);
                if (existing) {
                    existing.value += value;
                } else {
                    mergedEdges.set(key, { source, target, value });
                }
            }
            // Guard against accidental cycles during live static JSON/table edits so ECharts Sankey (DAG) never crashes.
            const adjacency = new Map<string, Set<string>>();
            const canReach = (from: string, goal: string): boolean => {
                const stack = [from];
                const visited = new Set<string>();
                while (stack.length > 0) {
                    const current = stack.pop()!;
                    if (current === goal) return true;
                    if (visited.has(current)) continue;
                    visited.add(current);
                    const nexts = adjacency.get(current);
                    if (nexts) {
                        for (const n of nexts) {
                            if (!visited.has(n)) stack.push(n);
                        }
                    }
                }
                return false;
            };
            const sankeyLinks: Array<{ source: string; target: string; value: number }> = [];
            for (const edge of mergedEdges.values()) {
                if (canReach(edge.target, edge.source)) continue;
                sankeyNodeSet.add(edge.source);
                sankeyNodeSet.add(edge.target);
                if (!adjacency.has(edge.source)) adjacency.set(edge.source, new Set());
                adjacency.get(edge.source)!.add(edge.target);
                sankeyLinks.push(edge);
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
            let treeData: TreeNode = { name: 'root', children: [] };
            if (typeof c.data === 'string') {
                try {
                    const parsed: unknown = JSON.parse(c.data);
                    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
                        treeData = parsed as TreeNode;
                    }
                } catch { /* use default */ }
            } else if (c.data && typeof c.data === 'object' && !Array.isArray(c.data)) {
                treeData = c.data as TreeNode;
            }
            const treeOrient = (c.orient as string) || 'LR';
            const treeLayout = (c.layout as string) || 'orthogonal';
            const cards = treeLayout === 'orthogonal' && (treeOrient === 'LR' || treeOrient === 'horizontal')
                ? horizontalTreeCards(treeData, props)
                : undefined;
            const treeAccent = seriesColors[0] || t.accentColor || '#2563EB';
            const labelBackdrop = t.echarts.tooltipBg || '#ffffff';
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
                    layout: treeLayout,
                    orient: treeOrient,
                    initialTreeDepth: typeof c.initialTreeDepth === 'number' ? c.initialTreeDepth : -1,
                    expandAndCollapse: c.expandAndCollapse !== false,
                    symbolSize: (c.symbolSize as number) || 14,
                    itemStyle: {
                        color: labelBackdrop,
                        borderColor: treeAccent,
                        borderWidth: 2,
                    },
                    label: {
                        position: 'left',
                        verticalAlign: 'middle',
                        align: 'right',
                        distance: 8,
                        color: t.textPrimary,
                        backgroundColor: labelBackdrop,
                        padding: [2, 6],
                        borderRadius: 4,
                        fontSize: seriesLabelFontSize,
                        formatter: formatItemName,
                    },
                    leaves: {
                        itemStyle: {
                            color: treeAccent,
                            borderColor: treeAccent,
                            borderWidth: 1.5,
                        },
                        label: {
                            position: 'right',
                            verticalAlign: 'middle',
                            align: 'left',
                            distance: 8,
                            color: t.textPrimary,
                            backgroundColor: labelBackdrop,
                            padding: [2, 6],
                            borderRadius: 4,
                            fontSize: seriesLabelFontSize,
                            formatter: formatItemName,
                        },
                    },
                    lineStyle: { color: '#94A3B8', width: 1.5, curveness: 0.5 },
                    animationDurationUpdate: 750,
                    ...cards,
                }],
            }, echartsClickHandler);
        }

        default:
            return null;
    }
}
