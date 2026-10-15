import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import type { ModelingImportSourceBinding } from "@/api/services/modelingImportContextService";
import { applyModelSecurityLevel, previewReadinessIssues } from "./ReverseModelingInspectionSteps";
import { suggestImportSourceMappings } from "./services/importSourceMapping";

const eqpSource = "source.pm.pm_ods_v2.eqp_v2";
const budgetSource = "source.pm.pm_ods_v2.budget_v2";
const eqpModel = "model.pm.eqp_summary";
const budgetModel = "model.pm.budget_summary";
const model = (id: string, dependencies: string[]) => ({
	dbtUniqueId: id,
	name: id.split(".").pop()!,
	dependencies,
	columns: [{ name: "id", dataType: "text" }],
	semantics: { modelType: "DIMENSION", domainCode: "PRJ" },
});
const inspection = {
	package: {
		sources: [
			{ dbtUniqueId: eqpSource, name: "eqp_v2" },
			{ dbtUniqueId: budgetSource, name: "budget_v2" },
		],
		models: [model(eqpModel, [eqpSource]), model(budgetModel, [budgetSource])],
	},
} as unknown as DbtArchiveInspection;
const binding = (id = "binding-eqp", table = "ods_eqp_v2"): ModelingImportSourceBinding => ({
	bindingId: id,
	sourceType: "CATALOG_TABLE",
	locator: { objectName: table },
	confirmationStatus: "CONFIRMED",
	resolutionStatus: "AVAILABLE",
	freshness: "CURRENT",
});
function readiness(
	selected = [eqpModel, budgetModel],
	sources = [binding()],
	sourceMappings: Record<string, string> = {},
	archive = inspection,
) {
	return previewReadinessIssues({
		inspection: archive,
		planId: "plan",
		selected,
		packageDomains: ["PRJ"],
		domainMappings: { PRJ: "domain" },
		semanticOverrides: Object.fromEntries(
			archive.package.models.map((item) => [
				item.dbtUniqueId,
				applyModelSecurityLevel({ modelUniqueId: item.dbtUniqueId }, ["id"], "INTERNAL"),
			]),
		),
		sources,
		sourceMappings,
	} as Parameters<typeof previewReadinessIssues>[0]);
}

describe("reverse modeling selected source readiness (S10DC-182)", () => {
	it("names the missing selected source before a preview is sent", () => {
		expect(readiness()).toEqual([expect.stringContaining("budget_v2")]);
		expect(readiness()[0]).toContain("未找到");
	});
	it("allows an independent selected subset despite an unrelated missing source", () => {
		expect(readiness([eqpModel])).toEqual([]);
	});
	it("follows upstream model dependencies to their external sources", () => {
		const archive = {
			...inspection,
			package: {
				...inspection.package,
				models: [...inspection.package.models, model("model.pm.overview", [budgetModel])],
			},
		};
		expect(readiness(["model.pm.overview"], [binding()], {}, archive)).toEqual([expect.stringContaining("budget_v2")]);
	});
	it("rejects ambiguous valid bindings and asks for an explicit choice", () => {
		const issues = readiness([eqpModel], [binding(), binding("binding-other")]);
		expect(issues).toEqual([expect.stringContaining("多个")]);
	});
	it("honors an explicit mapping even when table-name matching is ambiguous", () => {
		expect(readiness([eqpModel], [binding(), binding("binding-other")], { [eqpSource]: "binding-other" })).toEqual([]);
	});
	it("does not replace a missing explicit binding with an automatic match", () => {
		expect(readiness([eqpModel], [binding()], { [eqpSource]: "removed-binding" })).toEqual([
			expect.stringContaining("已失效"),
		]);
	});
	it.each([
		{ confirmationStatus: "CANDIDATE" },
		{ resolutionStatus: "MISSING" },
		{ freshness: "STALE" },
		{ freshness: "UNKNOWN" },
	])("rejects a mapped binding that is no longer ready: %j", (changed) => {
		expect(
			readiness([eqpModel], [{ ...binding(), ...changed } as ModelingImportSourceBinding], {
				[eqpSource]: "binding-eqp",
			}),
		).toEqual([expect.stringContaining("已失效")]);
	});
	it("checks external semantic source refs but not internal dbt model refs", () => {
		const archive = {
			...inspection,
			package: {
				...inspection.package,
				models: [
					{
						...model(eqpModel, []),
						semantics: {
							modelType: "DIMENSION",
							domainCode: "PRJ",
							sourceRefs: [
								{ kind: "DBT_MODEL", ref: budgetModel },
								{ kind: "TABLE", ref: "external_budget" },
							],
						},
					},
					model(budgetModel, []),
				],
			},
		};
		expect(readiness([eqpModel], [binding()], {}, archive)).toEqual([expect.stringContaining("external_budget")]);
	});
	it("follows internal semantic model refs even when dependencies omit the model", () => {
		const archive = {
			...inspection,
			package: {
				...inspection.package,
				models: [
					{
						...model(eqpModel, []),
						semantics: {
							modelType: "DIMENSION",
							domainCode: "PRJ",
							sourceRefs: [{ kind: "DBT_MODEL", ref: budgetModel }],
						},
					},
					model(budgetModel, [budgetSource]),
				],
			},
		};
		expect(readiness([eqpModel], [binding()], {}, archive)).toEqual([expect.stringContaining("budget_v2")]);
	});
	it("collects a shared source once and terminates a cyclic model graph", () => {
		const archive = {
			...inspection,
			package: {
				...inspection.package,
				models: [model(eqpModel, [budgetModel, budgetSource]), model(budgetModel, [eqpModel, budgetSource])],
			},
		};
		expect(readiness([eqpModel, budgetModel], [binding()], {}, archive)).toEqual([
			expect.stringContaining("budget_v2"),
		]);
	});
	it("follows dependencies through technical nodes without checking unrelated package sources", () => {
		const archive = {
			...inspection,
			package: {
				...inspection.package,
				models: [model(eqpModel, ["model.pm.ephemeral"])],
				technicalNodes: [{ dbtUniqueId: "model.pm.ephemeral", name: "ephemeral", dependencies: [budgetSource] }],
			},
		};
		expect(readiness([eqpModel], [binding()], {}, archive)).toEqual([expect.stringContaining("budget_v2")]);
	});
	it("accepts unique exact source identity matches and submits their binding IDs", () => {
		const source = { ...binding(), locator: { uniqueId: eqpSource } };
		expect(suggestImportSourceMappings([[eqpSource, "eqp_v2"]], [source], {})).toEqual({
			[eqpSource]: source.bindingId,
		});
	});
});
