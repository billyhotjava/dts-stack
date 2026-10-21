import Papa from "papaparse";
import { expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { exportFieldLevelSheet, importFieldLevelSheet } from "./ReverseImportFieldLevelSheet";

const inspection = {
	package: {
		models: Array.from({ length: 1000 }, (_, i) => ({
			dbtUniqueId: `model.p.${i}`,
			name: `m${i}`,
			columns: [{ name: "id" }, { name: "amount" }],
		})),
	},
} as unknown as DbtArchiveInspection;
const identity = { packageChecksum: "pkg", planId: "p", runId: "", previewHash: "", configurationVersion: "1" };
const floors = Object.fromEntries(inspection.package.models.map((model) => [model.dbtUniqueId, "SECRET"]));
function edit(csv: string, fn: (rows: Record<string, string>[]) => void) {
	const result = Papa.parse<Record<string, string>>(csv.replace(/^\uFEFF/, ""), { header: true, skipEmptyLines: true });
	fn(result.data);
	return Papa.unparse(result.data);
}
it("confirms 100 changed field rows as exactly 100 model overrides", () => {
	const csv = edit(exportFieldLevelSheet(inspection, {}, floors, identity), (rows) => {
		expect(rows).toHaveLength(2000);
		for (let i = 0; i < 200; i += 2) rows[i].confirmed_level = "SECRET";
	});
	const result = importFieldLevelSheet(csv, inspection, {}, floors, identity);
	expect(result.ok).toBe(true);
	if (!result.ok) return;
	expect(Object.keys(result.changes)).toHaveLength(100);
	expect(result.changedFields).toBe(100);
	expect(result.changes["model.p.0"].standardBindings).toEqual([{ fieldName: "id", securityLevel: "SECRET" }]);
});
it("rejects lowering and tampered upstream facts atomically", () => {
	const csv = edit(exportFieldLevelSheet(inspection, {}, floors, identity), (rows) => {
		rows[0].confirmed_level = "PUBLIC";
		rows[1].upstream_level = "PUBLIC";
		rows[1].confirmed_level = "INTERNAL";
	});
	const result = importFieldLevelSheet(csv, inspection, {}, floors, identity);
	expect(result.ok).toBe(false);
	if (!result.ok) {
		expect(result.errors.join()).toContain("第 2 行");
		expect(result.errors.join()).toContain("第 3 行");
		expect(result).not.toHaveProperty("changes");
	}
});
it("preserves standard references and lowers an earlier draft level down to the floor but not below", () => {
	const values = {
		"model.p.0": {
			modelUniqueId: "model.p.0",
			standardBindings: [{ fieldName: "id", standardElementId: "std", securityLevel: "CONFIDENTIAL" }],
		},
	};
	const lowered = importFieldLevelSheet(
		edit(exportFieldLevelSheet(inspection, values, floors, identity), (rows) => {
			rows[0].confirmed_level = "SECRET";
		}),
		inspection,
		values,
		floors,
		identity,
	);
	expect(lowered).toMatchObject({ ok: true, changedFields: 1 });
	if (lowered.ok)
		expect(lowered.changes["model.p.0"].standardBindings?.[0]).toEqual({
			fieldName: "id",
			standardElementId: "std",
			securityLevel: "SECRET",
		});
	const below = edit(exportFieldLevelSheet(inspection, values, floors, identity), (rows) => {
		rows[0].confirmed_level = "INTERNAL";
	});
	expect(importFieldLevelSheet(below, inspection, values, floors, identity).ok).toBe(false);
	const raised = importFieldLevelSheet(
		exportFieldLevelSheet(inspection, values, floors, identity),
		inspection,
		values,
		floors,
		identity,
	);
	expect(raised).toMatchObject({ ok: true, changedFields: 0, changes: {} });
});
