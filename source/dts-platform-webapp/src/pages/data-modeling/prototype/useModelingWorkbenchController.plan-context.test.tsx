// @vitest-environment jsdom
import { act, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { createMemoryRouter, RouterProvider } from "react-router";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import type { WarehousePlanSourceBindingView } from "@/api/warehousePlanApi";
import type { ModelWorkbenchContext } from "./services/modelWorkbenchService";

const mocks = vi.hoisted(() => ({
	loadContext: vi.fn(),
	loadDraft: vi.fn(),
	sources: vi.fn(),
	catalogReload: null as (() => Promise<void>) | null,
	authoringReload: null as ((modelId: string) => Promise<void>) | null,
}));
vi.mock("./services/modelWorkbenchService", async (original) => ({
	...(await original<typeof import("./services/modelWorkbenchService")>()),
	loadModelWorkbenchContext: mocks.loadContext,
	loadModelWorkbenchDraft: mocks.loadDraft,
}));
vi.mock("@/api/services/modelingImportContextService", async (original) => ({
	...(await original<typeof import("@/api/services/modelingImportContextService")>()),
	collectCurrentWarehousePlanSources: mocks.sources,
}));
vi.mock("@/store/userStore", () => ({ useUserInfo: () => ({ id: "owner" }) }));
vi.mock("./useModelingAccess", () => ({ useModelAccess: (ids: string[]) => ({
	isError: false, data: Object.fromEntries(ids.map(id => [id, { canEdit: true }]))
}) }));
vi.mock("./useDataModelingMenuGrant", () => ({ useDataModelingMenuGrant: () => true }));
vi.mock("./useModelAuthoringSession", () => ({
	useModelAuthoringSession: ({ loadWorkbench }: { loadWorkbench: (modelId: string) => Promise<void> }) => {
		mocks.authoringReload = loadWorkbench;
		return {};
	},
}));
vi.mock("./useConceptDimensionWorkflow", () => ({ useConceptDimensionWorkflow: () => ({}) }));
vi.mock("./useCatalogActions", () => ({ useCatalogActions: (options: { reload: () => Promise<void> }) => {
    mocks.catalogReload = options.reload;
    return {};
} }));

import { emptyModelDraft } from "./services/modelWorkbenchService";
import { useModelingWorkbenchController } from "./useModelingWorkbenchController";
import { ModelWorkbenchTabScope, type WorkbenchTabScopeValue } from "./ModelWorkbenchTabScope";

const source = (planId: string, suffix = "") => ({ bindingId: `${planId}-source${suffix}` }) as WarehousePlanSourceBindingView;
const model = (id: string, planId: string) => ({
	id, planId, name: id, modelType: "FACT", layer: "DWD", status: "DRAFT", revision: 1,
	checksum: id, contractVersion: 2, compatibilityMode: "CANONICAL", fields: [], standardBindings: [],
	sourceRefs: [], dependsOn: [], dimensionRefs: [],
}) as unknown as ModelSpecView;
const foreign = model("foreign", "plan-b"), another = model("another", "plan-c");
const base = {
	planId: "plan-a", domains: [], models: [foreign, another], dimensions: [], standards: [],
	dataMarts: [], subjectDomains: [], warehouseLayers: [], sources: [source("plan-a")],
	implementationCapabilities: {
		adapter: "postgres", inputModesByModelType: { FACT: ["PHYSICAL_ASSET", "UPSTREAM_MODEL"] },
		materializationsByLoadStrategy: { FULL: ["table"] }, loadStrategies: ["FULL"],
		settingKeys: [], partitionFieldsSupported: false, incrementalKeyRequired: true,
	},
} as unknown as ModelWorkbenchContext;
let latest: ReturnType<typeof useModelingWorkbenchController>;
function Probe() {
	const value = useModelingWorkbenchController(); latest = value;
	return <output data-plan={value.context?.planId} data-model={value.draft?.base?.id || ""}>
		{value.context?.sources.map(item => item.bindingId).join(",")}
	</output>;
}
let container: HTMLDivElement, root: Root;
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	mocks.loadContext.mockReset().mockResolvedValue(base);
	mocks.sources.mockReset().mockImplementation(async (planId: string) => [source(planId)]);
	mocks.loadDraft.mockReset().mockImplementation(async (selected: ModelSpecView) => ({
		...emptyModelDraft("fact", base), base: selected, planId: selected.planId, name: selected.name,
	}));
	container = document.createElement("div"); document.body.append(container); root = createRoot(container);
});
afterEach(() => { act(() => root.unmount()); container.remove(); });
async function mount(query = "") {
	const router = createMemoryRouter([{ path: "/model", element: <Probe /> }], { initialEntries: ["/model" + query] });
	await act(async () => root.render(<RouterProvider router={router} />));
	return router;
}
it("loads a deep-linked model's own source inventory", async () => {
	await mount("?modelSpecId=foreign");
	expect(mocks.sources).toHaveBeenCalledWith("plan-b");
	expect(container.querySelector("output")?.dataset.plan).toBe("plan-b");
	expect(container.textContent).toBe("plan-b-source");
});
it("opens a foreign-plan model without using the selected department's sources", async () => {
	await mount();
	await act(async () => latest.chooseModel(foreign));
	expect(container.querySelector("output")?.dataset.model).toBe("foreign");
	expect(container.textContent).toBe("plan-b-source");
});
it("keeps the default source context when creating after a foreign-plan edit", async () => {
	await mount(); await act(async () => latest.chooseModel(foreign));
	await act(async () => latest.setEditorSources([source("plan-b", "-registered")], "plan-b"));
	expect(container.textContent).toBe("plan-b-source-registered");
	await act(async () => latest.returnToList());
	await act(async () => latest.createModel("fact", ""));
	expect(latest.draft && "planId" in latest.draft && latest.draft.planId).toBe("");
	expect(container.querySelector("output")?.dataset.plan).toBe("plan-a");
	expect(container.textContent).toBe("plan-a-source");
});
it("does not replace a newer model's inventory with a late source request", async () => {
	const pending: Array<(value: WarehousePlanSourceBindingView[]) => void> = [];
	mocks.sources.mockImplementation((planId: string) => planId === "plan-b"
		? new Promise(resolve => { pending.push(resolve); }) : Promise.resolve([source(planId)]));
	await mount();
	let first!: Promise<void>;
	await act(async () => { first = latest.chooseModel(foreign); });
	await act(async () => latest.chooseModel(another));
	await act(async () => { pending.forEach(finish => finish([source("plan-b")])); await first; });
	expect(container.querySelector("output")?.dataset.model).toBe("another");
	expect(container.textContent).toBe("plan-c-source");
});
it("refreshes references for the model's plan rather than the default plan", async () => {
	await mount("?modelSpecId=foreign");
	mocks.sources.mockResolvedValue([source("plan-b", "-new")]);
	await act(async () => latest.refreshReferences());
	expect(mocks.sources).toHaveBeenLastCalledWith("plan-b");
	expect(container.textContent).toBe("plan-b-source-new");
});
it("shows source-load failure and never presents default-plan sources for the foreign model", async () => {
	mocks.sources.mockRejectedValue(new Error("inventory unavailable"));
	await mount("?modelSpecId=foreign");
	expect(latest.failure).not.toBeNull();
	expect(container.querySelector("output")?.dataset.plan).toBe("plan-b");
	expect(container.textContent).toBe("");
});
it("keeps the fully loaded draft when only the model plan's sources fail", async () => {
	mocks.sources.mockRejectedValue(new Error("inventory unavailable"));
	mocks.loadDraft.mockImplementation(async (selected: ModelSpecView) => ({
		...emptyModelDraft("fact", base), base: selected, planId: selected.planId, name: "完整草稿",
	}));
	await mount();
	await act(async () => latest.chooseModel(foreign));
	expect(latest.draft && "name" in latest.draft && latest.draft.name).toBe("完整草稿");
	expect(latest.failure?.message).toBe("该模型所属规划的来源列表读取失败，来源下拉暂时为空，刷新后可重试。");
});

