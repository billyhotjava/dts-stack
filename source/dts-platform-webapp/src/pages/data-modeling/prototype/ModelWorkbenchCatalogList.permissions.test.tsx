// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, expect, it, vi } from "vitest";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";

const state = vi.hoisted(() => ({ canRelease: true, deniedIds: [] as string[] }));
const routerPush = vi.hoisted(() => vi.fn());
const apiMocks = vi.hoisted(() => ({
	previewModelDeletion: vi.fn(),
	deleteModelSpec: vi.fn(),
}));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: state.canRelease } }),
	useModelAccess: (ids: string[]) => ({
		data: Object.fromEntries(
			ids.map((id) => [
				id,
				{
					canEdit: !state.deniedIds.includes(id),
					canManage: !state.deniedIds.includes(id),
				},
			]),
		),
	}),
}));
vi.mock("./useModelPlanDepartments", () => ({
	useModelPlanDepartments: () => new Map(),
	planDepartmentOptionLabel: () => "测试部门",
}));
vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: routerPush }) }));
vi.mock("@/api/modelDeliveryStatusApi", async (original) => ({
	...(await original<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelWorkbenchSummaries: vi.fn(async () => []),
}));
vi.mock("@/api/modelSpecApi", async (original) => ({
	...(await original<typeof import("@/api/modelSpecApi")>()),
	previewModelDeletion: apiMocks.previewModelDeletion,
	deleteModelSpec: apiMocks.deleteModelSpec,
	listModelWorkbenchCatalogPage: vi.fn(async () => ({
		content: models.map((model) => ({
			kind: "MODEL_SPEC",
			id: model.id,
			name: model.name,
			code: `ads_${model.id}`,
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
			updatedAt: model.updatedAt,
		})),
		totalElements: models.length,
		page: 0,
		size: 10,
		totalPages: 1,
	})),
}));
import { ModelWorkbenchCatalogList } from "./ModelWorkbenchCatalogList";

const models = ["own-model", "other-model"].map((id) => ({
	id,
	name: id,
	planId: "plan-1",
	domainId: "domain-1",
	modelType: "APPLICATION",
	layer: "ADS",
	status: "DRAFT",
	revision: 1,
	checksum: `chk-${id}`,
	compatibilityMode: "CANONICAL",
	updatedAt: "2026-11-20T08:00:00Z",
})) as ModelSpecView[];
let container: HTMLDivElement;
let root: Root;
const materialize = vi.fn();
const removeModels = vi.fn();
const onRefresh = vi.fn();
const props = {
	busy: false,
	canMaintain: true,
	models,
	dimensions: [],
	domains: [],
	failureMessage: "",
	onCloneDimension: vi.fn(),
	onChooseDimension: vi.fn(),
	onChooseModel: vi.fn(),
	onCreate: vi.fn(),
	onGoToGraphDimension: vi.fn(),
	onGoToGraphModel: vi.fn(),
	onMaterialize: materialize,
	onRefresh,
	onRemoveDimension: vi.fn(),
	onRemoveModel: vi.fn(),
	onRemoveModels: removeModels,
};
beforeAll(() => {
	Object.defineProperty(window, "matchMedia", {
		writable: true,
		value: (media: string) => ({
			matches: false,
			media,
			addListener() {},
			removeListener() {},
			addEventListener() {},
			removeEventListener() {},
		}),
	});
});
beforeEach(() => {
	Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
	state.canRelease = true;
	state.deniedIds = [];
	materialize.mockClear();
	removeModels.mockClear();
	onRefresh.mockClear();
	routerPush.mockClear();
	apiMocks.previewModelDeletion.mockReset().mockResolvedValue({ modelCount: 2, taskCount: 0, runCount: 0 });
	apiMocks.deleteModelSpec.mockReset().mockResolvedValue(undefined);
	container = document.createElement("div");
	document.body.append(container);
	root = createRoot(container);
});
afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});
const render = async () => {
	await act(async () => root.render(<ModelWorkbenchCatalogList {...props} />));
};
const button = (text: string, scope: ParentNode = document.body) =>
	Array.from(scope.querySelectorAll<HTMLButtonElement>("button")).find(
		(item) => item.textContent?.replace(/\s+/g, "") === text.replace(/\s+/g, ""),
	)!;

it("selects only editable models from the current page and confirms batch deploy", async () => {
	state.deniedIds = ["other-model"];
	await render();
	const other = container.querySelector<HTMLInputElement>('input[aria-label="选择 other-model"]')!;
	expect(other.disabled).toBe(true);
	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')!.click());
	expect(other.checked).toBe(false);
	expect(button("批量部署结构（1）", container).disabled).toBe(false);
	await act(async () => button("批量部署结构（1）", container).click());
	await act(async () => button("确认进入结构部署（1）").click());
	expect(materialize).toHaveBeenCalledWith([models[0]]);
});

it("keeps open/versions/delete available within 3 row actions and disables batch deploy/publish without release duties", async () => {
	state.canRelease = false;
	await render();
	const rows = Array.from(container.querySelectorAll("tbody tr")).filter((row) => row.textContent?.includes("-model"));
	expect(rows).toHaveLength(2);
	for (const row of rows) {
		const rowButtons = Array.from(row.querySelectorAll<HTMLButtonElement>("td:last-child button"));
		expect(rowButtons.length).toBeLessThanOrEqual(3);
		const action = (text: string) =>
			rowButtons.find((item) => item.textContent?.replace(/\s+/g, "") === text.replace(/\s+/g, ""))!;
		expect(action("打开").disabled).toBe(false);
		expect(action("版本记录").disabled).toBe(false);
		expect(action("删除").disabled).toBe(false);
		expect(action("查看发布单")).toBeUndefined();
	}
	// Without release duties models can still be selected for batch delete, but deploy/publish explain the reason.
	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')!.click());
	expect(container.textContent).toContain("已选 2 项");
	expect(button("批量部署结构（0）", container).disabled).toBe(true);
	expect(button("批量部署结构（0）", container).title).toContain("没有发布职责");
	expect(button("批量发布版本（0）", container).disabled).toBe(true);
	expect(button("批量发布版本（0）", container).title).toContain("没有发布职责");
	expect(button("批量删除（2）", container).disabled).toBe(false);
	await act(async () => button("批量删除（2）", container).click());
	await act(async () => button("确认永久删除（2）").click());
	expect(apiMocks.deleteModelSpec).toHaveBeenCalledTimes(2);
	expect(materialize).not.toHaveBeenCalled();
});

it("keeps idle list toolbar converged to <= 3 primary actions and reveals batch bar only when selected", async () => {
	await render();
	const toolbarButtons = Array.from(
		container.querySelectorAll<HTMLButtonElement>('[role="toolbar"][aria-label="列表主操作"] button'),
	);
	expect(toolbarButtons).toHaveLength(3);
	expect(toolbarButtons.map((item) => item.textContent?.replace(/\s+/g, ""))).toEqual(["刷新", "逆向建模", "新建模型"]);
	expect(container.querySelector('section[aria-label="批量操作"]')).toBeNull();

	await act(async () => button("逆向建模", container).click());
	expect(routerPush).toHaveBeenCalledWith("/data-modeling/dimensions/reverse");

	await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 own-model"]')!.click());
	expect(container.querySelector('section[aria-label="批量操作"]')).not.toBeNull();
	expect(container.textContent).toContain("已选 1 项");
	expect(button("批量删除（1）", container).disabled).toBe(false);
	expect(button("批量部署结构（1）", container).disabled).toBe(false);
});
