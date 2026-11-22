import { describe, expect, it } from "vitest";
import type { OdsTemplate } from "@/api/odsTemplateApi";
import {
	buildBatchColumnPlans,
	matchFileToOdsTemplates,
	resolveBatchFinalColumns,
} from "./odsTemplateBatchMatcher";
import { alignFileColumnsToOdsTemplate, diffOdsTemplateColumns } from "./odsTemplateColumns";

const budgetTemplate: OdsTemplate = {
	id: "tpl-budget",
	code: "ods_project_budget",
	packageKey: "finance",
	schemaName: "public",
	tableName: "ods_project_budget",
	displayName: "项目预算表",
	revision: 2,
	columns: [
		{ name: "project_code", label: "项目编号", dataType: "varchar", length: 64, nullable: false },
		{ name: "budget_amount", label: "预算金额", dataType: "numeric", precision: 18, scale: 2, nullable: true },
		{ name: "remark", label: "备注", dataType: "text", nullable: true },
		{ name: "_dts_task_id", label: "任务号", dataType: "bigint", nullable: true },
	],
};

describe("odsTemplateColumns & odsTemplateBatchMatcher (F2/S14/T04)", () => {
	it("aligns file columns by field name and Chinese header while excluding _dts_* technical columns", () => {
		const aligned = alignFileColumnsToOdsTemplate(
			[
				{ name: "col_1", label: "项目编号", type: "string" },
				{ name: "budget_amount", label: "金额", type: "string" },
				{ name: "extra_note", label: "补充说明", type: "string" },
			],
			budgetTemplate,
		);
		expect(aligned[0]).toMatchObject({ name: "project_code", type: "varchar(64)", _odsMatched: true });
		expect(aligned[1]).toMatchObject({ name: "budget_amount", type: "numeric(18,2)", _odsMatched: true });
		expect(aligned[2]).toMatchObject({ name: "extra_note", _odsMatched: false });
	});

	it("diffs added columns and widened types while ignoring drops and narrowing", () => {
		const diff = diffOdsTemplateColumns(
			[
				{ name: "project_code", type: "varchar(32)" },
				{ name: "budget_amount", type: "numeric(18,2)" },
				{ name: "legacy_col", type: "text" },
			],
			budgetTemplate,
		);
		expect(diff.hasApplicableChanges).toBe(true);
		expect(diff.addedColumns.map((c) => c.name)).toEqual(["remark"]);
		expect(diff.widenedColumns).toEqual([
			{ name: "project_code", label: "项目编号", beforeType: "varchar(32)", afterType: "varchar(64)" },
		]);
		expect(diff.ignoredChanges.some((c) => c.name === "legacy_col")).toBe(true);
	});

	it("matches Excel files/sheets to ODS templates and handles extra/ignored columns cleanly", () => {
		const match = matchFileToOdsTemplates(
			{ originalName: "2026项目预算表.xlsx", sheetName: "Sheet1" },
			[budgetTemplate],
		);
		expect(match.templateId).toBe("tpl-budget");

		const fileCols = [
			{ name: "c1", label: "项目编号", type: "string" },
			{ name: "c2", label: "自定义扩展列", type: "string" },
			{ name: "c3", label: "待忽略列", type: "string" },
		];
		const { plans, missingRequiredColumns, unmatchedExtraCount } = buildBatchColumnPlans(fileCols, budgetTemplate);
		expect(missingRequiredColumns).toHaveLength(0);
		expect(unmatchedExtraCount).toBe(2);
		expect(plans[0]).toMatchObject({ action: "map", matchedTemplateColumn: "project_code", autoMatched: true });
		expect(plans[1]).toMatchObject({ action: "keep_nullable", autoMatched: false });

		const adjusted = plans.map((plan) => (plan.sourceIndex === 2 ? { ...plan, action: "ignore" as const } : plan));
		const finalCols = resolveBatchFinalColumns(fileCols, adjusted, budgetTemplate);
		expect(finalCols.map((c) => c.name)).toEqual(["project_code", "c2"]);
	});
});
