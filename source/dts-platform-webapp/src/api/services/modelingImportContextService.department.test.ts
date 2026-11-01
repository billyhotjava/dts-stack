// @vitest-environment jsdom
import { beforeEach, expect, it, vi } from "vitest";

const mocks = vi.hoisted(() => ({
	context: vi.fn(),
	plan: vi.fn(),
	list: vi.fn(),
	authorization: vi.fn(),
}));
vi.mock("../modelSpecApi", () => ({ getModelSpecCreationContext: mocks.context }));
vi.mock("../modelingAccessApi", () => ({ getModelingAuthorization: mocks.authorization }));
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
	mocks.authorization.mockResolvedValue({
		canModel: true,
		canSelectDepartment: true,
		departmentCode: "1204",
		departments: [
			{ code: "1202", name: "财务部" },
			{ code: "1204", name: "规划部" },
		],
	});
	mocks.list.mockResolvedValue([
		{ id: "planning-public", name: "ods_progress_measure_v2", ownerDepartmentId: "1204", lifecycleStatus: "DRAFT" },
		{ id: "finance-public", name: "ods_finance_budget", ownerDepartmentId: "1202", lifecycleStatus: "DRAFT" },
	]);
});
it("uses the selected department context and names the public layer independently of its first source table", async () => {
	await expect(listModelingImportContexts()).resolves.toEqual([
		{ id: "finance-public", code: "wp_finance", name: "财务部公共层" },
	]);
	expect(mocks.context).toHaveBeenCalledOnce();
	expect(mocks.plan).toHaveBeenCalledWith("finance-public");
	expect(mocks.list).not.toHaveBeenCalled();
});
it("keeps an uninitialized department empty instead of adopting another department's legacy context", async () => {
	mocks.context.mockResolvedValue({ planId: null, departmentCode: "1202", writable: true });
	await expect(listModelingImportContexts()).resolves.toEqual([]);
	expect(mocks.list).not.toHaveBeenCalled();
	expect(mocks.plan).not.toHaveBeenCalled();
});
it("propagates a context lookup failure without silently falling back to the first readable plan", async () => {
	const denied = new Error("department lookup denied");
	mocks.context.mockRejectedValue(denied);
	await expect(listModelingImportContexts()).rejects.toBe(denied);
	expect(mocks.list).not.toHaveBeenCalled();
});
it("does not offer a read-only department context for importing drafts", async () => {
	mocks.context.mockResolvedValue({ planId: "finance-public", departmentCode: "1202", writable: false });
	await expect(listModelingImportContexts()).resolves.toEqual([]);
	expect(mocks.plan).not.toHaveBeenCalled();
});
it("rejects mismatched public-layer ownership instead of labelling a foreign plan as the current department", async () => {
	mocks.plan.mockResolvedValue({
		id: "finance-public",
		code: "wp_finance",
		ownerDepartmentId: "1204",
		lifecycleStatus: "DRAFT",
	});
	await expect(listModelingImportContexts()).rejects.toThrow("部门公共层归属不一致");
});
it("does not offer a public layer archived between context lookup and header lookup", async () => {
	mocks.plan.mockResolvedValue({
		id: "finance-public",
		code: "wp_finance",
		ownerDepartmentId: "1202",
		lifecycleStatus: "ARCHIVED",
	});
	await expect(listModelingImportContexts()).resolves.toEqual([]);
});
