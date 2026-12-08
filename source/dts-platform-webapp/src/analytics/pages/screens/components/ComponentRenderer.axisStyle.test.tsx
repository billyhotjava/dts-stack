// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { componentLibrary } from "../componentLibrary";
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
		"heatmap-chart",
		"graph-chart",
		"sankey-chart",
		"tree-chart",
		"sunburst-chart",
		"polar-bar-chart",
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
	axisLabel?: {
		fontSize?: number;
		color?: string;
		rotate?: number;
		interval?: number;
		hideOverlap?: boolean;
		overflow?: string;
		width?: number;
		lineHeight?: number;
		ellipsis?: string;
		formatter?: (value: unknown) => string;
	};
	splitLine?: { show?: boolean; lineStyle?: { color?: string } };
};

async function renderChartOption(
	type: ComponentType,
	config: Record<string, unknown>,
	dims?: { width?: number; height?: number },
) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const component: ScreenComponent = {
		id: `axis-${type}`,
		type,
		name: type,
		x: 0,
		y: 0,
		width: dims?.width ?? 640,
		height: dims?.height ?? 360,
		zIndex: 1,
		visible: true,
		locked: false,
		config,
	};
	await act(async () => root.render(<ComponentRenderer component={component} />));
	const option = captured.option;
	await act(async () => root.unmount());
	if (!option) throw new Error(`Expected ECharts option for ${type}`);
	return option as {
		xAxis: AxisOption;
		yAxis: AxisOption | AxisOption[];
		grid?: { left?: number; right?: number; top?: number; bottom?: number; containLabel?: boolean };
		dataZoom?: Array<Record<string, unknown>>;
	};
}

it("dispatches heatmap and graph components to their ECharts renderers", async () => {
	const heatmap = await renderChartOption("heatmap-chart", { rows: [["Q4", "ERP三期", 5]] });
	expect(heatmap).toMatchObject({
		xAxis: { data: ["Q4"] },
		yAxis: { data: ["ERP三期"] },
		tooltip: { renderMode: "richText" },
		series: [{ type: "heatmap", data: [[0, 0, 5]] }],
	});

	const graph = await renderChartOption("graph-chart", {
		layout: "star",
		rows: [["运维中枢", "ERP三期", 13]],
	});
	expect(graph).toMatchObject({
		series: [{
			type: "graph",
			layout: "none",
			data: [{ name: "运维中枢" }, { name: "ERP三期" }],
			links: [{ source: "运维中枢", target: "ERP三期", value: 13 }],
		}],
	});
});

it("renders the existing heatmap and graph presets dragged from the chart library", async () => {
	const items = componentLibrary.flatMap((category) => category.items);
	const heatmap = items.find((item) => item.type === "heatmap-chart")!.defaultConfig;
	const graph = items.find((item) => item.type === "graph-chart")!.defaultConfig;

	expect(await renderChartOption("heatmap-chart", heatmap)).toMatchObject({
		xAxis: { data: heatmap.xAxisData },
		yAxis: { data: heatmap.yAxisData },
		series: [{ type: "heatmap", data: heatmap.data }],
	});
	expect(await renderChartOption("graph-chart", graph)).toMatchObject({
		series: [{ type: "graph", data: graph.nodes, links: graph.links }],
	});
});

it("dispatches imported Sankey links and tree nodes to their ECharts renderers", async () => {
	const sankey = await renderChartOption("sankey-chart", {
		rows: [["安全检查", "整改复核", 53]],
	});
	expect(sankey).toMatchObject({
		tooltip: { renderMode: "richText" },
		series: [{
			type: "sankey",
			data: [{ name: "安全检查" }, { name: "整改复核" }],
			links: [{ source: "安全检查", target: "整改复核", value: 53 }],
		}],
	});

	const hierarchy = { name: "重大项目", children: [{ name: "子课题", children: [{ name: "评审成果" }] }] };
	expect(await renderChartOption("tree-chart", { data: hierarchy })).toMatchObject({
		tooltip: { renderMode: "richText" },
		series: [{ type: "tree", data: [hierarchy] }],
	});
});

