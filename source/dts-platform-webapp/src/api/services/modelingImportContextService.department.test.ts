// @vitest-environment jsdom
import { beforeEach, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	context: vi.fn(),
	plan: vi.fn(),
	list: vi.fn(),
}));
vi.mock("../modelSpecApi", () => ({ getModelSpecCreationContext: mocks.context }));
vi.mock("../warehousePlanApi", () => ({
	getWarehousePlan: mocks.plan,
	listWarehousePlans: mocks.list,
	getWarehousePlanCategories: vi.fn(),
	getWarehousePlanSources: vi.fn(),
}));
import { listModelingImportContexts } from "./modelingImportContextService";

beforeEach(() => {
	vi.resetAllMocks();
	mocks.context.mockResolvedValue({ planId: "finance-public", departmentCode: "1202", writable: true });
	mocks.plan.mockResolvedValue({
		id: "finance-public",
		code: "wp_finance",
		name: "ods_finance_budget",
		ownerDepartmentId: "1202",
		lifecycleStatus: "DRAFT",
	});
	mocks.list.mockResolvedValue([
		{ id: "planning-public", name: "ods_progress_measure_v2", ownerDepartmentId: "1204", lifecycleStatus: "DRAFT" },
		{ id: "finance-public", name: "ods_finance_budget", ownerDepartmentId: "1202", lifecycleStatus: "DRAFT" },
	]);
});
it("uses the selected department context and names the public layer independently of its first source table", async () => {
	await expect(listModelingImportContexts("1202", "财务部")).resolves.toEqual({ writable: true, plans: [
		{ id: "finance-public", code: "wp_finance", name: "财务部" },
	] });
	expect(mocks.context).toHaveBeenCalledOnce();
	expect(mocks.plan).toHaveBeenCalledWith("finance-public");
	expect(mocks.list).not.toHaveBeenCalled();
});
it("keeps an uninitialized department empty instead of adopting another department's legacy context", async () => {
	mocks.context.mockResolvedValue({ planId: null, departmentCode: "1202", writable: true });
	await expect(listModelingImportContexts("1202", "财务部")).resolves.toEqual({ writable: true, plans: [] });
	expect(mocks.list).not.toHaveBeenCalled();
	expect(mocks.plan).not.toHaveBeenCalled();
});
it("propagates a context lookup failure without silently falling back to the first readable plan", async () => {
	const denied = new Error("department lookup denied");
	mocks.context.mockRejectedValue(denied);
	await expect(listModelingImportContexts("1202", "财务部")).rejects.toBe(denied);
	expect(mocks.list).not.toHaveBeenCalled();
});
it("does not offer a read-only department context for importing drafts", async () => {
	mocks.context.mockResolvedValue({ planId: "finance-public", departmentCode: "1202", writable: false });
	await expect(listModelingImportContexts("1202", "财务部")).resolves.toEqual({ writable: false, plans: [] });
	expect(mocks.plan).not.toHaveBeenCalled();
});
it("rejects mismatched public-layer ownership instead of labelling a foreign plan as the current department", async () => {
	mocks.plan.mockResolvedValue({
		id: "finance-public",
		code: "wp_finance",
		ownerDepartmentId: "1204",
		lifecycleStatus: "DRAFT",
	});
	await expect(listModelingImportContexts("1202", "财务部")).rejects.toThrow("数仓规划归属与所选部门不一致");
});
it("does not offer a public layer archived between context lookup and header lookup", async () => {
	mocks.plan.mockResolvedValue({
		id: "finance-public",
		code: "wp_finance",
		ownerDepartmentId: "1202",
		lifecycleStatus: "ARCHIVED",
	});
	await expect(listModelingImportContexts("1202", "财务部")).resolves.toEqual({ writable: false, plans: [] });
});
