import { describe, expect, it } from "vitest";
import type { ModelSpecImportSemanticOverride } from "@/api/modelSpecImportApi";
import {
	applyModelSecurityLevel,
	modelSecurityLevel,
	previewReadinessIssues,
	summarizeReadinessIssues,
} from "./ReverseModelingInspectionSteps";

describe("reverse modeling classification override", () => {
	it("applies an explicit model classification without losing standard metadata", () => {
		const override: ModelSpecImportSemanticOverride = {
			modelUniqueId: "model.pjm.project_follow_up",
			standardBindings: [
				{
					fieldName: "project_no",
					standardElementId: "standard-project-no",
					standardElementVersion: 2,
				},
			],
		};

		const updated = applyModelSecurityLevel(override, ["project_no", "measure_date"], "INTERNAL");

		expect(updated.standardBindings).toEqual([
			{
				fieldName: "project_no",
				standardElementId: "standard-project-no",
				standardElementVersion: 2,
				securityLevel: "INTERNAL",
			},
			{ fieldName: "measure_date", securityLevel: "INTERNAL" },
		]);
		expect(modelSecurityLevel(updated, ["project_no", "measure_date"])).toBe("INTERNAL");
	});

	it("clears only classification evidence and preserves other bindings", () => {
		const override: ModelSpecImportSemanticOverride = {
			modelUniqueId: "model.pjm.project_follow_up",
			standardBindings: [
				{ fieldName: "project_no", standardElementId: "standard-project-no", securityLevel: "SECRET" },
				{ fieldName: "measure_date", securityLevel: "SECRET" },
			],
		};

		const updated = applyModelSecurityLevel(override, ["project_no", "measure_date"], "");

		expect(updated.standardBindings).toEqual([
			{ fieldName: "project_no", standardElementId: "standard-project-no", securityLevel: undefined },
		]);
		expect(modelSecurityLevel(updated, ["project_no", "measure_date"])).toBe("");
	});
});

describe("reverse modeling preview readiness", () => {
	const inspection = (columns: Array<{ name: string }>, modelType = "DIMENSION") =>
		({
			package: {
				models: [
					{
						dbtUniqueId: "model.pm.dim_risk_level_v2",
						name: "dim_risk_level_v2",
						columns,
						semantics: { modelType, domainCode: "PRJ" },
					},
				],
			},
		}) as unknown as Parameters<typeof previewReadinessIssues>[0]["inspection"];
	const base = {
		planId: "plan-1",
		selected: ["model.pm.dim_risk_level_v2"],
		packageDomains: ["PRJ"],
		domainMappings: { PRJ: "domain-1" },
	};

	it("names every unmet prerequisite instead of only disabling the button", () => {
		expect(
			previewReadinessIssues({
				...base,
				inspection: inspection([{ name: "risk_level_id" }], "FACT"),
				planId: "",
				domainMappings: {},
				semanticOverrides: {},
			}),
		).toEqual(["请返回上一步确认模型所属部门", "dim_risk_level_v2：请确认发布密级"]);
	});

	it.each(["FACT", "APPLICATION"])("lets a %s draft proceed before its business planning is completed", (modelType) => {
		const override = applyModelSecurityLevel(
			{ modelUniqueId: "model.pm.dim_risk_level_v2" },
			["risk_level_id"],
			"INTERNAL",
		);
		expect(
			previewReadinessIssues({
				...base,
				inspection: inspection([{ name: "risk_level_id" }], modelType),
				semanticOverrides: { "model.pm.dim_risk_level_v2": override },
			}),
		).toEqual([]);
	});

	it("accepts fields confirmed at different levels and still names a field left unconfirmed", () => {
		const columns = [{ name: "id" }, { name: "amount" }];
		const binding = (fieldName: string, securityLevel?: string) => ({ fieldName, securityLevel });
		const issues = (standardBindings: Array<{ fieldName: string; securityLevel?: string }>) =>
			previewReadinessIssues({
				...base,
				inspection: inspection(columns),
				semanticOverrides: {
					"model.pm.dim_risk_level_v2": { modelUniqueId: "model.pm.dim_risk_level_v2", standardBindings },
				},
			});
		expect(issues([binding("id", "INTERNAL"), binding("amount", "SECRET")])).toEqual([]);
		expect(issues([binding("id", "INTERNAL"), binding("amount")])).toEqual(["dim_risk_level_v2：请确认发布密级"]);
	});

	it("explains models whose package carries no typed field contract", () => {
		const issues = previewReadinessIssues({ ...base, inspection: inspection([]), semanticOverrides: {} });
		expect(issues).toHaveLength(1);
		expect(issues[0]).toContain("dim_risk_level_v2：dbt 包未提供带类型的字段定义");
	});

	it("is ready once the selected model classification is confirmed", () => {
		const override = applyModelSecurityLevel(
			{ modelUniqueId: "model.pm.dim_risk_level_v2" },
			["risk_level_id"],
			"INTERNAL",
		);
		expect(
			previewReadinessIssues({
				...base,
				inspection: inspection([{ name: "risk_level_id" }]),
				semanticOverrides: { "model.pm.dim_risk_level_v2": override },
			}),
		).toEqual([]);
		expect(
			previewReadinessIssues({
				...base,
				inspection: inspection([{ name: "risk_level_id" }]),
				selected: [],
				semanticOverrides: {},
			}),
		).toEqual(["请至少勾选一个可导入模型"]);
	});
});

describe("reverse modeling readiness summary", () => {
	it("lists each reason once for a large package and keeps short lists as they are", () => {
		const models = ["a", "b", "c", "d", "e"].map((name) => `${name}：请确认发布密级`);
		expect(
			summarizeReadinessIssues(["请返回上一步确认模型所属部门", ...models, "来源 crm.users：匹配到多个已确认来源，请明确选择一个"]),
		).toEqual([
			"请返回上一步确认模型所属部门",
			"请确认发布密级（5 项：a、b、c 等）",
			"来源 crm.users：匹配到多个已确认来源，请明确选择一个",
		]);
		expect(summarizeReadinessIssues(models.slice(0, 3))).toEqual(models.slice(0, 3));
	});
});
