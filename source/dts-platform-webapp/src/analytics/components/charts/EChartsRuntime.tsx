import {
	BarChart,
	EffectScatterChart,
	FunnelChart,
	GaugeChart,
	HeatmapChart,
	LineChart,
	LinesChart,
	MapChart,
	PieChart,
	RadarChart,
	ScatterChart,
	SunburstChart,
	TreemapChart,
} from "echarts/charts";
import {
	DatasetComponent,
	GeoComponent,
	GridComponent,
	LegendComponent,
	TitleComponent,
	TooltipComponent,
	TransformComponent,
	VisualMapComponent,
} from "echarts/components";
import * as echarts from "echarts/core";
import { CanvasRenderer } from "echarts/renderers";
import ReactEChartsCore from "echarts-for-react/lib/core";
import { type CSSProperties, useEffect, useRef } from "react";

echarts.use([
	TitleComponent,
	TooltipComponent,
	LegendComponent,
	GridComponent,
	DatasetComponent,
	GeoComponent,
	VisualMapComponent,
	TransformComponent,
	LineChart,
	BarChart,
	PieChart,
	GaugeChart,
	RadarChart,
	FunnelChart,
	ScatterChart,
	HeatmapChart,
	LinesChart,
	EffectScatterChart,
	MapChart,
	TreemapChart,
	SunburstChart,
	CanvasRenderer,
]);

export function registerEChartsMap(mapName: string, geoJson: unknown): boolean {
	const name = String(mapName || "").trim();
	if (!name || !geoJson || typeof geoJson !== "object") {
		return false;
	}
	const api = echarts as unknown as {
		getMap?: (id: string) => unknown;
		registerMap?: (id: string, data: unknown) => void;
	};
	try {
		if (!api.getMap?.(name)) {
			api.registerMap?.(name, geoJson);
		}
		return true;
	} catch {
		return false;
	}
}

export function hasEChartsMap(mapName: string): boolean {
	const name = String(mapName || "").trim();
	if (!name) {
		return false;
	}
	const api = echarts as unknown as {
		getMap?: (id: string) => unknown;
	};
	try {
		return Boolean(api.getMap?.(name));
	} catch {
		return false;
	}
}

export interface EChartsHighlightTarget {
	value: string;
	seriesName?: string;
	mode: "highlight" | "select";
	/** True when the highlight/select action originated from this same chart component. */
	sameSource?: boolean;
}

export function optionHasSeriesName(option: unknown, seriesName?: string): boolean {
	const targetName = String(seriesName ?? "").trim();
	if (!targetName || targetName.includes("\0")) {
		return false;
	}
	if (!option || typeof option !== "object") {
		return false;
	}
	const rawSeries = (option as Record<string, unknown>).series;
	const seriesList = Array.isArray(rawSeries) ? rawSeries : rawSeries ? [rawSeries] : [];
	return seriesList.some((entry) => {
		if (!entry || typeof entry !== "object") {
			return false;
		}
		return String((entry as Record<string, unknown>).name ?? "").trim() === targetName;
	});
}

export function resolveEChartsHighlightSeriesName(
	option: unknown,
	target?: EChartsHighlightTarget | null,
): string | undefined {
	if (!target?.seriesName) {
		return undefined;
	}
	const cleanName = String(target.seriesName).trim();
	if (!cleanName || cleanName.includes("\0")) {
		return undefined;
	}
	if (target.sameSource) {
		return cleanName;
	}
	return optionHasSeriesName(option, cleanName) ? cleanName : undefined;
}

export interface EChartsRuntimeProps {
	style?: CSSProperties;
	option: unknown;
	onEvents?: Record<string, (params: Record<string, unknown>) => void>;
	/**
	 * Replace the whole option instead of merging it into the previous one. Without this, ECharts keeps
	 * series that disappeared from the new option (S10DC-179: stale static bars/labels after switching
	 * the data source).
	 */
	notMerge?: boolean;
	lazyUpdate?: boolean;
	/** Optional highlight/select target propagated from ScreenRuntimeContext (Sprint113 S9/T02). */
	highlightTarget?: EChartsHighlightTarget | null;
}

export default function EChartsRuntime(props: EChartsRuntimeProps) {
	// Sprint-12 F4/T01: 监听父容器尺寸变化并调 chart.resize()。
	// echarts-for-react 只监听 window resize，不监听父容器；在 v2 网格布局里，
	// 组件容器会被 react-grid-layout / CSS flex 改变大小而 window 不变，
	// 这时需要我们主动触发 resize，否则图表保持旧尺寸被裁剪或留空。
	// Chrome 95 原生支持 ResizeObserver，无需 polyfill。
	const wrapperRef = useRef<HTMLDivElement | null>(null);
	const chartRef = useRef<ReactEChartsCore | null>(null);
	const prevSelectedPayloadRef = useRef<Record<string, unknown> | null>(null);

	useEffect(() => {
		const el = wrapperRef.current;
		if (!el || typeof ResizeObserver === "undefined") return;
		let rafId = 0;
		const observer = new ResizeObserver(() => {
			// 用 rAF 合并高频回调，避免拖动 resize 期间每帧重复调用
			if (rafId) cancelAnimationFrame(rafId);
			rafId = requestAnimationFrame(() => {
				const instance = chartRef.current?.getEchartsInstance?.();
				if (instance && typeof instance.resize === "function") {
					instance.resize();
				}
			});
		});
		observer.observe(el);
		return () => {
			if (rafId) cancelAnimationFrame(rafId);
			observer.disconnect();
		};
	}, []);

	useEffect(() => {
		const instance = chartRef.current?.getEchartsInstance?.() as
			| { dispatchAction?: (payload: Record<string, unknown>) => void }
			| undefined;
		if (!instance || typeof instance.dispatchAction !== "function") return;
		try {
			instance.dispatchAction({ type: "downplay" });
			if (prevSelectedPayloadRef.current) {
				try {
					instance.dispatchAction({ type: "unselect", ...prevSelectedPayloadRef.current });
				} catch {
					// Ignore charts without selection state
				}
				prevSelectedPayloadRef.current = null;
			}
			if (props.highlightTarget?.value) {
				const resolvedSeriesName = resolveEChartsHighlightSeriesName(props.option, props.highlightTarget);
				const payload: Record<string, unknown> = {
					name: props.highlightTarget.value,
					...(resolvedSeriesName ? { seriesName: resolvedSeriesName } : {}),
				};
				if (props.highlightTarget.mode === "select") {
					try {
						instance.dispatchAction({ type: "select", ...payload });
						prevSelectedPayloadRef.current = payload;
					} catch {
						// Ignore charts that do not support select
					}
					instance.dispatchAction({ type: "highlight", ...payload });
				} else {
					instance.dispatchAction({ type: "highlight", ...payload });
				}
			}
		} catch {
			// Ignore charts that do not support highlight/select actions
		}
	}, [
		props.highlightTarget?.mode,
		props.highlightTarget?.sameSource,
		props.highlightTarget?.seriesName,
		props.highlightTarget?.value,
		props.option,
	]);

	const style: CSSProperties = { width: "100%", height: "100%", ...props.style };

	return (
		<div ref={wrapperRef} style={style}>
			<ReactEChartsCore
				ref={(inst) => {
					chartRef.current = inst as unknown as ReactEChartsCore | null;
				}}
				echarts={echarts}
				option={props.option}
				notMerge={props.notMerge}
				lazyUpdate={props.lazyUpdate}
				style={{ width: "100%", height: "100%" }}
				onEvents={props.onEvents as Record<string, (params: unknown) => void> | undefined}
			/>
		</div>
	);
}
