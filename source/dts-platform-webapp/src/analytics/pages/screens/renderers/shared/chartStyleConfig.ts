import { estimateVisualTextWidth } from './chartUtils';

export type ChartPaddingKey = 'chartPaddingTop' | 'chartPaddingRight' | 'chartPaddingBottom' | 'chartPaddingLeft';
export type AxisLabelIntervalMode = 'auto' | 'all' | 'custom';
export type AxisLabelOverflowMode = 'auto' | 'break' | 'truncate' | 'none';

export interface AxisLabelPolicy {
    intervalMode: AxisLabelIntervalMode;
    interval?: number;
    hideOverlap?: boolean;
    overflow: AxisLabelOverflowMode;
    width?: number;
}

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
    xAxisLabelPolicy: AxisLabelPolicy;
    yAxisLabelPolicy: AxisLabelPolicy;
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

export function parseAxisLabelPolicy(axisCfg: Record<string, unknown>): AxisLabelPolicy {
    const modeRaw = pickTrimmedString(axisCfg.labelIntervalMode);
    const intervalMode: AxisLabelIntervalMode = modeRaw === 'all' || modeRaw === 'custom' ? modeRaw : 'auto';
    const intervalRaw = pickFiniteNumber(axisCfg.labelInterval);
    const overflowRaw = pickTrimmedString(axisCfg.labelOverflow);
    const overflow: AxisLabelOverflowMode = overflowRaw === 'break' || overflowRaw === 'truncate' || overflowRaw === 'none'
        ? overflowRaw
        : 'auto';
    const widthRaw = pickPositiveFiniteNumber(axisCfg.labelWidth);
    return {
        intervalMode,
        interval: intervalRaw !== undefined && intervalRaw >= 0 ? Math.round(intervalRaw) : undefined,
        hideOverlap: pickBoolean(axisCfg.hideOverlap),
        overflow,
        width: widthRaw !== undefined ? Math.round(clampNumber(widthRaw, widthRaw, 40, 400)) : undefined,
    };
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
        xAxisLabelPolicy: parseAxisLabelPolicy(xAxisCfg),
        yAxisLabelPolicy: parseAxisLabelPolicy(yAxisCfg),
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

export interface CategoryAxisLabelParams {
    color: string;
    fontSize: number;
    rotate: number;
    policy?: AxisLabelPolicy;
    orientation: 'horizontal' | 'vertical';
    axisSpanPx: number;
    canvasWidth: number;
    categoryCount: number;
    longestLabelLength: number;
    isCompactCanvas: boolean;
    isTinyCanvas: boolean;
    legacyInterval?: number;
    legacyMaxLength?: number;
    customFormatter?: (value: unknown) => string;
    labelMapper?: (value: unknown) => string;
}

const DEFAULT_AXIS_LABEL_POLICY: AxisLabelPolicy = {
    intervalMode: 'auto',
    overflow: 'auto',
};

function resolveDefaultLabelWidth(
    orientation: 'horizontal' | 'vertical',
    canvasWidth: number,
    axisSpanPx: number,
    categoryCount: number,
): number {
    if (orientation === 'vertical') {
        return Math.max(80, Math.min(220, Math.round(canvasWidth * 0.34)));
    }
    return Math.max(48, Math.min(140, Math.floor((Math.max(120, axisSpanPx) / Math.max(1, categoryCount)) * 0.9)));
}

export function resolveCategoryAxisLabelOptions(params: CategoryAxisLabelParams): Record<string, unknown> {
    const {
        color,
        fontSize,
        rotate,
        orientation,
        axisSpanPx,
        canvasWidth,
        categoryCount,
        longestLabelLength,
        isCompactCanvas,
        isTinyCanvas,
        legacyInterval,
        legacyMaxLength,
        customFormatter,
        labelMapper,
    } = params;
    const policy = params.policy ?? DEFAULT_AXIS_LABEL_POLICY;
    const safeSpan = Math.max(80, axisSpanPx);

    // 1. Overflow / width / formatter
    let width: number | undefined;
    let overflow: 'breakAll' | 'truncate' | undefined;
    let ellipsis: string | undefined;
    let lineHeight: number | undefined;
    let formatter: ((value: unknown) => string) | undefined = customFormatter;
    let effectiveTruncateChars = 0;

    if (policy.overflow === 'break') {
        width = policy.width ?? resolveDefaultLabelWidth(orientation, canvasWidth, safeSpan, categoryCount);
        overflow = 'breakAll';
        lineHeight = Math.round(fontSize * 1.25);
    } else if (policy.overflow === 'truncate') {
        width = policy.width ?? resolveDefaultLabelWidth(orientation, canvasWidth, safeSpan, categoryCount);
        overflow = 'truncate';
        ellipsis = '...';
    } else if (policy.overflow === 'none') {
        // Keep complete single-line label without truncation or width clipping.
    } else {
        // 'auto'
        if (orientation === 'vertical') {
            if (policy.width !== undefined) {
                width = policy.width;
                overflow = 'breakAll';
                lineHeight = Math.round(fontSize * 1.25);
            } else if (legacyMaxLength !== undefined && legacyMaxLength > 0) {
                effectiveTruncateChars = Math.round(Math.min(40, legacyMaxLength));
            }
        } else {
            const autoMax = isCompactCanvas ? (isTinyCanvas ? 8 : 12) : 0;
            if (legacyMaxLength !== undefined) {
                effectiveTruncateChars = Math.round(Math.min(40, Math.max(0, legacyMaxLength)));
            } else if (autoMax > 0 && longestLabelLength > autoMax) {
                effectiveTruncateChars = autoMax;
            }
        }
        if (!formatter) {
            if (effectiveTruncateChars > 0) {
                const keep = Math.max(1, effectiveTruncateChars);
                formatter = (value: unknown) => {
                    const text = labelMapper ? labelMapper(value) : String(value ?? '');
                    if (text.length <= keep) return text;
                    return `${text.slice(0, keep)}...`;
                };
            } else if (labelMapper) {
                formatter = labelMapper;
            }
        }
    }
    if (!formatter && labelMapper) {
        formatter = labelMapper;
    }

    // 2. Interval (orientation-aware in 'auto' mode)
    let interval: number;
    if (policy.intervalMode === 'all') {
        interval = 0;
    } else if (policy.intervalMode === 'custom') {
        interval = Math.max(0, Math.round(policy.interval ?? 0));
    } else if (legacyInterval !== undefined && legacyInterval >= 0) {
        interval = Math.max(0, Math.round(legacyInterval));
    } else if (categoryCount <= 1) {
        interval = 0;
    } else if (orientation === 'vertical') {
        const rowHeight = safeSpan / categoryCount;
        const minLabelHeight = Math.max(12, fontSize + 2);
        if (rowHeight >= minLabelHeight) {
            interval = 0;
        } else {
            const neededStep = Math.ceil(minLabelHeight / Math.max(4, rowHeight));
            interval = Math.max(0, Math.min(categoryCount - 1, neededStep - 1));
        }
    } else {
        if (!isCompactCanvas && categoryCount <= 12) {
            interval = 0;
        } else {
            const charSampleCount = Math.max(1, Math.min(16, effectiveTruncateChars || longestLabelLength));
            const rawProjectedWidth = Math.max(
                fontSize + 6,
                estimateVisualTextWidth('W'.repeat(charSampleCount), fontSize),
            );
            const projectedWidth = width !== undefined ? Math.min(rawProjectedWidth, width + 6) : rawProjectedWidth;
            const perCategorySpan = Math.max(8, safeSpan / categoryCount);
            const rotationFactor = Math.max(0.3, Math.cos(Math.abs(rotate) * Math.PI / 180));
            const neededStep = Math.ceil((projectedWidth * rotationFactor) / perCategorySpan);
            interval = Math.max(0, Math.min(categoryCount - 1, neededStep - 1));
        }
    }

    // 3. Overlap hiding
    const hideOverlap = policy.hideOverlap !== undefined
        ? policy.hideOverlap
        : !(policy.intervalMode === 'all' || policy.overflow === 'break');

    return {
        color,
        fontSize,
        rotate,
        hideOverlap,
        interval,
        ...(width !== undefined ? { width } : {}),
        ...(overflow !== undefined ? { overflow } : {}),
        ...(ellipsis !== undefined ? { ellipsis } : {}),
        ...(lineHeight !== undefined ? { lineHeight } : {}),
        ...(formatter !== undefined ? { formatter } : {}),
    };
}

export interface ValueAxisLabelParams {
    color: string;
    fontSize: number;
    rotate: number;
    policy?: AxisLabelPolicy;
    customFormatter?: (value: unknown) => string;
}

export function resolveValueAxisLabelOptions(params: ValueAxisLabelParams): Record<string, unknown> {
    const { color, fontSize, rotate, customFormatter } = params;
    const policy = params.policy ?? DEFAULT_AXIS_LABEL_POLICY;
    const out: Record<string, unknown> = {
        color,
        fontSize,
        rotate,
    };
    if (policy.intervalMode === 'all') {
        out.interval = 0;
    } else if (policy.intervalMode === 'custom') {
        out.interval = Math.max(0, Math.round(policy.interval ?? 0));
    }
    if (policy.hideOverlap !== undefined) {
        out.hideOverlap = policy.hideOverlap;
    } else if (policy.intervalMode === 'all' || policy.overflow === 'break') {
        out.hideOverlap = false;
    }
    if (policy.overflow === 'break') {
        out.width = policy.width ?? 120;
        out.overflow = 'breakAll';
        out.lineHeight = Math.round(fontSize * 1.25);
    } else if (policy.overflow === 'truncate') {
        out.width = policy.width ?? 120;
        out.overflow = 'truncate';
        out.ellipsis = '...';
    }
    if (customFormatter !== undefined) {
        out.formatter = customFormatter;
    }
    return out;
}

export interface AxisDataZoomParams {
    enabled: boolean;
    horizontal: boolean;
    categoryCount: number;
    visibleCount?: number;
    inverse?: boolean;
}

export function buildAxisDataZoomOption(
    params: AxisDataZoomParams,
): Array<Record<string, unknown>> | undefined {
    const { enabled, horizontal, categoryCount, visibleCount, inverse = false } = params;
    if (!enabled) return undefined;

    const safeVisible = visibleCount !== undefined && visibleCount >= 2
        ? Math.round(visibleCount)
        : undefined;
    const useValueRange = safeVisible !== undefined && categoryCount > safeVisible;
    const range: Record<string, number> = useValueRange
        ? (horizontal && !inverse
            ? { startValue: Math.max(0, categoryCount - safeVisible), endValue: categoryCount - 1 }
            : { startValue: 0, endValue: safeVisible - 1 })
        : { start: 0, end: 100 };

    if (horizontal) {
        return [
            { type: 'inside', yAxisIndex: 0, ...range },
            {
                type: 'slider',
                yAxisIndex: 0,
                orient: 'vertical',
                width: 14,
                right: 4,
                showDetail: false,
                showDataShadow: false,
                ...range,
            },
        ];
    }
    return [
        { type: 'inside', xAxisIndex: 0, ...range },
        { type: 'slider', xAxisIndex: 0, height: 18, bottom: 4, ...range },
    ];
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
