import { readFileSync } from "node:fs";
import * as echarts from "echarts/core";
import { SVGRenderer } from "echarts/renderers";
import { describe, expect, it, vi } from "vitest";
import "./EChartsRuntime";
import {
	buildAxisDataZoomOption,
	resolveCategoryAxisLabelOptions,
} from "../../pages/screens/renderers/shared/chartStyleConfig";

echarts.use([SVGRenderer]);

describe("S10DC-443: EChartsRuntime registers DataZoomComponent for real ECharts 6 rendering", () => {
	it("registers DataZoomComponent in EChartsRuntime.tsx", () => {
		const source = readFileSync(new URL("./EChartsRuntime.tsx", import.meta.url), "utf8");
		expect(source).toMatch(/DataZoomComponent/);
		expect(source).toMatch(/echarts\.use\(\[[\s\S]*DataZoomComponent[\s\S]*\]\)/);
	});

	it("renders horizontal bar with breakAll wrapping and vertical dataZoom without missing-component errors", () => {
		const projects = Array.from(
			{ length: 14 },
			(_, i) => `国家重大专项预算执行治理子工程名称${String(i + 1).padStart(2, "0")}`,
		);
		const errorSpy = vi.spyOn(console, "error").mockImplementation(() => {});
		const chart = echarts.init(null, null, { renderer: "svg", ssr: true, width: 568, height: 732 });
		try {
			const yAxisLabel = resolveCategoryAxisLabelOptions({
				color: "#5A6878",
				fontSize: 14,
				rotate: 0,
				policy: { intervalMode: "all", overflow: "break", width: 150 },
				orientation: "vertical",
				axisSpanPx: 640,
				canvasWidth: 568,
				categoryCount: 8,
				longestLabelLength: 20,
				isCompactCanvas: false,
				isTinyCanvas: false,
			});
			const dataZoom = buildAxisDataZoomOption({
				enabled: true,
				horizontal: true,
				categoryCount: projects.length,
				visibleCount: 8,
			});
			chart.setOption({
				animation: false,
				grid: { left: 12, right: 28, top: 40, bottom: 28, containLabel: true },
				xAxis: { type: "value", axisLabel: { fontSize: 14 } },
				yAxis: { type: "category", data: projects, axisLabel: yAxisLabel },
				series: [{ type: "bar", data: projects.map((_, i) => 40 + i * 4) }],
				dataZoom,
			});
			const svg = chart.renderToSVGString();

			expect(errorSpy).not.toHaveBeenCalled();
			// Top 8 projects (07..14) are visible and wrapped; items 01..06 are outside initial dataZoom window.
			expect(svg).toContain("名称14");
			expect(svg).toContain("名称07");
			expect(svg).not.toContain("名称01");
			expect(svg).not.toContain("名称06");
		} finally {
			chart.dispose();
			errorSpy.mockRestore();
		}
	});
});
