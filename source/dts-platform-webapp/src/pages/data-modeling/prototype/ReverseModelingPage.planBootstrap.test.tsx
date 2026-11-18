// @vitest-environment jsdom
import { act } from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createRoot, type Root } from "react-dom/client";
import { MemoryRouter } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { selectModelingDepartment } from "@/api/modelingAccessApi";
import { ReverseModelingPage } from "./ReverseModelingPage";

const mocks = vi.hoisted(() => ({
	authorization: vi.fn(), context: vi.fn(), initialize: vi.fn(), plan: vi.fn(), submit: vi.fn(),
}));
vi.mock("./useModelingAccess", () => ({ useModelingAuthorization: mocks.authorization }));
vi.mock("@/api/modelSpecApi", () => ({
	getModelSpecCreationContext: mocks.context, initializeModelSpecCreationContext: mocks.initialize,
}));
vi.mock("@/api/warehousePlanApi", () => ({ getWarehousePlan: mocks.plan }));
vi.mock("@/api/modelImportInspectionJobsApi", () => ({
	listImportInspections: vi.fn().mockResolvedValue([]), submitImportInspection: mocks.submit,
}));
vi.mock("@/api/modelSpecImportApi", () => ({
	listMyModelSpecImportPreviewJobs: vi.fn().mockResolvedValue([]),
	getModelSpecImportKeyMappings: vi.fn().mockResolvedValue([]),
	isApplyOutcomeUnknown: () => false,
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./ReverseImportOfflineKit", () => ({ ReverseImportOfflineKit: () => null }));
vi.mock("./ReverseModelingInspectionSteps", () => ({
	ConfirmStep: () => null,
	StrategyStep: ({ onArchive }: { onArchive: (file: File) => void }) => (
		<button type="button" onClick={() => onArchive(new File(["zip"], "eqp.zip"))}>
			选择 ZIP
		</button>
	),
	previewReadinessIssues: () => [],
	applyModelSecurityLevel: (value: unknown) => value,
	modelSecurityLevel: () => "",
}));
let host: HTMLDivElement;
let root: Root;
const button = (label: string) =>
	Array.from(host.querySelectorAll("button")).find((item) => item.textContent?.trim() === label) as
		| HTMLButtonElement
		| undefined;
const click = async (label: string) => {
	const target = button(label);
	expect(target, `button ${label}`).toBeDefined();
	await act(async () => target?.click());
};

const authorization = {
	canModel: true, canSelectDepartment: true, departmentCode: "A",
	departments: [{ code: "A", name: "规划部" }, { code: "B", name: "财务部" }],
};
let client: QueryClient;
const open = async () => {
	await act(async () => root.render(<QueryClientProvider client={client}><MemoryRouter>
		<ReverseModelingPage route={{ workspace: "dimensions", view: "reverse", title: "逆向建模", description: "" }} />
	</MemoryRouter></QueryClientProvider>));
	await click("快速开始");
	await click("选择 ZIP");
};
const select = async (code: string) => {
	const field = host.querySelector<HTMLSelectElement>('#reverse-import-department')!;
	await act(async () => { field.value = code; field.dispatchEvent(new Event("change", { bubbles: true })); });
};
const ready = () => vi.waitFor(() => expect(button("开始识别")?.disabled).toBe(false));

beforeEach(() => {
	vi.clearAllMocks();
	selectModelingDepartment("");
	mocks.authorization.mockReturnValue({ data: authorization });
	mocks.context.mockImplementation(async (code) => ({ departmentCode: code, writable: true, planId: null }));
	mocks.initialize.mockImplementation(async (code) => ({ departmentCode: code, writable: true, planId: "plan-" + code }));
	mocks.plan.mockImplementation(async (id) => ({ id, code: id, ownerDepartmentId: id.slice(5), lifecycleStatus: "DRAFT" }));
	// Stop after submission: this suite checks the boundary before background polling.
	mocks.submit.mockRejectedValue(new Error("识别服务暂不可用"));
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
	host = document.createElement("div");
	document.body.append(host);
	root = createRoot(host);
});
afterEach(async () => {
	await act(async () => root.unmount());
	client.clear();
	host.remove();
});

it("waits for an institute user to select a department and initializes once on start", async () => {
	await open();
	expect(host.textContent).toContain("请选择模型所属部门");
	expect(host.textContent).not.toContain("读取失败");
	expect(button("创建部门公共层")).toBeUndefined();
	expect(mocks.context).not.toHaveBeenCalled();
	expect(button("开始识别")?.disabled).toBe(true);
	await select("B");
	await ready();
	expect(mocks.context).toHaveBeenCalledWith("B");
	expect(mocks.initialize).not.toHaveBeenCalled();
	await click("开始识别");
	expect(mocks.initialize).toHaveBeenCalledWith("B");
	expect(mocks.submit).toHaveBeenCalledWith("plan-B", expect.any(File));
	await click("开始识别");
	expect(mocks.initialize).toHaveBeenCalledTimes(1);
});

it("uses the department user's existing plan without initialization", async () => {
	mocks.authorization.mockReturnValue({ data: { ...authorization, canSelectDepartment: false } });
	mocks.context.mockResolvedValue({ departmentCode: "A", writable: true, planId: "plan-A" });
	await open();
	await ready();
	expect(host.querySelector('#reverse-import-department')).toBeNull();
	await click("开始识别");
	expect(mocks.context).toHaveBeenCalledWith("A");
	expect(mocks.initialize).not.toHaveBeenCalled();
	expect(mocks.submit).toHaveBeenCalledWith("plan-A", expect.any(File));
});

it("explains missing department membership before loading the context", async () => {
	mocks.authorization.mockReturnValue({ data: { ...authorization, canSelectDepartment: false, departmentCode: "" } });
	await open();
	expect(host.textContent).toContain("账号尚未关联部门");
	expect(mocks.context).not.toHaveBeenCalled();
	expect(button("开始识别")?.disabled).toBe(true);
});

it.each(["readonly", "unavailable"])("blocks inspection when the department context is %s", async (kind) => {
	if (kind === "readonly") mocks.context.mockResolvedValue({ departmentCode: "B", writable: false, planId: "plan-B" });
	else mocks.context.mockRejectedValue({ response: { status: 503 } });
	await open();
	await select("B");
	await vi.waitFor(() => expect(host.textContent).toContain(kind === "readonly" ? "只读" : "读取失败"));
	expect(button("开始识别")?.disabled).toBe(true);
	expect(mocks.initialize).not.toHaveBeenCalled();
	expect(mocks.submit).not.toHaveBeenCalled();
});

it("ignores a late context response after switching departments", async () => {
	let finishA!: (context: unknown) => void;
	mocks.context.mockImplementation((code) => code === "A" ? new Promise((resolve) => { finishA = resolve; })
		: Promise.resolve({ departmentCode: "B", writable: true, planId: "plan-B" }));
	await open();
	await select("A");
	await select("B");
	await ready();
	await act(async () => finishA({ departmentCode: "A", writable: true, planId: "plan-A" }));
	await click("开始识别");
	expect(mocks.submit).toHaveBeenCalledWith("plan-B", expect.any(File));
	expect(mocks.initialize).not.toHaveBeenCalled();
});

it("does not submit the ZIP if initialization finds that the plan became read-only", async () => {
	mocks.initialize.mockResolvedValue({ departmentCode: "B", writable: false, planId: "plan-B" });
	await open();
	await select("B");
	await ready();
	await click("开始识别");
	await vi.waitFor(() => expect(button("开始识别")?.disabled).toBe(true));
	expect(host.textContent).toContain("只读");
	expect(mocks.submit).not.toHaveBeenCalled();
});

it.each(["forbidden", "unavailable"])("explains why authorization is %s without reading plans", async (kind) => {
	mocks.authorization.mockReturnValue(kind === "unavailable"
		? { isError: true } : { data: { ...authorization, canModel: false } });
	await open();
	expect(host.textContent).toContain(kind === "unavailable" ? "建模部门权限读取失败" : "当前账号没有建模权限");
	expect(mocks.context).not.toHaveBeenCalled();
	expect(button("开始识别")?.disabled).toBe(true);
});
