import { describe, expect, it } from "vitest";
import type { ModelSpecImportPreview } from "@/api/modelSpecImportApi";
import {
	changeSummaryLines,
	fieldResolutionRequests,
	fieldResolutionsChanged,
	fieldResolutionsFromPreview,
	governanceConflictLabel,
	governanceValue,
	importedModelIdsForBuild,
	isReviewableAction,
} from "./ReverseImportChangeSummary";

describe("re-import change summary (S106 F5-T01)", () => {
	it("describes attribute, field and implementation changes in Chinese", () => {
		expect(
			changeSummaryLines({
				attributes: ["layer", "businessProcessId"],
				fieldsAdded: ["currency"],
				fieldsRemoved: ["legacy"],
				fieldTypesChanged: [{ name: "amount", from: "numeric", to: "numeric(18,2)" }],
				fieldsOtherwiseChanged: ["note"],
				implementationChanged: true,
			}),
		).toEqual([
			"属性：分层、业务过程",
			"新增字段：currency",
			"删除字段：legacy",
			"类型变化：amount numeric→numeric(18,2)",
			"字段说明或角色变化：note",
			"加工逻辑（SQL、宏或配置）已变化",
		]);
	});

	it("shows nothing for unchanged models and hides only SKIP when filtering", () => {
		expect(changeSummaryLines(null)).toEqual([]);
		expect(isReviewableAction("SKIP")).toBe(false);
		expect(["CREATE", "UPDATE", "CONFLICT", "BLOCKED"].every(isReviewableAction)).toBe(true);
	});

	it("hands only created or updated models to the batch build (S106 F6-T01)", () => {
		expect(
			importedModelIdsForBuild([
				{ status: "CREATED", modelSpecId: "m1" },
				{ status: "UPDATED", modelSpecId: "m2" },
				{ status: "UPDATED", modelSpecId: "m2" },
				{ status: "SKIPPED", modelSpecId: "m3" },
				{ status: "FAILED", modelSpecId: null },
				{ status: "CREATED", modelSpecId: null },
			]),
		).toEqual(["m1", "m2"]);
	});
});

describe("governance field conflicts (S106 F5-T02)", () => {
	const preview = {
		items: [
			{
				dbtUniqueId: "model.pm.fact_budget",
				changeSummary: {
					attributes: [],
					fieldsAdded: [],
					fieldsRemoved: [],
					fieldTypesChanged: [],
					fieldsOtherwiseChanged: [],
					implementationChanged: false,
					governanceConflicts: [
						{ path: "businessName", current: "平台", incoming: "包", resolution: "KEEP_CURRENT" as const },
						{
							path: "fields.amount.displayName",
							current: "金额",
							incoming: "金额（万元）",
							resolution: "ACCEPT_INCOMING" as const,
						},
					],
				},
			},
		],
	} as unknown as ModelSpecImportPreview;

	it("labels paths and restores the choices a preview was computed with", () => {
		expect(governanceConflictLabel("fields.amount.displayName")).toBe("字段 amount 的显示名");
		expect(governanceConflictLabel("businessName")).toBe("业务名称");
		expect(governanceValue(null)).toBe("（空）");
		const restored = fieldResolutionsFromPreview(preview);
		expect(restored).toEqual({
			"model.pm.fact_budget": { businessName: "KEEP_CURRENT", "fields.amount.displayName": "ACCEPT_INCOMING" },
		});
		expect(fieldResolutionRequests(restored)).toEqual([
			{ dbtUniqueId: "model.pm.fact_budget", path: "businessName", resolution: "KEEP_CURRENT" },
			{ dbtUniqueId: "model.pm.fact_budget", path: "fields.amount.displayName", resolution: "ACCEPT_INCOMING" },
		]);
	});

	it("asks for a new preview only when a choice differs from the computed one", () => {
		const restored = fieldResolutionsFromPreview(preview);
		expect(fieldResolutionsChanged(preview, restored)).toBe(false);
		expect(
			fieldResolutionsChanged(preview, {
				...restored,
				"model.pm.fact_budget": { ...restored["model.pm.fact_budget"], businessName: "ACCEPT_INCOMING" },
			}),
		).toBe(true);
	});
});

describe("downstream impact line (S106 F5-T01)", () => {
	it("names dependants in the plan, counts published ones and others elsewhere", () => {
		const lines = changeSummaryLines({
			attributes: [],
			fieldsAdded: [],
			fieldsRemoved: ["amount"],
			fieldTypesChanged: [],
			fieldsOtherwiseChanged: [],
			implementationChanged: false,
			downstream: {
				models: [
					{ modelSpecId: "m1", name: "dws_budget", status: "PUBLISHED" },
					{ modelSpecId: "m2", name: "ads_board", status: "DRAFT" },
				],
				total: 3,
				otherPlans: 1,
			},
		});
		expect(lines).toContain(
			"下游可能受影响：3 个模型依赖本模型（dws_budget、ads_board），其中已发布 1 个，另有 1 个在其他规划",
		);
	});
});
