// @vitest-environment jsdom

import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { DimensionDefinitionView } from "@/features/modeling/contracts/dimensionDefinitionContract";
import type { ModelSpecView } from "@/features/modeling/contracts/modelSpecV2Contract";
import { ModelWorkbenchCatalogList } from "./ModelWorkbenchCatalogList";

// 整树渲染在并行跑批下会超过 vitest 默认的 5s（单跑 <2s），放宽文件级超时避免假红。
vi.setConfig({ testTimeout: 20_000 });

beforeAll(() => {
	if (!window.matchMedia) {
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
	}
});

const apiMocks = vi.hoisted(() => ({
	getDeliveryStatus: vi.fn(),
	getSummaries: vi.fn(),
	listWorkbenchCatalogPage: vi.fn(),
}));
const accessState = vi.hoisted(() => ({ denied: false, unavailable: false }));
vi.mock("./useModelingAccess", () => ({
	useModelingAuthorization: () => ({ data: { canModel: true, canReleaseModels: true } }),
	useModelAccess: (ids: string[]) => ({
		isError: accessState.unavailable,
		data: Object.fromEntries(ids.map((id) => [id, { canEdit: !accessState.denied, canManage: !accessState.denied }])),
	}),
}));
const routerPush = vi.hoisted(() => vi.fn());
const planDepartmentState = vi.hoisted(() => ({ value: new Map<string, unknown>() }));
vi.mock("./useModelPlanDepartments", async (importOriginal) => ({
	...(await importOriginal<typeof import("./useModelPlanDepartments")>()),
	useModelPlanDepartments: () => planDepartmentState.value,
}));

vi.mock("@/api/modelSpecApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelSpecApi")>()),
	listModelWorkbenchCatalogPage: apiMocks.listWorkbenchCatalogPage,
}));
vi.mock("@/api/modelDeliveryStatusApi", async (importOriginal) => ({
	...(await importOriginal<typeof import("@/api/modelDeliveryStatusApi")>()),
	getModelDeliveryStatus: apiMocks.getDeliveryStatus,
	getModelWorkbenchSummaries: apiMocks.getSummaries,
}));

vi.mock("@/routes/hooks", () => ({ useRouter: () => ({ push: routerPush }) }));

let container: HTMLDivElement;
let root: Root;

const draftModel = {
	id: "model-draft",
	name: "日期维度表",
	modelType: "DIMENSION",
	layer: "DWD",
	status: "DRAFT",
	revision: 2,
	compatibilityMode: "CANONICAL",
	domainId: "domain-1",
	planId: "plan-1",
} as ModelSpecView;
const publishedModel = {
	...draftModel,
	id: "model-published",
	name: "订单明细表",
	modelType: "FACT",
	status: "PUBLISHED",
} as ModelSpecView;
const emptyDeliveryStatus = {
	modelRevision: 2,
	candidate: null,
	steps: [
		{ key: "materialization", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "quality", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "publication", state: "NOT_STARTED", matchesCurrentTarget: false, resourceId: null },
		{ key: "catalog", state: "UNKNOWN", matchesCurrentTarget: false, resourceId: null },
		{ key: "analysis", state: "UNKNOWN", matchesCurrentTarget: false, resourceId: null },
	],
} as never;

// F15 K1 summary row: the latest build of the current revision and the latest published version.
const summaryFor = (id: string, buildState?: string, publishedRevision?: number) => ({
	modelSpecId: id,
	modelRevision: 2,
	modelChecksum: null,
	readState: "OK",
	reasonCode: null,
	progress: {
		state:
			buildState === "SUCCEEDED"
				? "READY"
				: buildState === "RUNNING"
					? "PROCESSING"
					: buildState === "FAILED"
						? "NEEDS_ATTENTION"
						: "NOT_READY",
		reasonCode: "TEST",
		message:
			buildState === "SUCCEEDED"
				? "构建完成"
				: buildState === "RUNNING"
					? "正在构建数据"
					: buildState === "FAILED"
						? "构建失败"
						: "尚未构建",
		taskId: null,
		executionId: null,
		upstreams: [],
		observedAt: null,
	},
	build: buildState
		? {
				state: buildState,
				reasonCode: null,
				modelSpecId: id,
				modelRevision: 2,
				modelChecksum: "checksum",
				implementationRevision: 1,
				implementationChecksum: null,
				buildMode: "DATA_BUILD",
				environment: "dev",
				candidateId: null,
				runGroupId: null,
				targetRelation: "public.orders",
				matchesCurrentTarget: true,
				observedAt: null,
			}
		: null,
	publishedReadState: "OK",
	published: publishedRevision
		? {
				releaseId: `release-${id}`,
				modelRevision: publishedRevision,
				environment: "prod",
				publishedAt: "2026-09-20T02:00:00Z",
			}
		: null,
});

