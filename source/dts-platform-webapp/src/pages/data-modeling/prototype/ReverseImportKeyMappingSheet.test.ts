import Papa from "papaparse";
import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import type { ModelingImportContext } from "@/api/services/modelingImportContextService";
import { exportKeyMappingSheet, importKeyMappingSheet } from "./ReverseImportKeyMappingSheet";

const inspection = {
	package: {
		models: Array.from({ length: 1000 }, (_, i) => ({
			dbtUniqueId: `model.p.${i}`,
			name: `m${i}`,
			semantics: { domainCode: "P", modelType: "FACT", groupKeys: { businessProcessKey: "BUILD" } },
		})),
	},
} as unknown as DbtArchiveInspection;
const context = {
	domains: [{ domainId: "d", code: "PROJECT" }],
	businessProcesses: [{ id: "bp", processId: "CONSTRUCTION", domainId: "d" }],
	dataMarts: [],
	subjectDomains: [],
} as unknown as ModelingImportContext;
const identity = { packageChecksum: "sha256:pkg", planId: "p", runId: "", previewHash: "", configurationVersion: "v1" };
function edit(csv: string, change: (rows: Record<string, string>[]) => void) {
	const parsed = Papa.parse<Record<string, string>>(csv.replace(/^\uFEFF/, ""), { header: true, skipEmptyLines: true });
	change(parsed.data);
	return Papa.unparse(parsed.data);
}
describe("key mapping worksheet", () => {
	it("exports one row per key and explicitly maps 1000 models using two edited rows", () => {
		const csv = edit(exportKeyMappingSheet(inspection, {}, context, identity), (rows) => {
			expect(rows).toHaveLength(2);
			for (const row of rows) row.target_code = row.key_type === "DOMAIN" ? "PROJECT" : "CONSTRUCTION";
		});
		const result = importKeyMappingSheet(csv, inspection, {}, context, identity);
		expect(result).toMatchObject({
			ok: true,
			changedKeys: 2,
			mappings: { DOMAIN: { P: "d" }, BUSINESS_PROCESS: { BUILD: "bp" } },
		});
	});
	it("does not turn unchanged mapped rows into new confirmations", () => {
		const current = { DOMAIN: { P: "d" }, BUSINESS_PROCESS: { BUILD: "bp" } };
		expect(
			importKeyMappingSheet(
				exportKeyMappingSheet(inspection, current, context, identity),
				inspection,
				current,
				context,
				identity,
			),
		).toMatchObject({ ok: true, changedKeys: 0, mappings: current });
	});
	it("reports all invalid rows without returning partial mappings", () => {
		const csv = edit(exportKeyMappingSheet(inspection, {}, context, identity), (rows) => {
			rows[0].affected_models = "1";
			rows[1].target_code = "UNKNOWN";
		});
		const result = importKeyMappingSheet(csv, inspection, {}, context, identity);
		expect(result.ok).toBe(false);
		if (!result.ok) {
			expect(result.errors.join()).toContain("第 2 行");
			expect(result.errors.join()).toContain("第 3 行");
			expect(result).not.toHaveProperty("mappings");
		}
	});
	it("rejects cross-domain business process assignments", () => {
		const csv = edit(exportKeyMappingSheet(inspection, { DOMAIN: { P: "d" } }, context, identity), (rows) => {
			rows[1].target_code = "CONSTRUCTION";
		});
		const wrongContext = { ...context, businessProcesses: [{ ...context.businessProcesses[0], domainId: "other" }] };
		expect(importKeyMappingSheet(csv, inspection, { DOMAIN: { P: "d" } }, wrongContext, identity).ok).toBe(false);
	});
});
