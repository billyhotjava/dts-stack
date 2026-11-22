// @vitest-environment jsdom
import { act, type ReactNode } from "react";
import { createRoot, type Root } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { DataModelingRoute } from "../types";
import type { ModelingWorkbenchEditorProps } from "./ModelingWorkbenchEditor";
import type { ModelWorkbenchCatalogListProps } from "./ModelWorkbenchCatalogList";
import type { ModelWorkbenchContext } from "./services/modelWorkbenchService";

const mocks = vi.hoisted(() => ({ loadContext: vi.fn() }));
vi.mock("./services/modelWorkbenchService", async (importOriginal) => ({
	...(await importOriginal<typeof import("./services/modelWorkbenchService")>()),
	loadModelWorkbenchContext: mocks.loadContext,
}));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "test-owner" }) }));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({
		isPending: false,
		isError: false,
		data: {
			canModel: true, canReleaseModels: true,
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
vi.mock("./ModelAccessDrawer", () => ({ ModelAccessDrawer: () => null }));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./useModelAuthoringSession", () => ({ useModelAuthoringSession: () => ({}) }));
vi.mock("./useConceptDimensionWorkflow", () => ({ useConceptDimensionWorkflow: () => ({}) }));
vi.mock("./useCatalogActions", () => ({ useCatalogActions: () => ({}) }));
vi.mock("./AdvancedDbtWorkspace", () => ({ AdvancedDbtWorkspace: () => null }));
vi.mock("./ModelWorkbenchDialog", () => ({ ModelWorkbenchDialog: () => null }));
vi.mock("./ConceptDimensionRecordDialog", () => ({ ConceptDimensionRecordDialog: () => null }));
vi.mock("./ModelPublishDialog", () => ({ ModelPublishDialog: () => null }));
vi.mock("./ModelWizardFrame", () => ({ ModelWizardFrame: ({ children }: { children: ReactNode }) => children }));
vi.mock("./ModelingWorkbenchEditor", () => ({
	ModelingWorkbenchEditor: ({ draft, definitionOnly }: ModelingWorkbenchEditorProps) => (
		<section data-model-kind={draft.createKind} data-definition={String(definitionOnly)}>
			{draft.domainId}
		</section>
	),
}));
vi.mock("./ModelWorkbenchCatalogList", async () => {
	const { ModelWorkbenchCreateMenu } = await import("./ModelWorkbenchCreateMenu");
	return {
		ModelWorkbenchCatalogList: ({ onCreate, domains, detailsReady = true }: ModelWorkbenchCatalogListProps) => (
			<ModelWorkbenchCreateMenu categoryRoots={domains} saving={!detailsReady} onCreate={onCreate} />
		),
	};
});

import { ModelingWorkbenchPage } from "./ModelingWorkbenchPage";

const context: ModelWorkbenchContext = {
	planId: "plan-test",
	domains: [],
	models: [],
	dimensions: [],
	standards: [],
	dataMarts: [],
	subjectDomains: [],
	warehouseLayers: [],
	sources: [],
	implementationCapabilities: {
		adapter: "postgres",
		inputModesByModelType: {
			DIMENSION: ["PHYSICAL_ASSET", "GENERATED"],
			FACT: ["PHYSICAL_ASSET", "UPSTREAM_MODEL"],
			SUMMARY: ["UPSTREAM_MODEL"],
			APPLICATION: ["UPSTREAM_MODEL"],
		},
		loadStrategies: ["FULL"],
		materializationsByLoadStrategy: { FULL: ["table"] },
		settingKeys: [],
		partitionFieldsSupported: false,
		incrementalKeyRequired: true,
	},
};
let container: HTMLDivElement;
let root: Root;
beforeEach(() => {
    for(const key of Object.keys(localStorage))if(key.startsWith("dts.modeling.tabs.v1:"))localStorage.removeItem(key);
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	mocks.loadContext.mockReset().mockResolvedValue(context);
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(() => {
	act(() => root.unmount());
	container.remove();
});

it.each([
	["创建明细表", "fact"],
	["创建汇总表", "summary"],
	["创建维度表", "dimension-table"],
	["创建应用表", "application"],
])("%s keeps its new draft when the wizard query changes", async (label, kind) => {
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "模型测试" } as DataModelingRoute} /> }],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	const button = Array.from(container.querySelectorAll("button")).find((item) => item.textContent === label);
	expect(button).toBeDefined();
	await act(async () => button!.click());
	expect(new URLSearchParams(router.state.location.search).get("step")).toBe("definition");
    expect(new URLSearchParams(router.state.location.search).get("view")).toBe("visual");
	expect(container.querySelector("[data-model-kind]")?.getAttribute("data-model-kind")).toBe(kind);
	expect(container.querySelector('[data-definition="true"]')).not.toBeNull();
	expect(mocks.loadContext).toHaveBeenCalledOnce();
	await act(async () => router.navigate("/model?step=definition&view=visual&environment=test"));
	expect(container.querySelector("[data-model-kind]")?.getAttribute("data-model-kind")).toBe(kind);
	expect(mocks.loadContext).toHaveBeenCalledOnce();
});

it("retires legacy shared dimension deep links and clears dimensionDefinitionId from the URL", async () => {
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "模型测试" } as DataModelingRoute} /> }],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	await act(async () => router.navigate("/model?dimensionDefinitionId=dimension-existing"));
	expect(new URLSearchParams(router.state.location.search).get("dimensionDefinitionId")).toBeNull();
	expect(container.querySelectorAll('[role="tab"]')).toHaveLength(1);
	expect(container.textContent).toContain("创建维度表");
});

