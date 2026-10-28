// @vitest-environment node
import { expect, it } from "vitest";
import { buildEquipmentGanttProjects, flattenEquipmentProjects } from "./equipmentGanttAdapter";

/** The database day the gantt reads (sprint108 D19); the adapter never falls back to the PC clock. */
const NOW = new Date(2026, 9, 28, 12).getTime();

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
		flattenEquipmentProjects(buildEquipmentGanttProjects(input, NOW), new Set()).map((row) => row.project.equipmentId),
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
	expect(buildEquipmentGanttProjects(input, NOW).map((p) => p.equipmentId)).toEqual(["B", "A"]);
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
	const result = buildEquipmentGanttProjects(input, NOW);
	expect(result.map((p) => p.equipmentId)).toEqual(["EQP-2", "EQP-3", "EQP-10"]);
	expect(result[0].kpi?.completionRate).toBe(100);
	expect(result[2].kpi?.completionRate).toBe(0);
});

it("preserves node risk statistics when the device supplies its completion rate", () => {
	const input = {
		cols: [
			"device_no",
			"milestone_label",
			"milestone_progress_rate",
			"is_completed",
			"is_overdue_open",
			"risk_level",
			"delay_days",
		].map((name) => ({ name })),
		rows: [["L", "合同签署", 42.9, false, true, "高", 18]],
	} as never;
	const [device] = buildEquipmentGanttProjects(input, NOW);
	expect(device.kpi?.completionRate).toBe(42.9);
	expect(device.kpi?.highRiskCount).toBe(1);
	expect(device.kpi?.delayDays).toBe(18);
	expect(device.equipmentTone).toBe("high");
});

it("rolls the highest descendant risk up without copying or duplicating procurement nodes", () => {
	const input = {
		cols: [
			"device_no",
			"parent_device_no",
			"milestone_label",
			"is_completed",
			"is_overdue_open",
			"risk_level",
			"delay_days",
		].map((name) => ({ name })),
		rows: [
			["ROOT", null, null, null, null, null, null],
			["WARN", "ROOT", "临期节点", false, false, "中", 0],
			["HIGH", "WARN", "逾期节点", false, true, "低", 8],
			["NORMAL", null, "按期完成节点", true, false, "高", 0],
			["DONE-LATE", null, "延期完成节点", true, false, "低", 5],
		],
	} as never;
	const devices = new Map(buildEquipmentGanttProjects(input, NOW).map((p) => [p.equipmentId, p]));
	expect(devices.get("ROOT")?.equipmentTone).toBe("high");
	expect(devices.get("WARN")?.equipmentTone).toBe("high");
	expect(devices.get("HIGH")?.equipmentTone).toBe("high");
	expect(devices.get("NORMAL")?.equipmentTone).toBe("normal");
	expect(devices.get("DONE-LATE")?.equipmentTone).toBe("warn");
	expect(devices.get("ROOT")?.subprojects).toHaveLength(0);
	expect(devices.get("WARN")?.subprojects.flatMap((s) => s.tasks)).toHaveLength(1);
});

it("shows due-soon and explicitly late-completed nodes as attention even without delay days", () => {
	const input = {
		cols: ["device_no", "milestone_label", "is_completed", "risk_level", "is_overdue_completed"].map((name) => ({
			name,
		})),
		rows: [
			["DUE", "临期节点", false, "中", false],
			["DONE", "已逾期完成", true, "低", true],
		],
	} as never;
	expect(buildEquipmentGanttProjects(input, NOW).map((p) => p.equipmentTone)).toEqual(["warn", "warn"]);
});

it("reads preserved 06patch display labels while keeping source-key hierarchy", () => {
	const input = {
		cols: ["device_no", "parent_device_no", "重大项目", "display_order"].map((name) => ({ name })),
		rows: [
			["EQP-01", null, "一 XX测控系统设备 [EQP-01]", 1],
			["EQP-01-01", "EQP-01", "│ (一) 测量分系统 [EQP-01-01]", 2],
			["EQP-01-01-01", "EQP-01-01", "││ 高精度测量雷达 [EQP-01-01-01]", 3],
		],
	} as never;
	const projects = buildEquipmentGanttProjects(input, NOW);
	expect(projects.map((p) => p.name)).toEqual(["一 XX测控系统设备", "(一) 测量分系统", "高精度测量雷达"]);
	expect(flattenEquipmentProjects(projects, new Set()).map((row) => row.depth)).toEqual([0, 1, 2]);
	expect(flattenEquipmentProjects(projects, new Set(["EQP-01"]))).toHaveLength(1);
});

it("prefers explicit equipment names and removes only the exact legacy identity suffix", () => {
	const input = {
		cols: ["device_no", "device_name", "重大项目"].map((name) => ({ name })),
		rows: [
			["A", "新版名称", "旧版名称 [A]"],
			["B", null, "设备 [专用] [B]"],
			["C", "", "设备 [其他编号]"],
		],
	} as never;
	expect(buildEquipmentGanttProjects(input, NOW).map((p) => p.name)).toEqual([
		"新版名称",
		"设备 [专用]",
		"设备 [其他编号]",
	]);
});

it("does not merge equal legacy names or invent identities from display labels", () => {
	const input = {
		cols: ["device_no", "重大项目"].map((name) => ({ name })),
		rows: [
			["A", "同名设备 [A]"],
			["B", "同名设备 [B]"],
			["C", "│ [C]"],
			[null, "没有稳定编号"],
		],
	} as never;
	const projects = buildEquipmentGanttProjects(input, NOW);
	expect(projects.map((p) => [p.equipmentId, p.name])).toEqual([
		["A", "同名设备"],
		["B", "同名设备"],
		["C", "C"],
	]);
});

it("takes 延期时间 from each leaf's current node and the largest leaf delay for parents", () => {
	const input = {
		cols: ["device_no", "parent_device_no", "milestone_label", "is_completed", "is_overdue_open", "delay_days"].map(
			(name) => ({ name }),
		),
		rows: [
			["ROOT", null, null, null, null, null],
			["MID", "ROOT", "父级自身节点", false, true, 99],
			["A", "MID", "发布公示", true, false, 4],
			["A", "MID", "完成招标", false, true, 12],
			["A", "MID", "合同签署", false, true, 3],
			["B", "MID", "发布公示", false, false, 0],
			["B", "MID", "完成招标", false, true, 30],
			["C", "ROOT", "发布公示", true, false, 0],
		],
	} as never;
	const delays = Object.fromEntries(buildEquipmentGanttProjects(input, NOW).map((p) => [p.equipmentId, p.kpi?.delayDays]));
	expect(delays).toEqual({ ROOT: 12, MID: 12, A: 12, B: 0, C: 0 });
});
