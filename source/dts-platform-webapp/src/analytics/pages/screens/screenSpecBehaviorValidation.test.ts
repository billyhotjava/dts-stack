import { describe, expect, it } from "vitest";
import { validateComponentBehavior } from "./screenSpecBehaviorValidation";

describe("validateComponentBehavior drill contracts", () => {
	it("rejects an incomplete executable target even when mappings exist", () => {
		const errors: string[] = [];

		validateComponentBehavior(
			{
				drillDown: {
					enabled: true,
					levels: [
						{
							label: "明细",
							dataSource: { type: "sql", sourceType: "sql", sqlConfig: { databaseId: 0, query: "" } },
							mappings: [{ sourcePath: "data.key", variableKey: "selectedKey" }],
						},
					],
				},
			},
			"components[0]",
			errors,
		);

		expect(errors).toEqual(
			expect.arrayContaining([expect.stringContaining("databaseId"), expect.stringContaining("query")]),
		);
	});

	it.each([
		["card", { type: "card", sourceType: "card", cardConfig: {} }, "cardId"],
		["metric", { type: "metric", sourceType: "metric", metricConfig: {} }, "cardId"],
		["dataset", { type: "dataset", sourceType: "dataset", datasetConfig: { queryBody: {} } }, "database"],
	])("rejects incomplete %s drill targets", (_name, dataSource, expectedField) => {
		const errors: string[] = [];
		validateComponentBehavior(
			{
				drillDown: {
					enabled: true,
					levels: [
						{
							label: "明细",
							dataSource,
							mappings: [{ sourcePath: "data.key", variableKey: "selectedKey" }],
						},
					],
				},
			},
			"components[0]",
			errors,
		);

		expect(errors).toEqual(expect.arrayContaining([expect.stringContaining(expectedField)]));
	});

	it("rejects drill actions when the component has no enabled drill chain", () => {
		const errors: string[] = [];

		validateComponentBehavior({ actions: [{ type: "drill-down" }, { type: "drill-up" }] }, "components[0]", errors);

		expect(errors).toEqual(
			expect.arrayContaining([expect.stringContaining("actions[0]"), expect.stringContaining("actions[1]")]),
		);
		expect(errors.every((error) => error.includes("启用有效下钻链路"))).toBe(true);
	});

	it("accepts 1~3600s timer intervals and valid triggerCondition, rejecting out-of-range intervals or invalid operators", () => {
		const validErrors: string[] = [];
		validateComponentBehavior(
			{
				actions: [
					{
						type: "trigger-refresh",
						trigger: "timer",
						intervalSeconds: 1,
						triggerCondition: { field: "status", operator: "in", value: "OPEN,WARN" },
					},
					{
						type: "set-variable",
						trigger: "timer",
						intervalSeconds: 3600,
						mappings: [{ sourcePath: "name", variableKey: "selected" }],
					},
				],
			},
			"components[0]",
			validErrors,
		);
		expect(validErrors).toEqual([]);

		const invalidErrors: string[] = [];
		validateComponentBehavior(
			{
				actions: [
					{ type: "trigger-refresh", trigger: "timer", intervalSeconds: 0 },
					{ type: "trigger-refresh", trigger: "timer", intervalSeconds: 3601 },
					{
						type: "set-variable",
						trigger: "click",
						triggerCondition: { field: "status", operator: "regex", value: ".*" },
					},
				],
			},
			"components[0]",
			invalidErrors,
		);
		expect(invalidErrors.some((e) => e.includes("actions[0].intervalSeconds"))).toBe(true);
		expect(invalidErrors.some((e) => e.includes("actions[1].intervalSeconds"))).toBe(true);
		expect(invalidErrors.some((e) => e.includes("actions[2].triggerCondition.operator"))).toBe(true);
	});
});