it("creates a draft directly under the first available top-level data domain without requiring a business category selector", async () => {
	const domains = [
		{ id: "top-domain-id", code: "FIN", name: "财务域", parentCode: null },
		{ id: "child-domain-id", code: "BUDGET", name: "预算域", parentCode: "FIN" },
	];
	mocks.loadContext.mockResolvedValue({ ...context, domains });
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "测试" } as DataModelingRoute} /> }],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.querySelector('select[aria-label="请选择业务分类"]')).toBeNull();
	await act(async () =>
		Array.from(container.querySelectorAll("button"))
			.find((button) => button.textContent === "创建明细表")!
			.click(),
	);
	expect(container.querySelector("[data-model-kind]")?.textContent).toBe("top-domain-id");
});

it.each(["top-domain-id", "child-domain-id"])("keeps the data domain %s selected in the creation link", async (domainId) => {
	const domains = [
		{ id: "top-domain-id", code: "FIN", name: "财务域", parentCode: null },
		{ id: "child-domain-id", code: "BUDGET", name: "预算域", parentCode: "FIN" },
	];
	mocks.loadContext.mockResolvedValue({ ...context, domains });
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "测试" } as DataModelingRoute} /> }],
		{ initialEntries: [`/model?createKind=fact&categoryId=${domainId}&step=definition&view=visual`] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.querySelector("[data-model-kind]")?.textContent).toBe(domainId);
});

it("shows the catalog before editor options arrive and then enables creation", async () => {
	let finish!: (value: ModelWorkbenchContext) => void;
	mocks.loadContext.mockImplementation((ready) => {
		ready({ domains: [], models: [], dimensions: [] });
		return new Promise((resolve) => {
			finish = resolve;
		});
	});
	const router = createMemoryRouter(
		[{ path: "/model", element: <ModelingWorkbenchPage route={{ description: "模型测试" } as DataModelingRoute} /> }],
		{ initialEntries: ["/model"] },
	);
	await act(async () => root.render(<RouterProvider router={router} />));
	const button = () =>
		Array.from(container.querySelectorAll("button")).find((item) => item.textContent === "创建明细表");
	expect(button()).toBeDefined();
	expect(button()?.disabled).toBe(true);
	await act(async () => finish(context));
	expect(button()?.disabled).toBe(false);
});
