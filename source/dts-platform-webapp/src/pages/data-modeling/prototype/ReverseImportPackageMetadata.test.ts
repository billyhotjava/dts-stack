import Papa from "papaparse";
import { expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { EMPTY_IMPORT_DEFAULTS, initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { planFieldLevelConfirmation } from "./ReverseImportFieldLevelPlan";
import { exportFieldLevelSheet, importFieldLevelSheet } from "./ReverseImportFieldLevelSheet";
import { applyKeyMappings } from "./ReverseImportKeyMappings";
import { effectiveValueSource } from "./ReverseImportValueSources";

const inspection = {
	package: {
		packageChecksum: "package",
		models: [
			{
				dbtUniqueId: "model.p.orders",
				name: "orders",
				columns: [{ name: "id" }, { name: "amount" }],
				semantics: {
					modelType: "FACT",
					layer: "DWD",
					displayName: "订单事实",
					classificationFloor: "SECRET",
					domainCode: "FIN",
					valueSource: { classificationFloor: "PACKAGE_META" },
				},
			},
		],
	},
} as unknown as DbtArchiveInspection;
const id = "model.p.orders";
const identity = {
	packageChecksum: "package",
	planId: "plan",
	runId: "",
	previewHash: "",
	configurationVersion: "version",
};
const upstream = { [id]: "PUBLIC" };

it("uses the declared business display name while retaining the dbt technical name", () => {
	const values = initialImportOverrides(inspection);
	expect(values[id].businessName).toBe("订单事实");
	expect(inspection.package.models[0].name).toBe("orders");
});
it("batch and key defaults cannot lower a package floor and the UI identifies the value source", () => {
	const defaults = { ...EMPTY_IMPORT_DEFAULTS, securityLevel: "PUBLIC" };
	const values = resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, [], {});
	expect(values[id].standardBindings?.map((binding) => binding.securityLevel)).toEqual(["SECRET", "SECRET"]);
	const keyed = applyKeyMappings(inspection, values, {}, [], { FIN: "PUBLIC" }, {});
	expect(keyed[id].standardBindings?.map((binding) => binding.securityLevel)).toEqual(["SECRET", "SECRET"]);
	expect(
		effectiveValueSource(inspection.package.models[0], "standardBindings", {
			defaults,
			domainLevels: { FIN: "PUBLIC" },
		}),
	).toBe("PACKAGE_META");
});
it("exports the declared floor read-only and rejects a lower worksheet confirmation", () => {
	const csv = exportFieldLevelSheet(inspection, {}, upstream, identity);
	const rows = Papa.parse<Record<string, string>>(csv.replace(/^\uFEFF/, ""), {
		header: true,
		skipEmptyLines: true,
	}).data;
	expect(rows[0].package_floor).toBe("SECRET");
	rows[0].confirmed_level = "PUBLIC";
	const lower = importFieldLevelSheet(Papa.unparse(rows), inspection, {}, upstream, identity);
	expect(lower.ok).toBe(false);
	if (!lower.ok) expect(lower.errors.join()).toContain("包内");
	rows[0].package_floor = "PUBLIC";
	rows[0].confirmed_level = "SECRET";
	const tampered = importFieldLevelSheet(Papa.unparse(rows), inspection, {}, upstream, identity);
	expect(tampered.ok).toBe(false);
	if (!tampered.ok) expect(tampered.errors.join()).toContain("只读");
});
it("direct confirmation cannot lower a package floor even if upstream is PUBLIC", () => {
	expect(planFieldLevelConfirmation(inspection, {}, upstream, "PUBLIC").ok).toBe(false);
	expect(planFieldLevelConfirmation(inspection, {}, upstream, "CONFIDENTIAL").ok).toBe(true);
});
