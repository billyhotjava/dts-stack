/**
 * useEChartsLoader — Lazy-loads ECharts, echarts-wordcloud, echarts-gl, and DataView modules.
 * Extracted from ComponentRenderer to reduce its line count.
 */
import { useEffect, useState } from 'react';
import type { ReactEChartsComponent } from '../renderers/types';
import { resolvePresetMapUrl, fetchGeoJsonWithCache } from '../renderers/shared/geoJsonCache';
import { embeddedMediaType, embeddedScreenMediaBytes, isRelativeScreenAssetUrl, parseScreenGeoJson } from '../utils/screenMediaAssets';

const ECHART_COMPONENT_TYPES = new Set([
    'line-chart', 'bar-chart', 'pie-chart', 'gauge-chart', 'gantt-chart',
    'radar-chart', 'funnel-chart', 'scatter-chart', 'map-chart', 'combo-chart',
    'wordcloud-chart', 'treemap-chart', 'sunburst-chart', 'sankey-chart', 'waterfall-chart',
    'globe-chart', 'bar3d-chart', 'scatter3d-chart',
    // 新增图表（P2/P3）
    'effectScatter-chart', 'lines-chart', 'bar-racing-chart',
    'polar-line-chart', 'polar-bar-chart', 'liquidFill-chart',
    'bar3D-chart', 'scatter3D-chart', 'line3D-chart', 'surface-chart', 'map3D-chart',
    // 其他已有但曾遗漏的
    'heatmap-chart', 'graph-chart', 'candlestick-chart', 'boxplot-chart',
    'parallel-chart', 'calendar-chart', 'tree-chart',
    'themeRiver-chart', 'pictorialBar-chart',
    // ECharts 6 & 业务扩展图表
    'matrix-chart', 'bullet-chart', 'range-bar-chart', 'chord-chart',
]);

const ECHART_3D_TYPES = new Set([
    'globe-chart', 'bar3d-chart', 'scatter3d-chart',
    // 新 3D 族
    'bar3D-chart', 'scatter3D-chart', 'line3D-chart', 'surface-chart', 'map3D-chart',
]);

const ECHART_LIQUIDFILL_TYPES = new Set(['liquidFill-chart']);

export { ECHART_COMPONENT_TYPES, ECHART_3D_TYPES };

export function isWebGLSupported(): boolean {
    try {
        const canvas = document.createElement('canvas');
        return !!(canvas.getContext('webgl') || canvas.getContext('webgl2'));
    } catch {
        return false;
    }
}

export interface EChartsLoaderResult {
    EChartsComponent: ReactEChartsComponent | null;
    registerMapFn: ((mapName: string, geoJson: unknown) => boolean) | null;
    hasMapFn: ((mapName: string) => boolean) | null;
    mapReadyVersion: number;
}

export function useEChartsLoader(
    type: string,
    config: Record<string, unknown>,
): EChartsLoaderResult {
    const needsECharts = ECHART_COMPONENT_TYPES.has(type);

    const [EChartsComponent, setEChartsComponent] = useState<ReactEChartsComponent | null>(null);
    const [registerMapFn, setRegisterMapFn] = useState<((mapName: string, geoJson: unknown) => boolean) | null>(null);
    const [hasMapFn, setHasMapFn] = useState<((mapName: string) => boolean) | null>(null);
    const [mapReadyVersion, setMapReadyVersion] = useState(0);

    useEffect(() => {
        if (!needsECharts || EChartsComponent) return;
        let cancelled = false;
        const imports: Promise<unknown>[] = [
            import('../../../components/charts/EChartsRuntime'),
        ];
        if (type === 'wordcloud-chart') {
            imports.push(import('echarts-wordcloud'));
        }
        if (type === 'map3D-chart') {
            // The package entry registers the shared shaders used by Map3D as well as the series.
            // @ts-expect-error echarts-gl does not publish TypeScript declarations.
            imports.push(import('echarts-gl'));
        } else if (ECHART_3D_TYPES.has(type)) {
            const glPkg = 'echarts-gl';
            imports.push(import(/* @vite-ignore */ glPkg).catch(() => null));
        }
        if (ECHART_LIQUIDFILL_TYPES.has(type)) {
            const liquidPkg = 'echarts-liquidfill';
            // 水球图扩展：未安装时安静降级（renderer 会回退提示）
            imports.push(import(/* @vite-ignore */ liquidPkg).catch(() => null));
        }
        Promise.all(imports).then(([echartsModule]) => {
            const mod = echartsModule as typeof import('../../../components/charts/EChartsRuntime');
            if (!cancelled) {
                setEChartsComponent(() => mod.default as ReactEChartsComponent);
                if (typeof mod.registerEChartsMap === 'function') {
                    setRegisterMapFn(() => mod.registerEChartsMap);
                }
                if (typeof mod.hasEChartsMap === 'function') {
                    setHasMapFn(() => mod.hasEChartsMap);
                }
            }
        }).catch((error: unknown) => {
            if (!cancelled) console.warn('[screen-chart] 图表运行库加载失败', error instanceof Error ? error.name : 'invalid');
        });
        return () => { cancelled = true; };
    }, [needsECharts, EChartsComponent, type]);

    useEffect(() => {
        if ((type !== 'map-chart' && type !== 'map3D-chart') || !registerMapFn) return;
        const mapScope = String(config.mapScope || 'china').trim();
        const mapName = String(config.mapName || config.mapScope || (type === 'map-chart' ? 'china' : 'dts-map')).trim();
        if (!mapName) return;
        const svgMap = type === 'map-chart' && typeof config.svgMap === 'string' ? config.svgMap.trim() : '';
        if (svgMap) {
            if (registerMapFn(mapName, { svg: svgMap })) {
                setMapReadyVersion((v) => v + 1);
            }
            return;
        }
        const geoJson = config.geoJson;
        const geoJsonUrlRaw = typeof config.geoJsonUrl === 'string' ? config.geoJsonUrl.trim() : '';
        const presetAllowed = config.usePresetGeoJson !== false;
        const presetUrl = presetAllowed ? resolvePresetMapUrl(mapScope) : undefined;
        const geoJsonUrl = geoJsonUrlRaw || presetUrl || '';
        let cancelled = false;
        if (geoJson && typeof geoJson === 'object') {
            if (registerMapFn(mapName, geoJson)) {
                setMapReadyVersion((v) => v + 1);
            }
            return;
        }
        if (!geoJsonUrl) return;
        const inlineType = embeddedMediaType(geoJsonUrl);
        if (!inlineType && !/^https?:\/\//i.test(geoJsonUrl) && !isRelativeScreenAssetUrl(geoJsonUrl)) return;
        if (inlineType && inlineType !== 'application/geo+json') return;
        const load = inlineType
            ? Promise.resolve().then(() => parseScreenGeoJson(embeddedScreenMediaBytes(geoJsonUrl)))
            : fetchGeoJsonWithCache(geoJsonUrl);
        load.then((loaded) => {
            if (cancelled || !loaded || typeof loaded !== 'object') return;
            if (registerMapFn(mapName, loaded)) {
                setMapReadyVersion((v) => v + 1);
            }
        }).catch((error: unknown) => {
            if (!cancelled) console.warn('[map-chart] 内嵌 GeoJSON 无法解析', error instanceof Error ? error.name : 'invalid');
        });
        return () => { cancelled = true; };
    }, [config, registerMapFn, type]);

    return {
        EChartsComponent,
        registerMapFn,
        hasMapFn,
        mapReadyVersion,
    };
}
