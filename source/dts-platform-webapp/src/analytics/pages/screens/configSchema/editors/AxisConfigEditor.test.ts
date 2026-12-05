import assert from "node:assert/strict";
import test from "node:test";
import { patchAxisConfig, readAxisConfig } from "./AxisConfigEditor";
import { COMPONENT_CONFIG_SCHEMAS } from "../schemas";

test("S10DC-442: patchAxisConfig updates plain object axis config without mutating input", () => {
	const original = { show: true, labelFontSize: 14, labelColor: "#111" };
	const updated = patchAxisConfig(original, { labelRotate: -30 });

	assert.equal(Array.isArray(updated), false);
	assert.deepEqual(updated, {
		show: true,
		labelFontSize: 14,
		labelColor: "#111",
		labelRotate: -30,
	});
	assert.equal("labelRotate" in original, false);
});

test("S10DC-442: patchAxisConfig preserves array yAxis entries (combo-chart dual Y axes)", () => {
	const original = [
		{ name: "销售额", max: 500 },
		{ name: "增长率(%)", max: 100 },
	];
	const afterFont = patchAxisConfig(original, { labelFontSize: 18 });
	assert.equal(Array.isArray(afterFont), true);
	assert.deepEqual(afterFont, [
		{ name: "销售额", max: 500, labelFontSize: 18 },
		{ name: "增长率(%)", max: 100, labelFontSize: 18 },
	]);

	const afterRotate = patchAxisConfig(afterFont, { labelRotate: 25 });
	assert.equal(Array.isArray(afterRotate), true);
	assert.deepEqual(afterRotate, [
		{ name: "销售额", max: 500, labelFontSize: 18, labelRotate: 25 },
		{ name: "增长率(%)", max: 100, labelFontSize: 18, labelRotate: 25 },
	]);

	assert.deepEqual(readAxisConfig(afterRotate), {
		name: "销售额",
		max: 500,
		labelFontSize: 18,
		labelRotate: 25,
	});
});

test("S10DC-442: all 2D Cartesian chart schemas expose separate xAxis and yAxis editors", () => {
	const cartesianTypes = [
		"line-chart",
		"bar-chart",
		"scatter-chart",
		"combo-chart",
		"waterfall-chart",
		"heatmap-chart",
		"candlestick-chart",
		"boxplot-chart",
		"pictorialBar-chart",
		"effectScatter-chart",
		"lines-chart",
		"bar-racing-chart",
	] as const;

	for (const type of cartesianTypes) {
		const schema = COMPONENT_CONFIG_SCHEMAS[type];
		assert.ok(schema, `Expected schema for ${type}`);
		const xField = schema.fields.find((f) => f.key === "xAxis" && f.type === "axis-config");
		const yField = schema.fields.find((f) => f.key === "yAxis" && f.type === "axis-config");
		assert.ok(xField, `Expected xAxis axis-config field on ${type}`);
		assert.ok(yField, `Expected yAxis axis-config field on ${type}`);
	}
});