it("loads sources when opening another model in a tab scope", async () => {
	function TabProbe() {
		const [params, setParams] = useState(new URLSearchParams("modelSpecId=foreign"));
		const scope = {
			active: true,
			params,
			setParams: (next: URLSearchParams | ((current: URLSearchParams) => URLSearchParams)) =>
				setParams(current => typeof next === "function" ? next(current) : next),
			openModel: (id: string) => setParams(new URLSearchParams({ modelSpecId: id })),
			openDimension: vi.fn(), create: vi.fn(), directory: vi.fn(), register: vi.fn(), unregister: vi.fn(),
			loadContext: mocks.loadContext, invalidateContext: vi.fn(),
		} as unknown as WorkbenchTabScopeValue;
		return <ModelWorkbenchTabScope.Provider value={scope}><Probe /></ModelWorkbenchTabScope.Provider>;
	}
	const router = createMemoryRouter([{ path: "/model", element: <TabProbe /> }], { initialEntries: ["/model"] });
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(container.textContent).toBe("plan-b-source");
	await act(async () => latest.chooseModel(another));
	expect(container.querySelector("output")?.dataset.model).toBe("another");
	expect(container.textContent).toBe("plan-c-source");
});

it("reloads the committed model version instead of reusing the tab context", async () => {
	const committed = { ...foreign, revision: 2, checksum: "committed" };
	const invalidateContext = vi.fn(() => mocks.loadContext.mockResolvedValue({ ...base, models: [committed, another] }));
	const scope = {
		active: true,
		params: new URLSearchParams("modelSpecId=foreign"),
		setParams: vi.fn(),
		loadContext: mocks.loadContext,
		invalidateContext,
		register: vi.fn(),
		unregister: vi.fn(),
	} as unknown as WorkbenchTabScopeValue;
	const router = createMemoryRouter([{
		path: "/model",
		element: <ModelWorkbenchTabScope.Provider value={scope}><Probe /></ModelWorkbenchTabScope.Provider>,
	}], { initialEntries: ["/model"] });
	await act(async () => root.render(<RouterProvider router={router} />));
	expect(latest.selectedModel?.revision).toBe(1);
	await act(async () => mocks.authoringReload?.("foreign"));
	expect(invalidateContext).toHaveBeenCalledOnce();
	expect(latest.selectedModel).toBe(committed);
});