const currentDimension = {
	id: "dimension-current",
	name: "日期",
	systemCode: "DIM_DATE",
	domainId: "domain-1",
	status: "CURRENT",
	revision: 3,
} as DimensionDefinitionView;

beforeEach(() => {
	planDepartmentState.value = new Map();
	accessState.denied = false;
	accessState.unavailable = false;
	(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
	container = document.createElement("div");
	document.body.appendChild(container);
	root = createRoot(container);
	apiMocks.getDeliveryStatus.mockReset();
	apiMocks.getDeliveryStatus.mockResolvedValue(emptyDeliveryStatus);
	apiMocks.getSummaries.mockReset();
	apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map((id) => summaryFor(id)));
	routerPush.mockReset();
	apiMocks.listWorkbenchCatalogPage.mockReset();
	const content = [
		{
			kind: "DIMENSION_DEFINITION",
			id: currentDimension.id,
			name: currentDimension.name,
			code: currentDimension.systemCode,
			planId: null,
			domainId: currentDimension.domainId,
			objectType: "DIMENSION_DEFINITION",
			layer: null,
			status: currentDimension.status,
			revision: currentDimension.revision,
		},
		...[draftModel, publishedModel].map((model) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: model.implementationPolicy?.physicalName || "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		})),
	];
	apiMocks.listWorkbenchCatalogPage.mockImplementation(
		async (params: { query?: string; page: number; size: number }) => {
			const query = params.query?.toLowerCase();
			const filtered = query
				? content.filter((entry) =>
						[entry.name, entry.code, entry.objectType, entry.status].join(" ").toLowerCase().includes(query),
					)
				: content;
			return {
				content: filtered,
				totalElements: filtered.length,
				page: params.page,
				size: params.size,
				totalPages: filtered.length ? Math.ceil(filtered.length / params.size) : 0,
			};
		},
	);
});

afterEach(async () => {
	await act(async () => root.unmount());
	container.remove();
});

describe("ModelWorkbenchCatalogList", () => {
	it.each(["selected-plan", null])("keeps department catalog queries within %s", async (scopePlanId) => {
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					scopePlanId={scopePlanId}
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={[]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		if (scopePlanId)
			expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenCalledWith(expect.objectContaining({ planId: scopePlanId }));
		else expect(apiMocks.listWorkbenchCatalogPage).not.toHaveBeenCalled();
		expect(container.querySelector('[aria-label="按规划筛选"]')).toBeNull();
		// S10DC-171: a department without a public layer is an empty state, never a paging outage.
		expect(container.textContent).not.toContain("分页服务暂不可用");
		if (!scopePlanId) expect(container.textContent).toContain("当前部门暂无模型");
	});

    it("filters locally loaded unplanned drafts by backend readiness before paging", async () => {
        apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map(id => summaryFor(id,id===draftModel.id?"SUCCEEDED":"FAILED")));
        await act(async () => root.render(<ModelWorkbenchCatalogList
            busy={false} scopePlanId={null} canMaintain dimensions={[]} domains={[]} failureMessage=""
            models={[draftModel,publishedModel]} onCloneDimension={vi.fn()} onChooseDimension={vi.fn()}
            onChooseModel={vi.fn()} onCreate={vi.fn()} onGoToGraphDimension={vi.fn()} onGoToGraphModel={vi.fn()}
            onMaterialize={vi.fn()} onRefresh={vi.fn()} onRemoveDimension={vi.fn()} onRemoveModel={vi.fn()} onRemoveModels={vi.fn()}
        />));
        const select=container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]');
        await act(async () => {
            if(select){select.value="READY";select.dispatchEvent(new Event("change",{bubbles:true}));}
            await new Promise(resolve=>setTimeout(resolve,20));
        });
        await act(async () => {await new Promise(resolve=>setTimeout(resolve,20));});
        const rows=Array.from(container.querySelectorAll("tbody tr")).map(row=>row.textContent);
        expect(rows.some(text=>text?.includes(draftModel.name))).toBe(true);
        expect(rows.some(text=>text?.includes(publishedModel.name))).toBe(false);
        expect(apiMocks.listWorkbenchCatalogPage).not.toHaveBeenCalled();
    });

	it("still reports a real paging outage for a department that has a public layer", async () => {
		apiMocks.listWorkbenchCatalogPage.mockRejectedValueOnce(new Error("503"));
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					scopePlanId="selected-plan"
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={[]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		expect(container.textContent).toContain("分页服务暂不可用");
		expect(container.textContent).not.toContain("当前部门暂无模型");
	});

	it("shows searchable records with explicit edit and view actions", async () => {
		const onChooseModel = vi.fn();
		const onChooseDimension = vi.fn();
		const onCreate = vi.fn();
		const onRemoveModel = vi.fn();
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={onChooseDimension}
					onChooseModel={onChooseModel}
					onCreate={onCreate}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={onRemoveModel}
					onRemoveModels={vi.fn()}
				/>,
			),
		);

		expect(container.textContent).not.toContain("进入目录编辑器");
		const create = Array.from(container.querySelectorAll("button")).find((button) => button.textContent === "新建模型");
		expect(create).toBeDefined();
		await act(async () => create?.click());
		const createDimensionTable = Array.from(container.querySelectorAll("button")).find(
			(button) => button.textContent === "创建维度表",
		);
		await act(async () => createDimensionTable?.click());
		expect(onCreate).toHaveBeenCalledWith("dimension-table", "");

		expect(container.textContent).toContain("日期维度表");
		expect(container.textContent).toContain("订单明细表");
		expect(container.textContent).toContain("日期");
		// antd 给“恰好两个汉字”的带边框按钮自动插空格（编辑 → 编 辑），比对前先去掉空白。
		const label = (button: Element) => (button.textContent ?? "").replace(/\s/g, "");
		const edits = Array.from(container.querySelectorAll("button")).filter((button) => label(button) === "编辑");
		const views = Array.from(container.querySelectorAll("button")).filter((button) => label(button) === "查看");
		expect(edits).toHaveLength(2);
		expect(views).toHaveLength(0);
		expect(onChooseDimension).not.toHaveBeenCalled();
		const draftModelRow = Array.from(container.querySelectorAll("tr")).find((row) =>
			row.textContent?.includes("日期维度表"),
		);
		const modelEdit = Array.from(draftModelRow?.querySelectorAll("button") || []).find(
			(button) => label(button) === "编辑",
		);
		await act(async () => modelEdit?.click());
		expect(onChooseModel).toHaveBeenCalledWith(draftModel);
		const publishedModelRow = Array.from(container.querySelectorAll("tr")).find((row) =>
			row.textContent?.includes("订单明细表"),
		);
		const publishedEdit = Array.from(publishedModelRow?.querySelectorAll("button") || []).find(
			(button) => label(button) === "编辑",
		);
		await act(async () => publishedEdit?.click());
		expect(onChooseModel).toHaveBeenCalledWith(publishedModel);
		expect(Array.from(draftModelRow?.querySelectorAll("button") || []).map(label)).toContain("删除");
		expect(Array.from(draftModelRow?.querySelectorAll("button") || []).map(label)).not.toContain("归档");
        expect(Array.from(publishedModelRow?.querySelectorAll("button") || []).map(label)).toContain("删除");
        expect(Array.from(publishedModelRow?.querySelectorAll("button") || []).map(label)).not.toContain("归档");
        const statusFilter = container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]');
        expect(statusFilter?.options[0]?.textContent).toBe("全部状态");
        expect(Array.from(statusFilter?.options || []).map((option) => option.textContent)).toEqual(["全部状态","草稿","构建中","构建完成","构建失败"]);
        await act(async () => {
            if (statusFilter) { statusFilter.value="READY"; statusFilter.dispatchEvent(new Event("change",{bubbles:true})); }
        });
        expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({status:"READY",page:0}));
        await act(async () => {
            if (statusFilter) { statusFilter.value=""; statusFilter.dispatchEvent(new Event("change",{bubbles:true})); }
        });

		const search = container.querySelector<HTMLInputElement>('input[aria-label="搜索模型列表"]');
		await act(async () => {
			if (!search) return;
			const valueSetter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, "value")?.set;
			valueSetter?.call(search, "订单");
			search.dispatchEvent(new Event("input", { bubbles: true }));
		});
		expect(container.textContent).not.toContain("日期维度表");
		expect(container.textContent).toContain("订单明细表");
	});

	it.each(["individual", "page"])("selects models from one plan using %s selection", async (selection) => {
		const onMaterialize = vi.fn();
		const otherPlanModel = { ...publishedModel, id: "other-plan-model", name: "其他规划模型", planId: "plan-2" };
		const originalPage = await apiMocks.listWorkbenchCatalogPage({ page: 0, size: 10 });
		apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
			...originalPage,
			content: [
				...originalPage.content,
				{
					kind: "MODEL_SPEC",
					id: otherPlanModel.id,
					name: otherPlanModel.name,
					planId: otherPlanModel.planId,
					domainId: otherPlanModel.domainId,
					objectType: otherPlanModel.modelType,
					layer: otherPlanModel.layer,
					status: otherPlanModel.status,
					revision: otherPlanModel.revision,
				},
			],
			totalElements: originalPage.totalElements + 1,
		});
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) => ids.map((id) => summaryFor(id, "SUCCEEDED")));

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel, otherPlanModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		expect(container.textContent).toContain("构建完成");
		const dateSelection = container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]');
		const orderSelection = container.querySelector<HTMLInputElement>('input[aria-label="选择 订单明细表"]');
		if (selection === "individual") {
			await act(async () => dateSelection?.click());
			await act(async () => orderSelection?.click());
		} else {
			await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]')?.click());
		}
		expect(container.querySelector<HTMLInputElement>('input[aria-label="选择 其他规划模型"]')?.checked).toBe(false);
		const materialize = Array.from(container.querySelectorAll("button")).find((item) =>
			item.textContent?.includes("生成构建发布单（2）"),
		);
		await act(async () => materialize?.click());

		expect(onMaterialize).toHaveBeenCalledWith([draftModel, publishedModel]);
	});

	it("reads build and published summaries for the page in one request without other modules", async () => {
		apiMocks.getSummaries.mockImplementation(async (ids: string[]) =>
			ids.map((id) => (id === publishedModel.id ? summaryFor(id, "SUCCEEDED", 1) : summaryFor(id))),
		);

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={[draftModel, publishedModel]}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		expect(apiMocks.getSummaries).toHaveBeenCalledTimes(1);
		expect(apiMocks.getSummaries).toHaveBeenCalledWith(
			[draftModel.id, publishedModel.id],
			undefined,
			expect.any(AbortSignal),
		);
		expect(apiMocks.getDeliveryStatus).not.toHaveBeenCalled();
		const row = (name: string) =>
			Array.from(container.querySelectorAll("tr")).find((item) => item.textContent?.includes(name));
		expect(row("订单明细表")?.textContent).toContain("构建完成");
		expect(row("日期维度表")?.textContent).toContain("草稿");
		expect(container.textContent).not.toContain("发布情况");
		expect(container.textContent).not.toContain("资产已登记");
		expect(container.textContent).not.toContain("分析准备");
	});

	it("requests a server page and preserves model selection while paging", async () => {
		const models = Array.from({ length: 11 }, (_, index) => ({
			...draftModel,
			id: `model-${index + 1}`,
			name: `模型 ${index + 1}`,
		})) as ModelSpecView[];
		const entry = (model: ModelSpecView) => ({
			kind: "MODEL_SPEC" as const,
			id: model.id,
			name: model.name,
			code: "—",
			planId: model.planId,
			domainId: model.domainId,
			objectType: model.modelType,
			layer: model.layer,
			status: model.status,
			revision: model.revision,
		});
		apiMocks.listWorkbenchCatalogPage
			.mockResolvedValueOnce({
				content: models.slice(0, 10).map(entry),
				totalElements: 11,
				page: 0,
				size: 10,
				totalPages: 2,
			})
			.mockResolvedValueOnce({
				content: [{ ...entry(models[10]), revision: 3 }],
				totalElements: 11,
				page: 1,
				size: 10,
				totalPages: 2,
			});
		const onMaterialize = vi.fn();

		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());

		const selectPage = container.querySelector<HTMLInputElement>('input[aria-label="选择当前页"]');
		await act(async () => selectPage?.click());
		expect(container.textContent).toContain("生成构建发布单（10）");
		const next = container.querySelector<HTMLElement>(".ant-pagination-next");
		await act(async () => next?.dispatchEvent(new MouseEvent("click", { bubbles: true })));
		await act(async () => Promise.resolve());

		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 10 }));
		const last = container.querySelector<HTMLInputElement>('input[aria-label="选择 模型 11"]');
		expect(Array.from(last?.closest("tr")?.querySelectorAll("td") ?? []).map((cell) => cell.textContent)).toContain(
			"V3",
		);
		await act(async () => last?.click());
		const materialize = Array.from(container.querySelectorAll("button")).find((button) =>
			button.textContent?.includes("生成构建发布单（11）"),
		);
		await act(async () => materialize?.click());

		expect(onMaterialize).toHaveBeenCalledWith(models);
	});

	it("uses the server status matches for cross-page selection and keeps empty results unselectable", async () => {
		const readyModels = Array.from({ length: 11 }, (_, index) => ({
			...draftModel,
			id: `ready-model-${index}`,
			name: `已构建模型 ${index}`,
		}));
		const models = [...readyModels, publishedModel];
		let finishDraftQuery!: () => void;
		const draftQuery = new Promise<void>((resolve) => {
			finishDraftQuery = resolve;
		});
		apiMocks.listWorkbenchCatalogPage.mockImplementation(async ({ status, page, size }) => {
			if (status === "NOT_READY") await draftQuery;
			if (status === "NEEDS_ATTENTION") throw new Error("status lookup failed");
			const matches = status === "NOT_READY" ? [] : status === "READY" ? readyModels : models;
			return {
				content: matches.slice(page * size, (page + 1) * size).map((model) => ({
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
				matchingModelIds: status ? matches.map((model) => model.id) : undefined,
				totalElements: matches.length,
				page,
				size,
				totalPages: Math.ceil(matches.length / size),
			};
		});
		const onMaterialize = vi.fn();
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[]}
					domains={[]}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={onMaterialize}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		const button = (label: string) =>
			Array.from(container.querySelectorAll("button")).find((item) => item.textContent?.includes(label));
		const changeStatus = async (value: string) => {
			const filter = container.querySelector<HTMLSelectElement>('select[aria-label="按状态筛选"]')!;
			await act(async () => {
				filter.value = value;
				filter.dispatchEvent(new Event("change", { bubbles: true }));
			});
		};

		expect(button("全选当前筛选（12）")).toBeDefined();
		await changeStatus("NOT_READY");
		expect(button("全选当前筛选")).toBeUndefined();
		await act(async () => finishDraftQuery());
		expect(container.textContent).toContain("没有匹配模型");
		expect(button("全选当前筛选")).toBeUndefined();

		await changeStatus("NEEDS_ATTENTION");
		expect(container.textContent).toContain("状态筛选失败");
		expect(button("全选当前筛选")).toBeUndefined();

		await changeStatus("READY");
		const selectAll = button("全选当前筛选（11）");
		expect(selectAll).toBeDefined();
		await act(async () => selectAll?.click());
		await act(async () => button("生成构建发布单（11）")?.click());
		expect(onMaterialize).toHaveBeenCalledWith(readyModels);
	});
});

