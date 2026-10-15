import { describe, expect, it } from "vitest";
import { buildFileBaseName, buildFileTableBaseName } from "./ingestionFormHelpers";

describe("file access default target table (S10DC-173)", () => {
	it("prefers the server-side readable suggestion", () => {
		expect(buildFileTableBaseName({ originalName: "项目1014.xlsx", suggestedTableName: "project_1014" })).toBe(
			"project_1014",
		);
	});

	it("never reuses the column col_ prefix for table names", () => {
		expect(buildFileTableBaseName({ originalName: "项目1014.xlsx" })).toBe("file_1014");
		expect(buildFileBaseName("预算.csv")).toBe("file");
		expect(buildFileBaseName("budget 2026.csv")).toBe("budget_2026");
	});

	it("ignores an invalid suggestion and falls back to the file name", () => {
		expect(buildFileTableBaseName({ originalName: "budget.csv", suggestedTableName: "  " })).toBe("budget");
	});
});
