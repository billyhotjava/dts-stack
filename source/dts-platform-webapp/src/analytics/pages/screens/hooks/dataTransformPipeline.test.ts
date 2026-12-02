import { describe, expect, it } from "vitest";
import type { CardData } from "../types";
import { applyDataTransform, applyDataTransformRows } from "./dataTransformPipeline";

const SAMPLE_DATA: CardData = {
	cols: [
		{ name: "dept", display_name: "部门", base_type: "type/Text" },
		{ name: "budget", display_name: "预算", base_type: "type/Float" },
		{ name: "spent", display_name: "已支出", base_type: "type/Float" },
	],
	rows: [
		["一室", 100, 80],
		["二室", 200, 150],
		["三室", 50, 0],
		["研发中心", 300, 240],
	],
};

describe("dataTransformPipeline (Sprint113 S9/T03)", () => {
	it("returns input unchanged when disabled or empty", () => {
		expect(applyDataTransform(SAMPLE_DATA, { enabled: false, steps: [{ kind: "limit", count: 1 }] })).toBe(SAMPLE_DATA);
		expect(applyDataTransform(SAMPLE_DATA, { enabled: true, steps: [] })).toBe(SAMPLE_DATA);
	});

	it("chains compute, filter, sort, limit, and fieldMap safely without mutating source", () => {
		const result = applyDataTransform(SAMPLE_DATA, {
			enabled: true,
			steps: [
				{ kind: "compute", leftField: "budget", operator: "sub", rightMode: "field", rightField: "spent", outputField: "remaining" },
				{ kind: "compute", leftField: "spent", operator: "div", rightMode: "field", rightField: "budget", outputField: "ratio" },
				{ kind: "compute", leftField: "ratio", operator: "mul", rightMode: "constant", rightConstant: 100, outputField: "ratio_pct" },
				{ kind: "filter", field: "budget", operator: "gte", value: "100" },
				{ kind: "sort", field: "remaining", order: "desc" },
				{ kind: "limit", count: 2 },
				{
					kind: "fieldMap",
					pickOnly: true,
					mappings: [
						{ source: "dept", target: "部门名称" },
						{ source: "remaining", target: "结余" },
						{ source: "ratio_pct", target: "执行率" },
					],
				},
			],
		});

		expect(result.cols.map((c) => c.name)).toEqual(["部门名称", "结余", "执行率"]);
		expect(result.rows).toEqual([
			["研发中心", 60, 80],
			["二室", 50, 75],
		]);
		// Original data untouched
		expect(SAMPLE_DATA.rows.length).toBe(4);
		expect(SAMPLE_DATA.cols.length).toBe(3);
	});

	it("handles division by zero safely without NaN or Infinity", () => {
		const result = applyDataTransform(SAMPLE_DATA, {
			enabled: true,
			steps: [
				{ kind: "compute", leftField: "budget", operator: "div", rightMode: "field", rightField: "spent", outputField: "factor" },
				{ kind: "filter", field: "dept", operator: "equals", value: "三室" },
			],
		});
		expect(result.rows).toEqual([["三室", 50, 0, null]]);
	});

	it("supports contains and notEquals filters on object rows", () => {
		const rows = applyDataTransformRows(
			[
				{ name: "华东区", score: 90 },
				{ name: "华南区", score: 70 },
				{ name: "西北区", score: 85 },
			],
			{
				enabled: true,
				steps: [
					{ kind: "filter", field: "name", operator: "contains", value: "华" },
					{ kind: "filter", field: "name", operator: "notEquals", value: "华南区" },
				],
			},
		);
		expect(rows).toEqual([{ name: "华东区", score: 90 }]);
	});

	it("supports map-values enum mapping with and without defaultValue without mutating source", () => {
		const enumData: CardData = {
			cols: [
				{ name: "status", display_name: "状态", base_type: "type/Text" },
				{ name: "count", display_name: "数量", base_type: "type/Integer" },
			],
			rows: [
				["PS-COMPLETED", 12],
				["PS-DELAYED", 3],
				["PS-UNKNOWN", 1],
			],
		};

		const withDefault = applyDataTransform(enumData, {
			enabled: true,
			steps: [
				{
					kind: "map-values",
					field: "status",
					mappings: {
						"PS-COMPLETED": "已完成",
						"PS-DELAYED": "已延期",
					},
					defaultValue: "其他状态",
				},
			],
		});
		expect(withDefault.rows).toEqual([
			["已完成", 12],
			["已延期", 3],
			["其他状态", 1],
		]);
		expect(enumData.rows[0][0]).toBe("PS-COMPLETED");

		const keepOriginal = applyDataTransform(enumData, {
			enabled: true,
			steps: [
				{
					kind: "map-values",
					field: "status",
					mappings: {
						"PS-COMPLETED": "已完成",
					},
				},
			],
		});
		expect(keepOriginal.rows).toEqual([
			["已完成", 12],
			["PS-DELAYED", 3],
			["PS-UNKNOWN", 1],
		]);
	});
});
