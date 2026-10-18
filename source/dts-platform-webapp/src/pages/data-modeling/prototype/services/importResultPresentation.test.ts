import { describe, expect, it } from "vitest";
import type { ModelSpecImportApplyResult } from "@/api/modelSpecImportApi";
import { importResultPresentation, canUndoImportItem } from "./importResultPresentation";
const result = (extra = {}) =>
	({
		status: "SUCCESS",
		summary: { selected: 1, pending: 0, succeeded: 0, created: 0, updated: 0, skipped: 1, failed: 0, blocked: 0 },
		items: [{ status: "SKIPPED", modelSpecId: "model" }],
		...extra,
	}) as ModelSpecImportApplyResult;
describe("import result presentation", () => {
	it("describes unchanged imports and allows opening their existing models", () => {
		const view = importResultPresentation(result());
		expect(view.title).toContain("无需重复导入");
		expect(view.canOpenWorkbench).toBe(true);
		expect(view.description).toContain("不会重新构建");
	});
	it("never offers undo for skipped items", () => {
		expect(canUndoImportItem("SKIPPED")).toBe(false);
		expect(canUndoImportItem("CREATED")).toBe(true);
		expect(canUndoImportItem("UPDATED")).toBe(true);
	});
	it("does not render failure as a successful import", () => {
		expect(importResultPresentation(result({ status: "FAILED", items: [] })).title).toContain("未完成");
		expect(importResultPresentation(result({ status: "FAILED", items: [] })).canOpenWorkbench).toBe(false);
	});
});