// F4: one unreadable model must not discard the other rows.
it("keeps successful summary rows when another model cannot be read", async () => {
	apiMocks.getSummaries.mockImplementation(async (ids: string[]) =>
		ids.map((id) =>
			id === draftModel.id
				? { ...summaryFor(id), readState: "FAILED", reasonCode: "MODEL_NOT_VISIBLE" }
				: summaryFor(id),
		),
	);
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				canMaintain
				dimensions={[]}
				domains={[]}
				failureMessage=""
				models={[draftModel, publishedModel]}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
	await act(async () => Promise.resolve());
	const rows = Array.from(container.querySelectorAll("tr"));
	expect(rows.find((row) => row.textContent?.includes(draftModel.name))?.textContent).toContain("状态读取失败");
	expect(rows.find((row) => row.textContent?.includes(publishedModel.name))?.textContent).not.toContain("状态读取失败");
});

async function renderPerformanceList(models: ModelSpecView[], detailsReady = true) {
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				detailsReady={detailsReady}
				canMaintain
				dimensions={[]}
				domains={[]}
				failureMessage=""
				models={models}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
}

it("marks every row unreadable when the summary request fails", async () => {
	apiMocks.getSummaries.mockRejectedValue(new Error("timeout"));
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	const rows = Array.from(container.querySelectorAll("tr")).filter((row) =>
		[draftModel.name, publishedModel.name].some((name) => row.textContent?.includes(name)),
	);
	expect(rows).toHaveLength(2);
	for (const row of rows) expect(row.textContent).toContain("状态读取失败");
});

