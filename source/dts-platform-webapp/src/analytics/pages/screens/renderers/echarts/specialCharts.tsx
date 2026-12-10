// @ts-nocheck — migrated from analytics-webapp, pending unused-import cleanup
import { formatRadarPercentage } from "./radarPercentage";
import type { ReactNode } from 'react';
import { ProjectGanttBoard, type ProjectGanttTask } from '../../../project-cockpit/components/ProjectGanttBoard';
import { BoardHierarchicalGanttWithModal } from '../../../project-cockpit/components/ProjectDetailGanttModal';
import { readGanttDetailFields, readGanttFieldOverrides } from '../../../project-cockpit/utils/ganttFields';
import { GanttDatabaseDay } from '../../../project-cockpit/components/GanttDatabaseDay';
import { PlainGanttChart } from './PlainGanttChart';
import { AnnualGantt } from './AnnualGantt';
import { readAnnualGanttSettings } from './annualGanttSettings';
import { type GanttLegendKey, resolveGanttStyleOptions, resolveGanttViewOptions } from '../../../project-cockpit/components/projectGanttBoard.helpers';
import { isLightColor, SCREEN_UI_FONT_FAMILY } from './optionBuilders';
import {
    applyAxisOverridesToOption,
    pickFiniteNumber,
    resolveCategoryAxisLabelOptions,
} from '../shared/chartStyleConfig';
import { formatOrgShortName, hasMatchingOrgShortName } from '../shared/orgShortName';
import type { EChartsRendererProps } from './types';

