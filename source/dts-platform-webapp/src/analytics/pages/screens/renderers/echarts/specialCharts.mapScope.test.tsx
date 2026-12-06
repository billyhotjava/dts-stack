// @vitest-environment jsdom
import { act, type ReactElement } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("../../../project-cockpit/components/ProjectGanttBoard", () => ({
	ProjectGanttBoard: () => null,
}));
vi.mock("../../../project-cockpit/components/ProjectDetailGanttModal", () => ({
	BoardHierarchicalGanttWithModal: () => null,
}));
vi.mock("../../../project-cockpit/components/GanttDatabaseDay", () => ({
	GanttDatabaseDay: () => null,
}));
vi.mock("../../../project-cockpit/components/projectGanttBoard.helpers", () => ({
	resolveGanttStyleOptions: () => ({}),
	resolveGanttViewOptions: () => ({}),
}));

import { renderSpecialChart } from "./specialCharts";

Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });

afterEach(() => {
	document.body.innerHTML = "";
});

function createBaseProps(config: Record<string, unknown>, overrides: Record<string, unknown> = {}) {
	const capturedOptions: Array<Record<string, unknown>> = [];
	const EChart = ({ option }: { option: Record<string, unknown> }) => {
		capturedOptions.push(option);
		return <div data-testid="mock-echart" />;
	};
	const runtime = {
		variables: {},
		setVariable: vi.fn(),
		subscribe: () => () => undefined,
		getVariable: () => undefined,
	};
	const props = {
		c: config,
		t: {
			textPrimary: "#e2e8f0",
			textSecondary: "#94a3b8",
			echarts: { axisLabelColor: "#94a3b8" },
		},
		height: 400,
		mode: "designer",
		componentId: "map-1",
		runtime,
		EChart,
		renderEChartWithHandles: (opt: Record<string, unknown>) => <EChart option={opt} />,
		themeOptions: {},
		chartMotionOption: {},
		chartTitleLayout: () => ({}),
		legendConfig: {},
		axisGrid: {},
		seriesColors: ["#3b82f6"],
		axisFontSize: 12,
		seriesLabelFontSize: 11,
		xAxisLabelRotate: 0,
		axisSeriesLabelShow: false,
		echartsClickHandler: undefined,
		componentActions: [],
		executeComponentActions: vi.fn(),
		plotCenterX: "50%",
		plotCenterY: "50%",
		radarRadius: "65%",
		radarAxisNameFontSize: 12,
		radarAxisNameColor: "#cbd5e1",
		radarAxisNameGap: 8,
		radarSeriesLabelShow: false,
		radarSeriesLabelPosition: "auto",
		mapDrillRegion: null,
		setMapDrillRegion: vi.fn(),
		mapReadyVersion: 1,
		hasMapFn: () => true,
		cardData: null,
		fontFamily: "sans-serif",
		...overrides,
	};
	return { props, capturedOptions };
}

describe("specialCharts map-chart provincial defaultRegions", () => {
	it("does not inject national sample regions when mapScope is a province without configured regions", async () => {
		const { props, capturedOptions } = createBaseProps({ mapScope: "440000", title: "广东省分布" });
		const host = document.createElement("div");
		document.body.append(host);
		const root = createRoot(host);

		await act(async () => {
			root.render(renderSpecialChart("map-chart", props as never) as ReactElement);
		});

		try {
			expect(capturedOptions).toHaveLength(1);
			const option = capturedOptions[0];
			const series = option.series as Array<{ data: unknown[] }>;
			expect(series[0].data).toEqual([]);
			const visualMap = option.visualMap as { min: number; max: number };
			expect(visualMap.min).toBe(0);
			expect(visualMap.max).toBe(1);
		} finally {
			await act(async () => root.unmount());
		}
	});

	it("renders explicit empty-state hint in fallback grid when provincial mapScope has no regions and GeoJSON is unavailable", async () => {
		const { props } = createBaseProps({ mapScope: "110000", title: "北京市分布" }, { hasMapFn: () => false });
		const host = document.createElement("div");
		document.body.append(host);
		const root = createRoot(host);

		await act(async () => {
			root.render(renderSpecialChart("map-chart", props as never) as ReactElement);
		});

		try {
			expect(host.textContent).toContain("暂无区域数据，请绑定数据源或配置区域数据");
			expect(host.textContent).not.toContain("上海市");
		} finally {
			await act(async () => root.unmount());
		}
	});

	it("keeps national and world defaultRegions intact for china and world presets", async () => {
		const chinaCase = createBaseProps({ mapScope: "china" });
		const worldCase = createBaseProps({ mapScope: "world" });
		const host = document.createElement("div");
		document.body.append(host);
		const root = createRoot(host);

		try {
			await act(async () => {
				root.render(renderSpecialChart("map-chart", chinaCase.props as never) as ReactElement);
			});
			const chinaSeries = (chinaCase.capturedOptions[0].series as Array<{ data: Array<{ name: string }> }>)[0];
			expect(chinaSeries.data.map((item) => item.name)).toContain("北京市");
			expect(chinaSeries.data.map((item) => item.name)).toContain("广东省");

			await act(async () => {
				root.render(renderSpecialChart("map-chart", worldCase.props as never) as ReactElement);
			});
			const worldSeries = (worldCase.capturedOptions[0].series as Array<{ data: Array<{ name: string }> }>)[0];
			expect(worldSeries.data.map((item) => item.name)).toContain("China");
			expect(worldSeries.data.map((item) => item.name)).toContain("United States of America");
		} finally {
			await act(async () => root.unmount());
		}
	});
});
