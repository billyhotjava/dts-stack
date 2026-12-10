/**
 * DataLayer — Extracted from ComponentRenderer.
 * Encapsulates data source resolution, parameter binding, drill state,
 * query context, card data fetching, and effectiveConfig computation.
 */

import { useEffect, useMemo } from 'react';
import type { CardData, DataTransformConfig, ScreenComponent, FieldMapping } from '../types';
import { DRILLABLE_TYPES } from '../types';
import { useCardDataSource } from '../hooks/useCardDataSource';
import { useDrillDown } from '../hooks/useDrillDown';
import { useSharedStore } from '../hooks/useSharedStore';
import { resolveNumberCardDataState } from "./numberCardDataState";
import { mapCardDataToConfig } from '../hooks/cardDataMapper';
import { applyFieldMapping } from '../hooks/fieldMappingTransform';
import { applyDataTransform } from '../hooks/dataTransformPipeline';
import { readComponentPluginMeta } from '../plugins/runtime';
import {
    normalizeParameterBindings, resolveDataSourceType,
    resolveComponentVariableVisibility,
} from './shared/chartUtils';
import type { ScreenRuntimeMeta } from '../ScreenRuntimeContext';

type ScreenRuntime = {
    values: Record<string, string>;
    runtimeMeta?: ScreenRuntimeMeta;
    hiddenComponentIds?: Record<string, boolean>;
    refreshTicks?: Record<string, number>;
};

export interface UseComponentDataResult {
    cardData: CardData | null;
    cardLoading: boolean;
    cardError: string | null;
    effectiveConfig: Record<string, unknown>;
    drillState: ReturnType<typeof useDrillDown>;
    drillRuntimeEnabled: boolean;
    drillActive: boolean;
    mergedQueryParameters: Array<{ name: string; value: string }>;
    visibleByVariableRule: boolean;
    bindingParameters: Array<{ name: string; value: string }>;
}