export function renderSpecialChart(type: string, props: EChartsRendererProps): ReactNode | null {
    const {
        c, t, width, height, mode, componentId, runtime,
        EChart, renderEChartWithHandles,
        themeOptions, chartMotionOption, chartTitleLayout, legendConfig, axisGrid, seriesColors,
        axisFontSize, xAxisFontSize: xAxisFontSizeProp, yAxisFontSize: yAxisFontSizeProp,
        axisLabelColor: axisLabelColorOverride,
        xAxisLabelColor: xAxisLabelColorOverride,
        yAxisLabelColor: yAxisLabelColorOverride,
        seriesLabelFontSize,
        xAxisLabelRotate, yAxisLabelRotate, xAxisLabelPolicy, yAxisLabelPolicy, axisOverrides,
        isCompactCanvas, isTinyCanvas,
        axisSeriesLabelShow,
        echartsClickHandler, componentActions, executeComponentActions,
        plotCenterX, plotCenterY, radarRadius,
        radarAxisNameFontSize, radarAxisNameColor, radarAxisNameGap,
        radarSeriesLabelShow, radarSeriesLabelPosition,
        mapDrillRegion, setMapDrillRegion, mapReadyVersion, hasMapFn,
        cardData, fontFamily,
        orgShortNameMap,
    } = props;

    const formatDept = (value: unknown) => formatOrgShortName(value, orgShortNameMap);

    const axisLabelColor = axisLabelColorOverride || t.echarts.axisLabelColor;
    const xAxisFontSize = xAxisFontSizeProp ?? axisFontSize;
    const yAxisFontSize = yAxisFontSizeProp ?? axisFontSize;
    const xAxisLabelColor = xAxisLabelColorOverride || t.echarts.axisLabelColor;
    const yAxisLabelColor = yAxisLabelColorOverride || t.echarts.axisLabelColor;
    const component = { id: componentId };

    switch (type) {
        case 'gantt-chart': {
            const ganttRenderMode = String(c.renderMode ?? '').trim().toLowerCase();
            if (ganttRenderMode === 'annual-month') {
                const settings = c.annualGantt === undefined ? undefined : readAnnualGanttSettings(c.annualGantt);
                return <AnnualGantt cardData={cardData} theme={t} colors={seriesColors} width={width} height={height} settings={settings} />;
            }
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const tasks = Array.isArray(c.tasks) ? (c.tasks as Array<Record<string, any>>) : [];
            const defaultZoomRaw = typeof c.defaultZoom === 'string' ? c.defaultZoom.trim().toLowerCase() : '';
            const defaultZoom = (['day', 'week', 'month', 'quarter'] as const).includes(defaultZoomRaw as any)
                ? (defaultZoomRaw as 'day' | 'week' | 'month' | 'quarter')
                : undefined;
            if (ganttRenderMode === 'board-hierarchical') {
                // 适应 (fit) needs the measured track of the hierarchical board; the plain board keeps the automatic level.
                return (
                    <BoardHierarchicalGanttWithModal
                        cardData={cardData ?? null}
                        hierarchyMode={c.hierarchyMode === "equipment" ? "equipment" : undefined}
                        defaultCollapsed={c.ganttDefaultCollapsed === true}
                        maxHeight={height}
                        sideTextColor={typeof c.sideTextColor === 'string' ? c.sideTextColor : undefined}
                        dark={isLightColor(t.textPrimary)}
                        defaultZoom={defaultZoomRaw === 'fit' ? 'fit' : defaultZoom}
                        detail={{
                            columns: c.detailColumns === 'planRange' ? 'planRange' : undefined,
                            legend: Array.isArray(c.detailLegend) ? (c.detailLegend as GanttLegendKey[]) : undefined,
                            hideEmptyInfo: c.detailHideEmptyInfo === true,
                        }}
                        styleOptions={resolveGanttStyleOptions(c)}
                        viewOptions={resolveGanttViewOptions(c)}
                        fieldOverrides={readGanttFieldOverrides(c)}
                        detailFields={readGanttDetailFields(c)}
                    />
                );
            }
            if (ganttRenderMode === 'board') {
                const onTaskClick = mode === 'preview' && componentActions.length > 0
                    ? (task: ProjectGanttTask) => {
                        executeComponentActions({
                            data: task,
                            name: task.name,
                            ...task,
                        });
                    }
                    : undefined;
                return (
                    <GanttDatabaseDay cardData={cardData} editor={mode === 'editor'}>
                        <ProjectGanttBoard
                            tasks={tasks as ProjectGanttTask[]}
                            maxHeight={height}
                            onTaskClick={onTaskClick}
                            sideTextColor={typeof c.sideTextColor === 'string' ? c.sideTextColor : undefined}
                            dark={isLightColor(t.textPrimary)}
                            defaultZoom={defaultZoom}
                            styleOptions={resolveGanttStyleOptions(c)}
                        />
                    </GanttDatabaseDay>
                );
            }
            // Sprint108 F3-T06: the plain gantt draws with the database day, see plainGanttOption.ts.
            return (
                <GanttDatabaseDay cardData={cardData} editor={mode === 'editor'}>
                    <PlainGanttChart
                        tasks={tasks}
                        themeOptions={themeOptions}
                        theme={t}
                        render={(option) => renderEChartWithHandles(option, echartsClickHandler)}
                    />
                </GanttDatabaseDay>
            );
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'radar-chart':
            {
                const mappedSeries = Array.isArray(c.series)
                    ? (c.series as Array<{ name?: string; data?: number[] }>)
                    : [];
                const radarSeries = mappedSeries.length > 0
                    ? mappedSeries.map((item, index) => ({
                        name: item.name,
                        value: Array.isArray(item.data) ? item.data : [],
                        // 默认填充透明度统一到 0.25 起步，逐系列递减，视觉更饱满
                        areaStyle: { opacity: Math.max(0.18, 0.35 - (index * 0.08)) },
                        lineStyle: { width: 2 },
                        symbol: 'circle',
                        symbolSize: 5,
                    }))
                    : [{
                        value: c.data as number[],
                        areaStyle: { opacity: 0.32 },
                        lineStyle: { width: 2 },
                        symbol: 'circle',
                        symbolSize: 5,
                    }];
                const radarIndicators = Array.isArray(c.indicator)
                    ? (c.indicator as Array<{ name: string; max: number }>)
                    : [];
                const displayRadarIndicators = radarIndicators.map((ind) => ({
                    ...ind,
                    name: formatDept(ind.name),
                }));
                const hasRadarShortName = hasMatchingOrgShortName(
                    radarIndicators.map((ind) => ind.name),
                    orgShortNameMap,
                );
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                legend: legendConfig,
                ...(c.valueSuffix === "%" ? { tooltip: {
                    trigger: "item", renderMode: "richText",
                    formatter: (params) => formatRadarPercentage(displayRadarIndicators, params.value),
                }} : {}),
                radar: {
                    indicator: radarIndicators,
                    center: [plotCenterX, plotCenterY],
                    radius: radarRadius,
                    axisNameGap: radarAxisNameGap,
                    ...(c.valueSuffix === "%" ? { axisLabel: { show: true, formatter: "{value}%" } } : {}),
                    axisName: {
                        color: radarAxisNameColor || t.radar.axisNameColor,
                        fontSize: radarAxisNameFontSize,
                        ...(hasRadarShortName ? { formatter: (value: string) => formatDept(value) } : {}),
                    },
                    axisLine: { lineStyle: { color: t.radar.splitLineColor } },
                    splitLine: { lineStyle: { color: t.radar.splitLineColor } },
                    // 交错色带替代单色背景，视觉更专业
                    splitArea: {
                        show: true,
                        areaStyle: {
                            color: ['rgba(148,163,184,0.04)', 'rgba(148,163,184,0.01)'],
                        },
                    },
                },
                series: [{
                    type: 'radar',
                    emphasis: { focus: 'self', lineStyle: { width: 3 } },
                    label: {
                        show: radarSeriesLabelShow,
                        position: radarSeriesLabelPosition,
                        color: t.textPrimary,
                        fontSize: seriesLabelFontSize,
                        ...(c.valueSuffix === "%" ? { formatter: '{c}%' } : {}),
                    },
                    labelLayout: { hideOverlap: true },
                    data: radarSeries,
                }],
            }, echartsClickHandler);
            }

        case 'wordcloud-chart':
            return renderEChartWithHandles({
                ...themeOptions,
                title: chartTitleLayout.titleOption,
                tooltip: { show: true, formatter: '{b}: {c}' },
                series: [{
                    type: 'wordCloud',
                    shape: (c.shape as string) || 'circle',
                    sizeRange: (c.fontSizeRange as [number, number]) || [14, 60],
                    rotationRange: (c.rotationRange as [number, number]) || [-45, 45],
                    rotationStep: 15,
                    gridSize: 8,
                    drawOutOfBound: false,
                    textStyle: {
                        fontFamily: fontFamily || SCREEN_UI_FONT_FAMILY,
                        color: () => t.echarts.colorPalette[Math.floor(Math.random() * t.echarts.colorPalette.length)],
                    },
                    data: (c.data as Array<{ name: string; value: number }>)?.map(d => ({
                        name: formatDept(d.name),
                        value: d.value,
                    })) || [],
                }],
            });

        case 'map-chart': {
            const title = String(c.title ?? '区域地图');
            const mapScope = String(c.mapScope || 'china').trim();
            const normalizedScope = mapScope.toLowerCase();
            const isWorldScope = normalizedScope === 'world' || normalizedScope === '世界';
            const isChinaScope =
                !normalizedScope ||
                normalizedScope === 'china' ||
                normalizedScope === '100000' ||
                normalizedScope === '中国';
            const defaultRegions = isWorldScope
                ? [
                    { name: 'China', code: 'CN', value: 260 },
                    { name: 'United States of America', code: 'US', value: 180 },
                    { name: 'Russia', code: 'RU', value: 150 },
                    { name: 'India', code: 'IN', value: 140 },
                    { name: 'Brazil', code: 'BR', value: 110 },
                    { name: 'Australia', code: 'AU', value: 90 },
                ]
                : isChinaScope
                    ? [
                        { name: '北京市', code: '110000', value: 120 },
                        { name: '上海市', code: '310000', value: 180 },
                        { name: '广东省', code: '440000', value: 140 },
                        { name: '浙江省', code: '330000', value: 95 },
                        { name: '四川省', code: '510000', value: 72 },
                        { name: '湖北省', code: '420000', value: 88 },
                    ]
                    : [];
            const regions = Array.isArray(c.regions) && c.regions.length > 0 ? c.regions as Array<Record<string, unknown>> : defaultRegions;
            const getChildren = (item: unknown): Array<Record<string, unknown>> => {
                if (!item || typeof item !== 'object') return [];
                const raw = (item as Record<string, unknown>).children;
                if (!Array.isArray(raw)) return [];
                return raw.filter((node): node is Record<string, unknown> => !!node && typeof node === 'object');
            };
            const activeRegion = mapDrillRegion
                ? regions.find((item) => String(item.name ?? '') === mapDrillRegion)
                : undefined;
            const canRegionDrill = c.enableRegionDrill !== false;
            const drillRows = getChildren(activeRegion);
            const listRows = drillRows.length > 0 ? drillRows : regions;

            const maxValue = Math.max(1, ...listRows.map((item) => Number(item.value ?? 0)));
            const minValue = Math.min(...listRows.map((item) => Number(item.value ?? 0)));
            const mapName = String(c.mapName || mapScope || `dts-${mapScope}`).trim();
            const usingGeoMap = !mapDrillRegion && Boolean(EChart) && Boolean(hasMapFn?.(mapName)) && mapReadyVersion >= 0;
            const regionCodeVariableKey = String(c.regionCodeVariableKey ?? '').trim();
            const resolveRegionCode = (item: Record<string, unknown> | undefined): string => {
                if (!item) return '';
                const candidate = item.code ?? item.adcode ?? item.regionCode ?? item.id;
                return String(candidate ?? '').trim();
            };

            if (usingGeoMap) {
                const mapMode = String(c.mapMode ?? 'region');
                const baseTitle = chartTitleLayout.titleOption;
                const mapClickHandler = (params: Record<string, unknown>) => {
                    const regionName = String(params.name ?? '');
                    const row = params.data && typeof params.data === 'object'
                        ? (params.data as Record<string, unknown>)
                        : undefined;
                    const clickedCode = String(row?.code ?? row?.adcode ?? '').trim();
                    const target = clickedCode
                        ? regions.find((item) => resolveRegionCode(item) === clickedCode)
                            || regions.find((item) => String(item.name ?? '') === regionName)
                        : regions.find((item) => String(item.name ?? '') === regionName);
                    if (canRegionDrill && target && getChildren(target).length > 0) {
                        setMapDrillRegion(regionName);
                    }
                    const variableKey = String(c.regionVariableKey ?? '').trim();
                    if (variableKey && regionName) {
                        runtime.setVariable(variableKey, regionName, `map-chart:${component.id}`);
                    }
                    const code = resolveRegionCode(target);
                    if (regionCodeVariableKey && code) {
                        runtime.setVariable(regionCodeVariableKey, code, `map-chart:${component.id}`);
                    }
                    echartsClickHandler?.click?.(params);
                };

                // Build mapMode-specific ECharts options
                let mapOption: Record<string, unknown>;
                const isSvgMapMode = mapMode === 'svg' || (typeof c.svgMap === 'string' && c.svgMap.trim().length > 0);
                if (isSvgMapMode) {
                    const scatterData = (c.scatterData as Array<{
                        name: string;
                        value: [number, number, number?];
                        status?: string;
                        detail?: string;
                    }>) || [];
                    const flowData = (c.flowData as Array<{
                        from: { name: string; coord: [number, number] };
                        to: { name: string; coord: [number, number] };
                        value?: number;
                    }>) || [];
                    const statusColor = (status?: string) => {
                        if (status === 'alert' || status === 'high') return '#ef4444';
                        if (status === 'warn' || status === 'medium') return '#f59e0b';
                        return '#10b981';
                    };
                    const regionByName = new Map(regions.map((item) => [String(item.name ?? ''), item] as const));
                    const showRegionValue = c.showRegionValue === true;
                    const regionValueSuffix = typeof c.regionValueSuffix === 'string' ? c.regionValueSuffix : '';
                    const geoRegions = regions.map((item) => {
                        const rName = String(item.name ?? '');
                        const areaColor = typeof item.areaColor === 'string' && item.areaColor.trim() ? item.areaColor.trim() : undefined;
                        const borderColor = typeof item.borderColor === 'string' && item.borderColor.trim() ? item.borderColor.trim() : undefined;
                        return {
                            name: rName,
                            itemStyle: {
                                ...(areaColor ? { areaColor } : {}),
                                ...(borderColor ? { borderColor, borderWidth: 1.5 } : {}),
                            },
                            emphasis: {
                                itemStyle: {
                                    areaColor: areaColor || 'rgba(59,130,246,0.22)',
                                    borderColor: borderColor || '#2563eb',
                                    borderWidth: 2,
                                },
                            },
                        };
                    });
                    const svgSeries: Array<Record<string, unknown>> = [];
                    if (flowData.length > 0) {
                        svgSeries.push({
                            type: 'lines',
                            coordinateSystem: 'geo',
                            zlevel: 2,
                            data: flowData.map((f) => ({
                                name: `${f.from?.name ?? ''} → ${f.to?.name ?? ''}`,
                                coords: [f.from.coord, f.to.coord],
                                value: f.value,
                            })),
                            lineStyle: { color: '#3b82f6', width: 2, curveness: 0.16, opacity: 0.65 },
                            effect: { show: true, period: 4, trailLength: 0.25, symbol: 'arrow', symbolSize: 6, color: '#2563eb' },
                        });
                    }
                    if (scatterData.length > 0) {
                        svgSeries.push({
                            type: 'effectScatter',
                            coordinateSystem: 'geo',
                            zlevel: 3,
                            rippleEffect: { brushType: 'stroke', scale: 2.6 },
                            symbolSize: (val: number[]) => Math.max(9, Math.min(20, 8 + Math.sqrt(Math.abs(val?.[2] ?? 4)) * 1.6)),
                            data: scatterData.map((d) => ({
                                name: d.name,
                                value: d.value,
                                status: d.status,
                                detail: d.detail,
                                itemStyle: { color: statusColor(d.status) },
                            })),
                            label: {
                                show: true,
                                formatter: '{b}',
                                position: 'right',
                                color: t.textPrimary,
                                fontSize: 11,
                                fontWeight: 600,
                                distance: 5,
                            },
                        });
                    }
                    mapOption = {
                        ...themeOptions,
                        ...chartMotionOption,
                        title: baseTitle,
                        tooltip: {
                            ...themeOptions.tooltip,
                            trigger: 'item',
                            renderMode: 'richText',
                            confine: true,
                            formatter: (p: Record<string, unknown>) => {
                                const name = String(p?.name ?? '');
                                const dataObj = (p?.data && typeof p.data === 'object' ? p.data : undefined) as Record<string, unknown> | undefined;
                                if (dataObj?.detail) {
                                    return `${name}\n${String(dataObj.detail)}`;
                                }
                                const region = regionByName.get(name);
                                if (region) {
                                    const summary = typeof region.summary === 'string' && region.summary.trim()
                                        ? `\n${region.summary.trim()}`
                                        : '';
                                    const val = region.value != null ? `：${region.value}${regionValueSuffix}` : '';
                                    return `${name}${val}${summary}`;
                                }
                                return name;
                            },
                        },
                        geo: {
                            map: mapName,
                            roam: c.roam === true,
                            ...(showRegionValue ? {
                                left: '2%', right: '2%', top: '4%', bottom: '4%',
                                label: {
                                    show: true,
                                    position: 'inside',
                                    color: t.textPrimary,
                                    fontSize: seriesLabelFontSize,
                                    fontWeight: 600,
                                    lineHeight: seriesLabelFontSize * 1.6,
                                    formatter: ({ name }: { name: string }) => {
                                        const value = regionByName.get(name)?.value;
                                        return value == null ? name : `${name}\n${value}${regionValueSuffix}`;
                                    },
                                },
                            } : { layoutCenter: ['50%', '50%'], layoutSize: '96%' }),
                            selectedMode: false,
                            tooltip: { show: true },
                            regions: geoRegions,
                        },
                        series: svgSeries,
                    };
                } else if (mapMode === 'bubble' || mapMode === 'scatter') {
                    const scatterData = (c.scatterData as Array<{ name: string; value: [number, number, number] }>) || [];
                    const sizeRange = (c.bubbleSizeRange as [number, number]) || (mapMode === 'scatter' ? [6, 6] : [8, 40]);
                    const maxMag = Math.max(1, ...scatterData.map(d => Math.abs(d.value?.[2] ?? 0)));
                    mapOption = {
                        ...themeOptions, ...chartMotionOption,
                        title: baseTitle,
                        tooltip: { trigger: 'item', formatter: (p: Record<string, unknown>) => {
                            const d = p.data as Record<string, unknown> | undefined;
                            return d ? `${d.name}: ${(d.value as number[])?.[2] ?? ''}` : '';
                        }},
                        geo: { map: mapName, roam: true, label: { show: false }, itemStyle: { areaColor: '#1e293b', borderColor: t.echarts.splitLineColor }, emphasis: { itemStyle: { areaColor: '#334155' } } },
                        series: [{
                            type: 'scatter', coordinateSystem: 'geo',
                            data: scatterData.map(d => ({ name: d.name, value: d.value })),
                            symbolSize: (val: number[]) => { const mag = val?.[2] ?? 0; return sizeRange[0] + (sizeRange[1] - sizeRange[0]) * (Math.abs(mag) / maxMag); },
                            itemStyle: { color: (c.bubbleColor as string) || t.echarts.colorPalette[0] },
                            label: { show: mapMode === 'scatter', formatter: '{b}', color: t.textPrimary, fontSize: 10 },
                        }],
                    };
                } else if (mapMode === 'heatmap') {
                    const heatmapData = (c.heatmapData as Array<[number, number, number]>) || [];
                    mapOption = {
                        ...themeOptions, ...chartMotionOption,
                        title: baseTitle,
                        tooltip: { show: true },
                        geo: { map: mapName, roam: true, label: { show: false }, itemStyle: { areaColor: '#1e293b', borderColor: t.echarts.splitLineColor }, emphasis: { itemStyle: { areaColor: '#334155' } } },
                        visualMap: { show: true, min: 0, max: Math.max(1, ...heatmapData.map(d => d[2] || 0)), left: 6, bottom: 8, itemWidth: 10, itemHeight: 60, textStyle: { color: t.textSecondary, fontSize: 10 }, inRange: { color: ['#3b82f6', '#f59e0b', '#ef4444'] } },
                        series: [{
                            type: 'heatmap', coordinateSystem: 'geo',
                            data: heatmapData,
                            pointSize: (c.heatmapRadius as number) || 20,
                            blurSize: ((c.heatmapRadius as number) || 20) * 1.5,
                        }],
                    };
                } else if (mapMode === 'flow') {
                    const flowData = (c.flowData as Array<{ from: { name: string; coord: [number, number] }; to: { name: string; coord: [number, number] }; value?: number }>) || [];
                    const curveness = (c.flowLineStyle as Record<string, unknown>)?.curveness as number ?? 0.2;
                    const flowColor = (c.flowLineStyle as Record<string, unknown>)?.color as string ?? t.echarts.colorPalette[0];
                    const showEffect = c.showFlowEffect !== false;
                    const endpoints = new Map<string, [number, number]>();
                    for (const f of flowData) {
                        if (f.from?.name && f.from?.coord) endpoints.set(f.from.name, f.from.coord);
                        if (f.to?.name && f.to?.coord) endpoints.set(f.to.name, f.to.coord);
                    }
                    mapOption = {
                        ...themeOptions, ...chartMotionOption,
                        title: baseTitle,
                        tooltip: { trigger: 'item' },
                        geo: { map: mapName, roam: true, label: { show: false }, itemStyle: { areaColor: '#1e293b', borderColor: t.echarts.splitLineColor }, emphasis: { itemStyle: { areaColor: '#334155' } } },
                        series: [
                            {
                                type: 'lines', coordinateSystem: 'geo',
                                data: flowData.map(f => ({ coords: [f.from.coord, f.to.coord], value: f.value })),
                                lineStyle: { color: flowColor, width: 1.5, curveness, opacity: 0.6 },
                                effect: showEffect ? { show: true, period: 4, trailLength: 0.2, symbol: 'arrow', symbolSize: 6, color: flowColor } : undefined,
                            },
                            {
                                type: 'effectScatter', coordinateSystem: 'geo',
                                data: Array.from(endpoints.entries()).map(([name, coord]) => ({ name, value: coord })),
                                symbolSize: 6,
                                rippleEffect: { brushType: 'stroke', scale: 3 },
                                itemStyle: { color: flowColor },
                                label: { show: true, formatter: '{b}', position: 'right', color: t.textPrimary, fontSize: 10 },
                            },
                        ],
                    };
                } else {
                    // Default: region fill map
                    mapOption = {
                        ...themeOptions, ...chartMotionOption,
                        title: baseTitle,
                        visualMap: {
                            min: Number.isFinite(minValue) ? minValue : 0,
                            max: Number.isFinite(maxValue) ? maxValue : 100,
                            text: ['高', '低'], left: 6, bottom: 8, itemWidth: 10, itemHeight: 60,
                            textStyle: { color: t.textSecondary, fontSize: 10 },
                            inRange: { color: ['#93c5fd', '#3b82f6', '#1d4ed8'] },
                        },
                        tooltip: { trigger: 'item', formatter: '{b}: {c}' },
                        series: [{
                            type: 'map', map: mapName, roam: true,
                            label: { show: true, color: t.textPrimary, fontSize: 10 },
                            emphasis: { label: { color: t.textPrimary } },
                            data: regions.map((item) => ({
                                name: String(item.name ?? ''),
                                value: Number(item.value ?? 0),
                                code: resolveRegionCode(item),
                            })),
                        }],
                    };
                }

                return (
                    <div style={{ width: '100%', height: '100%', position: 'relative' }}>
                        <EChart
                            style={{ width: '100%', height: '100%' }}
                            option={mapOption}
                            onEvents={{ click: mapClickHandler }}
                        />
                    </div>
                );
            }

            return (
                <div style={{ width: '100%', height: '100%', display: 'flex', flexDirection: 'column', gap: 10 }}>
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                        <div style={{ color: t.textPrimary, fontSize: 14, fontWeight: 600 }}>{title}</div>
                        {mapDrillRegion ? (
                            <button
                                type="button"
                                onClick={() => setMapDrillRegion(null)}
                                style={{
                                    border: '1px solid rgba(148,163,184,0.4)',
                                    background: 'rgba(15,23,42,0.45)',
                                    color: t.textPrimary,
                                    borderRadius: 4,
                                    fontSize: 11,
                                    cursor: 'pointer',
                                    padding: '2px 8px',
                                }}
                            >
                                返回上级
                            </button>
                        ) : null}
                    </div>
                    {listRows.length === 0 ? (
                        <div style={{
                            flex: 1,
                            display: 'flex',
                            alignItems: 'center',
                            justifyContent: 'center',
                            border: '1px dashed rgba(148,163,184,0.35)',
                            borderRadius: 8,
                            color: t.textSecondary,
                            fontSize: 12,
                            padding: 16,
                        }}>
                            暂无区域数据，请绑定数据源或配置区域数据
                        </div>
                    ) : (
                    <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(120px, 1fr))', gap: 8 }}>
                        {listRows.map((item, index) => {
                            const value = Number(item.value ?? 0);
                            const ratio = maxValue <= 0 ? 0 : Math.max(0, Math.min(1, value / maxValue));
                            const colorAlpha = 0.18 + ratio * 0.46;
                            const name = String(item.name ?? `区域${index + 1}`);
                            const hasChild = getChildren(item).length > 0;
                            return (
                                <button
                                    key={`${name}_${index}`}
                                    type="button"
                                    onClick={() => {
                                        if (canRegionDrill && hasChild) {
                                            setMapDrillRegion(name);
                                        }
                                        const variableKey = String(c.regionVariableKey ?? '').trim();
                                        if (variableKey) {
                                            runtime.setVariable(variableKey, name, `map-grid:${component.id}`);
                                        }
                                        const code = resolveRegionCode(item);
                                        if (regionCodeVariableKey && code) {
                                            runtime.setVariable(regionCodeVariableKey, code, `map-grid:${component.id}`);
                                        }
                                        echartsClickHandler?.click?.({
                                            componentType: 'series',
                                            seriesType: 'map',
                                            dataIndex: index,
                                            name,
                                            value,
                                            data: item,
                                        });
                                    }}
                                    style={{
                                        border: '1px solid rgba(148,163,184,0.25)',
                                        borderRadius: 8,
                                        background: `rgba(59,130,246,${colorAlpha.toFixed(3)})`,
                                        color: t.textPrimary,
                                        textAlign: 'left',
                                        padding: '8px 10px',
                                        minHeight: 56,
                                        cursor: 'pointer',
                                    }}
                                >
                                    <div style={{ fontSize: 12, fontWeight: 600 }}>{name}</div>
                                    <div style={{ marginTop: 4, fontSize: 12, color: t.textSecondary }}>
                                        {Number.isFinite(value) ? value.toLocaleString('zh-CN') : '-'}
                                    </div>
                                </button>
                            );
                        })}
                    </div>
                    )}
                </div>
            );
        }

        case 'heatmap-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const heatmapRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : undefined;
            const xCatSet = new Set<string>();
            const yCatSet = new Set<string>();
            const heatmapParsed: Array<[string, string, number]> = [];
            for (const row of heatmapRows ?? []) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                const x = String(vals[0] ?? '');
                const y = String(vals[1] ?? '');
                const v = Number(vals[2] ?? 0);
                xCatSet.add(x);
                yCatSet.add(y);
                heatmapParsed.push([x, y, v]);
            }
            // Library defaults and older screens store axis labels separately from indexed cells.
            const xCategories = heatmapRows ? Array.from(xCatSet) : Array.isArray(c.xAxisData) ? c.xAxisData.map(String) : [];
            const yCategories = heatmapRows ? Array.from(yCatSet) : Array.isArray(c.yAxisData) ? c.yAxisData.map(String) : [];
            const heatmapData = heatmapRows
                ? heatmapParsed.map(([x, y, v]) => [xCategories.indexOf(x), yCategories.indexOf(y), v])
                : Array.isArray(c.data) ? c.data : [];
            const heatmapPlotWidth = Math.max(120, width - (Number(axisGrid?.left) || 0) - (Number(axisGrid?.right) || 0));
            const heatmapPlotHeight = Math.max(80, height - (Number(axisGrid?.top) || 0) - (Number(axisGrid?.bottom) || 0));
            const longestHeatmapX = xCategories.reduce((m, s) => Math.max(m, formatDept(s).length), 0);
            const longestHeatmapY = yCategories.reduce((m, s) => Math.max(m, formatDept(s).length), 0);
            const heatmapXMapper = hasMatchingOrgShortName(xCategories, orgShortNameMap)
                ? (value: unknown) => formatDept(value)
                : undefined;
            const heatmapYMapper = hasMatchingOrgShortName(yCategories, orgShortNameMap)
                ? (value: unknown) => formatDept(value)
                : undefined;
            return renderEChartWithHandles(applyAxisOverridesToOption({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    renderMode: 'richText',
                    position: 'top',
                    formatter: (params: { value?: unknown }) => {
                        const val = Array.isArray(params?.value) ? params.value : [];
                        const xLabel = formatDept(xCategories[Number(val[0])] ?? val[0]);
                        const yLabel = formatDept(yCategories[Number(val[1])] ?? val[1]);
                        return `${xLabel} / ${yLabel}: ${val[2] ?? ''}`;
                    },
                },
                xAxis: {
                    type: 'category',
                    data: xCategories,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: resolveCategoryAxisLabelOptions({
                        color: xAxisLabelColor,
                        fontSize: xAxisFontSize,
                        rotate: xAxisLabelRotate,
                        policy: xAxisLabelPolicy,
                        orientation: 'horizontal',
                        axisSpanPx: heatmapPlotWidth,
                        canvasWidth: width,
                        categoryCount: xCategories.length,
                        longestLabelLength: longestHeatmapX,
                        isCompactCanvas,
                        isTinyCanvas,
                        legacyInterval: pickFiniteNumber(c.xAxisLabelInterval),
                        legacyMaxLength: pickFiniteNumber(c.xAxisLabelMaxLength),
                        labelMapper: heatmapXMapper,
                    }),
                },
                yAxis: {
                    type: 'category',
                    data: yCategories,
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                    axisLabel: resolveCategoryAxisLabelOptions({
                        color: yAxisLabelColor,
                        fontSize: yAxisFontSize,
                        rotate: yAxisLabelRotate,
                        policy: yAxisLabelPolicy,
                        orientation: 'vertical',
                        axisSpanPx: heatmapPlotHeight,
                        canvasWidth: width,
                        categoryCount: yCategories.length,
                        longestLabelLength: longestHeatmapY,
                        isCompactCanvas,
                        isTinyCanvas,
                        labelMapper: heatmapYMapper,
                    }),
                },
                visualMap: {
                    show: c.showVisualMap !== false,
                    min: (c.visualMapMin as number) ?? 0,
                    max: (c.visualMapMax as number) ?? 100,
                    inRange: { color: (c.visualMapColors as string[]) || ['#313695', '#4575b4', '#74add1', '#abd9e9', '#fee090', '#fdae61', '#f46d43', '#d73027', '#a50026'] },
                    calculable: c.showVisualMap !== false,
                    textStyle: { color: t.textSecondary },
                },
                series: [{
                    type: 'heatmap',
                    data: heatmapData,
                    itemStyle: {
                        // 单元格圆角 + 2px 间隙让热力图更像"卡片阵列"而不是一整块色块
                        borderRadius: 4,
                        borderColor: t.echarts.tooltipBg || 'rgba(255,255,255,0.85)',
                        borderWidth: 1,
                    },
                    emphasis: { itemStyle: { shadowBlur: 12, shadowColor: 'rgba(0,0,0,0.2)' } },
                    label: { show: axisSeriesLabelShow, color: t.textPrimary, fontSize: seriesLabelFontSize },
                }],
                grid: axisGrid,
            }, axisOverrides), echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'graph-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            let graphNodes: Array<{ name: string; symbolSize?: number; category?: number }> = [];
            let graphLinks: Array<{ source: string; target: string; value?: number }> = [];
            // Try JSON structure first
            if (typeof c.data === 'string') {
                try {
                    const parsed = JSON.parse(c.data as string);
                    if (parsed.nodes) graphNodes = parsed.nodes;
                    if (parsed.links) graphLinks = parsed.links;
                } catch { /* fall through to rows */ }
            } else if (c.data && typeof c.data === 'object' && !Array.isArray(c.data)) {
                const d = c.data as any;
                if (d.nodes) graphNodes = d.nodes;
                if (d.links) graphLinks = d.links;
            }
            if (graphNodes.length === 0) {
                const graphRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
                const nodeSet = new Set<string>();
                for (const row of graphRows) {
                    const vals = Array.isArray(row) ? row : Object.values(row);
                    const source = String(vals[0] ?? '');
                    const target = String(vals[1] ?? '');
                    const value = vals[2] != null ? Number(vals[2]) : undefined;
                    if (source && target) {
                        nodeSet.add(source);
                        nodeSet.add(target);
                        graphLinks.push({ source, target, value });
                    }
                }
                graphNodes = Array.from(nodeSet).map(name => ({ name }));
                // The component library stores its initial graph directly on the config.
                if (!Array.isArray(c.rows) && Array.isArray(c.nodes)) {
                    graphNodes = c.nodes as typeof graphNodes;
                    if (graphLinks.length === 0 && Array.isArray(c.links)) {
                        graphLinks = c.links as typeof graphLinks;
                    }
                }
            }
            const rawLayout = String(c.layout ?? 'force');
            const isStarLayout = rawLayout === 'star';
            const palette = seriesColors.length > 0 ? seriesColors : t.echarts.colorPalette;
            const blendHexTint = (hex: string, ratio = 0.14): string => {
                const raw = hex.trim().replace(/^#/, '');
                const full = raw.length === 3 ? raw.split('').map((ch) => ch + ch).join('') : raw;
                if (!/^[0-9a-fA-F]{6}$/.test(full)) return isLightColor(t.textPrimary) ? '#1e293b' : '#eef6ff';
                const r = parseInt(full.slice(0, 2), 16);
                const g = parseInt(full.slice(2, 4), 16);
                const b = parseInt(full.slice(4, 6), 16);
                const base = isLightColor(t.textPrimary) ? 24 : 255;
                const mix = (ch: number) => Math.round(base * (1 - ratio) + ch * ratio);
                return `rgb(${mix(r)}, ${mix(g)}, ${mix(b)})`;
            };
            const degreeMap = new Map<string, number>();
            for (const link of graphLinks) {
                degreeMap.set(link.source, (degreeMap.get(link.source) ?? 0) + 1);
                degreeMap.set(link.target, (degreeMap.get(link.target) ?? 0) + 1);
            }
            let hubName = graphNodes[0]?.name ?? '';
            let maxDeg = -1;
            for (const n of graphNodes) {
                const deg = degreeMap.get(n.name) ?? 0;
                if (deg > maxDeg) {
                    maxDeg = deg;
                    hubName = n.name;
                }
            }
            const satellites = graphNodes.filter((n) => n.name !== hubName);
            const satIndexByName = new Map(satellites.map((s, i) => [s.name, i]));
            const cx = width / 2;
            const cy = height / 2;
            const radius = Math.max(48, Math.min(width, height) * 0.34);
            const hubSize = Number(c.hubSymbolSize) || 74;
            const satSize = Number(c.symbolSize) || (isStarLayout ? 60 : 20);
            const styledNodes = graphNodes.map((n) => {
                const isHub = isStarLayout && n.name === hubName;
                const satIdx = satIndexByName.get(n.name) ?? -1;
                const angle = -Math.PI / 2 + (2 * Math.PI * Math.max(0, satIdx)) / Math.max(1, satellites.length);
                const accent = palette[(isHub ? 0 : Math.max(0, satIdx) + 1) % Math.max(1, palette.length)] || '#3A7BDB';
                return {
                    ...n,
                    ...(isStarLayout
                        ? {
                            x: isHub ? cx : cx + radius * Math.cos(angle),
                            y: isHub ? cy : cy + radius * Math.sin(angle),
                        }
                        : {}),
                    symbolSize: n.symbolSize || (isHub ? hubSize : satSize),
                    itemStyle: isStarLayout
                        ? {
                            color: blendHexTint(accent, isHub ? 0.18 : 0.14),
                            borderColor: accent,
                            borderWidth: isHub ? 2.4 : 2,
                        }
                        : undefined,
                    label: {
                        show: true,
                        position: isStarLayout ? 'inside' : ((c.labelPosition as 'inside' | 'right' | 'top' | 'bottom') || 'right'),
                        color: t.textPrimary,
                        fontSize: isHub ? (seriesLabelFontSize || 12) + 1 : (seriesLabelFontSize || 11),
                        fontWeight: isHub ? 700 : 600,
                        lineHeight: 14,
                    },
                };
            });
            const styledLinks = isStarLayout
                ? graphLinks.map((link, idx) => {
                    const satName = link.target === hubName ? link.source : link.target;
                    const satIdx = satIndexByName.get(satName);
                    const colorIdx = satIdx != null ? satIdx + 1 : idx + 1;
                    return {
                        ...link,
                        lineStyle: {
                            color: palette[colorIdx % Math.max(1, palette.length)] || t.echarts.splitLineColor,
                            width: 2,
                            opacity: 0.78,
                            curveness: 0,
                        },
                    };
                })
                : graphLinks;
            const cleanGraphLabel = (raw: unknown) => formatDept(String(raw ?? '').replace(/\s*\n+\s*/g, ' · '));
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                ...(seriesColors.length > 0 ? { color: seriesColors } : {}),
                title: chartTitleLayout.titleOption,
                tooltip: {
                    ...themeOptions.tooltip,
                    renderMode: 'richText',
                    formatter: (params: { dataType?: string; name?: unknown; value?: unknown; data?: { source?: unknown; target?: unknown; value?: unknown } }) => {
                        if (params?.dataType === 'edge' && params.data) {
                            const edgeVal = params.data.value ?? params.value;
                            const suffix = edgeVal != null && String(edgeVal) !== '' ? `: ${edgeVal}` : '';
                            return `${cleanGraphLabel(params.data.source)} → ${cleanGraphLabel(params.data.target)}${suffix}`;
                        }
                        return cleanGraphLabel(params?.name);
                    },
                },
                series: [{
                    type: 'graph',
                    layout: isStarLayout ? 'none' : rawLayout,
                    ...(isStarLayout ? { left: '14%', right: '14%', top: '13%', bottom: '13%' } : {}),
                    roam: isStarLayout ? false : c.roam !== false,
                    draggable: isStarLayout ? false : c.draggable !== false,
                    data: styledNodes,
                    links: styledLinks,
                    force: { repulsion: (c.repulsion as number) || 200, edgeLength: [50, 200] },
                    emphasis: { focus: 'adjacency' },
                    lineStyle: { curveness: isStarLayout ? 0 : 0.3, color: t.echarts.splitLineColor },
                    label: { show: true, position: isStarLayout ? 'inside' : 'right', color: t.textPrimary, fontSize: seriesLabelFontSize },
                }],
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'parallel-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const parallelRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            let parallelDims: string[] = [];
            let parallelData: number[][] = [];
            if (parallelRows.length > 0) {
                const firstRow = parallelRows[0];
                const firstVals = Array.isArray(firstRow) ? firstRow : Object.values(firstRow);
                // Check if first row looks like dimension names (all strings)
                if (firstVals.every((v: any) => typeof v === 'string' && isNaN(Number(v)))) {
                    parallelDims = firstVals.map(String);
                    parallelData = parallelRows.slice(1).map(row => {
                        const vals = Array.isArray(row) ? row : Object.values(row);
                        return vals.map(Number);
                    });
                } else {
                    // Use column keys or indices as dimension names
                    if (Array.isArray(c.cols) && (c.cols as any[]).length > 0) {
                        parallelDims = (c.cols as any[]).map((col: any) => String(col.name ?? col.label ?? col));
                    } else {
                        parallelDims = firstVals.map((_: any, i: number) => `Dim ${i + 1}`);
                    }
                    parallelData = parallelRows.map(row => {
                        const vals = Array.isArray(row) ? row : Object.values(row);
                        return vals.map(Number);
                    });
                }
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                parallelAxis: parallelDims.map((name, i) => ({
                    dim: i,
                    name,
                    nameTextStyle: { color: t.textPrimary, fontSize: axisFontSize },
                    axisLabel: { color: axisLabelColor, fontSize: axisFontSize },
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                })),
                series: [{
                    type: 'parallel',
                    data: parallelData,
                    lineStyle: { opacity: (c.lineOpacity as number) ?? 0.5 },
                    smooth: !!c.smooth,
                }],
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'calendar-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const calendarRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            const calendarData: Array<[string, number]> = [];
            let calendarMax = 0;
            for (const row of calendarRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                const date = String(vals[0] ?? '');
                const value = Number(vals[1] ?? 0);
                calendarData.push([date, value]);
                if (value > calendarMax) calendarMax = value;
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: { ...themeOptions.tooltip, formatter: (params: any) => `${params.value?.[0]}: ${params.value?.[1]}` },
                visualMap: {
                    min: 0,
                    max: calendarMax || 100,
                    inRange: { color: (c.visualMapColors as string[]) || ['#ebedf0', '#9be9a8', '#40c463', '#30a14e', '#216e39'] },
                    show: false,
                },
                calendar: {
                    range: (c.yearRange as string) || new Date().getFullYear().toString(),
                    cellSize: [(c.cellSize as number) || 16, (c.cellSize as number) || 16],
                    orient: (c.orient as string) || 'horizontal',
                    itemStyle: { borderColor: t.echarts.splitLineColor },
                    dayLabel: { color: axisLabelColor, fontSize: axisFontSize },
                    monthLabel: { color: axisLabelColor, fontSize: axisFontSize },
                    yearLabel: { color: t.textPrimary },
                },
                series: [{
                    type: 'heatmap',
                    coordinateSystem: 'calendar',
                    data: calendarData,
                }],
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        case 'themeRiver-chart': {
            /* eslint-disable @typescript-eslint/no-explicit-any */
            const riverRows = Array.isArray(c.rows) ? (c.rows as Array<Record<string, any>>) : [];
            const riverData: Array<[string, number, string]> = [];
            for (const row of riverRows) {
                const vals = Array.isArray(row) ? row : Object.values(row);
                riverData.push([String(vals[0] ?? ''), Number(vals[1] ?? 0), String(vals[2] ?? '')]);
            }
            return renderEChartWithHandles({
                ...themeOptions,
                ...chartMotionOption,
                title: chartTitleLayout.titleOption,
                tooltip: { ...themeOptions.tooltip, trigger: 'axis' },
                singleAxis: {
                    type: 'time',
                    axisTick: {},
                    axisLabel: { color: axisLabelColor, fontSize: axisFontSize },
                    axisLine: { lineStyle: { color: t.echarts.axisLineColor } },
                },
                series: [{
                    type: 'themeRiver',
                    data: riverData,
                    emphasis: { focus: 'series' },
                    label: { color: t.textPrimary, fontSize: seriesLabelFontSize },
                }],
            }, echartsClickHandler);
            /* eslint-enable @typescript-eslint/no-explicit-any */
        }

        default:
            return null;
    }
}
