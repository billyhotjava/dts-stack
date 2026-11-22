import { describe, expect, it } from "vitest";
import { buildFileBaseName, buildFileTableBaseName } from "./ingestionFormHelpers";

describe("file access default target table (S10DC-173 / F2-S14-T03)", () => {
	it("prefers the server-side readable suggestion", () => {
		expect(buildFileTableBaseName({ originalName: "项目1014.xlsx", suggestedTableName: "project_1014" })).toBe(
			"project_1014",
		);
	});

	it("never reuses the column col_ prefix and hashes pure Chinese names deterministically", () => {
		expect(buildFileTableBaseName({ originalName: "项目1014.xlsx" })).toBe("file_1014");
		const budgetName = buildFileBaseName("预算.csv");
		const costName = buildFileBaseName("成本.csv");
		expect(budgetName).toMatch(/^file_[0-9a-f]{4}$/);
		expect(costName).toMatch(/^file_[0-9a-f]{4}$/);
		expect(budgetName).toBe(buildFileBaseName("预算.xlsx"));
		expect(budgetName).not.toBe(costName);
		expect(budgetName).not.toBe("file");
		expect(buildFileBaseName("budget 2026.csv")).toBe("budget_2026");
	});

	it("ignores an invalid suggestion and falls back to the file name", () => {
		expect(buildFileTableBaseName({ originalName: "budget.csv", suggestedTableName: "  " })).toBe("budget");
	});
});
