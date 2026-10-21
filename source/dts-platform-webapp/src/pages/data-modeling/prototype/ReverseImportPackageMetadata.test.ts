import Papa from "papaparse";
import { expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { EMPTY_IMPORT_DEFAULTS, initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { planFieldLevelConfirmation } from "./ReverseImportFieldLevelPlan";
import { exportFieldLevelSheet, importFieldLevelSheet } from "./ReverseImportFieldLevelSheet";
import { applyKeyMappings } from "./ReverseImportKeyMappings";
import { exportImportSheet, importImportSheet } from "./ReverseImportSpreadsheet";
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
it("keeps a package default above the floor when no key level is selected", () => {
	const lowFloor = {
		package: {
			models: [
				{
					...inspection.package.models[0],
					semantics: { ...inspection.package.models[0].semantics, classificationFloor: "INTERNAL" },
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	const defaults = { ...EMPTY_IMPORT_DEFAULTS, securityLevel: "SECRET" };
	const values = resolveImportDefaults(lowFloor, initialImportOverrides(lowFloor), defaults, [], {});
	const levels = (result: typeof values) => result[id].standardBindings?.map((binding) => binding.securityLevel);
	expect(levels(applyKeyMappings(lowFloor, values, {}, [], {}, {}))).toEqual(["SECRET", "SECRET"]);
	// A selected key level replaces the package default for its domain, still never below the floor.
	expect(levels(applyKeyMappings(lowFloor, values, {}, [], { FIN: "CONFIDENTIAL" }, {}))).toEqual([
		"CONFIDENTIAL",
		"CONFIDENTIAL",
	]);
	expect(levels(applyKeyMappings(lowFloor, values, {}, [], { FIN: "PUBLIC" }, {}))).toEqual(["INTERNAL", "INTERNAL"]);
});
it("raises defaults and earlier choices to a higher sealed upstream level and names that source", () => {
	const defaults = { ...EMPTY_IMPORT_DEFAULTS, securityLevel: "SECRET" };
	const values = resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, [], {});
	const keyed = applyKeyMappings(inspection, values, {}, [], {}, {}, undefined, { [id]: "CONFIDENTIAL" });
	expect(keyed[id].standardBindings?.map((binding) => binding.securityLevel)).toEqual(["CONFIDENTIAL", "CONFIDENTIAL"]);
	expect(
		effectiveValueSource(inspection.package.models[0], "standardBindings", {
			defaults,
			classificationFloors: { [id]: "CONFIDENTIAL" },
		}),
	).toBe("UPSTREAM_FLOOR");
	// A field without a level stays unconfirmed: the floor never stands in for the operator's confirmation.
	const unset = applyKeyMappings(inspection, { [id]: { modelUniqueId: id } }, {}, [], {}, {}, undefined, {
		[id]: "CONFIDENTIAL",
	});
	expect(unset[id].standardBindings).toBeUndefined();
});
it("rejects a model worksheet level below the package floor or the sealed upstream level", () => {
	const context = { businessProcesses: [], dataMarts: [], subjectDomains: [] };
	const level = (value: string, upstream?: Record<string, string>) => {
		const rows = Papa.parse<Record<string, string>>(exportImportSheet(inspection, {}, context).replace(/^\uFEFF/, ""), {
			header: true,
			skipEmptyLines: true,
		}).data;
		rows[0].security_level = value;
		return importImportSheet(Papa.unparse(rows), inspection, {}, context, undefined, upstream);
	};
	expect(level("INTERNAL").ok).toBe(false);
	expect(level("SECRET").ok).toBe(true);
	expect(level("SECRET", { [id]: "CONFIDENTIAL" }).ok).toBe(false);
});
