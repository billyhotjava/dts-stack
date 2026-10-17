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