export function useComponentData(
    component: ScreenComponent,
    mode: 'designer' | 'preview',
    runtime: ScreenRuntime,
): UseComponentDataResult {
    const { type, config, dataSource, drillDown } = component;
    const sharedStore = useSharedStore();

    // Drill state selects the effective source; all source adapters consume the
    // same mapped query parameters below.
    const drillRuntimeEnabled = mode === "preview" && drillDown?.enabled === true;
    const drillActive = drillRuntimeEnabled && DRILLABLE_TYPES.has(type);
    const drillState = useDrillDown(
        drillRuntimeEnabled ? dataSource : undefined,
        drillRuntimeEnabled ? drillDown : undefined,
    );
    const effectiveDataSource = drillRuntimeEnabled ? drillState.effectiveDataSource : dataSource;
    const dataSourceType = useMemo(() => resolveDataSourceType(effectiveDataSource), [effectiveDataSource]);
    const isStaticSource = !dataSourceType || dataSourceType === 'static';
    const isStaticTable = isStaticSource && (type === 'table' || type === 'scroll-board')
        && !readComponentPluginMeta(config);
    const sourceBindings = useMemo(() => {
        if (dataSourceType === "card") {
            return normalizeParameterBindings(effectiveDataSource?.cardConfig?.parameterBindings);
        }
        if (dataSourceType === "metric") {
            return normalizeParameterBindings(effectiveDataSource?.metricConfig?.parameterBindings);
        }
        if (dataSourceType === "sql") {
            const sqlConfig = effectiveDataSource?.sqlConfig ?? effectiveDataSource?.databaseConfig;
            return normalizeParameterBindings(sqlConfig?.parameterBindings);
        }
        return [];
    }, [effectiveDataSource, dataSourceType]);

    const bindingParameters = useMemo(() => {
        if (!sourceBindings.length) return [] as Array<{ name: string; value: string }>;
        const out: Array<{ name: string; value: string }> = [];
        for (const item of sourceBindings) {
            let value = item.value ?? "";
            if (item.variableKey) {
                // Support {{ shared.KEY }} references
                const sharedMatch = /^shared\.(.+)$/.exec(item.variableKey);
                if (sharedMatch) {
                    const sv = sharedStore.getValue(sharedMatch[1]);
                    value = sv != null ? String(sv) : "";
                } else {
                    value = runtime.values[item.variableKey] ?? "";
                }
            }
            if ((item.name || "").trim().length === 0) continue;
            out.push({ name: item.name, value: String(value ?? "") });
        }
        return out;
    }, [sourceBindings, runtime.values, sharedStore]);

    const mergedQueryParameters = useMemo(() => {
        const merged = new Map<string, string>();
        for (const item of bindingParameters) {
            const name = (item.name || "").trim();
            if (!name) continue;
            merged.set(name, String(item.value ?? ""));
        }
        for (const item of (drillRuntimeEnabled ? drillState.queryParameters : [])) {
            const name = (item.name || "").trim();
            if (!name) continue;
            merged.set(name, String(item.value ?? ""));
        }
        return Array.from(merged.entries()).map(([name, value]) => ({ name, value }));
    }, [bindingParameters, drillRuntimeEnabled, drillState.queryParameters]);

    const drillDepth = drillRuntimeEnabled ? drillState.breadcrumbs.length : 0;
    const queryContext = useMemo(() => ({
        source: "screen-component",
        componentId: component.id,
        componentType: type,
        mode,
        ...(drillDepth > 0 ? { drillDepth } : {}),
        globalVariables: runtime.values,
        ...(runtime.runtimeMeta ? { runtimeMeta: runtime.runtimeMeta } : {}),
    }), [component.id, drillDepth, mode, runtime.runtimeMeta, runtime.values, type]);
    const hiddenByRuntimeAction = mode === 'preview' && runtime.hiddenComponentIds?.[component.id] === true;
    const visibleByVariableRule = mode !== 'preview'
        || (!hiddenByRuntimeAction && resolveComponentVariableVisibility(config, runtime.values));

    const componentRefreshTick = (runtime.refreshTicks?.[component.id] ?? 0) + (runtime.refreshTicks?.['*'] ?? 0);

    // Existing source hook is the unified SQL/API/Card/Dataset/Metric adapter.
    const queryResult = useCardDataSource(
        visibleByVariableRule ? effectiveDataSource : undefined,
        undefined,
        mergedQueryParameters.length > 0 ? mergedQueryParameters : undefined,
        queryContext,
        componentRefreshTick,
    );

    const dataTransform = (config._dataTransform as DataTransformConfig | undefined) ?? effectiveDataSource?.dataTransform;
    const rawCardData = isStaticTable ? null : queryResult.data;
    const cardData = useMemo(
        () => (rawCardData && dataTransform?.enabled ? applyDataTransform(rawCardData, dataTransform) : rawCardData),
        [dataTransform, rawCardData],
    );
    const cardLoading = !isStaticTable && queryResult.loading;
    const cardError = isStaticTable ? null : queryResult.error;

    // Write component exports to shared store after data loads
    useEffect(() => {
        if (!cardData || mode !== 'preview') return;
        const exports = config.exports as { key?: string; path?: string } | undefined;
        if (!exports?.key) return;
        const key = exports.key.trim();
        if (!key) return;
        let value: unknown = cardData;
        if (exports.path) {
            const parts = exports.path.split('.');
            let cursor: unknown = cardData;
            for (const part of parts) {
                if (cursor == null || typeof cursor !== 'object') { cursor = undefined; break; }
                cursor = (cursor as Record<string, unknown>)[part];
            }
            value = cursor;
        }
        sharedStore.setValue(key, value);
    }, [cardData, config.exports, mode, sharedStore]);

    // For static sources with inline header+data, synthesize CardData once so both
    // cardDataMapper and cardData-reading renderers (e.g. BoardHierarchicalGanttWithModal) work.
    // Inline static rows must not leak into a SQL/Card/API source that has not returned data yet.
    const resolvedCardData = useMemo<CardData | null>(() => {
        if (cardData) return cardData;
        if (!isStaticSource || !Array.isArray(config.header) || !Array.isArray(config.data)) {
            return null;
        }
        const header = config.header as string[];
        const data = config.data as string[][];
        if (header.length === 0) return null;
        const inlineData: CardData = {
            cols: header.map((h) => ({ name: String(h), display_name: String(h), base_type: 'type/Text' })),
            rows: data,
        };
        return dataTransform?.enabled ? applyDataTransform(inlineData, dataTransform) : inlineData;
    }, [cardData, config.data, config.header, dataTransform, isStaticSource]);

    // Merge card data into config: card data overrides data fields only, not display fields
    const effectiveConfig = useMemo(() => {
        if (isStaticTable) {
            // Inline table rows use the static column resolver, including positional
            // fallback for imported bindings that refer to the previous query.
            const tableConfig = dataTransform?.enabled && resolvedCardData
                ? { ...config, ...mapCardDataToConfig(type, resolvedCardData, config) }
                : config;
            const { _sourceColumns, ...staticConfig } = tableConfig;
            return staticConfig;
        }
        if (type === "number-card") {
            if (String(config.valueSourceMode ?? "data").trim().toLowerCase() === "manual") return config;
            const state = resolveNumberCardDataState(dataSourceType, config, cardData, cardLoading, cardError);
            if (state) return state;
        }
        if (!resolvedCardData) return config;
        const fieldMapping = config._fieldMapping as FieldMapping | undefined;
        const useFieldMapping = config._useFieldMapping !== false && fieldMapping
            && (fieldMapping.dimension || (fieldMapping.measures && fieldMapping.measures.length > 0));
        if (useFieldMapping) {
            const mapped = applyFieldMapping(type, fieldMapping, resolvedCardData);
            // A mapping whose fields are absent from the current result (e.g. left over from the previous
            // data source) maps nothing; fall back to automatic mapping instead of keeping stale series.
            if (Object.keys(mapped).length > 0) {
                return { ...config, ...mapped };
            }
        }
        const mapped = mapCardDataToConfig(type, resolvedCardData, config);
        return { ...config, ...mapped };
    }, [config, cardData, resolvedCardData, cardLoading, cardError, dataSourceType, dataTransform, isStaticTable, type]);

    return {
        cardData: isStaticTable ? cardData : resolvedCardData,
        cardLoading,
        cardError,
        effectiveConfig,
        drillState,
        drillRuntimeEnabled,
        drillActive,
        mergedQueryParameters,
        visibleByVariableRule,
        bindingParameters,
    };
}
