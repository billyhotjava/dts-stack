// @vitest-environment node
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, it } from "vitest";

it("ships the device key hierarchy and keeps ancestor/no-plan rows in the authoritative screen", () => {
	const source = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/202610/screen-instances/gpmc-eqp-tracking-1014.json"),
		"utf8",
	);
	expect(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/it/pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json"),
			"utf8",
		),
	).toBe(source);
	const screen = JSON.parse(source);
	const gantt = screen.components.find((c: { id: string }) => c.id === "eqp-gantt");
	expect(gantt.config.hierarchyMode).toBe("equipment");
	expect(gantt.dataSource.sqlConfig.query).toContain("AS parent_device_no");
	expect(gantt.dataSource.sqlConfig.query).toContain("LEFT JOIN public.biz_dwd_eqp_milestone");
	expect(gantt.dataSource.sqlConfig.query).toContain("WITH RECURSIVE");
	expect(gantt.dataSource.sqlConfig.query).toContain("ORDER BY b.display_order, m.milestone_seq");
});

it("keeps the dated v2.2.3 EQP delivery in schema v2 equipment tree mode", () => {
	const source = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/202610/screen-instances/gpmc-eqp-tracking-1014.json"),
		"utf8",
	);
	const delivered = readFileSync(
		resolve(process.cwd(), "../../worklog/v2.2.3/s10/it/eqp/screens/gpmc-eqp-tracking-20261018.json"),
		"utf8",
	);
	expect(delivered).toBe(source);
	const screen = JSON.parse(delivered);
	const gantt = screen.components.find((component: { id: string }) => component.id === "eqp-gantt");
	expect(screen.schemaVersion).toBe(2);
	expect(gantt.config.hierarchyMode).toBe("equipment");
	expect(gantt.config.detailColumns).toBe("planRange");
	expect(gantt.dataSource.sqlConfig.query).toContain("AS parent_device_no");
	expect(gantt.dataSource.sqlConfig.query).toContain("WITH RECURSIVE");
});

it("delivers the independent progress and node risk fields required by the equipment colors", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/it/eqp/screens/gpmc-eqp-tracking-20261018.json"),
			"utf8",
		),
	);
	const query = screen.components.find((c: { id: string }) => c.id === "eqp-gantt").dataSource.sqlConfig.query;
	for (const field of [
		"b.milestone_progress_rate",
		"m.is_completed",
		"m.is_overdue_completed",
		"m.is_overdue_open",
		"m.delay_days",
		"AS risk_level",
	])
		expect(query).toContain(field);
	expect(query).toContain("m.task_no = b.task_no");
});

it("supplies the customer's completion dates and the existing derived planned start without an independent baseline", () => {
	const screen = JSON.parse(
		readFileSync(
			resolve(process.cwd(), "../../worklog/v2.2.3/s10/it/eqp/screens/gpmc-eqp-tracking-20261018.json"),
			"utf8",
		),
	);
	const query = screen.components.find((component: { id: string }) => component.id === "eqp-gantt").dataSource.sqlConfig
		.query;
	for (const field of ["m.plan_start_date", "m.plan_finish_date", "m.actual_finish_date"])
		expect(query).toContain(field);
	expect(query).not.toMatch(/baseline_/);
});
