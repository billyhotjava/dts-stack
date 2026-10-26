import { expect, it } from "vitest";
import { equipmentRuntimeStatus } from "./equipmentRuntimeStatus";

const now = (day: number) => new Date(2026, 9, day, 12).getTime();
it("advances unfinished delay without rebuilding models and ignores time-zone offsets", () => {
	expect(equipmentRuntimeStatus("2026-10-20", "", now(26))).toMatchObject({ delay: 6, overdue: true, risk: "高" });
	expect(equipmentRuntimeStatus("2026-10-20", "", now(27)).delay).toBe(7);
});
it("keeps actual completion delay fixed and distinguishes early completion", () => {
	expect(equipmentRuntimeStatus("2026-10-20", "2026-10-22", now(26))).toMatchObject({
		delay: 2,
		completed: true,
		completedLate: true,
		overdue: false,
	});
	expect(equipmentRuntimeStatus("2026-10-20", "2026-10-18", now(26))).toMatchObject({
		delay: 0,
		completed: true,
		risk: "低",
	});
});
it("treats the due date as on time and due-soon as a 30-day window", () => {
	expect(equipmentRuntimeStatus("2026-10-26", "", now(26))).toMatchObject({ delay: 0, overdue: false, risk: "中" });
	expect(equipmentRuntimeStatus("2026-11-26", "", now(26)).risk).toBe("低");
});
it("does not invent delay or completion for missing or invalid dates", () => {
	for (const date of ["", "2026-02-30", "invalid"]) expect(equipmentRuntimeStatus(date, "", now(26)).delay).toBe(0);
	expect(equipmentRuntimeStatus("2026-10-20", "invalid", now(26))).toMatchObject({
		delay: 0,
		completed: false,
		overdue: false,
	});
});
