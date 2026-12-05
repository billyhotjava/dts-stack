// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { renderAxisChart } from "../renderers/echarts/axisCharts";
import { renderSpecialChart } from "../renderers/echarts/specialCharts";
import type { EChartsRendererProps } from "../renderers/echarts/types";
import { getThemeTokens } from "../screenThemes";
import type { ComponentType, ScreenComponent } from "../types";
import { ComponentRenderer } from "./ComponentRenderer";

const captured = vi.hoisted(() => ({ option: null as Record<string, unknown> | null }));
vi.mock("../ScreenRuntimeContext", () => ({
	useScreenRuntime: () => ({ values: {}, setVariable: vi.fn(), trackEvent: vi.fn() }),
}));
vi.mock("../plugins/useScreenPluginRuntime", () => ({ useScreenPluginRuntime: () => 0 }));
vi.mock("../hooks/useDesignerDataBridge", () => ({ useDesignerDataBridge: vi.fn() }));
vi.mock("../renderers/DataLayer", () => ({
	useComponentData: (component: ScreenComponent) => ({
		cardData: null,
		cardLoading: false,
		cardError: null,
		effectiveConfig: component.config,
		drillState: { canDrillDown: false, breadcrumbs: [], handleDrill: vi.fn() },
		drillRuntimeEnabled: false,
		drillActive: false,
		mergedQueryParameters: {},
		visibleByVariableRule: true,
		bindingParameters: {},
	}),
}));
vi.mock("../renderers/InteractionLayer", () => ({
	useComponentInteractions: () => ({
		componentActions: [],
		interactionMappings: [],
		filterVariableTimersRef: { current: new Map() },
	}),
	useResolvableJumpStatus: () => ({ hasResolvableJump: false, isResolving: false }),
	hasNonJumpInteractivity: () => false,
}));
vi.mock("../hooks/useEChartsLoader", () => ({
	ECHART_COMPONENT_TYPES: new Set([
		"bar-chart",
		"line-chart",
		"scatter-chart",
		"combo-chart",
		"waterfall-chart",
		"effectScatter-chart",
		"lines-chart",
		"bar-racing-chart",
	]),
	ECHART_3D_TYPES: new Set(),
	isWebGLSupported: () => true,
	useEChartsLoader: () => ({
		EChartsComponent: ({ option }: { option: Record<string, unknown> }) => {
			captured.option = option;
			return null;
		},
		hasMapFn: () => false,
		registerMapFn: vi.fn(),
		mapReadyVersion: 0,
	}),
}));

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
afterEach(() => {
	document.body.innerHTML = "";
	captured.option = null;
});

type AxisOption = {
	show?: boolean;
	name?: string;
	max?: number | string;
	axisLabel?: { fontSize?: number; color?: string; rotate?: number };
	splitLine?: { show?: boolean; lineStyle?: { color?: string } };
};

async function renderChartOption(type: ComponentType, config: Record<string, unknown>) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const component: ScreenComponent = {
		id: `axis-${type}`,
		type,
		name: type,
		x: 0,
		y: 0,
		width: 640,
		height: 360,
		zIndex: 1,
		visible: true,
		locked: false,
		config,
	};
	await act(async () => root.render(<ComponentRenderer component={component} />));
	const option = captured.option;
	await act(async () => root.unmount());
	if (!option) throw new Error(`Expected ECharts option for ${type}`);
	return option as { xAxis: AxisOption; yAxis: AxisOption | AxisOption[] };
}

