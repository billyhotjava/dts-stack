// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

const state = vi.hoisted(() => ({ canRelease: true, deniedIds: [] as string[] }));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: state.canRelease } }),
	useModelAccess: (ids: string[]) => ({ data: Object.fromEntries(ids.map(id => [id, {
		canEdit: !state.deniedIds.includes(id), canManage: !state.deniedIds.includes(id),
	}])) }),
}));
vi.mock("./useModelPlanDepartments", () => ({
	useModelPlanDepartments: () => new Map(), planDepartmentOptionLabel: () => "测试部门",
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: vi.fn() }) }));
vi.mock("@/api/modelDeliveryStatusApi", async (original) => ({
	...await original<typeof import("@/api/modelDeliveryStatusApi")>(),
	getModelWorkbenchSummaries: vi.fn(async () => []),
}));
vi.mock("@/api/modelSpecApi", async (original) => ({
	...(await original<typeof import("@/api/modelSpecApi")>()),
	listModelWorkbenchCatalogPage: vi.fn(async () => ({
		content: models.map(model => ({ kind: "MODEL_SPEC", id: model.id, name: model.name,
			planId: model.planId, domainId: model.domainId, objectType: model.modelType,
			layer: model.layer, status: model.status, revision: model.revision })),
		totalElements: models.length, page: 0, size: 10, totalPages: 1,
	})),
}));
import { ModelWorkbenchCatalogList } from "./ModelWorkbenchCatalogList";

const models = ["own-model", "other-model"].map(id => ({
	id, name: id, planId: "plan-1", domainId: "domain-1", modelType: "APPLICATION", layer: "ADS",
	status: "DRAFT", revision: 1, compatibilityMode: "CANONICAL",
})) as ModelSpecView[];
let container: HTMLDivElement;
let root: Root;
const materialize = vi.fn();
const removeModels = vi.fn();
const props = {
	busy: false, canMaintain: true, models, dimensions: [], domains: [], failureMessage: "",
	onArchiveModel: vi.fn(), onCloneDimension: vi.fn(), onChooseDimension: vi.fn(), onChooseModel: vi.fn(),
	onCreate: vi.fn(), onGoToGraphDimension: vi.fn(), onGoToGraphModel: vi.fn(),
	onMaterialize: materialize, onRefresh: vi.fn(),
	onRemoveDimension: vi.fn(), onRemoveModel: vi.fn(), onRemoveModels: removeModels,
};
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", { writable: true, value: (media: string) => ({
		matches: false, media, addListener() {}, removeListener() {}, addEventListener() {}, removeEventListener() {},
	}) });
});
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	state.canRelease = true;
	state.deniedIds = [];
	materialize.mockClear();
	removeModels.mockClear();
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(async () => { await act(async () => root.unmount()); container.remove(); });
const render = async () => { await act(async () => root.render(<ModelWorkbenchCatalogList {...props} />)); };
const button = (text: string) => Array.from(container.querySelectorAll<HTMLButtonElement>("button"))
	.find(item => item.textContent?.replace(/\s+/g, "") === text.replace(/\s+/g, ""))!;

it("selects only editable models from the current page", async () => {
	state.deniedIds = ["other-model"];
	await render();
	const other = container.querySelector<HTMLInputElement>('input[aria-label="选择 other-model"]')!;
	expect(other.disabled).toBe(true);
	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')!.click());
	expect(other.checked).toBe(false);
	expect(button("生成构建发布单（1）").disabled).toBe(false);
	await act(async () => button("生成构建发布单（1）").click());
	expect(materialize).toHaveBeenCalledWith([models[0]]);
});

it("keeps editing available but disables delivery entry points without release duties", async () => {
	state.canRelease = false;
	await render();
	const rows = Array.from(container.querySelectorAll("tbody tr")).filter(row => row.textContent?.includes("-model"));
	expect(rows).toHaveLength(2);
	for (const row of rows) {
		const action = (text: string) => Array.from(row.querySelectorAll<HTMLButtonElement>("button"))
			.find(item => item.textContent?.replace(/\s+/g, "") === text.replace(/\s+/g, ""))!;
		expect(action("编辑").disabled).toBe(false);
		expect(action("关系图").disabled).toBe(false);
		expect(action("构建").disabled).toBe(true);
		expect(action("查看发布单")).toBeUndefined();
	}
	// Without release duties the models can still be selected for deletion, but not for building.
	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')!.click());
	expect(container.textContent).toContain("已选 2 项");
	expect(button("生成构建发布单（0）").disabled).toBe(true);
	expect(button("生成构建发布单（0）").title).toContain("没有发布职责");
	expect(button("删除（2）").disabled).toBe(false);
	await act(async () => button("删除（2）").click());
	expect(removeModels).toHaveBeenCalledWith(models);
	expect(materialize).not.toHaveBeenCalled();
});

it("shows per-action counts and removes the reverse modeling shortcut from the list toolbar", async () => {
	await render();
	expect(button("删除（0）").disabled).toBe(true);
	expect(button("生成构建发布单（0）").disabled).toBe(true);
	expect(Array.from(container.querySelectorAll("button")).some(item => item.textContent?.includes("逆向建模"))).toBe(false);
	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 own-model"]')!.click());
	expect(container.textContent).toContain("已选 1 项");
	expect(button("删除（1）").disabled).toBe(false);
	expect(button("生成构建发布单（1）").disabled).toBe(false);
	await act(async () => button("删除（1）").click());
	expect(removeModels).toHaveBeenCalledWith([models[0]]);
});