it("renders the existing Sankey and tree presets dragged from the chart library", async () => {
	const items = componentLibrary.flatMap((category) => category.items);
	const sankey = items.find((item) => item.type === "sankey-chart")!.defaultConfig;
	const tree = items.find((item) => item.type === "tree-chart")!.defaultConfig;

	expect(await renderChartOption("sankey-chart", sankey)).toMatchObject({
		series: [{ type: "sankey", data: sankey.nodes, links: sankey.links }],
	});
	expect(await renderChartOption("sankey-chart", { ...sankey, rows: [] })).toMatchObject({
		series: [{ type: "sankey", data: [], links: [] }],
	});
	expect(await renderChartOption("tree-chart", tree)).toMatchObject({
		series: [{ type: "tree", data: [tree.data] }],
	});
});

it("renders the horizontal research tree with distinct project cards and wrapped outcome labels", async () => {
	const data = { name: "项目", children: [
		{ name: "子课题一", children: [{ name: "较长的成果标题用于确认窄画布上的标签换行", value: 2 }] },
		{ name: "子课题二", children: [{ name: "阶段验收成果" }] },
	] };
	const option = await renderChartOption("tree-chart", {
		data,
		chartPaddingLeft: 168,
		chartPaddingRight: 290,
		seriesColors: ["#4184d2", "#23886f"],
	}, { width: 420, height: 280 });
	const [series] = option.series as { left: number; right: number }[];
	expect(series.left + series.right).toBeLessThan(420);
	expect(option).toMatchObject({ series: [{ type: "tree", data: [{
		name: "项目", symbol: "roundRect", label: { position: "inside" }, children: [
			{
				name: "子课题一", symbol: "roundRect", lineStyle: { color: "#4184d2" }, children: [{
					name: data.children[0].children[0].name, value: 2, symbol: "circle",
					lineStyle: { color: "#4184d2" }, label: { position: "right", overflow: "breakAll" },
				}],
			},
			{ name: "子课题二", symbol: "roundRect", lineStyle: { color: "#23886f" } },
		],
	}] }] });

	const radial = await renderChartOption("tree-chart", { data, layout: "radial" });
	expect((radial.series as { data: unknown }[])[0].data).toEqual([data]);

	const styledData = { ...data, children: [{ name: "自定义分支", symbol: "diamond" }] };
	const styled = await renderChartOption("tree-chart", { data: styledData });
	expect((styled.series as { data: unknown }[])[0].data).toEqual([styledData]);
});

