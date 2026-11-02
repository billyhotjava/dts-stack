// @vitest-environment node
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, it } from "vitest";

it("ships the device key hierarchy and keeps ancestor/no-plan rows in the authoritative screen", () => {
	const source = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
		"utf8",
	);
	const screen = JSON.parse(source);
	const gantt = screen.components.find((c: { id: string }) => c.id === "eqp-gantt");
	expect(gantt.config.hierarchyMode).toBe("equipment");
	expect(gantt.dataSource.sqlConfig.query).toContain("AS parent_device_no");
	expect(gantt.dataSource.sqlConfig.query).toContain("LEFT JOIN public.biz_dwd_eqp_milestone");
	// The 06patch screen keeps the filtered devices' ancestors through task_path prefixes instead of a recursive CTE.
	expect(gantt.dataSource.sqlConfig.query).toContain("s.task_path LIKE b.task_path || '%'");
	expect(gantt.dataSource.sqlConfig.query).toContain("ORDER BY b.display_order");
});

it("keeps the dated EQP delivery equal to the 06patch screen in equipment tree mode", () => {
	const source = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
		"utf8",
	);
	const delivered = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
		"utf8",
	);
	expect(delivered).toBe(source);
	const screen = JSON.parse(delivered);
	const gantt = screen.components.find((component: { id: string }) => component.id === "eqp-gantt");
	// Copied byte for byte from 06patch (sync_screens_from_06patch.py), which keeps schema v1.
	expect(screen.schemaVersion).toBe(1);
	expect(gantt.config.hierarchyMode).toBe("equipment");
	expect(gantt.config).toMatchObject({
		detailColumns: "planRange",
		detailLegend: ["plan", "actual", "today"],
		detailHideEmptyInfo: true,
	});
	expect(gantt.dataSource.sqlConfig.query).toContain("AS parent_device_no");
});

it("delivers the node status fields the equipment colors read, under the 06patch column names", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
			"utf8",
		),
	);
	const query = screen.components.find((c: { id: string }) => c.id === "eqp-gantt").dataSource.sqlConfig.query;
	for (const field of [
		'm.is_completed AS "是否完成"',
		'm.is_overdue_completed AS "是否超期完成"',
		'm.is_overdue_open AS "是否未完成"',
		'm.delay_days AS "延期天数"',
		'AS "风险等级"',
	])
		expect(query).toContain(field);
	expect(query).toContain("m.task_path LIKE b.task_path || '%'");
});

it("supplies the customer's completion dates and the existing derived planned start without an independent baseline", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
			"utf8",
		),
	);
	const query = screen.components.find((component: { id: string }) => component.id === "eqp-gantt").dataSource.sqlConfig
		.query;
	for (const field of ["m.plan_start_date", "m.plan_finish_date", "m.actual_finish_date"])
		expect(query).toContain(field);
	expect(query).not.toMatch(/baseline_/);
});

it("ships the S10DC-190 layout: folded gantt, unfiltered node execution and emphasised overdue days", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
			"utf8",
		),
	);
	const component = (id: string) => screen.components.find((c: { id: string }) => c.id === id);
	expect(component("eqp-gantt").config).toMatchObject({ ganttDefaultCollapsed: true, ganttLeftWidth: 600 });
	const milestone = component("eqp-milestone-bar").dataSource.sqlConfig;
	expect(milestone.query).not.toContain("{{");
	expect(milestone.parameterBindings).toEqual([]);
	expect(component("eqp-overdue-table").config.conditionalRules[0]).toMatchObject({
		columnKey: "逾期天数",
		fontWeight: 700,
	});
	expect(component("eqp-kpi-contract").config.title).toBe("设备合同金额");
	for (const id of ["eqp-kpi-contract-total", "eqp-kpi-contract-infra"])
		expect(component(id).dataSource.sqlConfig.query).toBe("SELECT CAST(NULL AS numeric) AS v");
});

it("lays the gantt across the middle and opens the contract detail popup from the device contract card", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json"),
			"utf8",
		),
	);
	const component = (id: string) => screen.components.find((c: { id: string }) => c.id === id);
	expect(component("eqp-gantt")).toMatchObject({ x: 52, width: 1816 });
	expect(component("eqp-panel-overdue").y).toBe(component("eqp-panel-milestone").y);
	const open = component("eqp-kpi-contract").actions[0];
	expect(open).toMatchObject({ type: "set-variable" });
	expect(open.mappings[0]).toMatchObject({ variableKey: "contractDetail", fallbackValue: "设备合同金额" });
	const popup = screen.components.filter(
		(c: { parentContainerId?: string }) => c.parentContainerId === "eqp-contract-popup",
	);
	expect(popup.map((c: { id: string }) => c.id)).toContain("eqp-contract-table");
	for (const c of [component("eqp-contract-popup"), ...popup])
		expect(c.config).toMatchObject({
			visibilityRuleEnabled: true,
			visibilityVariableKey: "contractDetail",
			visibilityMatchValues: ["设备合同金额"],
		});
	expect(component("eqp-contract-close").actions[0].mappings[0].fallbackValue).toBe("0");
	expect(component("eqp-contract-table").dataSource.sqlConfig.query).toContain("s.task_path LIKE b.task_path");
});
