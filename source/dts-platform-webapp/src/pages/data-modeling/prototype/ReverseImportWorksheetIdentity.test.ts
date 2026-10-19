import Papa from "papaparse";
import { describe, expect, it } from "vitest";
import { attachWorksheetIdentity, verifyWorksheetIdentity } from "./ReverseImportWorksheetIdentity";

const identity = {
	packageChecksum: "sha256:pkg",
	planId: "p",
	runId: "r",
	previewHash: "h",
	configurationVersion: "v1",
};
describe("import worksheet identity", () => {
	it("round trips without changing formula-protected cells", () => {
		const source = "unique_id,business_name\nmodel.p.a,'=name";
		const csv = attachWorksheetIdentity(source, identity);
		const result = verifyWorksheetIdentity(csv, identity);
		expect(result.ok).toBe(true);
		if (result.ok) expect(result.csv).toContain("'=name");
	});
	it.each(["packageChecksum", "planId", "runId", "previewHash", "configurationVersion"] as const)(
		"rejects stale %s before reading edits",
		(key) => {
			const csv = attachWorksheetIdentity("unique_id,business_name\nm,x", identity);
			const result = verifyWorksheetIdentity(csv, { ...identity, [key]: "changed" });
			expect(result.ok).toBe(false);
			if (!result.ok) expect(result.errors.join()).toContain("重新导出");
		},
	);
	it("rejects unversioned sheets and mixed identities", () => {
		expect(verifyWorksheetIdentity("unique_id\nm", identity).ok).toBe(false);
		const parsed = Papa.parse<Record<string, string>>(
			attachWorksheetIdentity("unique_id\nm\nn", identity).replace(/^\uFEFF/, ""),
			{ header: true },
		);
		parsed.data[1].configuration_version = "old";
		const csv = Papa.unparse(parsed.data);
		expect(verifyWorksheetIdentity(csv, identity).ok).toBe(false);
	});
});