it("keeps a newly initialized public source plan as the default for later creation", async () => {
	mocks.loadContext.mockResolvedValue({ ...base, planId: "", sources: [] });
	await mount();
	await act(async () => latest.createModel("fact", ""));
	await act(async () => latest.setEditorSources([source("new-plan")], "new-plan"));
	await act(async () => latest.returnToList());
	await act(async () => latest.createModel("fact", ""));
	expect(container.querySelector("output")?.dataset.plan).toBe("new-plan");
	expect(container.textContent).toBe("new-plan-source");
});

it("does not initialize the default source plan from an existing foreign-plan model", async () => {
	mocks.loadContext.mockResolvedValue({ ...base, planId: "", sources: [] });
	await mount("?modelSpecId=foreign");
	await act(async () => latest.setEditorSources([source("plan-b", "-registered")], "plan-b"));
	await act(async () => latest.returnToList());
	await act(async () => latest.createModel("fact", ""));
	expect(container.querySelector("output")?.dataset.plan).toBe("");
	expect(container.textContent).toBe("");
});

it("clears only the source warning after references recover and keeps unsaved inputs", async () => {
	mocks.sources.mockRejectedValue(new Error("inventory unavailable"));
	await mount("?modelSpecId=foreign");
	await act(async () => latest.setDraft(current => current && "planId" in current ? {
		...current,
		name: "未保存修改",
		sourceRefs: [{
			kind: "TABLE", ref: "warehouse.source_table", layer: "ODS", role: "PRIMARY",
			alias: null, joinType: null, joinExpression: null, sourceBindingId: "bound-source",
			resolvedVersion: "v1", sortOrder: 0,
		}],
		fieldMappings: [{ targetField: "id", sourceField: "src_0.id" }],
	} : current));
	const dirtyDraft = latest.draft;
	mocks.sources.mockResolvedValue([source("plan-b", "-recovered")]);
	await act(async () => latest.refreshReferences());
	expect(latest.failure).toBeNull();
	expect(container.textContent).toBe("plan-b-source-recovered");
	expect(latest.draft).toBe(dirtyDraft);
	expect(latest.dirty).toBe(true);
});

