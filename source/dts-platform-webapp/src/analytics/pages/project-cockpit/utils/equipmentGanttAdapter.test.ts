// @vitest-environment node
import { expect, it } from "vitest";
import { buildEquipmentGanttProjects, flattenEquipmentProjects } from "./equipmentGanttAdapter";

it("sorts missing source row numbers by Chinese and dotted numeric sequence labels", () => {
	const input = {
		cols: ["device_no", "parent_device_no", "seq_no", "device_name", "display_order"].map((name) => ({ name })),
		rows: [
			["R2", null, "二", "二类", null],
			["C10", "R1", "4.10", "十号子件", null],
			["S2", "R2", "（二）", "二分系统", null],
			["R1", null, "一", "一类", null],
			["C2", "R1", "4.2", "二号子件", null],
			["S1", "R2", "（一）", "一分系统", null],
		],
	} as never;
	expect(
		flattenEquipmentProjects(buildEquipmentGanttProjects(input), new Set()).map((row) => row.project.equipmentId),
	).toEqual(["R1", "C2", "C10", "R2", "S1", "S2"]);
});
it("preserves explicitly supplied source row order even with unusual sequence labels", () => {
	const input = {
		cols: ["device_no", "seq_no", "display_order"].map((name) => ({ name })),
		rows: [
			["A", "一", 2],
			["B", "二", 1],
		],
	} as never;
	expect(buildEquipmentGanttProjects(input).map((p) => p.equipmentId)).toEqual(["B", "A"]);
});
it("keeps unknown sequence labels deterministic and interprets textual booleans correctly", () => {
	const input = {
		cols: ["device_no", "seq_no", "milestone_label", "is_completed"].map((name) => ({ name })),
		rows: [
			["EQP-10", "—", "节点", "false"],
			["EQP-2", "—", "节点", "true"],
			["EQP-3", "十一", "节点", false],
		],
	} as never;
	const result = buildEquipmentGanttProjects(input);
	expect(result.map((p) => p.equipmentId)).toEqual(["EQP-2", "EQP-3", "EQP-10"]);
	expect(result[0].kpi?.completionRate).toBe(100);
	expect(result[2].kpi?.completionRate).toBe(0);
});
