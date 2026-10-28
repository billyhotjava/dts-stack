// @vitest-environment node
import { describe, expect, it } from "vitest";
import { mapCardDataToConfig } from "../../screens/hooks/cardDataMapper";
import type { CardData } from "../../screens/types";
import { buildEquipmentGanttProjects } from "./equipmentGanttAdapter";
import { readGanttFieldOverrides, resolveGanttColumns } from "./ganttFields";
import { buildFlatRowsFromCardData } from "./projectGanttRows";

const card = (cols: string[], rows: unknown[][]) =>
	({ cols: cols.map((name) => ({ name, display_name: name, base_type: "type/Text" })), rows }) as CardData;

describe("resolveGanttColumns (F3-T01)", () => {
	it("takes the configured column first and the default candidates otherwise", () => {
		const resolved = resolveGanttColumns(["task_no", "设备全称", "device_name"], "equipment", { name: "设备全称" });
		expect(resolved.name).toMatchObject({ id: "task_no", name: "设备全称" });
		expect(resolved.index.name).toBe(1);
		expect(resolved.missingOverrides).toEqual([]);
	});

	it("falls back to the defaults and reports a configured column the query lacks", () => {
		const resolved = resolveGanttColumns(["device_no", "plan_finish_date"], "equipment", { planEnd: "plan_end" });
		expect(resolved.name.planEnd).toBe("plan_finish_date");
		expect(resolved.missingOverrides).toEqual([{ field: "planEnd", configured: "plan_end" }]);
		expect(resolved.index).not.toHaveProperty("actualEnd");
	});

	it("keeps each reader's handling of a repeated column name", () => {
		expect(resolveGanttColumns(["device_no", "x", "device_no"], "equipment").index.id).toBe(2);
		expect(resolveGanttColumns(["任务", "x", "任务"], "project").index.node).toBe(0);
		expect(resolveGanttColumns(["id", "x", "id"], "tasks").index.id).toBe(0);
	});

	it("reads only non-empty string overrides", () => {
		expect(readGanttFieldOverrides({ ganttFields: { name: " 设备全称 ", id: "", owner: 3, risk: null } })).toEqual({
			name: "设备全称",
		});
		expect(readGanttFieldOverrides({ ganttFields: ["name"] })).toEqual({});
		expect(readGanttFieldOverrides(undefined)).toEqual({});
	});
});

describe("ganttFields in the three readers", () => {
	it("renames the equipment name and planned finish columns", () => {
		const projects = buildEquipmentGanttProjects(
			card(
				["device_no", "设备全称", "milestone_label", "plan_end", "actual_finish_date"],
				[["E1", "主设备", "到货", "2026-03-01", null]],
			),
			new Date(2026, 9, 28, 12).getTime(),
			{ name: "设备全称", planEnd: "plan_end" },
		);
		expect(projects[0].name).toBe("主设备");
		expect(projects[0].subprojects[0].tasks[0]).toMatchObject({ name: "到货", isOverdue: true });
	});

	it("renames a project summary column", () => {
		const rows = buildFlatRowsFromCardData(card(["重大项目", "节点名称"], [["P1", "任务A"]]), { node: "节点名称" });
		expect(rows[0]).toMatchObject({ 重大项目: "P1", 任务: "任务A" });
	});

	it("renames a task column of the plain gantt from the component config", () => {
		const mapped = mapCardDataToConfig("gantt-chart", card(["节点", "plan_date"], [["任务A", "2026-01-01"]]), {
			ganttFields: { name: "节点" },
		}) as { tasks: Array<{ name: string }> };
		expect(mapped.tasks[0].name).toBe("任务A");
	});
});