it("bar-chart (vertical) controls X and Y fontSize, color, and rotate independently", async () => {
	const both = await renderChartOption("bar-chart", {
		xAxisData: ["一月", "二月", "三月"],
		series: [{ name: "销售额", data: [100, 200, 150] }],
		xAxis: { labelFontSize: 14, labelColor: "#ff0000", labelRotate: -30 },
		yAxis: { labelFontSize: 21, labelColor: "#00aa00", labelRotate: 25 },
	});
	const yBoth = both.yAxis as AxisOption;
	expect(both.xAxis.axisLabel?.fontSize).toBe(14);
	expect(both.xAxis.axisLabel?.color).toBe("#ff0000");
	expect(both.xAxis.axisLabel?.rotate).toBe(-30);
	expect(yBoth.axisLabel?.fontSize).toBe(21);
	expect(yBoth.axisLabel?.color).toBe("#00aa00");
	expect(yBoth.axisLabel?.rotate).toBe(25);

	const onlyX = await renderChartOption("bar-chart", {
		xAxisData: ["一月", "二月"],
		series: [{ name: "销售额", data: [100, 200] }],
		xAxis: { labelFontSize: 13, labelColor: "#ff0000" },
	});
	const yOnlyX = onlyX.yAxis as AxisOption;
	expect(onlyX.xAxis.axisLabel?.fontSize).toBe(13);
	expect(yOnlyX.axisLabel?.fontSize).toBe(17);
	expect(yOnlyX.axisLabel?.color).not.toBe("#ff0000");

	const onlyY = await renderChartOption("bar-chart", {
		xAxisData: ["一月", "二月"],
		series: [{ name: "销售额", data: [100, 200] }],
		yAxis: { labelFontSize: 22, labelColor: "#00aa00" },
	});
	const yOnlyY = onlyY.yAxis as AxisOption;
	expect(onlyY.xAxis.axisLabel?.fontSize).toBe(17);
	expect(onlyY.xAxis.axisLabel?.color).not.toBe("#00aa00");
	expect(yOnlyY.axisLabel?.fontSize).toBe(22);
	expect(yOnlyY.axisLabel?.color).toBe("#00aa00");
});

it("bar-chart (horizontal) binds visual X to xAxis and visual Y (category) to yAxis including rotate", async () => {
	const option = await renderChartOption("bar-chart", {
		horizontal: true,
		xAxisData: ["产品A", "产品B", "产品C"],
		series: [{ name: "销量", data: [120, 200, 150] }],
		xAxis: { labelFontSize: 13, labelColor: "#111111", labelRotate: 15 },
		yAxis: { labelFontSize: 19, labelColor: "#222222", labelRotate: -20 },
	});
	const yAxis = option.yAxis as AxisOption;
	expect(option.xAxis.axisLabel?.fontSize).toBe(13);
	expect(option.xAxis.axisLabel?.color).toBe("#111111");
	expect(option.xAxis.axisLabel?.rotate).toBe(15);
	expect(yAxis.axisLabel?.fontSize).toBe(19);
	expect(yAxis.axisLabel?.color).toBe("#222222");
	expect(yAxis.axisLabel?.rotate).toBe(-20);
});

it("line-chart, scatter-chart, and waterfall-chart keep X/Y fontSize, color, and rotate independent", async () => {
	const line = await renderChartOption("line-chart", {
		xAxisData: ["一月", "二月"],
		series: [{ name: "趋势", data: [10, 20] }],
		xAxis: { labelFontSize: 12, labelColor: "#111", labelRotate: -45 },
		yAxis: { labelFontSize: 18, labelColor: "#222", labelRotate: 30 },
	});
	expect(line.xAxis.axisLabel).toMatchObject({ fontSize: 12, color: "#111", rotate: -45 });
	expect(line.yAxis as AxisOption).toMatchObject({
		axisLabel: { fontSize: 18, color: "#222", rotate: 30 },
	});

	const scatter = await renderChartOption("scatter-chart", {
		data: [[10, 2], [20, 3]],
		xAxis: { labelFontSize: 14, labelColor: "#333", labelRotate: 20 },
		yAxis: { labelFontSize: 20, labelColor: "#444", labelRotate: -15 },
	});
	expect(scatter.xAxis.axisLabel).toMatchObject({ fontSize: 14, color: "#333", rotate: 20 });
	expect((scatter.yAxis as AxisOption).axisLabel).toMatchObject({ fontSize: 20, color: "#444", rotate: -15 });

	const waterfall = await renderChartOption("waterfall-chart", {
		data: [{ name: "期初", value: 100, isTotal: true }, { name: "增量", value: 50 }],
		xAxis: { labelFontSize: 15, labelColor: "#555", labelRotate: -25 },
		yAxis: { labelFontSize: 21, labelColor: "#666", labelRotate: 10 },
	});
	expect(waterfall.xAxis.axisLabel).toMatchObject({ fontSize: 15, color: "#555", rotate: -25 });
	expect((waterfall.yAxis as AxisOption).axisLabel).toMatchObject({ fontSize: 21, color: "#666", rotate: 10 });
});

