// @vitest-environment node
import { describe, expect, it, vi } from "vitest";
import { buildTimeScale, pickDefaultZoom, toDateValue, minMax } from "./GanttTimeline";

describe("shared gantt time scale", () => {
	it.each([
		[30, "day"],
		[90, "week"],
		[400, "month"],
		[900, "quarter"],
	])("keeps project zoom selection for %s days", (days, zoom) => {
		expect(pickDefaultZoom(Number(days))).toBe(zoom);
	});
	it.each(["day", "week", "month", "quarter"] as const)(
		"keeps valid aligned ticks and minimum bar widths at %s zoom",
		(zoom) => {
			vi.spyOn(Date, "now").mockReturnValue(Date.parse("2026-10-17"));
			try {
				const scale = buildTimeScale([Date.parse("2026-01-01"), Date.parse("2026-12-31")], zoom)!;
				expect(scale.ticks.length).toBeGreaterThan(0);
				expect(scale.widthPx(scale.start, scale.start)).toBe(4);
				expect(scale.toPx(scale.start)).toBe(0);
				expect(scale.end).toBeGreaterThanOrEqual(Date.parse("2026-12-31"));
			} finally {
				vi.restoreAllMocks();
			}
		},
	);
	it("keeps date guards and unsorted ranges", () => {
		expect(toDateValue("not-a-date")).toBeNull();
		expect(toDateValue()).toBeNull();
		expect(buildTimeScale([], "month")).toBeNull();
		expect(minMax([3, 1, 8, 2])).toEqual({ min: 1, max: 8 });
	});
});
