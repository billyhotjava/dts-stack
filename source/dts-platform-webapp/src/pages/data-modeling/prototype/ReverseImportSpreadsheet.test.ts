import Papa from "papaparse";
import { describe, expect, it } from "vitest";
import type { DbtArchiveInspection } from "@/api/modelSpecImportApi";
import { exportImportSheet, importImportSheet } from "./ReverseImportSpreadsheet";

const inspection = {
	package: {
		dbt: { projectName: "pm" },
		models: [
			{ dbtUniqueId: "model.pm.fact_budget", name: "fact_budget", columns: [{ name: "id" }], semantics: { modelType: "FACT", layer: "DWD" } },
			{ dbtUniqueId: "model.pm.app_board", name: "=HYPERLINK(\"x\")", columns: [{ name: "id" }], semantics: { modelType: "APPLICATION", layer: "ADS" } },
		],
	},
} as unknown as DbtArchiveInspection;

const context = {
	businessProcesses: [{ id: "bp-1", processId: "BUDGET" }],
	dataMarts: [{ id: "mart-1", code: "PM" }],
	subjectDomains: [{ id: "sub-1", code: "COST" }],
} as never;

const effective = {
	"model.pm.fact_budget": { modelUniqueId: "model.pm.fact_budget", businessName: "预算事实", businessProcessId: "bp-1" },
	"model.pm.app_board": { modelUniqueId: "model.pm.app_board", businessName: "看板" },
};

const edit = (csv: string, change: (rows: Record<string, string>[]) => void) => {
	const parsed = Papa.parse<Record<string, string>>(csv.replace(/^﻿/, ""), { header: true, skipEmptyLines: true });
	change(parsed.data);
	return Papa.unparse(parsed.data);
};

describe("import settings CSV round trip (S106 F2-T03)", () => {
	it("exports codes with a BOM and neutralises formula-like cells", () => {
		const csv = exportImportSheet(inspection, effective, context);
		expect(csv.startsWith("﻿")).toBe(true);
		expect(csv).toContain("BUDGET");
		expect(csv).toContain("'=HYPERLINK");
	});

	it("an unchanged sheet changes nothing", () => {
		const result = importImportSheet(exportImportSheet(inspection, effective, context), inspection, effective, context);
		expect(result).toEqual({ ok: true, changes: {}, changedCells: 0 });
	});

	it("applies only edited cells, resolving codes to the plan's objects", () => {
		const csv = edit(exportImportSheet(inspection, effective, context), (rows) => {
			rows[1].business_name = "项目看板";
			rows[1].data_mart_code = "PM";
			rows[1].subject_domain_code = "COST";
			rows[1].security_level = "secret";
		});
		const result = importImportSheet(csv, inspection, effective, context);
		expect(result.ok).toBe(true);
		if (!result.ok) return;
		expect(Object.keys(result.changes)).toEqual(["model.pm.app_board"]);
		expect(result.changes["model.pm.app_board"]).toMatchObject({ businessName: "项目看板", dataMartId: "mart-1", subjectDomainId: "sub-1" });
		expect(result.changes["model.pm.app_board"].standardBindings?.[0]).toMatchObject({ fieldName: "id", securityLevel: "SECRET" });
		expect(result.changedCells).toBe(4);
	});

	it("rejects the whole sheet and reports every invalid row", () => {
		const csv = edit(exportImportSheet(inspection, effective, context), (rows) => {
			rows[0].layer = "GOLD";
			rows[0].model_name = "renamed";
			rows[1].data_mart_code = "NOPE";
			rows.push({ ...rows[1], unique_id: "model.pm.unknown" });
		});
		const result = importImportSheet(csv, inspection, effective, context);
		expect(result.ok).toBe(false);
		if (result.ok) return;
		expect(result.errors.join("\n")).toContain("第 2 行：model_name 为只读列");
		expect(result.errors.join("\n")).toContain("第 2 行：layer GOLD 无效");
		expect(result.errors.join("\n")).toContain("第 3 行：数据集市编码 NOPE 在当前规划中不存在");
		expect(result.errors.join("\n")).toContain("第 4 行：unique_id model.pm.unknown 不在本次导入包中");
	});
});