it("aborts a stale summary request on refresh and ignores its late answer", async () => {
	const signals: AbortSignal[] = [];
	const completions: Array<() => void> = [];
	apiMocks.getSummaries.mockImplementation(
		(ids: string[], _environment: string | undefined, signal: AbortSignal) =>
			new Promise((resolve) => {
				signals.push(signal);
				completions.push(() => resolve(ids.map((id) => summaryFor(id, "SUCCEEDED"))));
			}),
	);
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	expect(signals).toHaveLength(1);
	await renderPerformanceList([draftModel, publishedModel]);
	await act(async () => Promise.resolve());
	expect(signals[0].aborted).toBe(true);
	expect(signals).toHaveLength(2);
	await act(async () => completions[0]());
	// The old request cannot complete the new generation.
	expect(container.textContent).toContain("读取中…");
	await act(async () => completions[1]());
	expect(container.textContent).not.toContain("读取中…");
	expect(container.textContent).toContain("构建完成");
});

it("keeps refresh available while editor options are unavailable", async () => {
	await renderPerformanceList([draftModel, publishedModel], false);
	const buttons = Array.from(container.querySelectorAll("button"));
	const label = (button: HTMLButtonElement) => button.textContent?.replace(/\s/g, "");
	expect(buttons.find((button) => label(button) === "新建模型")?.disabled).toBe(true);
	expect(buttons.find((button) => label(button) === "刷新")?.disabled).toBe(false);
	expect(buttons.find((button) => label(button) === "编辑")?.disabled).toBe(true);
});

