import assert from "node:assert/strict";
import test from "node:test";
import { resolveGanttBaselineRange, resolveGanttSideTextStyle } from "./projectGanttBoard.helpers";

test("resolveGanttBaselineRange prefers explicit baseline dates and normalizes reversed ranges", () => {
	const range = resolveGanttBaselineRange({
		planDate: "2026-03-08",
		baselineStartDate: "2026-03-12",
		baselineEndDate: "2026-03-06",
	});

	assert.deepEqual(range, {
		startDate: "2026-03-06",
		endDate: "2026-03-12",
	});
});

test("resolveGanttBaselineRange falls back to plan date when baseline dates are absent", () => {
	const range = resolveGanttBaselineRange({
		planDate: "2026-03-08",
	});

	assert.deepEqual(range, {
		startDate: "2026-03-08",
		endDate: "2026-03-08",
	});
});

test("resolveGanttSideTextStyle returns inline color when template provides an explicit side text color", () => {
	assert.deepEqual(resolveGanttSideTextStyle("#ffffff"), {
		color: "#ffffff",
	});
});

test("resolveGanttFlatColumns keeps the PJM layout unless planRange is asked for", async () => {
	const { resolveGanttFlatColumns } = await import("./projectGanttBoard.helpers");
	assert.deepEqual(
		resolveGanttFlatColumns().columns.map((c) => c.label),
		["任务", "责任人", "计划", "实际", "延期"],
	);
	assert.deepEqual(
		resolveGanttFlatColumns("unknown").columns.map((c) => c.label),
		["任务", "责任人", "计划", "实际", "延期"],
	);
	const range = resolveGanttFlatColumns("planRange");
	assert.deepEqual(
		range.columns.map((c) => c.label),
		["任务", "责任人", "计划开始", "计划完成", "实际完成", "延期"],
	);
	assert.equal(range.template.split(" ").length, range.columns.length);
});

test("resolveGanttLegend keeps every entry by default and the fixed order when filtered", async () => {
	const { resolveGanttLegend } = await import("./projectGanttBoard.helpers");
	assert.deepEqual(resolveGanttLegend(), ["plan", "actual", "baseline", "milestone", "today"]);
	assert.deepEqual(resolveGanttLegend(["today", "plan", "actual"]), ["plan", "actual", "today"]);
	assert.deepEqual(resolveGanttLegend(["nonsense"]), ["plan", "actual", "baseline", "milestone", "today"]);
});
