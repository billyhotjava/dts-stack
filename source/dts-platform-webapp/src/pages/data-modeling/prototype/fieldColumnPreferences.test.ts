import { describe, it, expect } from "vitest";
import { defaultFieldColumns, moveFieldColumn, normalizeFieldColumnPreferences } from "./fieldColumnPreferences";
describe("field display preferences", () => {
	it("recovers invalid preferences and retains one mandatory field identity column", () => {
		expect(normalizeFieldColumnPreferences("invalid", true)).toEqual(defaultFieldColumns(true));
		expect(
			normalizeFieldColumnPreferences(
				{ visible: ["securityLevel", "invalid", "securityLevel"], order: ["securityLevel", "invalid"] },
				true,
			).visible,
		).toEqual(["name", "securityLevel"]);
	});
	it("reorders within bounds without mutating the saved preference", () => {
		const p = defaultFieldColumns(true),
			before = [...p.order];
		expect(moveFieldColumn(p, "name", -1).order[0]).toBe("name");
		expect(p.order).toEqual(before);
		expect(moveFieldColumn(p, "seq", -1)).toBe(p);
		expect(moveFieldColumn(p, "missing", 1)).toBe(p);
	});
	it("separates dimension and model-specific columns without accepting row content", () => {
		const p = normalizeFieldColumnPreferences(
			{ visible: ["primaryKey", "dimensionAttributeCode", "role", "sourceFieldRef"], order: [], sql: "private" },
			false,
		);
		expect(p.visible).toEqual(["name", "role", "sourceFieldRef"]);
		expect(JSON.stringify(p)).not.toContain("private");
		expect(p.order).not.toContain("primaryKey");
	});
});
