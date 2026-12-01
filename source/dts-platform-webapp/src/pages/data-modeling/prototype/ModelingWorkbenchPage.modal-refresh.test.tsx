// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { DataModelingRoute } from "../types";
import type { ModelWorkbenchContext } from "./services/modelWorkbenchService";

vi.setConfig({ testTimeout: 20000 });
const mocks = vi.hoisted(() => ({
	loadContext: vi.fn(),
	listPage: vi.fn(),
	summaries: vi.fn(),
	state: "NOT_STARTED",
	total: 46,
}));
vi.mock("./services/modelWorkbenchService", async (original) => ({
	...(await original<typeof import("./services/modelWorkbenchService")>()),
	loadModelWorkbenchContext: mocks.loadContext,
}));
vi.mock("@/api/modelSpecApi", async (original) => ({
	...(await original<typeof import("@/api/modelSpecApi")>()),
	listModelWorkbenchCatalogPage: mocks.listPage,
}));
vi.mock("@/api/modelDeliveryStatusApi", async (original) => ({
	...(await original<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelWorkbenchSummaries: mocks.summaries,
}));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "owner" }) }));
vi.mock("./useModelPlanDepartments", async (importOriginal) => ({
	...(await importOriginal<typeof import("./useModelPlanDepartments")>()),
	useModelPlanDepartments: () => new Map(),
}));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({
		isPending: false,
		isError: false,
		data: {
			canModel: true,
			canReleaseModels: true,
			canSelectDepartment: false,
			departmentCode: "dept-test",
			departments: [{ code: "dept-test", name: "测试部门" }],
		},
	}),
	useModelAccess: (ids: string[]) => ({
		isError: false,
		data: Object.fromEntries(ids.map((id) => [id, { canEdit: true, canManage: true }])),
	}),
}));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./useModelAuthoringSession", () => ({ useModelAuthoringSession: () => ({}) }));
vi.mock("./useConceptDimensionWorkflow", () => ({ useConceptDimensionWorkflow: () => ({}) }));
vi.mock("./useCatalogActions", () => ({ useCatalogActions: () => ({}) }));
vi.mock("./AdvancedDbtWorkspace", () => ({ AdvancedDbtWorkspace: () => null }));
vi.mock("./ModelWorkbenchDialog", () => ({ ModelWorkbenchDialog: () => null }));
vi.mock("./ConceptDimensionRecordDialog", () => ({ ConceptDimensionRecordDialog: () => null }));
vi.mock("./ModelPublishDialog", () => ({
	ModelPublishDialog: ({ onClose, mode }: { onClose: () => void; mode: string }) => (
		<div role="dialog" aria-label={mode}>
			<button type="button" onClick={onClose}>
				关闭弹窗
			</button>
			<button type="button" onClick={onClose}>
				底部关闭
			</button>
		</div>
	),
}));

import { ModelingWorkbenchPage } from "./ModelingWorkbenchPage";

