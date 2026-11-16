import { expect, it } from "vitest";
import { emptyModelChangeDraft, modelChangeIntent } from "./ModelChangeIntentFields";

it("does not invent an acknowledgement for incremental updates or a correction for ordinary range rebuilds", () => {
	expect(modelChangeIntent(emptyModelChangeDraft, "INCREMENTAL", null)).toEqual({
		kind: "KEY_STABLE_UPSERTS",
		affectedRanges: [],
		affectedScopeConfirmed: false,
	});
	expect(
		modelChangeIntent(emptyModelChangeDraft, "BACKFILL", {
			field: "business_date",
			fromInclusive: "2026-11-01",
			toExclusive: "2026-12-01",
		}),
	).toBeNull();
});
it("sends both sides of a moved business key or date without replacing the operator's selected output range", () => {
	const selected = { field: "business_date", fromInclusive: "2026-11-01", toExclusive: "2027-01-01" };
	const draft = {
		...emptyModelChangeDraft,
		kind: "KEY_OR_DATE_CHANGE" as const,
		confirmed: true,
		beforeFrom: "2026-11-01",
		beforeTo: "2026-12-01",
		afterFrom: "2026-12-01",
		afterTo: "2027-01-01",
	};
	expect(modelChangeIntent(draft, "BACKFILL", selected)).toEqual({
		kind: "KEY_OR_DATE_CHANGE",
		affectedScopeConfirmed: true,
		affectedRanges: [
			{ field: "business_date", fromInclusive: "2026-11-01", toExclusive: "2026-12-01" },
			{ field: "business_date", fromInclusive: "2026-12-01", toExclusive: "2027-01-01" },
		],
	});
	expect(selected.fromInclusive).toBe("2026-11-01");
	expect(modelChangeIntent({ ...draft, beforeFrom: "" }, "BACKFILL", selected)?.affectedRanges).toEqual([]);
});