it.each(["denied", "unavailable"] as const)("disables model edits when object authorization is %s", async (failure) => {
	accessState[failure] = true;
	await renderPerformanceList([draftModel]);
	const edits = Array.from(container.querySelectorAll("button")).filter(
		(button) => button.textContent?.replace(/\s/g, "") === "编辑",
	);
	expect(edits).toHaveLength(0);
	const buttons = Array.from(container.querySelectorAll("button"));
	expect(buttons.some((button) => button.textContent?.replace(/\s/g, "") === "查看")).toBe(true);
	const writes = buttons.filter((button) =>
		["删除", "归档", "生成构建发布单"].some((label) => button.textContent?.includes(label)),
	);
	expect(writes.length).toBeGreaterThan(0);
	expect(writes.every((button) => button.disabled)).toBe(true);
});

it.each(["ready", "request_failed", "ingestion_failed"])(
	"refreshes processing ingestion and stops with %s",
	async (ending) => {
		vi.useFakeTimers();
		try {
			let reads = 0;
			apiMocks.getSummaries.mockImplementation(async (ids: string[]) => {
				reads++;
				if (reads > 1 && ending === "request_failed") throw new Error("timeout");
				return ids.map((id) => {
					const row = summaryFor(
						id,
						reads > 1 && id === draftModel.id && ending === "ingestion_failed" ? "FAILED" : "SUCCEEDED",
					);
					if (reads === 1 && id === draftModel.id)
						row.progress = { ...row.progress, state: "PROCESSING", message: "正在导入数据" };
					return row;
				});
			});
			await renderPerformanceList([draftModel, publishedModel]);
			await act(async () => {
				await vi.advanceTimersByTimeAsync(0);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(1);
			expect(container.textContent).toContain("正在导入数据");
			await act(async () => {
				await vi.advanceTimersByTimeAsync(10000);
			});
			await act(async () => {
				await vi.advanceTimersByTimeAsync(0);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(2);
			const tableText = container.querySelector("table")?.textContent || "";
			expect(tableText).toContain(
				ending === "request_failed" ? "状态读取失败" : ending === "ingestion_failed" ? "构建失败" : "构建完成",
			);
			if (ending === "request_failed") expect(tableText).not.toContain("构建完成");
			await act(async () => {
				await vi.advanceTimersByTimeAsync(60000);
			});
			expect(apiMocks.getSummaries).toHaveBeenCalledTimes(2);
		} finally {
			vi.useRealTimers();
		}
	},
);

it("distinguishes reusable dimension definitions from department-owned model tables", async () => {
	await act(async () =>
		root.render(
			<ModelWorkbenchCatalogList
				busy={false}
				canMaintain
				scopePlanId="plan-1"
				dimensions={[currentDimension]}
				domains={[]}
				failureMessage=""
				models={[draftModel, publishedModel]}
				onCloneDimension={vi.fn()}
				onChooseDimension={vi.fn()}
				onChooseModel={vi.fn()}
				onCreate={vi.fn()}
				onGoToGraphDimension={vi.fn()}
				onGoToGraphModel={vi.fn()}
				onMaterialize={vi.fn()}
				onRefresh={vi.fn()}
				onRemoveDimension={vi.fn()}
				onRemoveModel={vi.fn()}
				onRemoveModels={vi.fn()}
			/>,
		),
	);
	await act(async () => Promise.resolve());
	const definition = Array.from(container.querySelectorAll("tbody tr")).find((row) =>
		row.textContent?.includes("DIM_DATE"),
	);
	expect(definition).toBeUndefined();
    expect(container.textContent).not.toContain("维度定义（共享）");
});

describe("ModelWorkbenchCatalogList departments", () => {
	const otherDepartmentModel = {
		...publishedModel,
		id: "other-department-model",
		name: "专利登记表",
		planId: "plan-2",
	} as ModelSpecView;
	const unplannedModel = {
		...draftModel,
		id: "unplanned-model",
		name: "无规划草稿",
		planId: null,
	} as never as ModelSpecView;
	const twoDepartments = () =>
		new Map([
			["plan-1", { planId: "plan-1", planName: "部门公共层", departmentCode: "1204", departmentName: "规划部" }],
			["plan-2", { planId: "plan-2", planName: "部门公共层", departmentCode: "1203", departmentName: "信息部" }],
		]);
	const renderList = async (models: ModelSpecView[]) => {
		const page = await apiMocks.listWorkbenchCatalogPage({ page: 0, size: 10 });
		const extra = models
			.filter((model) => model.id !== draftModel.id && model.id !== publishedModel.id)
			.map((model) => ({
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
			}));
		apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
			...page,
			content: [...page.content, ...extra],
			totalElements: page.totalElements + extra.length,
		});
		await act(async () =>
			root.render(
				<ModelWorkbenchCatalogList
					busy={false}
					canMaintain
					dimensions={[currentDimension]}
					domains={[{ id: "domain-1", code: "finance", name: "财务域" }] as never}
					failureMessage=""
					models={models}
					onCloneDimension={vi.fn()}
					onChooseDimension={vi.fn()}
					onChooseModel={vi.fn()}
					onCreate={vi.fn()}
					onGoToGraphDimension={vi.fn()}
					onGoToGraphModel={vi.fn()}
					onMaterialize={vi.fn()}
					onRefresh={vi.fn()}
					onRemoveDimension={vi.fn()}
					onRemoveModel={vi.fn()}
					onRemoveModels={vi.fn()}
				/>,
			),
		);
		await act(async () => Promise.resolve());
	};
	const row = (name: string) =>
		Array.from(container.querySelectorAll("tbody tr")).find((item) => item.textContent?.includes(name));

	it("shows the owning department and filters by it when several departments are visible", async () => {
		planDepartmentState.value = twoDepartments();
		await renderList([draftModel, publishedModel, otherDepartmentModel]);

		expect(Array.from(container.querySelectorAll("th")).map((th) => th.textContent)).toContain("所属部门");
		expect(row("订单明细表")?.textContent).toContain("规划部");
		expect(row("专利登记表")?.textContent).toContain("信息部");
		expect(row("DIM_DATE")).toBeUndefined();

		const filter = container.querySelector<HTMLSelectElement>('select[aria-label="按所属部门筛选"]');
		expect(Array.from(filter?.options || []).map((option) => option.textContent)).toEqual([
			"全部部门",
			"规划部",
			"信息部",
		]);
		await act(async () => {
			if (filter) {
				filter.value = "plan-2";
				filter.dispatchEvent(new Event("change", { bubbles: true }));
			}
		});
		expect(apiMocks.listWorkbenchCatalogPage).toHaveBeenLastCalledWith(expect.objectContaining({ planId: "plan-2" }));
	});

	it("keeps the list unchanged for an account that sees only its own department", async () => {
		planDepartmentState.value = new Map([
			["plan-1", { planId: "plan-1", planName: "部门公共层", departmentCode: "1204", departmentName: "规划部" }],
		]);
		await renderList([draftModel, publishedModel]);

		expect(Array.from(container.querySelectorAll("th")).map((th) => th.textContent)).not.toContain("所属部门");
		expect(container.querySelector('select[aria-label="按所属部门筛选"]')).toBeNull();
	});

	it("explains why another department's model cannot join the batch", async () => {
		planDepartmentState.value = twoDepartments();
		await renderList([draftModel, publishedModel, otherDepartmentModel]);

		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]')?.click());
		const other = container.querySelector<HTMLInputElement>('input[aria-label="选择 专利登记表"]');
		expect(other?.disabled).toBe(true);
		expect(other?.title).toBe("只能批量选择同一部门的模型；已选模型属于“规划部”");
		expect(container.querySelector<HTMLInputElement>('input[aria-label="选择 订单明细表"]')?.disabled).toBe(false);
	});

	it("never mixes a model without a plan into a planned batch", async () => {
		await renderList([unplannedModel, draftModel]);

		await act(async () => container.querySelector<HTMLInputElement>('input[aria-label="选择 无规划草稿"]')?.click());
		expect(container.querySelector<HTMLInputElement>('input[aria-label="选择 日期维度表"]')?.disabled).toBe(true);
	});
});

it("re-reads server rows after a model is removed from the refreshed context", async () => {
	const props = {
		busy: false,
		canMaintain: true,
		dimensions: [],
		domains: [],
		failureMessage: "",
		models: [draftModel],
		onArchiveModel: vi.fn(),
		onCloneDimension: vi.fn(),
		onChooseDimension: vi.fn(),
		onChooseModel: vi.fn(),
		onCreate: vi.fn(),
		onGoToGraphDimension: vi.fn(),
		onGoToGraphModel: vi.fn(),
		onMaterialize: vi.fn(),
		onRefresh: vi.fn(),
		onRemoveDimension: vi.fn(),
		onRemoveModel: vi.fn(),
		onRemoveModels: vi.fn(),
	};
	await act(async () => root.render(<ModelWorkbenchCatalogList {...props} />));
	expect(container.textContent).toContain(draftModel.name);
	apiMocks.listWorkbenchCatalogPage.mockResolvedValue({
		content: [],
		totalElements: 0,
		page: 0,
		size: 10,
		totalPages: 0,
	});
	await act(async () => root.render(<ModelWorkbenchCatalogList {...props} models={[]} />));
	expect(container.textContent).not.toContain(draftModel.name);
});
