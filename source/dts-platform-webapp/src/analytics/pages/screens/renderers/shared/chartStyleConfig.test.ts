import assert from "node:assert/strict";
import test from "node:test";
import {
	applyAxisOverridesToOption,
	resolveAxisStyleConfig,
	resolveLegendStyleConfig,
	resolveSeriesColors,
	readPositivePaddingOverride,
} from "./chartStyleConfig";

test("resolveAxisStyleConfig prefers nested axis editor values over legacy flat fields", () => {
	const result = resolveAxisStyleConfig({
		axisFontSize: 11,
		axisLabelColor: "#999",
		xAxis: {
			labelFontSize: 16,
			labelColor: " #00f ",
			show: false,
			splitLineShow: true,
			splitLineColor: " #123 ",
			min: " 0 ",
			max: 100,
			type: " value ",
		},
		yAxis: {
			labelRotate: 30,
		},
	});

	assert.equal(result.axisFontSize, 16);
	assert.equal(result.xAxisFontSize, 16);
	assert.equal(result.yAxisFontSize, 11);
	assert.equal(result.axisLabelColor, "#00f");
	assert.equal(result.xAxisLabelColor, "#00f");
	assert.equal(result.yAxisLabelColor, "#999");
	assert.equal(result.yAxisLabelRotate, 30);
	assert.deepEqual(result.axisOverrides.x, {
		show: false,
		splitLineShow: true,
		splitLineColor: "#123",
		min: "0",
		max: 100,
		type: "value",
	});
});

test("S10DC-442: resolveAxisStyleConfig resolves X and Y font size, color, and rotate independently", () => {
	const bothSet = resolveAxisStyleConfig({
		xAxis: { labelFontSize: 14, labelColor: "#ff0000", labelRotate: -30 },
		yAxis: { labelFontSize: 20, labelColor: "#00ff00", labelRotate: 45 },
	});
	assert.equal(bothSet.xAxisFontSize, 14);
	assert.equal(bothSet.yAxisFontSize, 20);
	assert.equal(bothSet.xAxisLabelColor, "#ff0000");
	assert.equal(bothSet.yAxisLabelColor, "#00ff00");
	assert.equal(bothSet.yAxisLabelRotate, 45);

	const onlyX = resolveAxisStyleConfig({
		xAxis: { labelFontSize: 14, labelColor: "#ff0000" },
	});
	assert.equal(onlyX.xAxisFontSize, 14);
	assert.equal(onlyX.yAxisFontSize, 17);
	assert.equal(onlyX.xAxisLabelColor, "#ff0000");
	assert.equal(onlyX.yAxisLabelColor, undefined);

	const onlyY = resolveAxisStyleConfig({
		yAxis: { labelFontSize: 22, labelColor: "#00ff00", labelRotate: 120 },
	});
	assert.equal(onlyY.xAxisFontSize, 17);
	assert.equal(onlyY.yAxisFontSize, 22);
	assert.equal(onlyY.xAxisLabelColor, undefined);
	assert.equal(onlyY.yAxisLabelColor, "#00ff00");
	assert.equal(onlyY.yAxisLabelRotate, 90);

	const blankValues = resolveAxisStyleConfig({
		xAxis: { labelFontSize: null, labelColor: "   " },
		yAxis: { labelFontSize: "", labelRotate: null },
	});
	assert.equal(blankValues.xAxisFontSize, 17);
	assert.equal(blankValues.yAxisFontSize, 17);
	assert.equal(blankValues.xAxisLabelColor, undefined);
	assert.equal(blankValues.yAxisLabelRotate, 0);
});

test("S10DC-442: resolveAxisStyleConfig supports array yAxis without overwriting per-axis bounds", () => {
	const result = resolveAxisStyleConfig({
		yAxis: [
			{ name: "销售额", max: 500, labelFontSize: 15, labelColor: "#0ea5e9", labelRotate: 20 },
			{ name: "增长率(%)", max: 100, labelFontSize: 15, labelColor: "#0ea5e9", labelRotate: 20 },
		],
	});

	assert.equal(result.xAxisFontSize, 17);
	assert.equal(result.yAxisFontSize, 15);
	assert.equal(result.yAxisLabelColor, "#0ea5e9");
	assert.equal(result.yAxisLabelRotate, 20);
	assert.equal(result.axisOverrides.y.max, undefined);
	assert.equal(result.axisOverrides.y.min, undefined);
	assert.equal(result.axisOverrides.y.type, undefined);
});

test("S10DC-442: applyAxisOverridesToOption applies x and y overrides independently", () => {
	const option = {
		xAxis: { type: "category", show: true },
		yAxis: { type: "value", show: true, splitLine: { lineStyle: { color: "#ccc" } } },
	};
	const patched = applyAxisOverridesToOption(option, {
		x: { show: false },
		y: { splitLineShow: false, splitLineColor: "#123456" },
	});
	assert.equal((patched.xAxis as Record<string, unknown>).show, false);
	assert.equal((patched.yAxis as Record<string, unknown>).show, true);
	assert.deepEqual((patched.yAxis as Record<string, unknown>).splitLine, {
		show: false,
		lineStyle: { color: "#123456" },
	});
});

test("resolveLegendStyleConfig normalizes nested legend style overrides", () => {
	const result = resolveLegendStyleConfig({
		legendFontSize: 12,
		legend: {
			show: false,
			position: "right",
			color: " #fff ",
			fontSize: 18,
			reserveSize: 80,
			itemGap: 6,
		},
	});

	assert.equal(result.legendDisplayOverride, "hide");
	assert.equal(result.legendPositionOverride, "right");
	assert.equal(result.legendColorOverride, "#fff");
	assert.equal(result.legendFontSize, 18);
	assert.equal(result.legendReserveOverrideFromNested, 80);
	assert.equal(result.legendItemGapOverrideFromNested, 6);
});

test("chart style helpers keep only usable values", () => {
	assert.deepEqual(resolveSeriesColors({ seriesColors: ["#111", "", " #222 ", 42] }), ["#111", " #222 "]);
	assert.equal(readPositivePaddingOverride({ chartPaddingLeft: 24.4 }, "chartPaddingLeft"), 24);
	assert.equal(readPositivePaddingOverride({ chartPaddingLeft: 0 }, "chartPaddingLeft"), undefined);
});

test("S10DC-216: axis labels default to 17px and an explicit size still wins", () => {
	assert.equal(resolveAxisStyleConfig({}).axisFontSize, 17);
	assert.equal(resolveAxisStyleConfig({ axisFontSize: 13 }).axisFontSize, 13);
	assert.equal(resolveAxisStyleConfig({ yAxis: { labelFontSize: 12 } }).axisFontSize, 12);
	assert.equal(resolveAxisStyleConfig({}).xAxisFontSize, 17);
	assert.equal(resolveAxisStyleConfig({}).yAxisFontSize, 17);
	assert.equal(resolveAxisStyleConfig({ axisFontSize: 13 }).xAxisFontSize, 13);
	assert.equal(resolveAxisStyleConfig({ axisFontSize: 13 }).yAxisFontSize, 13);
});
