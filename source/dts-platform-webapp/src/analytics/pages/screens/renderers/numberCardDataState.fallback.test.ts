import { describe, expect, it } from "vitest";
import { resolveNumberCardDataState } from "./numberCardDataState";
describe("number-card legacy automatic fallback", () => {
	it("validates the first result when the configured valueField no longer exists", () => {
		const data = { cols: [{ name: "rate", base_type: "type/Float" }], rows: [[25], [null]] };
		expect(resolveNumberCardDataState("sql", { valueField: "old_rate" }, data, false, null)).toBeUndefined();
	});
	it("validates the actual valueField after an obsolete explicit mapping", () => {
		const data = {
			cols: [
				{ name: "label", base_type: "type/Text" },
				{ name: "rate", base_type: "type/Float" },
			],
			rows: [["ignored", 25]],
		};
		expect(
			resolveNumberCardDataState(
				"sql",
				{ valueField: "rate", _fieldMapping: { measures: ["old_rate"] } },
				data,
				false,
				null,
			),
		).toBeUndefined();
	});
});