it("sanitizes Sankey self-loops, duplicates, and cycles and styles tree/star-graph/rings/heatmap cleanly", async () => {
	const sankey = await renderChartOption("sankey-chart", {
		rows: [
			["阶段A", "阶段B", 10],
			["阶段A", "阶段B", 5],
			["阶段B", "阶段B", 3],
			["阶段B", "阶段C", 8],
			["阶段C", "阶段A", 4],
			["阶段A", "阶段D", 0],
		],
	});
	expect(sankey).toMatchObject({
		series: [{
			type: "sankey",
			links: [
				{ source: "阶段A", target: "阶段B", value: 15 },
				{ source: "阶段B", target: "阶段C", value: 8 },
			],
		}],
	});

	const graph = await renderChartOption("graph-chart", {
		layout: "star",
		seriesColors: ["#0EA5E9", "#818CF8", "#10B981"],
		rows: [
			["运维中枢\n四大方向", "ERP三期\n13项验收", 13],
			["运维中枢\n四大方向", "PLM二期\n11项验收", 11],
		],
	});
	const graphSeries = (graph.series as Array<Record<string, unknown>>)[0];
	const graphNodes = graphSeries.data as Array<{ itemStyle?: { color?: string } }>;
	expect(graph.tooltip).toMatchObject({ renderMode: "richText" });
	expect(graphNodes[0].itemStyle?.color).toMatch(/^rgb\(/);
	expect(graphSeries.left).toBe("14%");

	const tree = await renderChartOption("tree-chart", {
		data: { name: "重大项目", children: [{ name: "子课题", children: [{ name: "成果" }] }] },
	});
	expect(tree).toMatchObject({
		series: [{
			type: "tree",
			initialTreeDepth: -1,
			label: { backgroundColor: expect.any(String) },
		}],
	});

	const heatmap = await renderChartOption("heatmap-chart", {
		showVisualMap: false,
		rows: [["Q1", "ERP三期", 2]],
	});
	expect(heatmap).toMatchObject({ visualMap: { show: false } });

	const rings = await renderChartOption(
		"polar-bar-chart",
		{
			polarMode: "rings",
			polarRadius: 108,
			barWidth: 11,
			centerText: "全域护航",
			centerSubtext: "闭环归档",
			categories: ["账号核查", "补丁加固", "边界拦截", "操作审计", "SIEM闭环"],
			series: [{ name: "达标分", data: [99, 97, 98, 99, 100] }],
		},
		{ width: 242, height: 312 },
	);
	const ringSeries = (rings.series as Array<{ barWidth?: number }>)[0];
	expect(rings.tooltip).toMatchObject({ renderMode: "richText" });
	expect(ringSeries.barWidth).toBeLessThanOrEqual(8);

	const sunburst = await renderChartOption("sunburst-chart", {
		centerText: "1 重大",
		centerSubtext: "12任务",
		data: [{ name: "方案与需求", children: [{ name: "架构指标论证", value: 3 }] }],
	});
	expect(sunburst).toMatchObject({
		tooltip: { renderMode: "richText" },
		title: { top: "43%" },
		series: [{ type: "sunburst", label: { rotate: "tangential", overflow: "truncate" } }],
	});
});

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

it("S10DC-443: horizontal bar-chart with 14 long project names shows all categories without horizontal-width skipping and supports breakAll wrap", async () => {
	const projects = Array.from({ length: 14 }, (_, i) => `新一代高精度惯导系统研发专项工程${String(i + 1).padStart(2, "0")}`);
	const defaultOption = await renderChartOption(
		"bar-chart",
		{
			horizontal: true,
			axisFontSize: 17,
			chartPaddingTop: 40,
			chartPaddingBottom: 28,
			chartPaddingLeft: 12,
			chartPaddingRight: 20,
			xAxisData: projects,
			series: [
				{ name: "序时进度", data: projects.map((_, i) => 50 + i) },
				{ name: "预算执行率", data: projects.map((_, i) => 40 + i * 3) },
			],
		},
		{ width: 568, height: 732 },
	);
	const yDefault = defaultOption.yAxis as AxisOption;
	expect(yDefault.axisLabel?.interval).toBe(0);
	expect(yDefault.axisLabel?.formatter).toBeUndefined();

	const wrappedOption = await renderChartOption(
		"bar-chart",
		{
			horizontal: true,
			xAxisData: projects,
			series: [{ name: "预算执行率", data: projects.map((_, i) => 40 + i * 3) }],
			yAxis: {
				labelFontSize: 14,
				labelIntervalMode: "all",
				labelOverflow: "break",
				labelWidth: 150,
			},
		},
		{ width: 568, height: 732 },
	);
	const yWrapped = wrappedOption.yAxis as AxisOption;
	expect(yWrapped.axisLabel).toMatchObject({
		fontSize: 14,
		interval: 0,
		hideOverlap: false,
		overflow: "breakAll",
		width: 150,
		lineHeight: 18,
	});
	expect(yWrapped.axisLabel?.formatter).toBeUndefined();
});

it("S10DC-443: horizontal bar-chart enableDataZoom binds yAxisIndex with vertical slider and visibleCount", async () => {
	const projects = Array.from({ length: 14 }, (_, i) => `重大科研项目名称示例${i + 1}`);
	const option = await renderChartOption(
		"bar-chart",
		{
			horizontal: true,
			enableDataZoom: true,
			dataZoomVisibleCount: 8,
			chartPaddingRight: 16,
			xAxisData: projects,
			series: [{ name: "执行率", data: projects.map((_, i) => 50 + i) }],
		},
		{ width: 568, height: 732 },
	);
	expect(option.dataZoom).toEqual([
		{ type: "inside", yAxisIndex: 0, startValue: 6, endValue: 13 },
		{
			type: "slider",
			yAxisIndex: 0,
			orient: "vertical",
			width: 14,
			right: 4,
			showDetail: false,
			showDataShadow: false,
			startValue: 6,
			endValue: 13,
		},
	]);
	expect(option.grid?.right).toBeGreaterThanOrEqual(28);

	// Dense dataset (30 items on 450px height) with visibleCount=8 computes auto interval from 8 visible rows, not 30.
	const denseProjects = Array.from({ length: 30 }, (_, i) => `超长项目名称示例编号${i + 1}`);
	const denseOption = await renderChartOption(
		"bar-chart",
		{
			horizontal: true,
			enableDataZoom: true,
			dataZoomVisibleCount: 8,
			xAxisData: denseProjects,
			series: [{ name: "执行率", data: denseProjects.map((_, i) => 20 + i) }],
		},
		{ width: 568, height: 450 },
	);
	expect((denseOption.yAxis as AxisOption).axisLabel?.interval).toBe(0);
	expect(denseOption.dataZoom).toEqual([
		{ type: "inside", yAxisIndex: 0, startValue: 22, endValue: 29 },
		{
			type: "slider",
			yAxisIndex: 0,
			orient: "vertical",
			width: 14,
			right: 4,
			showDetail: false,
			showDataShadow: false,
			startValue: 22,
			endValue: 29,
		},
	]);
});

it("S10DC-443: compact horizontal bar does not auto-rotate value X axis or apply legacy xAxisLabelMaxLength to Y axis", async () => {
	const projects = Array.from({ length: 14 }, (_, i) => `国家重大专项预算执行治理子工程名称${i + 1}`);
	const option = await renderChartOption(
		"bar-chart",
		{
			horizontal: true,
			xAxisLabelMaxLength: 10,
			xAxisData: projects,
			series: [{ name: "执行率", data: projects.map((_, i) => 40 + i * 3) }],
		},
		{ width: 500, height: 732 },
	);
	expect(option.xAxis.axisLabel?.rotate).toBe(0);
	const yAxis = option.yAxis as AxisOption;
	expect(yAxis.axisLabel?.interval).toBe(0);
	expect(yAxis.axisLabel?.formatter).toBeUndefined();

	const scatterZoom = await renderChartOption(
		"scatter-chart",
		{
			enableDataZoom: true,
			data: [[10, 2, 3], [20, 3, 4]],
		},
		{ width: 560, height: 320 },
	);
	expect(scatterZoom.dataZoom).toEqual([
		{ type: "inside", xAxisIndex: 0, start: 0, end: 100 },
		{ type: "slider", xAxisIndex: 0, height: 18, bottom: 4, start: 0, end: 100 },
	]);
	expect(scatterZoom.grid?.bottom).toBeGreaterThanOrEqual(36);
});

it("S10DC-443: vertical bar-chart and line-chart honor labelIntervalMode, labelOverflow, hideOverlap, and vertical dataZoom", async () => {
	const cats = Array.from({ length: 14 }, (_, i) => `长分类指标名称${i + 1}`);
	const option = await renderChartOption(
		"bar-chart",
		{
			horizontal: false,
			enableDataZoom: true,
			dataZoomVisibleCount: 6,
			xAxisData: cats,
			series: [{ name: "数值", data: cats.map((_, i) => i * 10) }],
			xAxis: {
				labelIntervalMode: "all",
				labelOverflow: "break",
				labelWidth: 70,
			},
		},
		{ width: 568, height: 320 },
	);
	expect(option.xAxis.axisLabel).toMatchObject({
		interval: 0,
		hideOverlap: false,
		overflow: "breakAll",
		width: 70,
	});
	expect(option.dataZoom).toEqual([
		{ type: "inside", xAxisIndex: 0, startValue: 0, endValue: 5 },
		{ type: "slider", xAxisIndex: 0, height: 18, bottom: 4, startValue: 0, endValue: 5 },
	]);
});