it("keeps a permission failure when a later reference refresh succeeds", async () => {
	mocks.sources.mockRejectedValue({ response: { status: 403 } });
	await mount("?modelSpecId=foreign");
	const failure = latest.failure;
	expect(failure?.kind).toBe("permission");
	mocks.sources.mockResolvedValue([source("plan-b")]);
	await act(async () => latest.refreshReferences());
	expect(latest.failure).toBe(failure);
});

it("keeps other model failures when a later reference refresh succeeds", async () => {
	mocks.loadDraft.mockRejectedValue(new Error("模型编辑信息读取异常"));
	await mount("?modelSpecId=foreign");
	const failure = latest.failure;
	expect(failure?.message).toBe("模型编辑信息读取异常");
	await act(async () => latest.refreshReferences());
	expect(latest.failure).toBe(failure);
});

it("keeps the warning, candidates and dirty draft when source refresh still fails", async () => {
	mocks.sources.mockRejectedValue(new Error("inventory unavailable"));
	await mount("?modelSpecId=foreign");
	await act(async () => latest.setDraft(current => current ? { ...current, name: "未保存修改" } : current));
	const failure = latest.failure;
	const context = latest.context;
	const dirtyDraft = latest.draft;
	mocks.loadContext.mockResolvedValue({ ...base, standards: [{ id: "new-standard" }] });
	await act(async () => {
		await expect(latest.refreshReferences()).rejects.toThrow("inventory unavailable");
	});
	expect(latest.failure).toBe(failure);
	expect(latest.context).toBe(context);
	expect(latest.draft).toBe(dirtyDraft);
	expect(latest.dirty).toBe(true);
});

it.each(["catalog mutation", "return to directory"])("reads fresh tab context after %s", async (trigger) => {
    let cached: Promise<ModelWorkbenchContext> | null = null;
    let activate!: (active: boolean) => void;
    const scopeLoad = () => cached || (cached = mocks.loadContext());
    const scopeInvalidate = () => { cached = null; };
    function CachedTab() {
        const [active, setActive] = useState(trigger === "catalog mutation");
        activate = setActive;
        const scope = {
            active, params: new URLSearchParams(), setParams: vi.fn(),
            openModel: vi.fn(), openDimension: vi.fn(), create: vi.fn(), directory: vi.fn(),
            register: vi.fn(), unregister: vi.fn(), loadContext: scopeLoad, invalidateContext: scopeInvalidate,
        } as unknown as WorkbenchTabScopeValue;
        return <ModelWorkbenchTabScope.Provider value={scope}><Probe /></ModelWorkbenchTabScope.Provider>;
    }
    const router = createMemoryRouter([{ path: "/model", element: <CachedTab /> }], { initialEntries: ["/model"] });
    await act(async () => root.render(<RouterProvider router={router} />));
    expect(latest.context?.models).toContain(foreign);
    mocks.loadContext.mockResolvedValue({ ...base, models: [another] });
    if (trigger === "catalog mutation") await act(async () => mocks.catalogReload!());
    else {
        scopeInvalidate(); // the editor saved a change while the directory was hidden
        await act(async () => activate(true));
    }
    expect(latest.context?.models).toEqual([another]);
});
