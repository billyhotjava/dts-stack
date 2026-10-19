import { describe, expect, it } from "vitest";
import { EMPTY_IMPORT_DEFAULTS } from "./ReverseImportBatchSettings";
import {
	conventionRuleNumbers,
	effectiveValueSource,
	type ImportModel,
	restoreImportInheritance,
	trackImportFieldChanges,
} from "./ReverseImportValueSources";

const model: ImportModel = {
	dbtUniqueId: "model.pm.fact",
	name: "fact",
	semantics: {
		modelType: "FACT",
		layer: "DWD",
		domainCode: "PM",
		overrideSource: "manifest.meta.dts;dts_project.yml#rules[1, 3]",
		valueSource: { modelType: "PACKAGE_META", layer: "DIRECTORY_RULE" },
		groupKeys: { businessProcessKey: "BP" },
	},
};
describe("import field provenance", () => {
	it("distinguishes directory-filled fields from explicitly declared fields", () => {
		const context = { defaults: EMPTY_IMPORT_DEFAULTS };
		expect(effectiveValueSource(model, "layer", context)).toBe("DIRECTORY_RULE");
		expect(effectiveValueSource(model, "modelType", context)).toBe("PACKAGE_META");
		expect(effectiveValueSource(model, "businessProcessId", context)).toBe("UNSET");
		expect(conventionRuleNumbers(model)).toBe("1、3");
	});
	it("reports field override > key mapping > batch default and never freezes an unrelated field", () => {
		const context = {
			defaults: { ...EMPTY_IMPORT_DEFAULTS, businessProcessId: "batch" },
			keyMappings: { BUSINESS_PROCESS: { BP: "keyed" } },
			customFields: { "model.pm.fact": ["businessName" as const] },
		};
		expect(effectiveValueSource(model, "businessName", context)).toBe("ITEM_OVERRIDE");
		expect(effectiveValueSource(model, "businessProcessId", context)).toBe("KEY_MAPPING");
		expect(effectiveValueSource(model, "businessProcessId", { ...context, keyMappings: {} })).toBe("BATCH_DEFAULT");
	});
	it("records only changed cells and removes a cleared override, without changing the original mask", () => {
		const current = { m: ["businessName" as const, "businessProcessId" as const] };
		const before = { m: { modelUniqueId: "m", businessName: "名称", businessProcessId: "old", layer: "DWD" } };
		const changes = { m: { ...before.m, businessProcessId: undefined, layer: "ADS" } };
		const result = trackImportFieldChanges(current, before, changes);
		expect(result.m).toEqual(["businessName", "layer"]);
		expect(current.m).toEqual(["businessName", "businessProcessId"]);
		expect(restoreImportInheritance(result, ["m"], ["layer"])).toEqual({ m: ["businessName"] });
		expect(restoreImportInheritance(result, ["m"])).toEqual({});
	});
	it("allows an explicit bulk confirmation of a value equal to the inherited value", () => {
		const values = { m: { modelUniqueId: "m", layer: "DWD" } };
		expect(trackImportFieldChanges({}, values, values, ["layer"])).toEqual({ m: ["layer"] });
	});
});

it("tracks grain statements and business keys independently", () => {
	const before = { m: { modelUniqueId: "m", grain: { statement: "粒度", keys: ["id"] } } };
	const after = { m: { modelUniqueId: "m", grain: { statement: "粒度", keys: ["other"] }, businessKeys: ["other"] } };
	expect(trackImportFieldChanges({}, before, after)).toEqual({ m: ["businessKeys"] });
});