const models = Array.from({ length: 46 }, (_, i) => ({
	id: `model-${i + 1}`,
	name: `Model-${String(i + 1).padStart(2, "0")}`,
	planId: "plan-test",
	domainId: "domain-test",
	modelType: "FACT",
	layer: "DWD",
	status: "DRAFT",
	revision: 1,
	checksum: "checksum",
	compatibilityMode: "CANONICAL",
})) as ModelSpecView[];
const context = {
	planId: "plan-test",
	domains: [{ id: "domain-test", code: "TEST", name: "测试域" }],
	models,
	dimensions: [],
	standards: [],
	dataMarts: [],
	subjectDomains: [],
	warehouseLayers: [],
	sources: [],
	implementationCapabilities: {},
} as unknown as ModelWorkbenchContext;
let container: HTMLDivElement;
let root: Root;
const settle = async () => {
	await act(async () => {
		await new Promise((resolve) => setTimeout(resolve, 30));
	});
};
const click = async (label: string, parent: ParentNode = container) => {
	const button = Array.from(parent.querySelectorAll<HTMLButtonElement>("button")).find(
		(button) => button.textContent?.replace(/\s+/g, "") === label.replace(/\s+/g, ""),
	);
	expect(button, label).toBeDefined();
	await act(async () => button!.click());
	await settle();
};
const change = async (selector: string, value: string) => {
	const input = container.querySelector<HTMLInputElement | HTMLSelectElement>(selector)!;
	await act(async () => {
		const proto = input instanceof HTMLInputElement ? HTMLInputElement.prototype : HTMLSelectElement.prototype;
		Object.getOwnPropertyDescriptor(proto, "value")!.set!.call(input, value);
		input.dispatchEvent(new Event(input instanceof HTMLInputElement ? "input" : "change", { bubbles: true }));
	});
	await settle();
};
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (query: string) => ({
			matches: false,
			media: query,
			onchange: null,
			addListener: () => {},
			removeListener: () => {},
			addEventListener: () => {},
			removeEventListener: () => {},
			dispatchEvent: () => false,
		}),
	});
});
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	mocks.state = "NOT_STARTED";
	mocks.total = 46;
	mocks.loadContext.mockReset().mockResolvedValue(context);
	mocks.listPage
		.mockReset()
		.mockImplementation(async ({ page, size, query }: { page: number; size: number; query?: string }) => {
			const visible = models.slice(0, mocks.total).filter((model) => !query || model.name.includes(query));
			return {
				content: visible.slice(page * size, (page + 1) * size).map((model) => ({
					kind: "MODEL_SPEC",
					id: model.id,
					name: model.name,
					code: "—",
					planId: model.planId,
					domainId: model.domainId,
					objectType: model.modelType,
					layer: model.layer,
					status: model.status,
					revision: model.revision,
				})),
				totalElements: visible.length,
				page,
				size,
				totalPages: Math.ceil(visible.length / size),
			};
		});
	mocks.summaries.mockReset().mockImplementation(async (ids: string[]) =>
		ids.map((id) => ({
			modelSpecId: id,
			modelRevision: 1,
			modelChecksum: "checksum",
			readState: "OK",
			progress: {
				state: mocks.state === "SUCCEEDED" ? "READY" : "NOT_READY",
				reasonCode: mocks.state === "SUCCEEDED" ? "READY" : "MODEL_STRUCTURE_MISSING",
				message: mocks.state === "SUCCEEDED" ? "结构与本次结果已就绪" : "尚未就绪",
				taskId: null,
				executionId: null,
				upstreams: [],
				observedAt: null,
			},
			reasonCode: null,
			build: {
				state: mocks.state,
				reasonCode: null,
				modelSpecId: id,
				modelRevision: 1,
				modelChecksum: "checksum",
				environment: "dev",
				matchesCurrentTarget: true,
			},
			publishedReadState: "OK",
			published: null,
		})),
	);
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});
const render = async () => {
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "测试" } as DataModelingRoute} /> }],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	await settle();
};
const page = () => container.querySelector(".ant-pagination-item-active")?.textContent;
const fourth = async () => {
	await act(async () => (container.querySelector(".ant-pagination-item-4") as HTMLElement).click());
	await settle();
	expect(page()).toBe("4");
};
const row = () =>
	Array.from(container.querySelectorAll("tbody tr")).find((row) => row.textContent?.includes("Model-31"))!;

it.each([
	["批量部署结构（1）", "关闭弹窗"],
	["批量部署结构（1）", "底部关闭"],
])("%s / %s preserves page, filters and selection while refreshing current results", async (action, close) => {
	await render();
	await change('[aria-label="搜索模型列表"]', "Model");
	await change('[aria-label="按数据域筛选"]', "domain-test");
	await fourth();
	await act(async () => (row().querySelector('input[type="checkbox"]') as HTMLInputElement).click());
	await settle();
	expect(container.textContent).toContain("批量部署结构（1）");
	const count = mocks.summaries.mock.calls.length;
	await click(action);
	await click("确认进入结构部署（1）", document.body);
	expect(container.querySelector('[role="dialog"]')).not.toBeNull();
	mocks.state = "SUCCEEDED";
	await click(close);
	expect(page()).toBe("4");
	expect(row().textContent).toContain("已就绪");
	expect((container.querySelector('[aria-label="搜索模型列表"]') as HTMLInputElement).value).toBe("Model");
	expect((container.querySelector('[aria-label="按数据域筛选"]') as HTMLSelectElement).value).toBe("domain-test");
	expect(container.textContent).toContain("批量部署结构（1）");
	expect((row().querySelector('input[type="checkbox"]') as HTMLInputElement).checked).toBe(true);
	expect(mocks.listPage).toHaveBeenLastCalledWith(
		expect.objectContaining({ page: 3, query: "Model", domainId: "domain-test" }),
	);
	expect(mocks.summaries.mock.calls.length).toBeGreaterThan(count);
	expect(mocks.summaries.mock.calls.at(-1)![0]).toEqual(models.slice(30, 40).map((model) => model.id));
});
it("returns to the last valid page when refreshed data removes the original page", async () => {
	await render();
	await fourth();
	await act(async () => (row().querySelector('input[type="checkbox"]') as HTMLInputElement).click());
	await settle();
	await click("批量部署结构（1）");
	await click("确认进入结构部署（1）", document.body);
	mocks.total = 21;
	await click("底部关闭");
	await settle();
	expect(page()).toBe("3");
	expect(container.textContent).toContain("Model-21");
	expect(mocks.listPage).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }));
});
it("still resets paging when the user changes search conditions", async () => {
	await render();
	await fourth();
	await change('[aria-label="搜索模型列表"]', "Model-01");
	expect(page()).toBe("1");
	expect(container.textContent).toContain("Model-01");
	expect(container.textContent).not.toContain("Model-31");
});

it("queries all visible plans even when a default creation plan exists", async () => {
	await render();
	expect(mocks.listPage).toHaveBeenCalledWith(expect.objectContaining({ planId: undefined, domainId: undefined }));
});
