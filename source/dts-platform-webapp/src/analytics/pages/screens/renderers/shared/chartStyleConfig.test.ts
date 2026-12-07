import assert from "node:assert/strict";
import test from "node:test";
import {
	applyAxisOverridesToOption,
	buildAxisDataZoomOption,
	resolveAxisStyleConfig,
	resolveCategoryAxisLabelOptions,
	resolveLegendStyleConfig,
	resolveSeriesColors,
	resolveValueAxisLabelOptions,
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

test("S10DC-443: vertical category axis (14 items x 20 chars) does not skip labels and supports breakAll wrapping", () => {
	const autoOpt = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 17,
		rotate: 0,
		policy: { intervalMode: "auto", overflow: "auto" },
		orientation: "vertical",
		axisSpanPx: 640,
		canvasWidth: 568,
		categoryCount: 14,
		longestLabelLength: 20,
		isCompactCanvas: false,
		isTinyCanvas: false,
	});
	assert.equal(autoOpt.interval, 0);
	assert.equal(autoOpt.formatter, undefined);

	const wrapOpt = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 14,
		rotate: 0,
		policy: { intervalMode: "all", overflow: "break", width: 150 },
		orientation: "vertical",
		axisSpanPx: 640,
		canvasWidth: 568,
		categoryCount: 14,
		longestLabelLength: 20,
		isCompactCanvas: true,
		isTinyCanvas: false,
	});
	assert.equal(wrapOpt.interval, 0);
	assert.equal(wrapOpt.hideOverlap, false);
	assert.equal(wrapOpt.overflow, "breakAll");
	assert.equal(wrapOpt.width, 150);
	assert.equal(wrapOpt.lineHeight, 18);
	assert.equal(wrapOpt.formatter, undefined);

	const autoWidthWrap = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 17,
		rotate: 0,
		policy: { intervalMode: "auto", overflow: "break" },
		orientation: "vertical",
		axisSpanPx: 640,
		canvasWidth: 568,
		categoryCount: 14,
		longestLabelLength: 20,
		isCompactCanvas: false,
		isTinyCanvas: false,
	});
	assert.equal(autoWidthWrap.width, 193);
	assert.equal(autoWidthWrap.overflow, "breakAll");
	assert.equal(autoWidthWrap.hideOverlap, false);
});

test("S10DC-443: horizontal category axis respects explicit interval=0, all, custom, truncate, and none", () => {
	const explicitZero = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 17,
		rotate: 0,
		policy: { intervalMode: "auto", overflow: "auto" },
		orientation: "horizontal",
		axisSpanPx: 536,
		canvasWidth: 568,
		categoryCount: 14,
		longestLabelLength: 16,
		isCompactCanvas: false,
		isTinyCanvas: false,
		legacyInterval: 0,
	});
	assert.equal(explicitZero.interval, 0);

	const custom = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 14,
		rotate: -30,
		policy: { intervalMode: "custom", interval: 2, hideOverlap: true, overflow: "truncate", width: 80 },
		orientation: "horizontal",
		axisSpanPx: 536,
		canvasWidth: 568,
		categoryCount: 14,
		longestLabelLength: 16,
		isCompactCanvas: true,
		isTinyCanvas: false,
	});
	assert.equal(custom.interval, 2);
	assert.equal(custom.hideOverlap, true);
	assert.equal(custom.overflow, "truncate");
	assert.equal(custom.width, 80);
	assert.equal(custom.ellipsis, "...");

	const noneOnCompact = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 14,
		rotate: 0,
		policy: { intervalMode: "all", overflow: "none" },
		orientation: "horizontal",
		axisSpanPx: 400,
		canvasWidth: 460,
		categoryCount: 10,
		longestLabelLength: 18,
		isCompactCanvas: true,
		isTinyCanvas: false,
	});
	assert.equal(noneOnCompact.interval, 0);
	assert.equal(noneOnCompact.hideOverlap, false);
	assert.equal(noneOnCompact.formatter, undefined);
	assert.equal(noneOnCompact.overflow, undefined);

	const breakHorizontal = resolveCategoryAxisLabelOptions({
		color: "#5A6878",
		fontSize: 14,
		rotate: 0,
		policy: { intervalMode: "auto", overflow: "break", width: 90 },
		orientation: "horizontal",
		axisSpanPx: 480,
		canvasWidth: 540,
		categoryCount: 6,
		longestLabelLength: 14,
		isCompactCanvas: true,
		isTinyCanvas: false,
	});
	assert.equal(breakHorizontal.overflow, "breakAll");
	assert.equal(breakHorizontal.hideOverlap, false);
});

