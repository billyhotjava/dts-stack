import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { applyModelSecurityLevel, previewReadinessIssues } from "./ReverseModelingInspectionSteps";

describe("unbound model draft import", () => {
	it.each([undefined, "LEGACY_UNKNOWN_DOMAIN"])("does not require a domain mapping for %s", (domainCode) => {
		const model = {
			dbtUniqueId: "model.pjm.budget",
			name: "budget",
			columns: [{ name: "id" }],
			semantics: { modelType: "SOURCE", layer: "ODS", domainCode, sourceRefs: [] },
		};
		const inspection = {
			package: { models: [model], sources: [], technicalNodes: [] },
		} as unknown as DbtArchiveInspection;
		const overrides = {
			[model.dbtUniqueId]: applyModelSecurityLevel({ modelUniqueId: model.dbtUniqueId }, ["id"], "INTERNAL"),
		};
		expect(
			previewReadinessIssues({
				inspection,
				planId: "plan",
				selected: [model.dbtUniqueId],
				packageDomains: domainCode ? [domainCode] : [],
				domainMappings: {},
				semanticOverrides: overrides,
			}),
		).toEqual([]);
	});
	it("continues to require a plan and explicit field classification", () => {
		const inspection = {
			package: {
				models: [
					{
						dbtUniqueId: "model.pjm.budget",
						name: "budget",
						columns: [{ name: "id" }],
						semantics: { modelType: "SOURCE", layer: "ODS", domainCode: "LEGACY", sourceRefs: [] },
					},
				],
				sources: [],
				technicalNodes: [],
			},
		} as unknown as DbtArchiveInspection;
		expect(
			previewReadinessIssues({
				inspection,
				planId: "",
				selected: ["model.pjm.budget"],
				packageDomains: ["LEGACY"],
				domainMappings: {},
				semanticOverrides: {},
			}),
		).toEqual(["请返回上一步确认模型所属部门", "budget：请确认发布密级"]);
	});
});
