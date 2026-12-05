export type ChartPaddingKey = 'chartPaddingTop' | 'chartPaddingRight' | 'chartPaddingBottom' | 'chartPaddingLeft';

// S10DC-216 screen standard: axis labels 17px unless the chart sets its own size.
const DEFAULT_AXIS_FONT_SIZE = 17;

export interface AxisStyleConfig {
    xAxisCfg: Record<string, unknown>;
    yAxisCfg: Record<string, unknown>;
    axisFontSize: number;
    xAxisFontSize: number;
    yAxisFontSize: number;
    axisLabelColor?: string;
    xAxisLabelColor?: string;
    yAxisLabelColor?: string;
    yAxisLabelRotate: number;
    axisOverrides: {
        x: AxisOverrides;
        y: AxisOverrides;
    };
}

export interface AxisOverrides {
    show?: boolean;
    splitLineShow?: boolean;
    splitLineColor?: string;
    min?: number | string;
    max?: number | string;
    type?: string;
}

export interface LegendStyleConfig {
    legendDisplayOverride?: 'show' | 'hide';
    legendPositionOverride?: 'top' | 'bottom' | 'left' | 'right';
    legendColorOverride?: string;
    legendFontSize: number;
    legendReserveOverrideFromNested?: number;
    legendItemGapOverrideFromNested?: number;
}

export function pickFiniteNumber(value: unknown): number | undefined {
    if (value === null || value === undefined || typeof value === 'boolean') return undefined;
    if (typeof value === 'string' && value.trim() === '') return undefined;
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : undefined;
}

export function pickPositiveFiniteNumber(value: unknown): number | undefined {
    const parsed = pickFiniteNumber(value);
    return parsed !== undefined && parsed > 0 ? parsed : undefined;
}

export function pickTrimmedString(value: unknown): string | undefined {
    return (typeof value === 'string' && value.trim()) ? value.trim() : undefined;
}

export function pickBoolean(value: unknown): boolean | undefined {
    return typeof value === 'boolean' ? value : undefined;
}

export function pickAxisBound(value: unknown): number | string | undefined {
    if (typeof value === 'number' && Number.isFinite(value)) return value;
    if (typeof value === 'string' && value.trim()) return value.trim();
    return undefined;
}

export function clampNumber(raw: unknown, fallback: number, min: number, max: number): number {
    const parsed = pickFiniteNumber(raw);
    if (parsed === undefined) return fallback;
    return Math.min(max, Math.max(min, parsed));
}

export function readPositivePaddingOverride(config: Record<string, unknown>, key: ChartPaddingKey): number | undefined {
    const parsed = pickPositiveFiniteNumber(config[key]);
    if (parsed === undefined) return undefined;
    return Math.round(Math.max(0, parsed));
}

function readAxisConfigObject(raw: unknown): { record: Record<string, unknown>; isArray: boolean } {
    if (Array.isArray(raw)) {
        const first = raw.find((item) => item && typeof item === 'object' && !Array.isArray(item));
        return {
            record: (first as Record<string, unknown> | undefined) ?? {},
            isArray: true,
        };
    }
    if (raw && typeof raw === 'object') {
        return { record: raw as Record<string, unknown>, isArray: false };
    }
    return { record: {}, isArray: false };
}

export function resolveAxisStyleConfig(config: Record<string, unknown>): AxisStyleConfig {
    const { record: xAxisCfg, isArray: xIsArray } = readAxisConfigObject(config.xAxis);
    const { record: yAxisCfg, isArray: yIsArray } = readAxisConfigObject(config.yAxis);

    const legacyAxisFontSize = pickPositiveFiniteNumber(config.axisFontSize);
    const xNestedFontSize = pickPositiveFiniteNumber(xAxisCfg.labelFontSize);
    const yNestedFontSize = pickPositiveFiniteNumber(yAxisCfg.labelFontSize);

    const legacyAxisLabelColor = pickTrimmedString(config.axisLabelColor);
    const xNestedLabelColor = pickTrimmedString(xAxisCfg.labelColor);
    const yNestedLabelColor = pickTrimmedString(yAxisCfg.labelColor);

    const yRotateRaw = pickFiniteNumber(yAxisCfg.labelRotate);

    return {
        xAxisCfg,
        yAxisCfg,
        axisFontSize: xNestedFontSize ?? yNestedFontSize ?? legacyAxisFontSize ?? DEFAULT_AXIS_FONT_SIZE,
        xAxisFontSize: xNestedFontSize ?? legacyAxisFontSize ?? DEFAULT_AXIS_FONT_SIZE,
        yAxisFontSize: yNestedFontSize ?? legacyAxisFontSize ?? DEFAULT_AXIS_FONT_SIZE,
        axisLabelColor: xNestedLabelColor ?? yNestedLabelColor ?? legacyAxisLabelColor,
        xAxisLabelColor: xNestedLabelColor ?? legacyAxisLabelColor,
        yAxisLabelColor: yNestedLabelColor ?? legacyAxisLabelColor,
        yAxisLabelRotate: yRotateRaw !== undefined ? clampNumber(yRotateRaw, 0, -90, 90) : 0,
        axisOverrides: {
            x: {
                show: pickBoolean(xAxisCfg.show),
                splitLineShow: pickBoolean(xAxisCfg.splitLineShow),
                splitLineColor: pickTrimmedString(xAxisCfg.splitLineColor),
                min: xIsArray ? undefined : pickAxisBound(xAxisCfg.min),
                max: xIsArray ? undefined : pickAxisBound(xAxisCfg.max),
                type: xIsArray ? undefined : pickTrimmedString(xAxisCfg.type),
            },
            y: {
                show: pickBoolean(yAxisCfg.show),
                splitLineShow: pickBoolean(yAxisCfg.splitLineShow),
                splitLineColor: pickTrimmedString(yAxisCfg.splitLineColor),
                min: yIsArray ? undefined : pickAxisBound(yAxisCfg.min),
                max: yIsArray ? undefined : pickAxisBound(yAxisCfg.max),
                type: yIsArray ? undefined : pickTrimmedString(yAxisCfg.type),
            },
        },
    };
}

