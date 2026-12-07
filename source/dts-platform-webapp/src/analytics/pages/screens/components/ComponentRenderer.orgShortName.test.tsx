// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { formatViewerScopeBadgeText } from "../ScreenRuntimeContext";
import { buildOrgShortNameMap } from "../renderers/shared/orgShortName";
import type { ComponentType, ScreenComponent } from "../types";
import { ComponentRenderer } from "./ComponentRenderer";

const captured = vi.hoisted(() => ({
	option: null as Record<string, unknown> | null,
	setVariable: vi.fn(),
	executeComponentActions: vi.fn(),
	orgShortNameMap: new Map<string, string>(),
}));

vi.mock("../ScreenRuntimeContext", async () => {
	const actual = await vi.importActual<typeof import("../ScreenRuntimeContext")>("../ScreenRuntimeContext");
	return {
		...actual,
		useScreenRuntime: () => ({
			values: {},
			setVariable: captured.setVariable,
			trackEvent: vi.fn(),
			orgShortNameMap: captured.orgShortNameMap,
		}),
	};
});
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
		mergedQueryParameters: [],
		visibleByVariableRule: true,
		bindingParameters: [],
	}),
}));
vi.mock("../renderers/InteractionLayer", () => ({
	useComponentInteractions: () => ({
		componentActions: [{ type: "set-variable", mappings: [{ variableKey: "dept", sourcePath: "row.责任部门" }] }],
		interactionMappings: [],
		executeComponentActions: captured.executeComponentActions,
		filterVariableTimersRef: { current: new Map() },
	}),
	useResolvableJumpStatus: () => ({ hasResolvableJump: false, isResolving: false }),
	hasNonJumpInteractivity: () => true,
}));
vi.mock("../hooks/useEChartsLoader", () => ({
	ECHART_COMPONENT_TYPES: new Set(["bar-chart", "pie-chart"]),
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

const DEPT_FULL_1 = "中国航天某研究院质量安全与综合管理部";
const DEPT_FULL_2 = "中国航天某研究院科研生产计划与综合协调部";

afterEach(() => {
	document.body.innerHTML = "";
	captured.option = null;
	captured.setVariable.mockReset();
	captured.executeComponentActions.mockReset();
	captured.orgShortNameMap = new Map();
});

function mountComponent(type: ComponentType, config: Record<string, unknown>, dims?: { width?: number; height?: number }) {
	const host = document.createElement("div");
	document.body.appendChild(host);
	const root = createRoot(host);
	const component: ScreenComponent = {
		id: `comp-${type}`,
		type,
		name: type,
		x: 0,
		y: 0,
		width: dims?.width ?? 480,
		height: dims?.height ?? 300,
		zIndex: 1,
		visible: true,
		locked: false,
		config,
	};
	return { host, root, component };
}

describe("ComponentRenderer department short name display", () => {
	it("formats bar-chart axis labels and tooltips with short names while keeping raw full names in data", async () => {
		captured.orgShortNameMap = new Map([
			[DEPT_FULL_1, "质管部"],
			[DEPT_FULL_2, "科研部"],
		]);
		const { root, component } = mountComponent("bar-chart", {
			xAxisData: [DEPT_FULL_1, DEPT_FULL_2],
			series: [{ name: DEPT_FULL_1, data: [12, 8] }],
		});
		await act(async () => {
			root.render(<ComponentRenderer component={component} mode="preview" theme="glacier" />);
		});

		const option = captured.option as {
			xAxis: { data: string[]; axisLabel: { rotate?: number; formatter?: (v: unknown) => string } };
			tooltip: { formatter?: (raw: unknown) => string };
			legend: { formatter?: (name: string) => string };
		};

		// Raw full names stay intact in xAxis.data for click interaction / linkage
		expect(option.xAxis.data).toEqual([DEPT_FULL_1, DEPT_FULL_2]);
		// Short names are short (3 chars), so compact canvas does not force auto-rotation
		expect(option.xAxis.axisLabel.rotate).toBe(0);
		expect(option.xAxis.axisLabel.formatter?.(DEPT_FULL_1)).toBe("质管部");
		expect(option.xAxis.axisLabel.formatter?.(DEPT_FULL_2)).toBe("科研部");
		expect(option.legend.formatter?.(DEPT_FULL_1)).toBe("质管部");
		// Tooltip shows short name
		const tooltipHtml = option.tooltip.formatter?.([
			{ axisValue: DEPT_FULL_1, seriesName: DEPT_FULL_1, value: 12, marker: "" },
		]);
		expect(tooltipHtml).toContain("质管部");
		expect(tooltipHtml).not.toContain(DEPT_FULL_1);

		await act(async () => root.unmount());
	});

	it("formats pie-chart labels and tooltips with short names while preserving raw data.name", async () => {
		captured.orgShortNameMap = new Map([[DEPT_FULL_1, "质管部"]]);
		const { root, component } = mountComponent("pie-chart", {
			data: [{ name: DEPT_FULL_1, value: 42 }],
		});
		await act(async () => {
			root.render(<ComponentRenderer component={component} mode="preview" theme="glacier" />);
		});

		const option = captured.option as {
			tooltip: { formatter?: (p: { name?: unknown; value?: unknown; percent?: unknown }) => string };
			series: Array<{
				data: Array<{ name: string; value: number }>;
				label: { formatter?: (p: { name?: unknown; percent?: unknown }) => string };
			}>;
		};
		expect(option.series[0].data[0].name).toBe(DEPT_FULL_1);
		expect(option.series[0].label.formatter?.({ name: DEPT_FULL_1, percent: 60 })).toBe("质管部: 60%");
		expect(option.tooltip.formatter?.({ name: DEPT_FULL_1, value: 42, percent: 60 })).toBe("质管部: 42 (60%)");

		await act(async () => root.unmount());
	});

	it("shows short name in table cells with full name on hover title and passes raw full name on row click", async () => {
		captured.orgShortNameMap = new Map([[DEPT_FULL_1, "质管部"]]);
		const { host, root, component } = mountComponent("table", {
			header: ["责任部门", "数量"],
			data: [[DEPT_FULL_1, "15"]],
		});
		await act(async () => {
			root.render(<ComponentRenderer component={component} mode="preview" theme="glacier" />);
		});

		const cell = host.querySelector("tbody tr td") as HTMLTableCellElement | null;
		expect(cell?.textContent).toBe("质管部");
		expect(cell?.getAttribute("title")).toBe(DEPT_FULL_1);

		const row = host.querySelector("tbody tr") as HTMLTableRowElement | null;
		expect(row?.getAttribute("title")).toContain(DEPT_FULL_1);
		await act(async () => {
			row?.click();
		});
		expect(captured.executeComponentActions).toHaveBeenCalledWith(
			expect.objectContaining({
				name: DEPT_FULL_1,
				责任部门: DEPT_FULL_1,
				row: [DEPT_FULL_1, "15"],
			}),
		);

		await act(async () => root.unmount());
	});

	it("shows short name in filter-select option labels while keeping full name in value and hover title", async () => {
		captured.orgShortNameMap = new Map([[DEPT_FULL_1, "质管部"]]);
		const { host, root, component } = mountComponent("filter-select", {
			label: "责任部门",
			variableKey: "deptName",
			options: [{ label: DEPT_FULL_1, value: DEPT_FULL_1 }],
		});
		await act(async () => {
			root.render(<ComponentRenderer component={component} mode="preview" theme="glacier" />);
		});

		const options = Array.from(host.querySelectorAll("select option"));
		const deptOpt = options.find((opt) => opt.getAttribute("value") === DEPT_FULL_1);
		expect(deptOpt?.textContent).toBe("质管部");
		expect(deptOpt?.getAttribute("title")).toBe(DEPT_FULL_1);
		expect(deptOpt?.getAttribute("value")).toBe(DEPT_FULL_1);

		await act(async () => root.unmount());
	});

	it("formats viewerScope badge text using short names when map is supplied", () => {
		const map = buildOrgShortNameMap([
			{ id: 1, name: DEPT_FULL_1, shortName: "质管部" },
			{ id: 2, name: DEPT_FULL_2, shortName: "科研部" },
		]);
		const text = formatViewerScopeBadgeText(
			{
				scope: "DEPTS",
				deptCodes: ["D1", "D2"],
				deptLabels: { D1: DEPT_FULL_1, D2: DEPT_FULL_2 },
			},
			map,
		);
		expect(text).toBe("数据范围：质管部、科研部");
	});
});
