import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection, ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import { initialImportOverrides, resolveImportDefaults } from "./ReverseImportBatchSettings";
import { applyKeyMappings } from "./ReverseImportKeyMappings";
import { restoreImportInheritance, trackImportFieldChanges } from "./ReverseImportValueSources";

const inspection = {
	package: {
		models: Array.from({ length: 1_000 }, (_, i) => ({
			dbtUniqueId: `model.pjm.${i}`,
			name: `model_${i}`,
			columns: [{ name: "id" }],
			semantics: { modelType: "FACT", layer: "DWD", domainCode: "PRJ", groupKeys: { businessProcessKey: "BUILD" } },
		})),
	},
} as unknown as DbtArchiveInspection;
const defaults = {
	domainId: "domain",
	businessProcessId: "new-process",
	dataMartId: "",
	subjectDomainId: "",
	securityLevel: "SECRET",
};

describe("field-level import inheritance", () => {
	it("keeps a custom business name while inheriting a changed batch process and classification", () => {
		const overrides: Record<string, ModelSpecImportSemanticOverride> = initialImportOverrides(inspection);
		overrides["model.pjm.0"] = {
			...overrides["model.pjm.0"],
			businessName: "自定义名称",
			businessProcessId: "old-process",
		};
		const result = resolveImportDefaults(inspection, overrides, defaults, ["model.pjm.0"], {
			"model.pjm.0": ["businessName"],
		});
		expect(result["model.pjm.0"].businessName).toBe("自定义名称");
		expect(result["model.pjm.0"].businessProcessId).toBe("new-process");
		expect(result["model.pjm.0"].standardBindings?.[0].securityLevel).toBe("SECRET");
		expect(Object.keys(result)).toHaveLength(1_000);
	});
	it("applies confirmed key mappings to fields that were not customized", () => {
		const effective = resolveImportDefaults(inspection, initialImportOverrides(inspection), defaults, []);
		effective["model.pjm.0"].businessName = "自定义名称";
		const result = applyKeyMappings(
			inspection,
			effective,
			{ BUSINESS_PROCESS: { BUILD: "keyed-process" } },
			["model.pjm.0"],
			{ PRJ: "CONFIDENTIAL" },
			{ "model.pjm.0": ["businessName"] },
		);
		expect(result["model.pjm.0"].businessProcessId).toBe("keyed-process");
		expect(result["model.pjm.0"].standardBindings?.[0].securityLevel).toBe("CONFIDENTIAL");
		expect(result["model.pjm.0"].businessName).toBe("自定义名称");
	});
	it("restores package values when an override field is removed from the custom mask", () => {
		const overrides: Record<string, ModelSpecImportSemanticOverride> = initialImportOverrides(inspection);
		overrides["model.pjm.0"].businessName = "旧的单独设置";
		overrides["model.pjm.0"].layer = "ADS";
		const result = resolveImportDefaults(inspection, overrides, defaults, [], {});
		expect(result["model.pjm.0"].businessName).toBe("model_0");
		expect(result["model.pjm.0"].layer).toBe("DWD");
		expect(result["model.pjm.0"].businessProcessId).toBe("new-process");
	});
});

it("restores business keys independently from a custom grain statement", () => {
	const pkg = {
		package: {
			models: [
				{
					dbtUniqueId: "m",
					name: "m",
					semantics: {
						modelType: "FACT",
						grain: { statement: "包内粒度", keys: ["id"] },
					},
					columns: [{ name: "id" }, { name: "other" }],
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	const raw = { m: { modelUniqueId: "m", grain: { statement: "单独粒度", keys: ["other"] }, businessKeys: ["other"] } };
	const result = resolveImportDefaults(pkg, raw, defaults, ["m"], { m: ["grain"] });
	expect(result.m.grain).toEqual({ statement: "单独粒度", keys: ["id"] });
	expect(result.m.businessKeys).toBeUndefined();
});

it("keeps one confirmed field level while other fields inherit later batch and key levels", () => {
	const pkg = {
		package: {
			models: [
				{
					dbtUniqueId: "m",
					name: "m",
					columns: [{ name: "id" }, { name: "amount" }],
					semantics: { modelType: "FACT", domainCode: "P" },
				},
			],
		},
	} as unknown as DbtArchiveInspection;
	const original = resolveImportDefaults(pkg, {}, { ...defaults, securityLevel: "PUBLIC" }, [], {});
	const changes = {
		m: {
			...original.m,
			standardBindings: [
				{ fieldName: "id", securityLevel: "SECRET" },
				{ fieldName: "amount", securityLevel: "PUBLIC" },
			],
		},
	};
	const fields = trackImportFieldChanges({}, original, changes);
	const next = resolveImportDefaults(pkg, changes, { ...defaults, securityLevel: "INTERNAL" }, ["m"], fields);
	expect(next.m.standardBindings?.find((item) => item.fieldName === "id")?.securityLevel).toBe("SECRET");
	expect(next.m.standardBindings?.find((item) => item.fieldName === "amount")?.securityLevel).toBe("INTERNAL");
	const keyed = applyKeyMappings(pkg, next, {}, ["m"], { P: "CONFIDENTIAL" }, fields);
	expect(keyed.m.standardBindings?.find((item) => item.fieldName === "id")?.securityLevel).toBe("SECRET");
	expect(keyed.m.standardBindings?.find((item) => item.fieldName === "amount")?.securityLevel).toBe("CONFIDENTIAL");
	const restored = resolveImportDefaults(
		pkg,
		changes,
		{ ...defaults, securityLevel: "INTERNAL" },
		[],
		restoreImportInheritance(fields, ["m"], ["standardBindings"]),
	);
	expect(restored.m.standardBindings?.map((item) => item.securityLevel)).toEqual(["INTERNAL", "INTERNAL"]);
});
