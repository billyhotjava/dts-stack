// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, expect, it, vi } from "vitest";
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
	ECHART_COMPONENT_TYPES: new Set(["bar-chart"]),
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

async function renderChart(config: Record<string, unknown>) {
	const host = document.createElement("div");
	document.body.append(host);
	const root = createRoot(host);
	const component: ScreenComponent = {
		id: "labels",
		type: "bar-chart",
		name: "数值标签",
		x: 0,
		y: 0,
		width: 320,
		height: 220,
		zIndex: 1,
		visible: true,
		locked: false,
		config: {
			xAxisData: Array.from({ length: 24 }, (_, index) => `项目${index + 1}`),
			series: Array.from({ length: 3 }, (_, index) => ({
				name: `金额${index + 1}`,
				data: Array.from({ length: 24 }, (_, point) => point + index + 1),
			})),
			...config,
		},
	};
	await act(async () => root.render(<ComponentRenderer component={component} />));
	const option = captured.option;
	await act(async () => root.unmount());
	if (!option) throw new Error("Expected a rendered ECharts option");
	return option.series as Array<{
		label: { show: boolean; formatter: (point: unknown) => string };
		labelLayout: { hideOverlap: boolean };
	}>;
}

it("shows every value of every dense bar series when all labels are selected", async () => {
	const series = await renderChart({ axisSeriesLabelStrategy: "all" });
	expect(series).toHaveLength(3);
	for (const item of series) {
		expect(item.label.show).toBe(true);
		for (let dataIndex = 0; dataIndex < 24; dataIndex += 1) {
			expect(item.label.formatter({ dataIndex, value: dataIndex + 1 })).toBe(String(dataIndex + 1));
		}
	}
});

it("keeps automatic density hiding and the explicit off setting", async () => {
	for (const axisSeriesLabelStrategy of ["auto", "none"]) {
		const series = await renderChart({ axisSeriesLabelStrategy });
		expect(series.every((item) => !item.label.show)).toBe(true);
		expect(series.every((item) => item.labelLayout.hideOverlap)).toBe(true);
	}
});

it("retains a deliberately configured interval when all series are enabled", async () => {
	const [series] = await renderChart({ axisSeriesLabelStrategy: "all", axisSeriesLabelStep: 2 });
	expect(series.label.formatter({ dataIndex: 0, value: 10 })).toBe("10");
	expect(series.label.formatter({ dataIndex: 1, value: 20 })).toBe("");
});

it("keeps every explicitly enabled bar label out of overlap suppression", async () => {
	const series = await renderChart({ axisSeriesLabelStrategy: "all" });
	expect(series.every((item) => !item.labelLayout.hideOverlap)).toBe(true);
});
