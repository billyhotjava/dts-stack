import Papa from "papaparse";
import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { exportImportSheet, importImportSheet } from "./ReverseImportSpreadsheet";

const id = "model.pm.fact_budget";
const inspection = {
	package: {
		models: [{ dbtUniqueId: id, name: "fact_budget", columns: [], semantics: { modelType: "FACT", layer: "DWD" } }],
	},
} as unknown as DbtArchiveInspection;
const effective = { [id]: { modelUniqueId: id, businessName: "预算事实" } };
const context = {
	businessProcesses: [
		{ id: "bp-a", domainId: "domain-a", processId: "SHARED" },
		{ id: "bp-b", domainId: "domain-b", processId: "SHARED" },
	],
	dataMarts: [],
	subjectDomains: [],
} as never;

const sheet = () => exportImportSheet(inspection, effective, context);

describe("CSV import validation (S106 R06/R07)", () => {
	it("rejects a process code shared by multiple domains instead of selecting the last object", () => {
		const rows = Papa.parse<Record<string, string>>(sheet().replace(/^\uFEFF/, ""), { header: true }).data;
		rows[0].business_process_code = "SHARED";
		const result = importImportSheet(Papa.unparse(rows), inspection, effective, context);
		expect(result.ok).toBe(false);
		if (!result.ok) expect(result.errors.join("\n")).toMatch(/SHARED.*(多个|歧义)/);
	});

	it("rejects a row with more cells than the header", () => {
		const malformed = `${sheet()},unexpected-cell`;
		expect(Papa.parse(malformed.replace(/^\uFEFF/, ""), { header: true }).errors).not.toHaveLength(0);
		const result = importImportSheet(malformed, inspection, effective, context);
		expect(result.ok).toBe(false);
		if (!result.ok) expect(result.errors.join("\n")).toMatch(/第 2 行/);
	});

	it("does not reinterpret an unchanged process code when the current object is already explicit", () => {
		const assigned = { [id]: { ...effective[id], businessProcessId: "bp-a" } };
		const csv = exportImportSheet(inspection, assigned, context);
		expect(importImportSheet(csv, inspection, assigned, context)).toEqual({ ok: true, changes: {}, changedCells: 0 });
	});
});
