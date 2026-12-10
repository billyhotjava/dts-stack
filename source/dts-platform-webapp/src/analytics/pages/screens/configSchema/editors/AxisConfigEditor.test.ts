import assert from "node:assert/strict";
import test from "node:test";
import { patchAxisConfig, readAxisConfig, resolveAxisHideOverlapChecked } from "./AxisConfigEditor";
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

test("S10DC-443: patchAxisConfig preserves new label policy fields across plain and array axes", () => {
	const plain = patchAxisConfig(
		{ labelFontSize: 14 },
		{ labelIntervalMode: "all", labelOverflow: "break", labelWidth: 160, hideOverlap: false },
	);
	assert.deepEqual(plain, {
		labelFontSize: 14,
		labelIntervalMode: "all",
		labelOverflow: "break",
		labelWidth: 160,
		hideOverlap: false,
	});

	const dualY = patchAxisConfig(
		[{ name: "销售额", max: 500 }, { name: "增长率(%)", max: 100 }],
		{ labelIntervalMode: "custom", labelInterval: 1, labelOverflow: "truncate", labelWidth: 120 },
	);
	assert.equal(Array.isArray(dualY), true);
	assert.deepEqual(dualY, [
		{ name: "销售额", max: 500, labelIntervalMode: "custom", labelInterval: 1, labelOverflow: "truncate", labelWidth: 120 },
		{ name: "增长率(%)", max: 100, labelIntervalMode: "custom", labelInterval: 1, labelOverflow: "truncate", labelWidth: 120 },
	]);
});

test("S10DC-443: bar-chart and line-chart expose dataZoomVisibleCount when enableDataZoom is enabled", () => {
	for (const type of ["bar-chart", "line-chart"] as const) {
		const schema = COMPONENT_CONFIG_SCHEMAS[type];
		assert.ok(schema);
		const field = schema.fields.find((f) => f.key === "dataZoomVisibleCount");
		assert.ok(field, `Expected dataZoomVisibleCount on ${type}`);
		assert.equal(field.showIf?.({ enableDataZoom: false }), false);
		assert.equal(field.showIf?.({ enableDataZoom: true }), true);
	}
});

test("S10DC-443: resolveAxisHideOverlapChecked stays aligned with renderer defaults", () => {
	assert.equal(resolveAxisHideOverlapChecked({}, "auto", "auto"), true);
	assert.equal(resolveAxisHideOverlapChecked({}, "all", "auto"), false);
	assert.equal(resolveAxisHideOverlapChecked({}, "auto", "break"), false);
	assert.equal(resolveAxisHideOverlapChecked({ hideOverlap: true }, "all", "break"), true);
	assert.equal(resolveAxisHideOverlapChecked({ hideOverlap: false }, "auto", "auto"), false);
});