test("S10DC-443: resolveValueAxisLabelOptions applies label policy while keeping custom formatter", () => {
	const fmt = (v: unknown) => `${v}%`;
	const opt = resolveValueAxisLabelOptions({
		color: "#333",
		fontSize: 15,
		rotate: 15,
		policy: { intervalMode: "all", overflow: "truncate", width: 90 },
		customFormatter: fmt,
	});
	assert.equal(opt.interval, 0);
	assert.equal(opt.hideOverlap, false);
	assert.equal(opt.overflow, "truncate");
	assert.equal(opt.width, 90);
	assert.equal(opt.formatter, fmt);
});

test("S10DC-443: buildAxisDataZoomOption binds yAxisIndex for horizontal bars and xAxisIndex for vertical charts", () => {
	assert.equal(buildAxisDataZoomOption({ enabled: false, horizontal: true, categoryCount: 14 }), undefined);

	const horiz = buildAxisDataZoomOption({
		enabled: true,
		horizontal: true,
		categoryCount: 14,
		visibleCount: 8,
	});
	assert.ok(horiz);
	assert.equal(horiz.length, 2);
	assert.deepEqual(horiz[0], { type: "inside", yAxisIndex: 0, startValue: 6, endValue: 13 });
	assert.deepEqual(horiz[1], {
		type: "slider",
		yAxisIndex: 0,
		orient: "vertical",
		width: 14,
		right: 4,
		showDetail: false,
		showDataShadow: false,
		startValue: 6,
		endValue: 13,
	});

	const vert = buildAxisDataZoomOption({
		enabled: true,
		horizontal: false,
		categoryCount: 14,
		visibleCount: 6,
	});
	assert.ok(vert);
	assert.deepEqual(vert[0], { type: "inside", xAxisIndex: 0, startValue: 0, endValue: 5 });
	assert.deepEqual(vert[1], {
		type: "slider",
		xAxisIndex: 0,
		height: 18,
		bottom: 4,
		startValue: 0,
		endValue: 5,
	});
});

test("resolveCategoryAxisLabelOptions applies labelMapper before auto truncation and preserves breakAll overflow", () => {
	const mapDept = (v: unknown) => (v === "质量安全与综合管理部" ? "质管部" : String(v ?? ""));

	const autoTruncated = resolveCategoryAxisLabelOptions({
		color: "#fff",
		fontSize: 17,
		rotate: 0,
		orientation: "horizontal",
		axisSpanPx: 320,
		canvasWidth: 420,
		categoryCount: 4,
		longestLabelLength: 12,
		isCompactCanvas: true,
		isTinyCanvas: false,
		legacyMaxLength: 5,
		labelMapper: mapDept,
	});
	const fmt = autoTruncated.formatter as ((v: unknown) => string) | undefined;
	assert.ok(fmt);
	assert.equal(fmt("质量安全与综合管理部"), "质管部");
	assert.equal(fmt("超长未映射业务名称"), "超长未映射...");

	const breakMapped = resolveCategoryAxisLabelOptions({
		color: "#fff",
		fontSize: 15,
		rotate: 0,
		policy: { intervalMode: "all", overflow: "break", width: 120 },
		orientation: "vertical",
		axisSpanPx: 400,
		canvasWidth: 560,
		categoryCount: 6,
		longestLabelLength: 3,
		isCompactCanvas: false,
		isTinyCanvas: false,
		labelMapper: mapDept,
	});
	assert.equal(breakMapped.overflow, "breakAll");
	assert.equal((breakMapped.formatter as (v: unknown) => string)("质量安全与综合管理部"), "质管部");
});
