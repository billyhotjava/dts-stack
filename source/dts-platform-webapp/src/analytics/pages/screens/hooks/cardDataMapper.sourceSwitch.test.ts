import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { mapCardDataToConfig } from "./cardDataMapper";

// S10DC-179: after switching a bar chart from static data to SQL the chart kept the static bars/labels.
describe("axis chart mapping after a data source switch", () => {
	const staticConfig = {
		xAxisData: ["一月", "二月", "三月", "四月", "五月", "六月"],
		series: [{ name: "系列1", data: [120, 200, 150, 80, 70, 110] }],
	};

	it("maps a single-column result (select 1) to one series instead of an empty series list", () => {
		const mapped = mapCardDataToConfig(
			"bar-chart",
			{ cols: [{ name: "?column?", display_name: "?column?", base_type: "type/Integer" }], rows: [[1]] },
			staticConfig,
		);

		expect(mapped.xAxisData).toEqual(["1"]);
		expect(mapped.series).toEqual([{ name: "?column?", data: [1] }]);
	});

	it("ignores explicit series fields that the new result does not contain", () => {
		const mapped = mapCardDataToConfig(
			"bar-chart",
			{
				cols: [
					{ name: "node_name", display_name: "node_name", base_type: "type/Text" },
					{ name: "cnt", display_name: "cnt", base_type: "type/Integer" },
				],
				rows: [
					["A", 3],
					["B", 5],
				],
			},
			{ ...staticConfig, series: [{ name: "销量", field: "销量" }] },
		);

		expect(mapped.xAxisData).toEqual(["A", "B"]);
		expect(mapped.series).toEqual([{ name: "cnt", data: [3, 5] }]);
	});
});

describe("EChartsRuntime", () => {
	it("forwards notMerge so a new option replaces the previous series", () => {
		const source = readFileSync(new URL("../../../components/charts/EChartsRuntime.tsx", import.meta.url), "utf8");
		expect(source).toMatch(/notMerge=\{props\.notMerge\}/);
	});
});