function mergeSingleAxisOverride(axis: unknown, ov: AxisOverrides | undefined): unknown {
    if (!axis || typeof axis !== 'object' || !ov) return axis;
    const base = axis as Record<string, unknown>;
    const next: Record<string, unknown> = { ...base };
    if (ov.show === false || ov.show === true) next.show = ov.show;
    if (ov.type !== undefined) next.type = ov.type;
    if (ov.min !== undefined) next.min = ov.min;
    if (ov.max !== undefined) next.max = ov.max;
    if (ov.splitLineShow === true || ov.splitLineShow === false || ov.splitLineColor !== undefined) {
        const prev = (base.splitLine && typeof base.splitLine === 'object')
            ? (base.splitLine as Record<string, unknown>)
            : {};
        const prevStyle = (prev.lineStyle && typeof prev.lineStyle === 'object')
            ? (prev.lineStyle as Record<string, unknown>)
            : {};
        next.splitLine = {
            ...prev,
            ...(ov.splitLineShow === true || ov.splitLineShow === false ? { show: ov.splitLineShow } : {}),
            ...(ov.splitLineColor !== undefined
                ? { lineStyle: { ...prevStyle, color: ov.splitLineColor } }
                : {}),
        };
    }
    return next;
}

function applyOverrideToAxis(axis: unknown, ov: AxisOverrides | undefined): unknown {
    if (!ov) return axis;
    if (Array.isArray(axis)) return axis.map((item) => mergeSingleAxisOverride(item, ov));
    return mergeSingleAxisOverride(axis, ov);
}

export function applyAxisOverridesToOption(
    option: Record<string, unknown>,
    axisOverrides?: { x: AxisOverrides; y: AxisOverrides },
): Record<string, unknown> {
    if (!axisOverrides) return option;
    const out: Record<string, unknown> = { ...option };
    if (out.xAxis && axisOverrides.x) out.xAxis = applyOverrideToAxis(out.xAxis, axisOverrides.x);
    if (out.yAxis && axisOverrides.y) out.yAxis = applyOverrideToAxis(out.yAxis, axisOverrides.y);
    return out;
}

export function resolveLegendStyleConfig(config: Record<string, unknown>): LegendStyleConfig {
    const legendNested = (config.legend && typeof config.legend === 'object' ? config.legend : {}) as Partial<{
        show: boolean;
        position: 'top' | 'bottom' | 'left' | 'right';
        fontSize: number;
        color: string;
        reserveSize: number;
        itemGap: number;
    }>;

    return {
        legendDisplayOverride: legendNested.show === true
            ? 'show'
            : (legendNested.show === false ? 'hide' : undefined),
        legendPositionOverride: legendNested.position,
        legendColorOverride: pickTrimmedString(legendNested.color),
        legendFontSize: (typeof legendNested.fontSize === 'number' && legendNested.fontSize > 0
            ? legendNested.fontSize
            : (config.legendFontSize as number)) || 15,
        legendReserveOverrideFromNested: typeof legendNested.reserveSize === 'number' && legendNested.reserveSize >= 0
            ? legendNested.reserveSize
            : undefined,
        legendItemGapOverrideFromNested: typeof legendNested.itemGap === 'number' && legendNested.itemGap >= 0
            ? legendNested.itemGap
            : undefined,
    };
}

export function resolveSeriesColors(config: Record<string, unknown>): string[] {
    return Array.isArray(config.seriesColors)
        ? (config.seriesColors as string[]).filter((color) => typeof color === 'string' && color.trim().length > 0)
        : [];
}