it("combo-chart preserves dual Y axes, names, and individual bounds while applying X/Y styles independently", async () => {
	const combo = await renderChartOption("combo-chart", {
		xAxisData: ["一月", "二月"],
		series: [
			{ name: "销售额", type: "bar", yAxisIndex: 0, data: [120, 200] },
			{ name: "增长率", type: "line", yAxisIndex: 1, data: [12, 18] },
		],
		xAxis: { labelFontSize: 13, labelColor: "#aa0000", labelRotate: -30 },
		yAxis: [
			{ name: "销售额", max: 500, labelFontSize: 19, labelColor: "#00aa00", labelRotate: 20 },
			{ name: "增长率(%)", max: 100, labelFontSize: 19, labelColor: "#00aa00", labelRotate: 20 },
		],
	});
	expect(combo.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	const yAxes = combo.yAxis as AxisOption[];
	expect(Array.isArray(yAxes)).toBe(true);
	expect(yAxes).toHaveLength(2);
	expect(yAxes[0]).toMatchObject({
		name: "销售额",
		max: 500,
		axisLabel: { fontSize: 19, color: "#00aa00", rotate: 20 },
	});
	expect(yAxes[1]).toMatchObject({
		name: "增长率(%)",
		max: 100,
		axisLabel: { fontSize: 19, color: "#00aa00", rotate: 20 },
	});
});

it("extended 2D charts (effectScatter, lines, bar-racing) apply X/Y axis styles and overrides independently", async () => {
	const effectScatter = await renderChartOption("effectScatter-chart", {
		data: [[10, 20, 5]],
		xAxis: { labelFontSize: 12, labelColor: "#a00", labelRotate: 15, show: false },
		yAxis: { labelFontSize: 18, labelColor: "#0a0", labelRotate: -25, splitLineShow: false },
	});
	expect(effectScatter.xAxis.show).toBe(false);
	expect(effectScatter.xAxis.axisLabel).toMatchObject({ fontSize: 12, color: "#a00", rotate: 15 });
	expect((effectScatter.yAxis as AxisOption).axisLabel).toMatchObject({ fontSize: 18, color: "#0a0", rotate: -25 });
	expect((effectScatter.yAxis as AxisOption).splitLine?.show).toBe(false);

	const lines = await renderChartOption("lines-chart", {
		data: [{ coords: [[10, 20], [30, 40]] }],
		xAxis: { labelFontSize: 13, labelColor: "#b00", labelRotate: 10 },
		yAxis: { labelFontSize: 19, labelColor: "#0b0", labelRotate: -10 },
	});
	expect(lines.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#b00", rotate: 10 });
	expect((lines.yAxis as AxisOption).axisLabel).toMatchObject({ fontSize: 19, color: "#0b0", rotate: -10 });

	const racing = await renderChartOption("bar-racing-chart", {
		series: [{ name: "A", data: [10, 20] }],
		categories: ["T1", "T2"],
		xAxis: { labelFontSize: 14, labelColor: "#c00", labelRotate: 20 },
		yAxis: { labelFontSize: 20, labelColor: "#0c0", labelRotate: -20 },
	});
	expect(racing.xAxis.axisLabel).toMatchObject({ fontSize: 14, color: "#c00", rotate: 20 });
	expect((racing.yAxis as AxisOption).axisLabel).toMatchObject({ fontSize: 20, color: "#0c0", rotate: -20 });
});

it("preserves legacy flat axisFontSize and axisLabelColor when only one nested axis overrides them", async () => {
	const option = await renderChartOption("bar-chart", {
		xAxisData: ["一月", "二月"],
		series: [{ name: "销量", data: [10, 20] }],
		axisFontSize: 13,
		axisLabelColor: "#888888",
		xAxis: { labelFontSize: 19, labelColor: "#ff0000" },
	});
	const yAxis = option.yAxis as AxisOption;
	expect(option.xAxis.axisLabel).toMatchObject({ fontSize: 19, color: "#ff0000" });
	expect(yAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#888888" });
});

it("axisCharts and specialCharts apply independent X/Y styles to candlestick, boxplot, pictorialBar, and heatmap", () => {
	const t = getThemeTokens("legacy-dark");
	const capture = (
		fn: (type: string, props: EChartsRendererProps) => unknown,
		type: string,
		c: Record<string, unknown>,
	) => {
		let opt: Record<string, unknown> | null = null;
		const props: EChartsRendererProps = {
			type,
			c,
			t,
			width: 640,
			height: 360,
			mode: "preview",
			componentId: `direct-${type}`,
			runtime: { setVariable: vi.fn() },
			EChart: () => null,
			renderEChartWithHandles: (option) => {
				opt = option;
				return null;
			},
			themeOptions: {},
			chartMotionOption: {},
			chartTitleLayout: { titleOption: {} },
			legendConfig: {},
			axisGrid: {},
			seriesColors: [],
			axisFontSize: 17,
			xAxisFontSize: 13,
			yAxisFontSize: 21,
			axisLabelColor: "#111111",
			xAxisLabelColor: "#aa0000",
			yAxisLabelColor: "#00aa00",
			seriesLabelFontSize: 12,
			xAxisLabelRotate: -30,
			yAxisLabelRotate: 25,
			xAxisLabelInterval: 0,
			formatXAxisLabel: (v) => String(v ?? ""),
			axisOverrides: { x: { show: false }, y: { splitLineShow: false } },
			axisSeriesLabelShow: false,
			resolvedAxisSeriesLabelStrategy: "none",
			axisSeriesLabelFormatter: (v) => String(v ?? ""),
			axisLineLabelPosition: "top",
			axisBarLabelPosition: "top",
			axisBarLabelColor: "#fff",
			axisTooltipFormatter: () => "",
			isCompactCanvas: false,
			isTinyCanvas: false,
			xAxisCategoryCount: 3,
			plotCenterX: 320,
			plotCenterY: 180,
			pieInnerRadius: 40,
			pieOuterRadius: 80,
			pieLabelShow: false,
			pieLabelPosition: "outside",
			radarRadius: 80,
			radarAxisNameFontSize: 12,
			radarAxisNameColor: "#fff",
			radarAxisNameGap: 8,
			radarSeriesLabelShow: false,
			radarSeriesLabelPosition: "top",
			funnelLeft: 0,
			funnelRight: 0,
			funnelTop: 0,
			funnelBottom: 0,
			funnelLabelShow: false,
			funnelLabelPosition: "inside",
			seriesLabelLineLength: 10,
			seriesLabelLineLength2: 10,
			seriesLabelMinAngle: 2,
			echartsClickHandler: undefined,
			componentActions: { length: 0 },
			executeComponentActions: vi.fn(),
			mapDrillRegion: null,
			setMapDrillRegion: vi.fn(),
			mapReadyVersion: 0,
			hasMapFn: null,
		};
		fn(type, props);
		if (!opt) throw new Error(`Expected option for ${type}`);
		return opt as { xAxis: AxisOption; yAxis: AxisOption };
	};

	const candle = capture(renderAxisChart, "candlestick-chart", {
		rows: [["2026-01", 20, 30, 10, 35]],
	});
	expect(candle.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	expect(candle.yAxis.axisLabel).toMatchObject({ fontSize: 21, color: "#00aa00", rotate: 25 });

	const boxVert = capture(renderAxisChart, "boxplot-chart", {
		rows: [["A", 1, 2, 3, 4, 5]],
		orient: "vertical",
	});
	expect(boxVert.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	expect(boxVert.yAxis.axisLabel).toMatchObject({ fontSize: 21, color: "#00aa00", rotate: 25 });

	const boxHoriz = capture(renderAxisChart, "boxplot-chart", {
		rows: [["A", 1, 2, 3, 4, 5]],
		orient: "horizontal",
	});
	expect(boxHoriz.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	expect(boxHoriz.yAxis.axisLabel).toMatchObject({ fontSize: 21, color: "#00aa00", rotate: 25 });

	const pic = capture(renderAxisChart, "pictorialBar-chart", {
		rows: [["A", 10]],
	});
	expect(pic.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	expect(pic.yAxis.axisLabel).toMatchObject({ fontSize: 21, color: "#00aa00", rotate: 25 });

	const heatmap = capture(renderSpecialChart, "heatmap-chart", {
		rows: [["周一", "早上", 5]],
	});
	expect(heatmap.xAxis.show).toBe(false);
	expect(heatmap.xAxis.axisLabel).toMatchObject({ fontSize: 13, color: "#aa0000", rotate: -30 });
	expect(heatmap.yAxis.axisLabel).toMatchObject({ fontSize: 21, color: "#00aa00", rotate: 25 });
	expect(heatmap.yAxis.splitLine?.show).toBe(false);
});
