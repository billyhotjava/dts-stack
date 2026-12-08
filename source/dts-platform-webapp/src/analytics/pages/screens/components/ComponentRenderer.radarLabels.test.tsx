// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
import { COMPONENT_CONFIG_SCHEMAS } from "../configSchema/schemas";
import type { ScreenComponent } from "../types";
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
	ECHART_COMPONENT_TYPES: new Set(["radar-chart"]),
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

interface RadarOptionSnapshot {
	radar: {
		center: [number, number];
		radius: number;
		axisNameGap: number;
		axisName: { color: string; fontSize: number };
	};
	series: Array<{
		label: {
			show: boolean;
			position: string;
			color: string;
			fontSize: number;
			formatter?: string;
		};
		labelLayout: { hideOverlap: boolean };
	}>;
}

async function renderRadar(
	config: Record<string, unknown>,
	dimensions: { width?: number; height?: number } = {},
): Promise<RadarOptionSnapshot> {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const component: ScreenComponent = {
		id: "radar-labels",
		type: "radar-chart",
		name: "不合格品按检验类别分布",
		x: 0,
		y: 0,
		width: dimensions.width ?? 592,
		height: dimensions.height ?? 182,
		zIndex: 1,
		visible: true,
		locked: false,
		config: {
			indicator: [
				{ name: "过程检验", max: 20 },
				{ name: "入所检验", max: 20 },
				{ name: "最终检验", max: 20 },
			],
			series: [
				{ name: "总记录数", data: [18, 15, 15] },
				{ name: "未闭环数", data: [7, 6, 5] },
			],
			legend: { show: true, position: "right" },
			autoLegendAvoid: false,
			...config,
		},
	};
	await act(async () => root.render(<ComponentRenderer component={component} />));
	const option = captured.option;
	await act(async () => root.unmount());
	if (!option) throw new Error("Expected a rendered ECharts option");
	return option as unknown as RadarOptionSnapshot;
}

it("applies radarAxisNameFontSize and radarAxisNameColor to radar.axisName and keeps vertex value labels hidden by default", async () => {
	const defaultOption = await renderRadar({});
	expect(defaultOption.radar.axisName.fontSize).toBe(12);
	expect(defaultOption.series[0].label.show).toBe(false);

	const styledOption = await renderRadar({
		radarAxisNameFontSize: 20,
		radarAxisNameColor: "#1E2833",
	});
	expect(styledOption.radar.axisName.fontSize).toBe(20);
	expect(styledOption.radar.axisName.color).toBe("#1E2833");
	expect(styledOption.series[0].label.show).toBe(false);

	const minClamped = await renderRadar({ radarAxisNameFontSize: 6 });
	expect(minClamped.radar.axisName.fontSize).toBe(10);

	const maxClamped = await renderRadar({ radarAxisNameFontSize: 60 });
	expect(maxClamped.radar.axisName.fontSize).toBe(32);
});

it("wires seriesLabelPosition and seriesLabelFontSize to radar series vertex labels", async () => {
	for (const seriesLabelPosition of ["auto", "none"]) {
		const hidden = await renderRadar({ seriesLabelPosition, seriesLabelFontSize: 18 });
		expect(hidden.series[0].label.show).toBe(false);
	}

	const outside = await renderRadar({
		seriesLabelPosition: "outside",
		seriesLabelFontSize: 18,
	});
	expect(outside.series[0].label.show).toBe(true);
	expect(outside.series[0].label.position).toBe("top");
	expect(outside.series[0].label.fontSize).toBe(18);
	expect(outside.series[0].labelLayout.hideOverlap).toBe(true);

	const insidePercent = await renderRadar({
		seriesLabelPosition: "inside",
		seriesLabelFontSize: 15,
		valueSuffix: "%",
	});
	expect(insidePercent.series[0].label.show).toBe(true);
	expect(insidePercent.series[0].label.position).toBe("inside");
	expect(insidePercent.series[0].label.fontSize).toBe(15);
	expect(insidePercent.series[0].label.formatter).toBe("{c}%");
});

it("reserves vertical clearance for enlarged indicator labels on compact radar cards", async () => {
	const option = await renderRadar({ radarAxisNameFontSize: 20, chartScalePercent: 100 }, { width: 592, height: 182 });
	const [, centerY] = option.radar.center;
	const topTextEdge = centerY - option.radar.radius - option.radar.axisNameGap - Math.ceil(20 * 1.2);
	expect(topTextEdge).toBeGreaterThanOrEqual(0);
});

it("reserves horizontal clearance for long indicator labels on narrow radar cards", async () => {
	const option = await renderRadar(
		{
			indicator: [
				{ name: "系统建设交付", max: 100 },
				{ name: "纵深安全防护", max: 100 },
				{ name: "核心系统稳行", max: 100 },
				{ name: "终端与台账服务", max: 100 },
				{ name: "专网科研攻关", max: 100 },
			],
			series: [{ name: "达成评分", data: [95, 96, 99, 94, 93] }],
			legend: { show: false },
			legendDisplay: "hide",
			radarAxisNameFontSize: 12,
		},
		{ width: 348, height: 380 },
	);
	const [centerX] = option.radar.center;
	const sideLabelWidth = 6 * 12;
	expect(centerX - option.radar.radius - option.radar.axisNameGap - sideLabelWidth).toBeGreaterThanOrEqual(0);
});

it("exposes split radar label fields in radarChartSchema without mutating shared chart schemas", () => {
	const radarSchema = COMPONENT_CONFIG_SCHEMAS["radar-chart"];
	expect(radarSchema).toBeDefined();

	const axisFontField = radarSchema.fields.find((f) => f.key === "radarAxisNameFontSize");
	const axisColorField = radarSchema.fields.find((f) => f.key === "radarAxisNameColor");
	const valuePosField = radarSchema.fields.find((f) => f.key === "seriesLabelPosition");
	const valueFontField = radarSchema.fields.find((f) => f.key === "seriesLabelFontSize");

	expect(axisFontField).toMatchObject({ label: "指标字号", type: "number", defaultValue: 12, min: 10, max: 32 });
	expect(axisColorField).toMatchObject({ label: "指标颜色", type: "color", themeTokenKey: "radar.axisNameColor" });
	expect(valuePosField?.label).toBe("数值标签位置");
	expect(valueFontField?.label).toBe("数值标签字号");

	expect(valueFontField?.showIf?.({})).toBe(false);
	expect(valueFontField?.showIf?.({ seriesLabelPosition: "auto" })).toBe(false);
	expect(valueFontField?.showIf?.({ seriesLabelPosition: "none" })).toBe(false);
	expect(valueFontField?.showIf?.({ seriesLabelPosition: "outside" })).toBe(true);
	expect(valueFontField?.showIf?.({ seriesLabelPosition: "inside" })).toBe(true);

	const barSchema = COMPONENT_CONFIG_SCHEMAS["bar-chart"];
	const barValueFontField = barSchema.fields.find((f) => f.key === "seriesLabelFontSize");
	expect(barValueFontField?.label).toBe("标签字号");
	expect(barValueFontField?.showIf?.({})).toBe(true);
});
